package com.audframe.app.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.io.File

/**
 * Creates the single process-wide ExoPlayer owned by [com.audframe.app.di.AppContainer].
 *
 * Lifecycle: the player is created lazily, shared by [ExoPlayerPlaybackEngine] (same process,
 * direct control) and by [AudFramePlaybackService] (MediaSession for lockscreen / headset), and
 * released once from `AppContainer.releasePlayback()`. `DefaultRenderersFactory` enables
 * `SilenceSkippingAudioProcessor` so `skipSilenceEnabled` can be toggled directly.
 */
object PlaybackPlayerFactory {

    fun create(context: Context): ExoPlayer {
        val appContext = context.applicationContext
        val renderersFactory = DefaultRenderersFactory(appContext)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableAudioFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(true)
        return ExoPlayer.Builder(appContext, renderersFactory)
            .setAudioAttributes(audioAttributes(), /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            // Local .m4a files only: no network wake lock needed, and no Wi-Fi lock is held.
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
    }

    private fun audioAttributes() = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
        .build()

    fun toMediaItem(chunk: PlaybackMediaChunk, sessionTitle: String): MediaItem {
        val file = File(chunk.absolutePath)
        return MediaItem.Builder()
            .setUri(android.net.Uri.fromFile(file))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(sessionTitle)
                    .build(),
            )
            .build()
    }
}

/**
 * Thin adapter over the shared ExoPlayer. All playlist/seek parameters are media-item indices
 * and local positions already resolved by [SessionPlaybackController] through `SessionTimeMap`.
 *
 * Every method here must be called from the main thread (ExoPlayer's application thread); the
 * controller guarantees that via `engineDispatcher`.
 *
 * MediaSession activation: [AudFramePlaybackService] only publishes its lockscreen notification
 * and headset buttons once a controller is connected. Because the player is shared in-process
 * and normally driven directly, this engine connects a [MediaController] lazily on the first
 * play request. The future is cached so repeated plays never rebind, and released on
 * [stopAndClear] / [release].
 */
class ExoPlayerPlaybackEngine(
    private val player: Player,
    private val appContext: Context,
) : PlaybackEngine {

    private var listener: PlaybackEngine.Listener? = null
    private var mediaControllerFuture: ListenableFuture<MediaController>? = null
    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            listener?.onPlaybackStateChanged()
        }

        override fun onPlayerError(error: PlaybackException) {
            listener?.onPlaybackError(error.errorCodeName)
        }
    }

    init {
        player.addListener(playerListener)
    }

    override val currentMediaItemIndex: Int get() = player.currentMediaItemIndex
    override val currentLocalPositionMs: Long get() = player.currentPosition.coerceAtLeast(0L)
    override val isPlaying: Boolean get() = player.isPlaying
    override val isBuffering: Boolean get() = player.playbackState == Player.STATE_BUFFERING

    override fun setListener(listener: PlaybackEngine.Listener?) {
        this.listener = listener
    }

    override fun setPlaylist(
        items: List<PlaybackMediaChunk>,
        startIndex: Int,
        startPositionMs: Long,
        playWhenReady: Boolean,
        sessionTitle: String,
    ) {
        player.setMediaItems(items.map { PlaybackPlayerFactory.toMediaItem(it, sessionTitle) }, startIndex, startPositionMs)
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.playWhenReady = playWhenReady
        player.prepare()
        if (playWhenReady) ensureMediaSessionConnected()
    }

    override fun play() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0, 0L)
        player.playWhenReady = true
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        ensureMediaSessionConnected()
    }

    override fun pause() {
        player.playWhenReady = false
    }

    override fun stopAndClear() {
        releaseMediaController()
        player.stop()
        player.clearMediaItems()
    }

    override fun seekTo(mediaItemIndex: Int, localPositionMs: Long) {
        if (mediaItemIndex < 0 || mediaItemIndex >= player.mediaItemCount) return
        player.seekTo(mediaItemIndex, localPositionMs.coerceAtLeast(0L))
    }

    override fun setPlaybackSpeed(speed: Float) {
        player.setPlaybackSpeed(speed)
    }

    override fun setSkipSilenceEnabled(enabled: Boolean) {
        // Same-process direct access: MediaController does not expose skipSilenceEnabled.
        if (player is ExoPlayer) player.skipSilenceEnabled = enabled
    }

    /** Must run on the main thread: `MediaController.Builder` enforces it. */
    private fun ensureMediaSessionConnected() {
        if (mediaControllerFuture != null) return
        val token = SessionToken(appContext, ComponentName(appContext, AudFramePlaybackService::class.java))
        mediaControllerFuture = MediaController.Builder(appContext, token).buildAsync()
    }

    private fun releaseMediaController() {
        val future = mediaControllerFuture ?: return
        mediaControllerFuture = null
        MediaController.releaseFuture(future)
    }

    fun release() {
        releaseMediaController()
        player.removeListener(playerListener)
        listener = null
    }
}
