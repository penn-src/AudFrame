package com.audframe.app.recording

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import com.audframe.app.audio.AacEncoderConfig
import com.audframe.app.audio.AacToM4aRemuxer
import com.audframe.app.audio.AacWriteResult
import com.audframe.app.audio.ChannelEnergyRecorder
import com.audframe.app.audio.HardwareAacChunkWriter
import com.audframe.app.audio.RemuxResult
import com.audframe.app.audio.SileroVadDetector
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.audio.FakeStereoSlidingDetector
import com.audframe.core.domain.audio.FakeStereoVerdict
import com.audframe.core.domain.audio.VadSplitDecision
import com.audframe.core.domain.audio.VadSplitPolicy
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max

/** Native capture orchestrator. All blocking media work runs off the Android main thread. */
class AudioCaptureEngine(
    private val context: Context,
    private val fileLayout: SessionFileLayout,
    private val checkpointStore: RecordingCheckpointStore,
    private val sessionStore: RecordingSessionStore,
) {
    private enum class Command { RECORDING, PAUSE, STOP }
    private data class SealedChunk(val index: Int, val raw: File, val energy: File?, val csd0: ByteArray?,
        val speechDurationMs: Long, val hasSpeech: Boolean)
    private sealed interface RemuxTask {
        data class Chunk(val value: SealedChunk) : RemuxTask
        data class Checkpoint(val value: RecordingCheckpoint) : RemuxTask
        data object Stop : RemuxTask
    }
    private data class SessionRuntime(val config: RecordingCaptureConfig, val createdAt: Long, val channels: Int,
        val vad: SileroVadDetector, val queue: LinkedBlockingQueue<RemuxTask>, val remuxThread: Thread)

    private val command = AtomicReference(Command.STOP)
    @Volatile
    private var runtime: SessionRuntime? = null
    private var captureThread: Thread? = null
    private var record: AudioRecord? = null
    private var writer: HardwareAacChunkWriter? = null
    private var energyRecorder: ChannelEnergyRecorder? = null
    private var splitPolicy = VadSplitPolicy()
    private var chunkIndex = 0
    private var pcmBuffer = ByteArray(0)
    private var lastWaveAt = 0L
    private var lastHeartbeatAt = 0L
    private var nextEstimatedStartMs = 0L
    private var finalDurationMs = 0L
    private var finalSpeechDurationMs = 0L
    @Volatile private var completedCount = 0
    @Volatile private var workerFailed: Throwable? = null
    @Volatile private var preferredDeviceId: Int? = null
    private val remuxer = AacToM4aRemuxer()
    private val _state = MutableStateFlow(RecordingLiveState())
    val state: StateFlow<RecordingLiveState> = _state.asStateFlow()
    val hasActiveSession: Boolean get() = runtime != null

    @Synchronized
    fun start(config: RecordingCaptureConfig) {
        check(runtime == null) { "A recording session is already active" }
        val channels = if (config.channelMode == ChannelMode.MONO) 1 else 2
        val createdAt = System.currentTimeMillis()
        val queue = LinkedBlockingQueue<RemuxTask>()
        val vad = SileroVadDetector.create(context)
        val worker = Thread({ remuxLoop(config.sessionId, queue) }, "AudFrame-Remux")
        val newRuntime = SessionRuntime(config, createdAt, channels, vad, queue, worker)
        runtime = newRuntime
        preferredDeviceId = config.preferredInputDeviceId
        chunkIndex = 0; completedCount = 0; nextEstimatedStartMs = 0L
        finalDurationMs = 0L; finalSpeechDurationMs = 0L; workerFailed = null
        lastWaveAt = 0L; lastStereoCheckAt = 0L
        stereoDetector.reset()
        splitPolicy = VadSplitPolicy()
        _state.value = RecordingLiveState(RecordingStatus.STARTING, config.sessionId, config.title,
            config.scenePresetId, config.channelMode,
            stereoHealth = if (channels == 2) StereoHealth.UNKNOWN else StereoHealth.NOT_APPLICABLE)
        try {
            runBlocking {
                sessionStore.upsertSession(RecordingSession(config.sessionId, config.title, config.scenePresetId,
                    channelMode = config.channelMode, createdAtEpochMs = createdAt))
            }
            worker.start()
            openChunk(newRuntime)
            startCaptureThread(newRuntime)
        } catch (t: Throwable) {
            cleanupFailedStart(newRuntime)
            throw t
        }
    }

    @Synchronized
    fun pause() {
        val active = runtime ?: return
        if (!command.compareAndSet(Command.RECORDING, Command.PAUSE)) return
        _state.value = _state.value.copy(status = RecordingStatus.PAUSED, leftAmplitude = 0f, rightAmplitude = 0f)
        runCatching { record?.stop() }
        joinUninterruptibly(captureThread)
        runBlocking { sessionStore.getSession(active.config.sessionId)?.let {
            sessionStore.upsertSession(it.copy(status = SessionStatus.PAUSED))
        } }
    }

    @Synchronized
    fun resume() {
        val active = runtime ?: return
        if (command.get() != Command.PAUSE) return
        try {
            chunkIndex = nextRecordingChunkIndex(chunkIndex, RecordingChunkBoundary.PAUSE)
            openChunk(active)
            command.set(Command.RECORDING)
            _state.value = _state.value.copy(status = RecordingStatus.RECORDING)
            startCaptureThread(active)
        } catch (e: CancellationException) {
            fail(e)
            throw e
        } catch (t: Throwable) {
            fail(t)
        }
    }

    @Synchronized
    fun stop() {
        val active = runtime ?: return
        var failure: Throwable? = null
        var cancellation: CancellationException? = null
        command.set(Command.STOP)
        _state.value = _state.value.copy(status = RecordingStatus.STOPPING, leftAmplitude = 0f, rightAmplitude = 0f)
        runCatching { record?.stop() }
        joinUninterruptibly(captureThread)
        // Even a failed capture must seal and remux every valid completed chunk before finalizing.
        try {
            sealChunk(active)
        } catch (e: CancellationException) {
            cancellation = e
        } catch (t: Throwable) {
            failure = t
        }
        try {
            active.queue.offer(RemuxTask.Stop)
            joinUninterruptibly(active.remuxThread)
        } finally {
            runCatching { active.vad.close() }
            runCatching { writer?.abort() }
            runCatching { energyRecorder?.abort() }
            writer = null; energyRecorder = null; record = null; captureThread = null; runtime = null
        }
        cancellation?.let { throw it }
        failure = failure ?: workerFailed
        runBlocking {
            val existing = sessionStore.getSession(active.config.sessionId)
            if (existing != null) sessionStore.upsertSession(existing.copy(
                status = if (failure == null) SessionStatus.RECORDED else SessionStatus.FAILED,
                totalDurationMs = finalDurationMs, speechDurationMs = finalSpeechDurationMs))
        }
        if (failure == null) {
            checkpointStore.delete(active.config.sessionId)
            _state.value = _state.value.copy(status = RecordingStatus.STOPPED, elapsedMs = finalDurationMs,
                completedChunkCount = completedCount)
        } else fail(failure)
    }

    fun setPreferredDevice(deviceId: Int?) {
        preferredDeviceId = deviceId
        val device = deviceId?.let { id ->
            val manager = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            manager.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id }
        }
        record?.setPreferredDevice(device)
    }

    private fun startCaptureThread(active: SessionRuntime) {
        val thread = Thread({ captureLoop(active) }, "AudFrame-AudioRecord")
        captureThread = thread
        command.set(Command.RECORDING)
        _state.value = _state.value.copy(status = RecordingStatus.RECORDING)
        thread.start()
    }

    private fun captureLoop(active: SessionRuntime) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                if (active.channels == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT)
            if (minBuffer <= 0) throw AudioCaptureException(CaptureFailureReason.AUDIO_RECORD_INIT_FAILED, "Invalid AudioRecord buffer size")
            val bufferBytes = maxOf(minBuffer * 4, 16_384)
            val audioRecord = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                if (active.channels == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release()
                throw AudioCaptureException(CaptureFailureReason.AUDIO_RECORD_INIT_FAILED, "AudioRecord initialization failed")
            }
            record = audioRecord
            preferredDeviceId?.let { id ->
                val manager = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                audioRecord.setPreferredDevice(manager.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id })
            }
            val readChunkBytes = SileroVadDetector.FRAME_SAMPLES * 2 * active.channels
            pcmBuffer = ByteArray(readChunkBytes)
            audioRecord.startRecording()
            while (command.get() == Command.RECORDING) {
                val read = audioRecord.read(pcmBuffer, 0, pcmBuffer.size, AudioRecord.READ_BLOCKING)
                if (read < 0) throw AudioCaptureException(CaptureFailureReason.READ_FAILED, "AudioRecord read failed: $read")
                if (read == 0 || command.get() != Command.RECORDING) continue
                processPcm(active, read)
            }
            if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) audioRecord.stop()
            sealChunk(active)
        } catch (e: CancellationException) {
            command.set(Command.STOP)
            workerFailed = e
            fail(e)
            throw e
        }
        catch (t: Throwable) {
            command.set(Command.STOP)
            workerFailed = t
            try {
                sealChunk(active)
            } catch (e: CancellationException) {
                throw e
            } catch (sealFailure: Throwable) {
                t.addSuppressed(sealFailure)
            }
            fail(t)
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
            record = null
        }
    }

    private fun processPcm(active: SessionRuntime, bytesRead: Int) {
        updateWaveform(active, bytesRead)
        if (active.channels == 2) {
            updateStereoHealth(bytesRead)
            energyRecorder?.writeStereoPcm16(pcmBuffer, 0, bytesRead)
        }
        writer?.writePcm(pcmBuffer, 0, bytesRead)
        val vadResults = active.vad.processPcm16(pcmBuffer, 0, bytesRead, active.channels)
        var shouldSplit = false
        for (result in vadResults) {
            val snapshot = splitPolicy.onFrame(result.speechProbability, result.frameDurationMs)
            _state.value = _state.value.copy(isSpeech = result.speechProbability >= 0.5f)
            if (snapshot.decision != VadSplitDecision.CONTINUE) shouldSplit = true
        }
        // Seal after the complete PCM read so VAD, encoder and energy recorder share one boundary.
        if (shouldSplit) {
            sealChunk(active)
            chunkIndex = nextRecordingChunkIndex(chunkIndex, RecordingChunkBoundary.VAD_SPLIT)
            active.vad.reset()
            openChunk(active)
        }
        val elapsed = nextEstimatedStartMs + splitPolicy.finalizeChunk().chunkDurationMs
        _state.value = _state.value.copy(elapsedMs = elapsed, chunkIndex = chunkIndex,
            completedChunkCount = completedCount)
        val now = System.currentTimeMillis()
        if (now - lastHeartbeatAt >= HEARTBEAT_MS) enqueueCheckpoint(active)
    }

    private fun openChunk(active: SessionRuntime) {
        val raw = fileLayout.rawAacChunkFile(active.config.sessionId, chunkIndex)
        writer = HardwareAacChunkWriter(raw, AacEncoderConfig(SAMPLE_RATE, active.channels)).also { it.start() }
        energyRecorder = if (active.channels == 2) ChannelEnergyRecorder(
            fileLayout.energyProfileFile(active.config.sessionId, chunkIndex)) else null
        lastHeartbeatAt = 0L
        enqueueCheckpoint(active)
    }

    private fun sealChunk(active: SessionRuntime) {
        val currentWriter = writer ?: return
        val summary = splitPolicy.finalizeChunk()
        val result = currentWriter.finish()
        energyRecorder?.finish()
        writer = null; energyRecorder = null
        when (result) {
            is AacWriteResult.Success -> if (result.writtenFrameCount > 0) {
                active.queue.put(RemuxTask.Chunk(SealedChunk(chunkIndex, result.rawFile,
                    if (active.channels == 2) fileLayout.energyProfileFile(active.config.sessionId, chunkIndex) else null,
                    result.csd0, summary.speechDurationMs, summary.hasSpeech)))
                nextEstimatedStartMs += result.estimatedDurationMs
            }
            is AacWriteResult.Failure -> if (workerFailed == null) {
                workerFailed = result.cause ?: IllegalStateException(result.reason)
            }
        }
        splitPolicy.reset()
    }

    private fun remuxLoop(sessionId: String, queue: LinkedBlockingQueue<RemuxTask>) {
        var authoritativeOffset = 0L
        try {
            while (true) {
                when (val task = queue.take()) {
                    RemuxTask.Stop -> break
                    is RemuxTask.Checkpoint -> checkpointStore.write(task.value.copy(
                        chunkStartSessionMs = authoritativeOffset,
                        completedChunkCount = completedCount,
                    ))
                    is RemuxTask.Chunk -> {
                        val sealed = task.value
                        if (workerFailed != null) continue
                        when (val result = remuxer.remux(sealed.raw,
                            fileLayout.m4aChunkFile(sessionId, sealed.index), sealed.csd0,
                            deleteSourceOnSuccess = true)) {
                            is RemuxResult.Success -> {
                                val chunk = AudioChunk("${sessionId}_chunk_%04d".format(sealed.index), sessionId,
                                    sealed.index, RecordingFormat.chunkRelativePath(sealed.index, "m4a"), authoritativeOffset,
                                    result.actualDurationMs, sealed.hasSpeech,
                                    sealed.energy?.takeIf(File::isFile)?.let { RecordingFormat.chunkRelativePath(sealed.index, "energy") })
                                runBlocking {
                                    sessionStore.saveChunk(chunk)
                                    sessionStore.getSession(sessionId)?.let { sessionStore.upsertSession(it.copy(
                                        totalDurationMs = authoritativeOffset + result.actualDurationMs,
                                        speechDurationMs = finalSpeechDurationMs + sealed.speechDurationMs)) }
                                }
                                authoritativeOffset += result.actualDurationMs
                                finalDurationMs = authoritativeOffset
                                finalSpeechDurationMs += sealed.speechDurationMs
                                completedCount = max(completedCount, sealed.index + 1)
                                _state.value = _state.value.copy(completedChunkCount = completedCount)
                            }
                            is RemuxResult.NoValidFrames -> workerFailed =
                                IllegalStateException("No valid AAC frames in chunk ${sealed.index}")
                            is RemuxResult.Failure -> workerFailed =
                                result.cause ?: IllegalStateException(result.message)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            workerFailed = e
            throw e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            workerFailed = e
        } catch (t: Throwable) {
            workerFailed = t
        }
    }

    private fun enqueueCheckpoint(active: SessionRuntime) {
        val now = System.currentTimeMillis()
        active.queue.offer(RemuxTask.Checkpoint(RecordingCheckpoint(active.config.sessionId, active.config.title,
            active.config.scenePresetId, active.config.channelMode, SAMPLE_RATE, active.channels, chunkIndex,
            RecordingFormat.chunkRelativePath(chunkIndex, "aac"),
            if (active.channels == 2) RecordingFormat.chunkRelativePath(chunkIndex, "energy") else null,
            0L, active.createdAt, now, completedCount)))
        lastHeartbeatAt = now
    }

    private fun updateWaveform(active: SessionRuntime, bytesRead: Int) {
        val now = System.nanoTime()
        if (now - lastWaveAt < WAVE_INTERVAL_NS) return
        val stride = active.channels * 2
        if (bytesRead < stride) return
        lastWaveAt = now
        val (leftAmplitude, rightAmplitude) = WaveformAmplitudeCalculator.computePeakAmplitude(
            pcmBytes = pcmBuffer,
            bytesRead = bytesRead,
            channelCount = active.channels,
        )
        _state.value = _state.value.copy(leftAmplitude = leftAmplitude, rightAmplitude = rightAmplitude)
    }

    private fun updateStereoHealth(bytesRead: Int) {
        // One bounded window per UI update keeps correlation work away from every 512-sample VAD frame.
        val now = System.nanoTime()
        if (now - lastStereoCheckAt < STEREO_CHECK_INTERVAL_NS) return
        lastStereoCheckAt = now
        val size = minOf(bytesRead / 4, 1_600)
        if (size <= 0) return
        val left = ShortArray(size); val right = ShortArray(size)
        for (i in 0 until size) { left[i] = readShort(i * 4).toShort(); right[i] = readShort(i * 4 + 2).toShort() }
        when (stereoDetector.addFrame(left, right).verdict) {
            FakeStereoVerdict.FAKE_STEREO -> _state.value = _state.value.copy(stereoHealth = StereoHealth.FAKE_STEREO_DETECTED)
            FakeStereoVerdict.TRUE_STEREO -> _state.value = _state.value.copy(stereoHealth = StereoHealth.TRUE_STEREO)
            FakeStereoVerdict.INCONCLUSIVE -> Unit
        }
    }
    private val stereoDetector = FakeStereoSlidingDetector()
    private var lastStereoCheckAt = 0L
    private fun readShort(offset: Int): Int = (pcmBuffer[offset].toInt() and 0xff) or
        (pcmBuffer[offset + 1].toInt() shl 8)

    private fun cleanupFailedStart(active: SessionRuntime) {
        command.set(Command.STOP); active.queue.offer(RemuxTask.Stop)
        runCatching { writer?.abort() }; runCatching { energyRecorder?.abort() }; runCatching { active.vad.close() }
        joinUninterruptibly(active.remuxThread)
        runtime = null; writer = null; energyRecorder = null
    }

    private fun joinUninterruptibly(thread: Thread?) {
        if (thread == null || thread === Thread.currentThread()) return
        var interrupted = false
        while (thread.isAlive) {
            try {
                thread.join()
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }
    private fun fail(t: Throwable) {
        _state.value = _state.value.copy(status = RecordingStatus.ERROR,
            errorMessage = context.getString(captureFailureMessageRes(t)))
    }

    private fun captureFailureMessageRes(error: Throwable): Int = when ((error as? AudioCaptureException)?.reason) {
        CaptureFailureReason.AUDIO_RECORD_INIT_FAILED -> com.audframe.app.R.string.recording_error_audio_init
        CaptureFailureReason.STEREO_NOT_SUPPORTED -> com.audframe.app.R.string.recording_error_stereo
        CaptureFailureReason.READ_FAILED -> com.audframe.app.R.string.recording_error_audio_read
        CaptureFailureReason.ENCODER_FAILED -> com.audframe.app.R.string.recording_error_encoder
        CaptureFailureReason.RECORDING_STATE_INVALID, null -> com.audframe.app.R.string.recording_error_failed
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val HEARTBEAT_MS = 30_000L
        const val WAVE_INTERVAL_NS = 25_000_000L
        const val STEREO_CHECK_INTERVAL_NS = 100_000_000L
    }
}

/** Pure JVM helper for computing normalized PCM-16 waveform peak amplitudes. */
internal object WaveformAmplitudeCalculator {
    private const val PCM16_SCALE = 32_768f

    fun computePeakAmplitude(
        pcmBytes: ByteArray,
        bytesRead: Int,
        channelCount: Int,
    ): Pair<Float, Float> {
        require(channelCount == 1 || channelCount == 2) {
            "Unsupported channelCount: $channelCount (expected 1 or 2)"
        }
        val limit = bytesRead.coerceIn(0, pcmBytes.size)
        val stride = channelCount * 2
        if (limit < stride) return 0f to 0f

        var leftPeak = 0
        var rightPeak = 0
        var offset = 0
        while (offset + stride <= limit) {
            val leftSample = readPcm16(pcmBytes, offset)
            val leftMag = abs(leftSample)
            if (leftMag > leftPeak) leftPeak = leftMag

            if (channelCount == 2) {
                val rightSample = readPcm16(pcmBytes, offset + 2)
                val rightMag = abs(rightSample)
                if (rightMag > rightPeak) rightPeak = rightMag
            }
            offset += stride
        }
        val leftNormalized = (leftPeak / PCM16_SCALE).coerceIn(0f, 1f)
        val rightNormalized = if (channelCount == 2) {
            (rightPeak / PCM16_SCALE).coerceIn(0f, 1f)
        } else {
            leftNormalized
        }
        return leftNormalized to rightNormalized
    }

    private fun readPcm16(pcmBytes: ByteArray, offset: Int): Int =
        (pcmBytes[offset].toInt() and 0xFF) or (pcmBytes[offset + 1].toInt() shl 8)
}
