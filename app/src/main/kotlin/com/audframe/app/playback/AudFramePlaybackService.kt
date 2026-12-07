package com.audframe.app.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.audframe.app.AudFrameApplication
import com.audframe.app.MainActivity

/**
 * Lockscreen notification + Bluetooth / wired headset controls.
 *
 * Lifecycle: the ExoPlayer instance is owned by [com.audframe.app.di.AppContainer] and shared
 * with the in-process [ExoPlayerPlaybackEngine]. This service merely *borrows* it:
 *  - `onCreate` builds a MediaSession around `container.playbackPlayer`; notification media
 *    buttons and headset commands are forwarded by Media3 directly to that same player.
 *  - `onDestroy` releases only the MediaSession. The player is released exactly once by
 *    `AppContainer.releasePlayback()`, so there is no double-release leak.
 * Because both the controller and this service live in the same process, `skipSilenceEnabled`
 * is set straight on the ExoPlayer without a custom SessionCommand round-trip.
 *
 * Activation: a `MediaSessionService` only starts (and posts its notification) once a
 * `MediaController` connects. `ExoPlayerPlaybackEngine` opens that connection on the first
 * `play()` so the lockscreen / headset UI appears exactly when playback starts, and releases it
 * on `stopAndClear()` so an idle player leaves no stale notification behind.
 */
class AudFramePlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = (application as? AudFrameApplication)?.container?.playbackPlayer ?: return
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(contentIntent())
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    private fun contentIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
