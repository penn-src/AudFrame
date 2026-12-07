package com.audframe.app.asr

import android.content.Context
import com.audframe.app.audio.SileroVadDetector
import com.audframe.core.ai.asr.WhisperHallucinationFilter
import com.audframe.core.ai.contract.AsrClient
import com.audframe.core.ai.contract.AsrResponse
import com.audframe.core.ai.contract.AsrSegmentResult
import com.audframe.core.ai.http.AiClientException
import com.audframe.core.ai.http.AiErrorType
import com.audframe.core.domain.audio.SpeechSpan
import com.audframe.core.domain.audio.VadUtteranceSegmenter
import com.audframe.core.domain.audio.VadUtteranceSegmenterConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Minimal offline ASR inference engine seam hiding Sherpa-ONNX JNI calls for unit testing.
 */
interface SherpaRecognizerEngine : AutoCloseable {
    fun decode(samples: FloatArray, sampleRate: Int): String
}

/**
 * Minimal 16 kHz / 512-sample mono VAD evaluator seam for [LocalSherpaAsrClient].
 */
interface FloatFrameVadEvaluator : AutoCloseable {
    fun speechProbability(frame512: FloatArray): Float
    fun reset()
}

internal class SileroFloatFrameVadEvaluator(
    private val detector: SileroVadDetector,
) : FloatFrameVadEvaluator {
    override fun speechProbability(frame512: FloatArray): Float =
        detector.processMonoFrame(frame512).speechProbability

    override fun reset() {
        detector.reset()
    }

    override fun close() {
        detector.close()
    }
}

/**
 * Production Sherpa-ONNX engine configured for SenseVoice-Small int8 loaded from app storage.
 */
class AndroidSherpaRecognizerEngine(
    modelPath: String,
    tokensPath: String,
    language: String = "auto",
    numThreads: Int = defaultNumThreads(),
) : SherpaRecognizerEngine {

    private val recognizer: OfflineRecognizer
    private val closed = AtomicBoolean(false)

    init {
        val config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = modelPath,
                    language = language,
                    useInverseTextNormalization = true,
                ),
                tokens = tokensPath,
                numThreads = numThreads,
                debug = false,
            ),
        )
        recognizer = OfflineRecognizer(assetManager = null, config = config)
    }

    override fun decode(samples: FloatArray, sampleRate: Int): String {
        check(!closed.get()) { "AndroidSherpaRecognizerEngine has been closed" }
        if (samples.isEmpty()) return ""
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, sampleRate)
            recognizer.decode(stream)
            recognizer.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { recognizer.release() }
        }
    }

    companion object {
        fun defaultNumThreads(): Int =
            (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
    }
}

/**
 * On-device offline [AsrClient] powered by Sherpa-ONNX + SenseVoice-Small int8 + Silero VAD
 * utterance segmentation.
 *
 * Pipeline per chunk:
 * 1. Verify the downloaded model bundle is ready (otherwise fail fast with [ERROR_MODEL_MISSING]).
 * 2. Decode local `.m4a` / `.aac` / `.wav` / `.mp3` to 16 kHz mono normalized Float PCM.
 * 3. Run 512-sample (32 ms) Silero VAD frames + [VadUtteranceSegmenter] to extract bounded spans
 *    (<= 28 s each), with full-clip fallback for quiet short recordings <= 28 s.
 * 4. Decode each span via [SherpaRecognizerEngine], strip SenseVoice `<|...|>` control tags, and
 *    clean hallucinations via [WhisperHallucinationFilter].
 */
class LocalSherpaAsrClient(
    private val modelDirProvider: () -> File?,
    private val decoder: AudioPcmDecoder,
    private val vadFactory: () -> FloatFrameVadEvaluator,
    private val engineFactory: (modelFile: File, tokensFile: File) -> SherpaRecognizerEngine,
    private val segmenter: VadUtteranceSegmenter = VadUtteranceSegmenter(),
    private val releaseEngineAfterTranscribe: Boolean = false,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : AsrClient, AutoCloseable {

    constructor(
        context: Context,
        modelManager: LocalAsrModelManager,
        decoder: AudioPcmDecoder = M4aToPcm16Decoder(),
        segmenter: VadUtteranceSegmenter = VadUtteranceSegmenter(),
        releaseEngineAfterTranscribe: Boolean = false,
        workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ) : this(
        modelDirProvider = { if (modelManager.isModelReady()) modelManager.modelDir else null },
        decoder = decoder,
        vadFactory = {
            SileroFloatFrameVadEvaluator(SileroVadDetector.create(context.applicationContext))
        },
        engineFactory = { modelFile, tokensFile ->
            AndroidSherpaRecognizerEngine(
                modelPath = modelFile.absolutePath,
                tokensPath = tokensFile.absolutePath,
            )
        },
        segmenter = segmenter,
        releaseEngineAfterTranscribe = releaseEngineAfterTranscribe,
        workerDispatcher = workerDispatcher,
    )

    private val inferenceMutex = Mutex()
    private var cachedEngine: SherpaRecognizerEngine? = null
    private var cachedEngineKey: String? = null

    override suspend fun transcribe(
        audioFilePath: String,
        prompt: String,
        languageHint: String?,
    ): Result<AsrResponse> = withContext(workerDispatcher) {
        currentCoroutineContext().ensureActive()

        val modelDir = modelDirProvider()
        val modelFile = modelDir?.let { File(it, LocalAsrModelManager.MODEL_FILE_NAME) }
        val tokensFile = modelDir?.let { File(it, LocalAsrModelManager.TOKENS_FILE_NAME) }
        if (modelFile == null || tokensFile == null ||
            !modelFile.exists() || modelFile.length() == 0L ||
            !tokensFile.exists() || tokensFile.length() == 0L
        ) {
            releaseCachedEngine()
            return@withContext Result.failure(
                AiClientException(
                    errorType = AiErrorType.NON_RETRYABLE_BAD_REQUEST,
                    httpCode = null,
                    safeMessage = ERROR_MODEL_MISSING,
                ),
            )
        }

        val audioFile = File(audioFilePath)
        if (!audioFile.exists() || !audioFile.isFile) {
            return@withContext Result.failure(
                AiClientException(
                    errorType = AiErrorType.NON_RETRYABLE_BAD_REQUEST,
                    httpCode = null,
                    safeMessage = "Audio file not found: ${audioFile.name}",
                ),
            )
        }

        inferenceMutex.withLock {
            try {
                currentCoroutineContext().ensureActive()
                val samples = decoder.decodeToFloatArray(audioFile)
                currentCoroutineContext().ensureActive()

                val totalSamples = samples.size
                if (totalSamples == 0) {
                    return@withLock Result.success(
                        AsrResponse(
                            segments = emptyList(),
                            audioSeconds = 0.0,
                            hasWordOrSegmentTimestamps = true,
                        ),
                    )
                }

                val audioSeconds = totalSamples.toDouble() / SAMPLE_RATE.toDouble()
                val totalDurationMs = (totalSamples.toLong() * 1_000L) / SAMPLE_RATE

                val frameProbabilities = evaluateVadFrames(samples)
                currentCoroutineContext().ensureActive()

                var spans = segmenter.segment(frameProbabilities, totalDurationMs = totalDurationMs)
                if (spans.isEmpty() && totalDurationMs in 1L..SHORT_CLIP_FALLBACK_MAX_MS) {
                    // Quiet short recordings may be missed by VAD: fall back to a single whole-clip pass.
                    spans = listOf(SpeechSpan(startMs = 0L, endMs = totalDurationMs))
                }

                if (spans.isEmpty()) {
                    return@withLock Result.success(
                        AsrResponse(
                            segments = emptyList(),
                            audioSeconds = audioSeconds,
                            hasWordOrSegmentTimestamps = true,
                        ),
                    )
                }

                val engine = getOrCreateEngine(modelFile, tokensFile)
                val segments = ArrayList<AsrSegmentResult>(spans.size)

                try {
                    for (span in spans) {
                        currentCoroutineContext().ensureActive()
                        val startSample = msToSampleIndex(span.startMs, totalSamples)
                        val endSample = msToSampleIndex(span.endMs, totalSamples)
                        if (endSample <= startSample) continue

                        val slice = samples.copyOfRange(startSample, endSample)
                        val rawText = engine.decode(slice, SAMPLE_RATE)
                        val cleaned = cleanSenseVoiceOutput(rawText)
                        if (cleaned.isNotEmpty()) {
                            segments.add(
                                AsrSegmentResult(
                                    startLocalMs = span.startMs,
                                    endLocalMs = span.endMs,
                                    text = cleaned,
                                ),
                            )
                        }
                    }
                } finally {
                    if (releaseEngineAfterTranscribe) {
                        releaseCachedEngine()
                    }
                }

                Result.success(
                    AsrResponse(
                        segments = segments,
                        audioSeconds = audioSeconds,
                        hasWordOrSegmentTimestamps = true,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiClientException) {
                Result.failure(e)
            } catch (t: Throwable) {
                Result.failure(
                    AiClientException(
                        errorType = AiErrorType.NON_RETRYABLE_BAD_REQUEST,
                        httpCode = null,
                        safeMessage = t.message?.takeIf { it.isNotBlank() } ?: "Local offline ASR failed",
                    ),
                )
            }
        }
    }

    override fun close() {
        releaseCachedEngine()
    }

    private suspend fun evaluateVadFrames(samples: FloatArray): FloatArray {
        val frameCount = (samples.size + VAD_FRAME_SAMPLES - 1) / VAD_FRAME_SAMPLES
        val probabilities = FloatArray(frameCount)
        val frameScratch = FloatArray(VAD_FRAME_SAMPLES)

        vadFactory().use { vad ->
            vad.reset()
            for (frameIndex in 0 until frameCount) {
                if (frameIndex and 0x3F == 0) {
                    currentCoroutineContext().ensureActive()
                }
                val start = frameIndex * VAD_FRAME_SAMPLES
                val copyLen = minOf(VAD_FRAME_SAMPLES, samples.size - start)
                samples.copyInto(
                    destination = frameScratch,
                    destinationOffset = 0,
                    startIndex = start,
                    endIndex = start + copyLen,
                )
                if (copyLen < VAD_FRAME_SAMPLES) {
                    frameScratch.fill(0f, fromIndex = copyLen, toIndex = VAD_FRAME_SAMPLES)
                }
                probabilities[frameIndex] = vad.speechProbability(frameScratch)
            }
        }
        return probabilities
    }

    private fun getOrCreateEngine(
        modelFile: File,
        tokensFile: File,
    ): SherpaRecognizerEngine {
        val key = "${modelFile.absolutePath}|${tokensFile.absolutePath}|${modelFile.length()}"
        val existing = cachedEngine
        if (existing != null && cachedEngineKey == key) {
            return existing
        }
        releaseCachedEngine()
        val created = engineFactory(modelFile, tokensFile)
        cachedEngine = created
        cachedEngineKey = key
        return created
    }

    private fun releaseCachedEngine() {
        val existing = cachedEngine
        cachedEngine = null
        cachedEngineKey = null
        runCatching { existing?.close() }
    }

    private fun msToSampleIndex(ms: Long, maxSamples: Int): Int {
        val sample = (ms * SAMPLE_RATE.toLong()) / 1_000L
        return sample.coerceIn(0L, maxSamples.toLong()).toInt()
    }

    companion object {
        const val SAMPLE_RATE: Int = 16_000
        const val VAD_FRAME_SAMPLES: Int = SileroVadDetector.FRAME_SAMPLES
        const val SHORT_CLIP_FALLBACK_MAX_MS: Long = VadUtteranceSegmenterConfig.DEFAULT_MAX_SEGMENT_DURATION_MS
        const val ERROR_MODEL_MISSING: String = "LOCAL_ASR_MODEL_MISSING"

        private val SENSE_VOICE_CONTROL_TAG_REGEX = Regex("""<\|[^|<>]+\|>""")
        private val MULTI_SPACE_REGEX = Regex("""[ \t]{2,}""")

        /**
         * Strips SenseVoice inline metadata tags (e.g. `<|zh|>`, `<|NEUTRAL|>`, `<|Speech|>`,
         * `<|withitn|>`) and runs [WhisperHallucinationFilter.clean].
         */
        fun cleanSenseVoiceOutput(rawText: String): String {
            if (rawText.isBlank()) return ""
            val withoutTags = SENSE_VOICE_CONTROL_TAG_REGEX.replace(rawText, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
            if (withoutTags.isEmpty()) return ""
            return WhisperHallucinationFilter.clean(withoutTags)
        }
    }
}
