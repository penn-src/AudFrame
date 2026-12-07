package com.audframe.app.playback

import com.audframe.app.recording.RecordingStatus

/** Android-free contracts and immutable UI snapshots for session playback. */
data class PlaybackMediaChunk(
    val chunkIndex: Int,
    val absolutePath: String,
    val actualDurationMs: Long,
)

object PlaybackSpeedPresets {
    val values: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f)

    fun nextSpeed(current: Float): Float = values.firstOrNull { it > current }
        ?: values.first()

    fun sanitize(speed: Float): Float = values.minByOrNull { kotlin.math.abs(it - speed) } ?: 1.0f
}

/** Pure `MM:SS` / `H:MM:SS` formatter for the mini player; hour style kicks in at >= 1 hour. */
object PlaybackTimeFormat {
    const val HOUR_MS: Long = 3_600_000L

    /** Renders [ms] in hour style only when [totalDurationMs] itself reaches one hour. */
    fun format(ms: Long, totalDurationMs: Long): String {
        val totalSeconds = ms.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (totalDurationMs >= HOUR_MS) "%d:%02d:%02d".format(hours, minutes, seconds)
        else "%02d:%02d".format(minutes, seconds)
    }
}

data class PlaybackState(
    val sessionId: String? = null,
    val sessionTitle: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val currentSessionMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val skipSilenceEnabled: Boolean = false,
    val autoScrollTranscript: Boolean = true,
    val activeChunkIndex: Int = -1,
    val error: PlaybackError? = null,
)

sealed interface PlaybackError {
    data object AudioDeletedArchived : PlaybackError
    data object NoPlayableChunks : PlaybackError
    data class PlaybackEngineError(val detail: String) : PlaybackError
}

sealed interface PlaybackUiEffect {
    data class ShowMessage(val error: PlaybackError) : PlaybackUiEffect
}

interface PlaybackEngine {
    val currentMediaItemIndex: Int
    val currentLocalPositionMs: Long
    val isPlaying: Boolean
    val isBuffering: Boolean

    fun setListener(listener: Listener?)
    /** [sessionTitle] becomes the media notification title so lockscreen / headset UI shows the session, not a file name. */
    fun setPlaylist(
        items: List<PlaybackMediaChunk>,
        startIndex: Int,
        startPositionMs: Long,
        playWhenReady: Boolean,
        sessionTitle: String,
    )
    fun play()
    fun pause()
    fun stopAndClear()
    fun seekTo(mediaItemIndex: Int, localPositionMs: Long)
    fun setPlaybackSpeed(speed: Float)
    fun setSkipSilenceEnabled(enabled: Boolean)

    interface Listener {
        fun onPlaybackStateChanged()
        fun onPlaybackError(detail: String)
    }
}

/** Pure predicate shared by AppContainer's recording->playback mutual exclusion and unit tests. */
object PlaybackRecordingGuard {
    fun shouldPausePlayback(status: RecordingStatus): Boolean =
        status == RecordingStatus.STARTING ||
            status == RecordingStatus.RECORDING
}
