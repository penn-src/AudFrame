package com.audframe.app.feature.importing

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.audframe.app.audio.AacEncoderConfig
import com.audframe.app.audio.AacToM4aRemuxer
import com.audframe.app.audio.AacWriteResult
import com.audframe.app.audio.HardwareAacChunkWriter
import com.audframe.app.audio.RemuxResult
import com.audframe.app.audio.SileroVadDetector
import com.audframe.app.recording.RecordingFormat
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.audio.PcmResampler
import com.audframe.core.domain.audio.VadSplitConfig
import com.audframe.core.domain.audio.VadSplitDecision
import com.audframe.core.domain.audio.VadSplitPolicy
import com.audframe.core.domain.audio.WavPcmParser
import com.audframe.core.domain.audio.WavParseException
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.StepStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.roundToInt

interface Mono16kVadFrameDetector : AutoCloseable {
    fun speechProbability(frame512: ShortArray): Float
    fun reset()
}

internal class SileroMono16kVadDetector(
    private val detector: SileroVadDetector,
) : Mono16kVadFrameDetector {
    private val floatScratch = FloatArray(SileroVadDetector.FRAME_SAMPLES)

    override fun speechProbability(frame512: ShortArray): Float {
        for (i in frame512.indices) {
            floatScratch[i] = frame512[i].toFloat() * INV_PCM16_SCALE
        }
        return detector.processMonoFrame(floatScratch).speechProbability
    }

    override fun reset() {
        detector.reset()
    }

    override fun close() {
        detector.close()
    }

    private companion object {
        const val INV_PCM16_SCALE = 1f / 32_768f
    }
}

sealed interface ChunkEncodeOutcome {
    data class Success(val actualDurationMs: Long) : ChunkEncodeOutcome
    data object NoValidFrames : ChunkEncodeOutcome
    data class Failure(val reason: String, val cause: Throwable? = null) : ChunkEncodeOutcome
}

interface ChunkPcmEncoder {
    fun writePcm16Le(pcmBytes: ByteArray, length: Int)
    fun finishAndRemux(targetM4aFile: File): ChunkEncodeOutcome
    fun abort()
}

internal class AndroidAacChunkEncoder(
    private val rawAacFile: File,
    private val remuxer: AacToM4aRemuxer,
) : ChunkPcmEncoder {
    private val writer = HardwareAacChunkWriter(
        outputFile = rawAacFile,
        config = AacEncoderConfig(
            sampleRate = PcmResampler.TARGET_SAMPLE_RATE,
            channelCount = 1,
            bitRate = AacEncoderConfig.DEFAULT_MONO_BIT_RATE,
            syncToDiskOnFlush = false,
        ),
    )

    override fun writePcm16Le(pcmBytes: ByteArray, length: Int) {
        writer.writePcm(pcmBytes, offset = 0, length = length)
    }

    override fun finishAndRemux(targetM4aFile: File): ChunkEncodeOutcome {
        return when (val writeResult = writer.finish()) {
            is AacWriteResult.Failure -> {
                runCatching { rawAacFile.delete() }
                ChunkEncodeOutcome.Failure(writeResult.reason, writeResult.cause)
            }
            is AacWriteResult.Success -> {
                if (writeResult.writtenFrameCount == 0) {
                    runCatching { rawAacFile.delete() }
                    return ChunkEncodeOutcome.NoValidFrames
                }
                when (val remux = remuxer.remux(rawAacFile, targetM4aFile, writeResult.csd0, deleteSourceOnSuccess = true)) {
                    is RemuxResult.Success -> ChunkEncodeOutcome.Success(remux.actualDurationMs)
                    is RemuxResult.NoValidFrames -> {
                        runCatching { rawAacFile.delete() }
                        ChunkEncodeOutcome.NoValidFrames
                    }
                    is RemuxResult.Failure -> {
                        runCatching { rawAacFile.delete() }
                        ChunkEncodeOutcome.Failure(remux.message, remux.cause)
                    }
                }
            }
        }
    }

    override fun abort() {
        writer.abort()
        runCatching { rawAacFile.delete() }
    }
}

class AudioDecodeException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

fun interface AudioStreamDecoder {
    suspend fun decodeTo16kMonoFrames(
        sourceFile: File,
        format: SupportedAudioFormat,
        resampler: PcmResampler,
        onDecodeProgress: (fraction: Float, decodedDurationMs: Long) -> Unit,
        onFrame: (frame512: ShortArray, validSamples: Int) -> Unit,
    )
}

/**
 * Streaming decoder using native Android [MediaExtractor] + [MediaCodec] with automatic
 * `INFO_OUTPUT_FORMAT_CHANGED` adaptation (for SBR/HE-AAC etc.) and automatic fallback to
 * [WavPcmParser] when `.wav` (`audio/raw`) lacks a hardware codec on vendor devices.
 */
class AndroidAudioStreamDecoder : AudioStreamDecoder {

    override suspend fun decodeTo16kMonoFrames(
        sourceFile: File,
        format: SupportedAudioFormat,
        resampler: PcmResampler,
        onDecodeProgress: (fraction: Float, decodedDurationMs: Long) -> Unit,
        onFrame: (frame512: ShortArray, validSamples: Int) -> Unit,
    ) {
        val isWavCandidate = format == SupportedAudioFormat.WAV || isRiffWaveFile(sourceFile)
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var fallbackToWav = false

        try {
            try {
                extractor.setDataSource(sourceFile.absolutePath)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (isWavCandidate) {
                    fallbackToWav = true
                } else {
                    throw AudioDecodeException("Unable to open audio container: ${t.message}", t)
                }
            }

            if (!fallbackToWav) {
                val trackIndex = findAudioTrack(extractor)
                if (trackIndex < 0) {
                    if (isWavCandidate) {
                        fallbackToWav = true
                    } else {
                        throw AudioDecodeException("No audio track found in imported file")
                    }
                } else {
                    extractor.selectTrack(trackIndex)
                    val trackFormat = extractor.getTrackFormat(trackIndex)
                    val mime = trackFormat.getString(MediaFormat.KEY_MIME).orEmpty()

                    if (mime.equals("audio/raw", ignoreCase = true) && isWavCandidate) {
                        fallbackToWav = true
                    } else {
                        val startedCodec = tryStartMediaCodec(mime, trackFormat)
                        if (startedCodec == null) {
                            if (isWavCandidate) {
                                fallbackToWav = true
                            } else {
                                throw AudioDecodeException("No decoder available for MIME type: $mime")
                            }
                        } else {
                            decoder = startedCodec
                            runMediaCodecLoop(
                                extractor = extractor,
                                codec = startedCodec,
                                initialFormat = trackFormat,
                                resampler = resampler,
                                onDecodeProgress = onDecodeProgress,
                                onFrame = onFrame,
                            )
                        }
                    }
                }
            }
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }

        if (fallbackToWav) {
            decodeWithWavParser(
                sourceFile = sourceFile,
                resampler = resampler,
                onDecodeProgress = onDecodeProgress,
                onFrame = onFrame,
            )
        }

        resampler.flushFinalFrame()?.let { tail ->
            onFrame(tail.frame, tail.validSampleCount)
        }
    }

    private fun tryStartMediaCodec(mime: String, format: MediaFormat): MediaCodec? {
        if (mime.isBlank()) return null
        var codec: MediaCodec? = null
        return try {
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            codec
        } catch (e: CancellationException) {
            runCatching { codec?.release() }
            throw e
        } catch (_: Throwable) {
            runCatching { codec?.release() }
            null
        }
    }

    private suspend fun runMediaCodecLoop(
        extractor: MediaExtractor,
        codec: MediaCodec,
        initialFormat: MediaFormat,
        resampler: PcmResampler,
        onDecodeProgress: (fraction: Float, decodedDurationMs: Long) -> Unit,
        onFrame: (frame512: ShortArray, validSamples: Int) -> Unit,
    ) {
        var currentSampleRate = if (initialFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            initialFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else {
            PcmResampler.TARGET_SAMPLE_RATE
        }
        var currentChannelCount = if (initialFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            initialFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else {
            1
        }
        var currentPcmEncoding = if (initialFormat.containsKey(KEY_PCM_ENCODING)) {
            initialFormat.getInteger(KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
        val estimatedDurationUs = if (initialFormat.containsKey(MediaFormat.KEY_DURATION)) {
            initialFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
        } else {
            0L
        }

        val bufferInfo = MediaCodec.BufferInfo()
        var scratchBytes = ByteArray(16 * 1024)
        var scratchShorts = ShortArray(4096)
        var inputDone = false
        var outputDone = false
        var lastProgressNanos = System.nanoTime()

        while (!outputDone) {
            currentCoroutineContext().ensureActive()
            var progressed = false

            if (!inputDone) {
                val inputIndex = codec.dequeueInputBuffer(CODEC_POLL_TIMEOUT_US)
                if (inputIndex >= 0) {
                    progressed = true
                    val inputBuffer = codec.getInputBuffer(inputIndex)
                        ?: throw AudioDecodeException("MediaCodec returned null inputBuffer")
                    inputBuffer.clear()
                    val sampleSize = extractor.readSampleData(inputBuffer, 0)
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                        codec.queueInputBuffer(inputIndex, 0, sampleSize, ptsUs, 0)
                        extractor.advance()
                    }
                }
            }

            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_POLL_TIMEOUT_US)
            when {
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    progressed = true
                    val outFormat = codec.outputFormat
                    if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        currentSampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        currentChannelCount = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    if (outFormat.containsKey(KEY_PCM_ENCODING)) {
                        currentPcmEncoding = outFormat.getInteger(KEY_PCM_ENCODING)
                    }
                }

                outputIndex >= 0 -> {
                    progressed = true
                    val size = bufferInfo.size
                    val offset = bufferInfo.offset
                    val flags = bufferInfo.flags
                    val ptsUs = bufferInfo.presentationTimeUs.coerceAtLeast(0L)
                    try {
                        if (size > 0) {
                            val outBuffer = codec.getOutputBuffer(outputIndex)
                            if (outBuffer != null) {
                                outBuffer.position(offset)
                                outBuffer.limit(offset + size)
                                if (scratchBytes.size < size) {
                                    scratchBytes = ByteArray(maxOf(size, scratchBytes.size * 2))
                                }
                                outBuffer.get(scratchBytes, 0, size)
                                when (currentPcmEncoding) {
                                    AudioFormat.ENCODING_PCM_FLOAT -> {
                                        val sampleCount = size / 4
                                        if (scratchShorts.size < sampleCount) {
                                            scratchShorts = ShortArray(maxOf(sampleCount, scratchShorts.size * 2))
                                        }
                                        val bb = ByteBuffer.wrap(scratchBytes, 0, sampleCount * 4).order(ByteOrder.LITTLE_ENDIAN)
                                        for (i in 0 until sampleCount) {
                                            val f = bb.float.let { if (it.isNaN()) 0f else it.coerceIn(-1f, 1f) }
                                            val s = if (f >= 0f) (f * 32_767f).roundToInt() else (f * 32_768f).roundToInt()
                                            scratchShorts[i] = s.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                                        }
                                        resampler.push(
                                            samples = scratchShorts,
                                            sampleCount = sampleCount,
                                            channelCount = currentChannelCount,
                                            inputSampleRate = currentSampleRate,
                                        ) { frame -> onFrame(frame, PcmResampler.FRAME_SAMPLES) }
                                    }

                                    AudioFormat.ENCODING_PCM_8BIT -> {
                                        if (scratchShorts.size < size) {
                                            scratchShorts = ShortArray(maxOf(size, scratchShorts.size * 2))
                                        }
                                        for (i in 0 until size) {
                                            scratchShorts[i] = (((scratchBytes[i].toInt() and 0xFF) - 128) shl 8).toShort()
                                        }
                                        resampler.push(
                                            samples = scratchShorts,
                                            sampleCount = size,
                                            channelCount = currentChannelCount,
                                            inputSampleRate = currentSampleRate,
                                        ) { frame -> onFrame(frame, PcmResampler.FRAME_SAMPLES) }
                                    }

                                    else -> {
                                        resampler.pushPcm16Le(
                                            pcmBytes = scratchBytes,
                                            offset = 0,
                                            length = size,
                                            channelCount = currentChannelCount,
                                            inputSampleRate = currentSampleRate,
                                        ) { frame -> onFrame(frame, PcmResampler.FRAME_SAMPLES) }
                                    }
                                }
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(outputIndex, false)
                    }

                    val fraction = if (estimatedDurationUs > 0L) {
                        (ptsUs.toFloat() / estimatedDurationUs.toFloat()).coerceIn(0f, 0.98f)
                    } else {
                        0f
                    }
                    onDecodeProgress(fraction, ptsUs / 1_000L)

                    if ((flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }

            if (progressed) {
                lastProgressNanos = System.nanoTime()
            } else if (System.nanoTime() - lastProgressNanos > DECODE_STALL_TIMEOUT_NANOS) {
                throw AudioDecodeException("Timed out waiting for MediaCodec decoder progress")
            }
        }
    }

    private suspend fun decodeWithWavParser(
        sourceFile: File,
        resampler: PcmResampler,
        onDecodeProgress: (fraction: Float, decodedDurationMs: Long) -> Unit,
        onFrame: (frame512: ShortArray, validSamples: Int) -> Unit,
    ) {
        val context = currentCoroutineContext()
        try {
            BufferedInputStream(FileInputStream(sourceFile), 32 * 1024).use { input ->
                val header = WavPcmParser.parseHeader(input)
                val bytesPerFrame = header.channelCount * (header.bitsPerSample / 8)
                val estimatedTotalFrames = if (header.dataSizeBytes != 0xFFFF_FFFFL && bytesPerFrame > 0) {
                    (header.dataSizeBytes / bytesPerFrame).coerceAtLeast(1L)
                } else {
                    0L
                }
                var processedInputFrames = 0L

                WavPcmParser.streamSamples(input, header) { samples, sampleCount ->
                    context.ensureActive()
                    val framesInBatch = sampleCount / header.channelCount
                    processedInputFrames += framesInBatch.toLong()
                    resampler.push(
                        samples = samples,
                        sampleCount = sampleCount,
                        channelCount = header.channelCount,
                        inputSampleRate = header.sampleRate,
                    ) { frame -> onFrame(frame, PcmResampler.FRAME_SAMPLES) }

                    val decodedMs = processedInputFrames * 1_000L / header.sampleRate
                    val fraction = if (estimatedTotalFrames > 0L) {
                        (processedInputFrames.toFloat() / estimatedTotalFrames.toFloat()).coerceIn(0f, 0.98f)
                    } else {
                        0f
                    }
                    onDecodeProgress(fraction, decodedMs)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: WavParseException) {
            throw AudioDecodeException(e.message ?: "Invalid WAV file", e)
        }
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) return i
        }
        return -1
    }

    private fun isRiffWaveFile(file: File): Boolean {
        if (!file.isFile || file.length() < 12L) return false
        return runCatching {
            FileInputStream(file).use { input ->
                val header = ByteArray(12)
                if (input.read(header) != 12) return@use false
                String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(header, 8, 4, Charsets.US_ASCII) == "WAVE"
            }
        }.getOrDefault(false)
    }

    private companion object {
        const val KEY_PCM_ENCODING = "pcm-encoding"
        const val CODEC_POLL_TIMEOUT_US = 10_000L
        const val DECODE_STALL_TIMEOUT_NANOS = 10_000_000_000L
    }
}

/**
 * Streaming importer that converts an external SAF audio URI into standard 16 kHz mono M4A chunks
 * split at Silero VAD silence boundaries, ready for [com.audframe.app.pipeline.SessionPipelineRunner]
 * and [com.audframe.app.playback.SessionPlaybackController].
 */
class ExternalAudioImporter(
    private val contentSource: ImportContentSource,
    private val sessionFileLayout: SessionFileLayout,
    private val importCacheRootDir: File,
    private val vadSplitConfig: VadSplitConfig = VadSplitConfig(),
    private val vadDetectorFactory: () -> Mono16kVadFrameDetector,
    private val chunkEncoderFactory: (rawAacFile: File) -> ChunkPcmEncoder = { rawFile ->
        AndroidAacChunkEncoder(rawFile, AacToM4aRemuxer())
    },
    private val streamDecoder: AudioStreamDecoder = AndroidAudioStreamDecoder(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    constructor(
        context: Context,
        sessionFileLayout: SessionFileLayout,
        contentSource: ImportContentSource = AndroidSafContentSource(context),
    ) : this(
        contentSource = contentSource,
        sessionFileLayout = sessionFileLayout,
        importCacheRootDir = File(context.cacheDir, "imports"),
        vadDetectorFactory = {
            SileroMono16kVadDetector(SileroVadDetector.create(context.applicationContext))
        },
    )

    suspend fun importFromUri(
        uriString: String,
        onProgress: (ImportAudioProgress) -> Unit = {},
    ): AudioImportResult = withContext(ioDispatcher) {
        val inspected = try {
            contentSource.inspectAudio(uriString)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return@withContext AudioImportResult.Failure(
                reason = ImportFailureReason.READ_FAILED,
                message = t.message ?: "Failed to read audio metadata",
                cause = t,
            )
        }

        val format = SupportedAudioFormat.resolve(inspected.displayName, inspected.mimeType)
            ?: return@withContext AudioImportResult.Failure(
                reason = ImportFailureReason.UNSUPPORTED_FORMAT,
                message = "Unsupported audio format: ${inspected.displayName} (${inspected.mimeType ?: "unknown"})",
            )

        val sessionId = idGenerator()
        val stagingDir = File(importCacheRootDir, sessionId).apply { mkdirs() }
        val sourceCopy = File(stagingDir, "source.${format.extension}")
        val sessionDir = sessionFileLayout.sessionDir(sessionId)

        var activeEncoder: ChunkPcmEncoder? = null
        var vadDetector: Mono16kVadFrameDetector? = null

        try {
            val copiedBytes = contentSource.copyAudioToFile(uriString, sourceCopy)
            if (copiedBytes <= 0L) {
                cleanupAll(sessionDir, stagingDir)
                return@withContext AudioImportResult.Failure(
                    reason = ImportFailureReason.READ_FAILED,
                    message = "Imported audio file is empty",
                )
            }

            val resolvedLastModified = contentSource.enrichAudioTimestampIfMissing(
                copiedFile = sourceCopy,
                currentLastModifiedMs = inspected.lastModifiedEpochMs,
            )
            val sourceMetadata = ImportSourceMetadata(
                displayName = inspected.displayName,
                format = format,
                mimeType = inspected.mimeType,
                sizeBytes = inspected.sizeBytes ?: copiedBytes,
                lastModifiedEpochMs = resolvedLastModified,
                referenceTimeKnown = resolvedLastModified != null && resolvedLastModified > 0L,
            )

            val detector = vadDetectorFactory().also { vadDetector = it }
            val splitPolicy = VadSplitPolicy(vadSplitConfig)
            val resampler = PcmResampler()

            val chunks = mutableListOf<AudioChunk>()
            var chunkIndex = 0
            var authoritativeOffsetMs = 0L
            var totalSpeechDurationMs = 0L
            var pcmByteScratch = ByteArray(PcmResampler.FRAME_SAMPLES * 2)

            fun openChunkIfNeeded() {
                if (activeEncoder == null) {
                    val rawAac = sessionFileLayout.rawAacChunkFile(sessionId, chunkIndex)
                    activeEncoder = chunkEncoderFactory(rawAac)
                    splitPolicy.reset()
                    detector.reset()
                }
            }

            fun sealCurrentChunk(hasSpeech: Boolean, speechDurationMs: Long, isFinalTail: Boolean) {
                val encoder = activeEncoder ?: return
                activeEncoder = null
                val targetM4a = sessionFileLayout.m4aChunkFile(sessionId, chunkIndex)
                when (val outcome = encoder.finishAndRemux(targetM4a)) {
                    is ChunkEncodeOutcome.Success -> {
                        val chunk = AudioChunk(
                            id = "${sessionId}_chunk_%04d".format(chunkIndex),
                            sessionId = sessionId,
                            chunkIndex = chunkIndex,
                            filePath = RecordingFormat.chunkRelativePath(chunkIndex, "m4a"),
                            startSessionMs = authoritativeOffsetMs,
                            actualDurationMs = outcome.actualDurationMs,
                            hasSpeech = hasSpeech,
                            asrStatus = StepStatus.PENDING,
                        )
                        chunks += chunk
                        authoritativeOffsetMs += outcome.actualDurationMs
                        totalSpeechDurationMs += speechDurationMs
                        chunkIndex += 1
                    }

                    ChunkEncodeOutcome.NoValidFrames -> {
                        // A tiny trailing residue after a rollover may not hold a full 1024-sample AAC frame.
                        // Ignore it if earlier chunks already succeeded; fail only when zero chunks exist.
                        if (!isFinalTail || chunks.isEmpty()) {
                            throw AudioDecodeException("Encoded chunk $chunkIndex produced no valid AAC frames")
                        }
                    }

                    is ChunkEncodeOutcome.Failure -> {
                        throw AudioDecodeException(outcome.reason, outcome.cause)
                    }
                }
            }

            streamDecoder.decodeTo16kMonoFrames(
                sourceFile = sourceCopy,
                format = format,
                resampler = resampler,
                onDecodeProgress = { fraction, decodedDurationMs ->
                    onProgress(
                        ImportAudioProgress(
                            fraction = fraction,
                            decodedDurationMs = decodedDurationMs,
                            completedChunks = chunks.size,
                        ),
                    )
                },
                onFrame = { frame512, validSamples ->
                    openChunkIfNeeded()
                    val byteLen = validSamples * 2
                    if (pcmByteScratch.size < byteLen) {
                        pcmByteScratch = ByteArray(byteLen)
                    }
                    shortsToLeBytes(frame512, validSamples, pcmByteScratch)
                    activeEncoder!!.writePcm16Le(pcmByteScratch, byteLen)

                    val speechProb = detector.speechProbability(frame512)
                    val frameDurationMs = (validSamples * 1_000L / PcmResampler.TARGET_SAMPLE_RATE).coerceAtLeast(1L)
                    val snapshot = splitPolicy.onFrame(speechProb, frameDurationMs)

                    if (snapshot.decision == VadSplitDecision.SPLIT_ON_SILENCE ||
                        snapshot.decision == VadSplitDecision.SPLIT_HARD_LIMIT
                    ) {
                        sealCurrentChunk(
                            hasSpeech = snapshot.hasSpeech,
                            speechDurationMs = snapshot.speechDurationMs,
                            isFinalTail = false,
                        )
                    }
                },
            )

            if (activeEncoder != null) {
                val summary = splitPolicy.finalizeChunk()
                sealCurrentChunk(
                    hasSpeech = summary.hasSpeech,
                    speechDurationMs = summary.speechDurationMs,
                    isFinalTail = true,
                )
            }

            // Delete the copied source file right after encoding; only chunks/*.m4a remain needed.
            runCatching { sourceCopy.delete() }

            if (chunks.isEmpty() || authoritativeOffsetMs <= 0L) {
                cleanupAll(sessionDir, stagingDir)
                return@withContext AudioImportResult.Failure(
                    reason = ImportFailureReason.NO_AUDIO_FRAMES,
                    message = "No decodable audio frames found in imported file",
                )
            }

            onProgress(
                ImportAudioProgress(
                    fraction = 1.0f,
                    decodedDurationMs = authoritativeOffsetMs,
                    completedChunks = chunks.size,
                ),
            )

            AudioImportResult.Success(
                StagedAudioImport(
                    sessionId = sessionId,
                    chunks = chunks,
                    totalDurationMs = authoritativeOffsetMs,
                    speechDurationMs = totalSpeechDurationMs.coerceAtMost(authoritativeOffsetMs),
                    sourceMetadata = sourceMetadata,
                    stagingImportDir = stagingDir,
                ),
            )
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                runCatching { activeEncoder?.abort() }
                runCatching { vadDetector?.close() }
                cleanupAll(sessionDir, stagingDir)
            }
            throw e
        } catch (e: AudioDecodeException) {
            withContext(NonCancellable) {
                runCatching { activeEncoder?.abort() }
                cleanupAll(sessionDir, stagingDir)
            }
            AudioImportResult.Failure(
                reason = ImportFailureReason.DECODE_FAILED,
                message = e.message ?: "Failed to decode audio file",
                cause = e,
            )
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching { activeEncoder?.abort() }
                cleanupAll(sessionDir, stagingDir)
            }
            AudioImportResult.Failure(
                reason = ImportFailureReason.ENCODE_FAILED,
                message = t.message ?: "Failed to process imported audio",
                cause = t,
            )
        } finally {
            runCatching { vadDetector?.close() }
        }
    }

    private fun shortsToLeBytes(samples: ShortArray, count: Int, dest: ByteArray) {
        var byteIdx = 0
        for (i in 0 until count) {
            val s = samples[i].toInt()
            dest[byteIdx++] = (s and 0xFF).toByte()
            dest[byteIdx++] = ((s ushr 8) and 0xFF).toByte()
        }
    }

    private fun cleanupAll(sessionDir: File, stagingDir: File) {
        runCatching { sessionDir.deleteRecursively() }
        runCatching { stagingDir.deleteRecursively() }
    }
}
