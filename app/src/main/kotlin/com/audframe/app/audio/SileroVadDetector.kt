package com.audframe.app.audio

import android.content.Context
import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/**
 * Per-frame VAD inference output aligned to 16 kHz / 512-sample (32 ms) framing.
 *
 * In mono mode [rightProbability] is `null` and [speechProbability] equals [leftProbability].
 * In stereo mode both channels are evaluated independently and
 * [speechProbability] equals `maxOf(leftProbability, rightProbability)`, so silence is declared
 * only when both channels stay below the speech threshold.
 */
data class VadFrameResult(
    val speechProbability: Float,
    val leftProbability: Float,
    val rightProbability: Float?,
    val frameDurationMs: Long = SileroVadDetector.FRAME_DURATION_MS,
)

/**
 * Supported Silero VAD ONNX graph schemas auto-detected from input tensor names.
 */
enum class SileroModelSchema {
    /** Silero VAD v5 (`input[1, 576]` with 64-sample context + `state[2, 1, 128]` + `sr` -> `output`, `stateN`). */
    V5_COMBINED_STATE,

    /** Silero VAD v4 (`input[1, 512]` + `h[2, 1, 64]` + `c[2, 1, 64]` + `sr` -> `output`, `hn`, `cn`). */
    V4_SPLIT_HC,
}

/**
 * Per-channel recurrent hidden state and pre-allocated input scratch buffer.
 *
 * Stereo mode maintains two strictly isolated instances so left and right channels never share
 * recurrent memory or trailing 64-sample context.
 */
class VadChannelState {
    internal val v5State: FloatArray = FloatArray(SileroVadDetector.V5_STATE_SIZE)
    internal val v5Context: FloatArray = FloatArray(SileroVadDetector.V5_CONTEXT_SAMPLES)
    internal val v5InputBuffer: FloatArray = FloatArray(SileroVadDetector.V5_INPUT_SAMPLES)
    internal val v4H: FloatArray = FloatArray(SileroVadDetector.V4_HIDDEN_SIZE)
    internal val v4C: FloatArray = FloatArray(SileroVadDetector.V4_HIDDEN_SIZE)

    fun reset() {
        v5State.fill(0f)
        v5Context.fill(0f)
        v5InputBuffer.fill(0f)
        v4H.fill(0f)
        v4C.fill(0f)
    }
}

/**
 * Pure-JVM testable inference seam hiding native VAD runtime JNI calls from framing and state logic.
 */
internal interface VadInferenceBackend : AutoCloseable {
    val schema: SileroModelSchema

    /**
     * When `true`, the backend manages per-channel recurrent hidden states and trailing context
     * natively (e.g., Sherpa-ONNX [Vad]), so [SileroVadDetector] routes frames directly to
     * [inferNativeFrame] and resets via [resetNative].
     */
    val usesNativeChannelState: Boolean
        get() = false

    /**
     * Runs v5 inference on [input576] (`[64 context | 512 frame]`) using [state] (`[2, 1, 128]`),
     * writing updated `stateN` back into [state] in place to avoid per-frame allocations.
     */
    fun inferV5(input576: FloatArray, state: FloatArray): Float =
        throw UnsupportedOperationException("inferV5 is not supported by this backend")

    /**
     * Runs v4 inference on [input512] using [h] and [c] (`[2, 1, 64]` each),
     * writing updated `hn` and `cn` back into [h] and [c] in place.
     */
    fun inferV4(input512: FloatArray, h: FloatArray, c: FloatArray): Float =
        throw UnsupportedOperationException("inferV4 is not supported by this backend")

    /**
     * Runs single-frame 512-sample inference using backend-managed native per-channel state.
     */
    fun inferNativeFrame(frame512: FloatArray, isRightChannel: Boolean): Float =
        throw UnsupportedOperationException("inferNativeFrame is not supported by this backend")

    /**
     * Resets any backend-managed native per-channel recurrent state.
     */
    fun resetNative() = Unit
}

/**
 * Detects the Silero VAD ONNX tensor schema from the session's input tensor names.
 */
internal fun detectSileroModelSchema(inputNames: Set<String>): SileroModelSchema = when {
    "state" in inputNames -> SileroModelSchema.V5_COMBINED_STATE
    "h" in inputNames && "c" in inputNames -> SileroModelSchema.V4_SPLIT_HC
    else -> throw IllegalArgumentException(
        "Unsupported Silero VAD ONNX input signature: $inputNames (expected v5 'state' or v4 'h'+'c')",
    )
}

/**
 * Production Sherpa-ONNX Silero VAD backend sharing the single `libonnxruntime.so` bundled by
 * `sherpa-onnx`.
 *
 * Maintains a primary native [Vad] instance for mono/left channel inference and lazily creates an
 * independent [rightVad] instance on demand for stereo recordings so left and right recurrent
 * hidden states remain strictly isolated.
 */
internal class SherpaSileroVadBackend(
    private val assetManager: AssetManager?,
    private val assetPath: String,
    private val sampleRate: Int = SileroVadDetector.SAMPLE_RATE,
    private val onCloseCleanup: (() -> Unit)? = null,
) : VadInferenceBackend {

    override val schema: SileroModelSchema = SileroModelSchema.V5_COMBINED_STATE
    override val usesNativeChannelState: Boolean = true

    private val config: VadModelConfig = VadModelConfig(
        sileroVadModelConfig = SileroVadModelConfig(
            model = assetPath,
            threshold = DEFAULT_THRESHOLD,
            minSilenceDuration = DEFAULT_MIN_SILENCE_DURATION_SEC,
            minSpeechDuration = DEFAULT_MIN_SPEECH_DURATION_SEC,
            windowSize = SileroVadDetector.FRAME_SAMPLES,
            maxSpeechDuration = DEFAULT_MAX_SPEECH_DURATION_SEC,
        ),
        sampleRate = sampleRate,
        numThreads = 1,
        debug = false,
    )

    private val leftVad: Vad = Vad(assetManager = assetManager, config = config)
    private var rightVad: Vad? = null

    @Volatile
    private var closed: Boolean = false

    @Synchronized
    override fun inferNativeFrame(frame512: FloatArray, isRightChannel: Boolean): Float {
        check(!closed) { "SherpaSileroVadBackend has been closed" }
        val vad = if (isRightChannel) {
            rightVad ?: Vad(assetManager = assetManager, config = config).also { rightVad = it }
        } else {
            leftVad
        }
        return vad.compute(frame512)
    }

    @Synchronized
    override fun resetNative() {
        check(!closed) { "SherpaSileroVadBackend has been closed" }
        leftVad.reset()
        rightVad?.reset()
    }

    @Synchronized
    override fun close() {
        if (closed) {
            return
        }
        closed = true
        runCatching { leftVad.release() }
        runCatching { rightVad?.release() }
        rightVad = null
        runCatching { onCloseCleanup?.invoke() }
    }

    private companion object {
        const val DEFAULT_THRESHOLD: Float = 0.5f
        const val DEFAULT_MIN_SILENCE_DURATION_SEC: Float = 0.6f
        const val DEFAULT_MIN_SPEECH_DURATION_SEC: Float = 0.25f
        const val DEFAULT_MAX_SPEECH_DURATION_SEC: Float = 28.0f
    }
}

/**
 * On-device Silero VAD (ONNX) streaming detector for 16 kHz / 512-sample (32 ms) audio frames.
 *
 * Maintains two completely independent [VadChannelState] instances for stereo mode while sharing
 * one underlying inference backend. Directly feeds [com.audframe.core.domain.audio.VadSplitPolicy].
 */
class SileroVadDetector internal constructor(
    private val backend: VadInferenceBackend,
) : AutoCloseable {

    private val leftState = VadChannelState()
    private val rightState = VadChannelState()

    // Pre-allocated streaming buffers reused across calls to minimize GC pressure.
    private val leftFrameBuffer = FloatArray(FRAME_SAMPLES)
    private val rightFrameBuffer = FloatArray(FRAME_SAMPLES)
    private var bufferedSampleCount: Int = 0

    private val pendingPcmBytes = ByteArray(STEREO_SAMPLE_BYTES)
    private var pendingPcmByteCount: Int = 0
    private var activeStreamChannelCount: Int = 0

    private var closed: Boolean = false

    val modelSchema: SileroModelSchema
        get() = backend.schema

    /**
     * Runs VAD inference on a single 16 kHz mono frame of exactly [FRAME_SAMPLES] normalized floats.
     */
    @Synchronized
    fun processMonoFrame(frame512: FloatArray): VadFrameResult {
        ensureOpen()
        require(frame512.size == FRAME_SAMPLES) {
            "Mono VAD frame must have exactly $FRAME_SAMPLES samples, got ${frame512.size}"
        }
        return processMonoFrameInternal(frame512)
    }

    /**
     * Runs independent VAD inference on both left and right 16 kHz frames (each [FRAME_SAMPLES]).
     *
     * Returns [VadFrameResult.speechProbability] as `maxOf(leftProbability, rightProbability)`.
     */
    @Synchronized
    fun processStereoFrame(left512: FloatArray, right512: FloatArray): VadFrameResult {
        ensureOpen()
        require(left512.size == FRAME_SAMPLES) {
            "Left VAD frame must have exactly $FRAME_SAMPLES samples, got ${left512.size}"
        }
        require(right512.size == FRAME_SAMPLES) {
            "Right VAD frame must have exactly $FRAME_SAMPLES samples, got ${right512.size}"
        }
        return processStereoFrameInternal(left512, right512)
    }

    /**
     * Streams arbitrary-length 16-bit Little-Endian PCM bytes through internal framing buffers,
     * normalizing samples to `[-1.0f, 1.0f]` (`sample / 32768f`), deinterleaving stereo pairs
     * `[L0, R0, L1, R1, ...]`, and emitting one [VadFrameResult] per completed 512-sample frame.
     */
    @Synchronized
    fun processPcm16(
        pcmBytes: ByteArray,
        offset: Int = 0,
        length: Int = pcmBytes.size,
        channelCount: Int,
    ): List<VadFrameResult> {
        ensureOpen()
        require(channelCount == 1 || channelCount == 2) {
            "Unsupported channelCount: $channelCount (expected 1 or 2)"
        }
        require(offset >= 0 && length >= 0 && offset + length <= pcmBytes.size) {
            "Invalid PCM slice: offset=$offset length=$length size=${pcmBytes.size}"
        }
        if (length == 0) {
            return emptyList()
        }

        if (activeStreamChannelCount != 0 && activeStreamChannelCount != channelCount) {
            // Channel layout changed without reset(): discard stale partial stream buffers to avoid misalignment.
            bufferedSampleCount = 0
            pendingPcmByteCount = 0
        }
        activeStreamChannelCount = channelCount

        val sampleStrideBytes = if (channelCount == 1) MONO_SAMPLE_BYTES else STEREO_SAMPLE_BYTES
        var results: MutableList<VadFrameResult>? = null
        var cursor = offset
        val end = offset + length

        // Complete any pending partial sample bytes carried over from the previous call.
        if (pendingPcmByteCount > 0) {
            while (pendingPcmByteCount < sampleStrideBytes && cursor < end) {
                pendingPcmBytes[pendingPcmByteCount] = pcmBytes[cursor]
                pendingPcmByteCount += 1
                cursor += 1
            }
            if (pendingPcmByteCount == sampleStrideBytes) {
                appendNormalizedSample(pendingPcmBytes, 0, channelCount)
                pendingPcmByteCount = 0
                if (bufferedSampleCount == FRAME_SAMPLES) {
                    val result = emitBufferedFrame(channelCount)
                    if (results == null) results = ArrayList(2)
                    results.add(result)
                }
            }
        }

        // Fast path over contiguous full samples in the caller's byte array.
        while (cursor + sampleStrideBytes <= end) {
            appendNormalizedSample(pcmBytes, cursor, channelCount)
            cursor += sampleStrideBytes
            if (bufferedSampleCount == FRAME_SAMPLES) {
                val result = emitBufferedFrame(channelCount)
                if (results == null) {
                    val remainingFramesEstimate = ((end - cursor) / (sampleStrideBytes * FRAME_SAMPLES)) + 1
                    results = ArrayList(remainingFramesEstimate)
                }
                results.add(result)
            }
        }

        // Stash remaining 1..(sampleStrideBytes - 1) tail bytes for the next call.
        while (cursor < end) {
            pendingPcmBytes[pendingPcmByteCount] = pcmBytes[cursor]
            pendingPcmByteCount += 1
            cursor += 1
        }

        return results ?: emptyList()
    }

    /**
     * Clears left/right recurrent hidden states, v5 trailing context windows, and pending stream buffers.
     * Call at chunk rollover or new session start.
     */
    @Synchronized
    fun reset() {
        ensureOpen()
        leftState.reset()
        rightState.reset()
        if (backend.usesNativeChannelState) {
            backend.resetNative()
        }
        bufferedSampleCount = 0
        pendingPcmByteCount = 0
        activeStreamChannelCount = 0
    }

    /**
     * Idempotently closes the underlying ONNX Runtime session and native resources.
     * Any subsequent processing or [reset] call fails fast with [IllegalStateException].
     */
    @Synchronized
    override fun close() {
        if (closed) {
            return
        }
        closed = true
        bufferedSampleCount = 0
        pendingPcmByteCount = 0
        activeStreamChannelCount = 0
        leftState.reset()
        rightState.reset()
        backend.close()
    }

    private fun appendNormalizedSample(bytes: ByteArray, index: Int, channelCount: Int) {
        val leftShort = ((bytes[index].toInt() and 0xFF) or (bytes[index + 1].toInt() shl 8)).toShort()
        leftFrameBuffer[bufferedSampleCount] = leftShort.toFloat() * PCM16_INV_SCALE
        if (channelCount == 2) {
            val rightShort = ((bytes[index + 2].toInt() and 0xFF) or (bytes[index + 3].toInt() shl 8)).toShort()
            rightFrameBuffer[bufferedSampleCount] = rightShort.toFloat() * PCM16_INV_SCALE
        }
        bufferedSampleCount += 1
    }

    private fun emitBufferedFrame(channelCount: Int): VadFrameResult {
        bufferedSampleCount = 0
        return if (channelCount == 1) {
            processMonoFrameInternal(leftFrameBuffer)
        } else {
            processStereoFrameInternal(leftFrameBuffer, rightFrameBuffer)
        }
    }

    private fun processMonoFrameInternal(frame512: FloatArray): VadFrameResult {
        val leftProb = inferChannel(frame512, leftState, isRightChannel = false)
        return VadFrameResult(
            speechProbability = leftProb,
            leftProbability = leftProb,
            rightProbability = null,
            frameDurationMs = FRAME_DURATION_MS,
        )
    }

    private fun processStereoFrameInternal(left512: FloatArray, right512: FloatArray): VadFrameResult {
        val leftProb = inferChannel(left512, leftState, isRightChannel = false)
        val rightProb = inferChannel(right512, rightState, isRightChannel = true)
        return VadFrameResult(
            speechProbability = maxOf(leftProb, rightProb),
            leftProbability = leftProb,
            rightProbability = rightProb,
            frameDurationMs = FRAME_DURATION_MS,
        )
    }

    private fun inferChannel(
        frame512: FloatArray,
        state: VadChannelState,
        isRightChannel: Boolean,
    ): Float {
        val rawProbability = if (backend.usesNativeChannelState) {
            backend.inferNativeFrame(frame512, isRightChannel)
        } else {
            when (backend.schema) {
                SileroModelSchema.V5_COMBINED_STATE -> {
                    System.arraycopy(state.v5Context, 0, state.v5InputBuffer, 0, V5_CONTEXT_SAMPLES)
                    System.arraycopy(frame512, 0, state.v5InputBuffer, V5_CONTEXT_SAMPLES, FRAME_SAMPLES)
                    val prob = backend.inferV5(state.v5InputBuffer, state.v5State)
                    System.arraycopy(
                        frame512,
                        FRAME_SAMPLES - V5_CONTEXT_SAMPLES,
                        state.v5Context,
                        0,
                        V5_CONTEXT_SAMPLES,
                    )
                    prob
                }

                SileroModelSchema.V4_SPLIT_HC -> {
                    backend.inferV4(frame512, state.v4H, state.v4C)
                }
            }
        }
        return if (rawProbability.isNaN()) 0f else rawProbability.coerceIn(0f, 1f)
    }

    private fun ensureOpen() {
        check(!closed) { "SileroVadDetector has been closed" }
    }

    companion object {
        const val SAMPLE_RATE: Int = 16_000
        const val FRAME_SAMPLES: Int = 512
        const val FRAME_DURATION_MS: Long = 32L
        const val V5_CONTEXT_SAMPLES: Int = 64
        const val V5_INPUT_SAMPLES: Int = V5_CONTEXT_SAMPLES + FRAME_SAMPLES
        const val V5_STATE_SIZE: Int = 2 * 1 * 128
        const val V4_HIDDEN_SIZE: Int = 2 * 1 * 64
        const val DEFAULT_MODEL_ASSET_PATH: String = "models/silero_vad.onnx"

        private const val MONO_SAMPLE_BYTES: Int = 2
        private const val STEREO_SAMPLE_BYTES: Int = 4
        private const val PCM16_INV_SCALE: Float = 1f / 32_768f

        fun create(
            context: Context,
            assetPath: String = DEFAULT_MODEL_ASSET_PATH,
        ): SileroVadDetector = create(context.assets, assetPath)

        fun create(
            assetManager: AssetManager,
            assetPath: String = DEFAULT_MODEL_ASSET_PATH,
        ): SileroVadDetector = SileroVadDetector(
            SherpaSileroVadBackend(
                assetManager = assetManager,
                assetPath = assetPath,
                sampleRate = SAMPLE_RATE,
            ),
        )

        fun createFromBytes(modelBytes: ByteArray): SileroVadDetector {
            require(modelBytes.isNotEmpty()) { "Silero VAD model bytes must not be empty" }
            val tempModelFile = File.createTempFile("audframe_silero_vad_", ".onnx")
            return try {
                tempModelFile.writeBytes(modelBytes)
                SileroVadDetector(
                    SherpaSileroVadBackend(
                        assetManager = null,
                        assetPath = tempModelFile.absolutePath,
                        sampleRate = SAMPLE_RATE,
                        onCloseCleanup = { tempModelFile.delete() },
                    ),
                )
            } catch (t: Throwable) {
                runCatching { tempModelFile.delete() }
                throw t
            }
        }
    }
}
