package com.audframe.app.recording

import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.RecordingSession
import java.util.Locale
import java.util.UUID

/** Lifecycle of the capture engine as observed by UI, service and notifications. */
enum class RecordingStatus {
    IDLE,
    STARTING,
    RECORDING,
    PAUSED,
    STOPPING,
    STOPPED,
    ERROR;

    val isActive: Boolean
        get() = this == STARTING || this == RECORDING || this == PAUSED || this == STOPPING
}

/** Real-time verdict of the dual-channel health for the active session. */
enum class StereoHealth {
    NOT_APPLICABLE,
    UNKNOWN,
    TRUE_STEREO,
    FAKE_STEREO_DETECTED,
}

/**
 * Immutable snapshot of the live recording, throttled to 30-60 Hz for waveform updates.
 * [elapsedMs] is a sample-count estimate while recording and becomes the authoritative
 * sum of remuxed `actualDurationMs` once the session reaches [RecordingStatus.STOPPED].
 */
data class RecordingLiveState(
    val status: RecordingStatus = RecordingStatus.IDLE,
    val sessionId: String? = null,
    val title: String = "",
    val scenePresetId: String = "",
    val channelMode: ChannelMode = ChannelMode.MONO,
    val elapsedMs: Long = 0L,
    val chunkIndex: Int = 0,
    val completedChunkCount: Int = 0,
    val leftAmplitude: Float = 0f,
    val rightAmplitude: Float = 0f,
    val isSpeech: Boolean = false,
    val stereoHealth: StereoHealth = StereoHealth.NOT_APPLICABLE,
    val inputRoute: AudioInputRouteState? = null,
    val errorMessage: String? = null,
)

/** User-facing request to start a new native recording session. */
data class RecordingCaptureConfig(
    val title: String,
    val scenePresetId: String,
    val channelMode: ChannelMode = ChannelMode.MONO,
    val preferredInputDeviceId: Int? = null,
    val sessionId: String = UUID.randomUUID().toString(),
)

enum class CaptureFailureReason {
    AUDIO_RECORD_INIT_FAILED,
    STEREO_NOT_SUPPORTED,
    RECORDING_STATE_INVALID,
    READ_FAILED,
    ENCODER_FAILED,
}

class AudioCaptureException(
    val reason: CaptureFailureReason,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Persistence seam between the capture engine / crash recovery and the chunk storage.
 *
 * M1.4 persists chunks in a crash-safe per-session manifest; M2.1 swaps the default
 * implementation for a Room `AudioChunkDao` without touching the engine.
 */
interface RecordingSessionStore {
    suspend fun upsertSession(session: RecordingSession)

    suspend fun getSession(sessionId: String): RecordingSession?

    suspend fun saveChunk(chunk: AudioChunk)

    suspend fun replaceSessionChunks(sessionId: String, chunks: List<AudioChunk>)

    suspend fun getSessionChunks(sessionId: String): List<AudioChunk>
}

object RecordingFormat {
    fun formatDurationMs(ms: Long): String {
        val totalSeconds = ms.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    }

    fun chunkRelativePath(chunkIndex: Int, extension: String): String =
        String.format(Locale.ROOT, "chunks/chunk_%04d.%s", chunkIndex, extension)
}
