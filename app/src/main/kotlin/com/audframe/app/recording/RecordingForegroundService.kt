package com.audframe.app.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.audframe.app.AudFrameApplication
import com.audframe.app.MainActivity
import com.audframe.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class RecordingForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotificationKey = ""
    private var isForegroundStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val controller = (application as AudFrameApplication).container.recordingController
        serviceScope.launch {
            controller.liveState.collect { state ->
                if (isForegroundStarted && state.status.isActive) {
                    updateNotification(state)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = (application as AudFrameApplication).container.recordingController
        try {
            if (!hasRecordPermission()) throw SecurityException(getString(R.string.recording_error_permission))
            val action = intent?.action
            if (action == null || action == ACTION_START) {
                startForegroundWithNotification(controller.liveState.value)
            }
            when (action) {
                ACTION_START -> controller.onServiceStarted(intent.recordingConfig())
                ACTION_PAUSE -> controller.onServicePause()
                ACTION_RESUME -> if (intent.getBooleanExtra(EXTRA_VISIBLE_ACTIVITY_ACTION, false)) {
                    controller.onServiceResume()
                }
                ACTION_STOP -> controller.onServiceStop()
                ACTION_UPDATE -> Unit
                else -> Unit
            }
            when {
                action == ACTION_STOP -> Unit
                action == ACTION_PAUSE -> releaseWakeLock()
                controller.shouldHoldWakeLock -> acquireWakeLock()
                else -> Unit
            }
            updateNotification(controller.liveState.value)
        } catch (e: CancellationException) { throw e }
        catch (e: SecurityException) { failStart(controller, getString(R.string.recording_error_permission)) }
        catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= 31 && e is android.app.ForegroundServiceStartNotAllowedException) {
                failStart(controller, getString(R.string.recording_error_start))
            } else {
                controller.reportServiceError(getString(R.string.recording_error_failed))
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isForegroundStarted = false
        serviceScope.cancel()
        val controller = (application as AudFrameApplication).container.recordingController
        val cleanupPending = try {
            controller.onServiceDestroyed(::releaseWakeLock)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!cleanupPending) releaseWakeLock()
        super.onDestroy()
    }

    private fun hasRecordPermission(): Boolean = ContextCompat.checkSelfPermission(this,
        android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun startForegroundWithNotification(state: RecordingLiveState) {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(state),
            if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        isForegroundStarted = true
        lastNotificationKey = notificationKey(state)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudFrame:Recording").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun updateNotification(state: RecordingLiveState) {
        val key = notificationKey(state)
        if (key == lastNotificationKey) return
        lastNotificationKey = key
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification(state)) }
    }

    private fun notificationKey(state: RecordingLiveState): String =
        "${state.status}:${state.elapsedMs / 1000}:${state.completedChunkCount}:${state.inputRoute?.displayName}"

    private fun buildNotification(state: RecordingLiveState): Notification {
        ensureChannel()
        val contentIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = getString(if (state.status == RecordingStatus.PAUSED) R.string.recording_notification_paused
            else R.string.recording_notification_recording)
        val route = state.inputRoute?.displayName ?: getString(R.string.audio_route_builtin_mic)
        val text = "${RecordingFormat.formatDurationMs(state.elapsedMs)} · " +
            getString(R.string.recording_notification_chunks, state.completedChunkCount) + " · " +
            getString(R.string.recording_notification_input, route)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title).setContentText(text).setOngoing(true)
            .setSilent(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentIntent)
        val pauseAction = if (state.status == RecordingStatus.PAUSED) ACTION_RESUME else ACTION_PAUSE
        val pauseLabel = if (state.status == RecordingStatus.PAUSED) R.string.recording_notification_resume
            else R.string.recording_notification_pause
        builder.addAction(0, getString(pauseLabel), notificationActionIntent(pauseAction, 1))
        builder.addAction(0, getString(R.string.recording_notification_stop), notificationActionIntent(ACTION_STOP, 2))
        return builder.build()
    }

    private fun notificationActionIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getActivity(this,
        requestCode, RecordingNotificationActionActivity.createIntent(this, action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun actionIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(this,
        requestCode, Intent(this, RecordingForegroundService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun ensureChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID,
            getString(R.string.recording_notification_channel), NotificationManager.IMPORTANCE_LOW).apply {
            description = getString(R.string.recording_notification_description)
        })
    }

    private fun failStart(controller: RecordingController, message: String) {
        controller.reportServiceError(message)
        stopSelf()
    }

    companion object {
        const val ACTION_START = "com.audframe.app.recording.START"
        const val ACTION_PAUSE = "com.audframe.app.recording.PAUSE"
        const val ACTION_RESUME = "com.audframe.app.recording.RESUME"
        const val ACTION_STOP = "com.audframe.app.recording.STOP"
        const val ACTION_UPDATE = "com.audframe.app.recording.UPDATE"
        const val NOTIFICATION_ID = 4104
        private const val CHANNEL_ID = "recording_foreground"
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1_000L
        private const val EXTRA_SESSION_ID = "session_id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SCENE = "scene"
        private const val EXTRA_CHANNEL_MODE = "channel_mode"
        private const val EXTRA_DEVICE_ID = "device_id"
        private const val EXTRA_VISIBLE_ACTIVITY_ACTION = "visible_activity_action"

        fun startIntent(context: Context, config: RecordingCaptureConfig): Intent =
            Intent(context, RecordingForegroundService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_SESSION_ID, config.sessionId).putExtra(EXTRA_TITLE, config.title)
                .putExtra(EXTRA_SCENE, config.scenePresetId).putExtra(EXTRA_CHANNEL_MODE, config.channelMode.name)
                .putExtra(EXTRA_DEVICE_ID, config.preferredInputDeviceId ?: -1)

        fun actionIntent(context: Context, action: String): Intent =
            Intent(context, RecordingForegroundService::class.java).setAction(action)

        fun visibleActivityActionIntent(context: Context, action: String): Intent =
            actionIntent(context, action).putExtra(EXTRA_VISIBLE_ACTIVITY_ACTION, true)

        private fun Intent.recordingConfig(): RecordingCaptureConfig {
            val modeName = getStringExtra(EXTRA_CHANNEL_MODE) ?: com.audframe.core.domain.model.ChannelMode.MONO.name
            return RecordingCaptureConfig(title = getStringExtra(EXTRA_TITLE).orEmpty(),
                scenePresetId = getStringExtra(EXTRA_SCENE).orEmpty(),
                channelMode = com.audframe.core.domain.model.ChannelMode.valueOf(modeName),
                preferredInputDeviceId = getIntExtra(EXTRA_DEVICE_ID, -1).takeIf { it >= 0 },
                sessionId = getStringExtra(EXTRA_SESSION_ID) ?: error("Missing recording session id"))
        }
    }
}
