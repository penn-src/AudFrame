package com.audframe.app.recording

import androidx.activity.ComponentActivity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/** UI-facing recording boundary. Android service/media details remain internal to this package. */
class RecordingController internal constructor(
    private val context: Context,
    private val engine: AudioCaptureEngine,
    private val routeMonitor: AudioInputRouteMonitor,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val workDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AudFrame-RecordingActions")
    }.asCoroutineDispatcher()
    private val coordinator = RecordingSessionCoordinator(
        start = {
            val config = pendingConfig ?: return@RecordingSessionCoordinator RecordingActionResult.UNCHANGED
            engine.start(config)
            RecordingActionResult.RECORDING
        },
        pause = {
            engine.pause()
            RecordingActionResult.PAUSED
        },
        resume = {
            engine.resume()
            RecordingActionResult.RECORDING
        },
        stop = {
            stopEngine()
            stopService()
            RecordingActionResult.STOPPED
        },
        destroy = {
            try {
                stopEngine()
            } finally {
                routeMonitor.close()
            }
        },
        onFailure = { _ ->
            scope.launch { reportServiceError(context.getString(com.audframe.app.R.string.recording_error_failed)) }
            stopService()
        },
        onDestroyed = ::notifyDestroyedCleanupComplete,
        commandExecutor = { runnable -> scope.launch(workDispatcher) { runnable.run() } },
    )
    private val _liveState = MutableStateFlow(RecordingLiveState())
    val liveState: StateFlow<RecordingLiveState> = _liveState.asStateFlow()
    private val _recoveryBannerVisible = MutableStateFlow(false)
    val recoveryBannerVisible: StateFlow<Boolean> = _recoveryBannerVisible.asStateFlow()
    @Volatile private var serviceRunning = false
    @Volatile private var stopRequested = false
    private var pendingConfig: RecordingCaptureConfig? = null
    internal val shouldHoldWakeLock: Boolean get() = coordinator.shouldHoldWakeLock

    init {
        scope.launch {
            engine.state.collect { state ->
                _liveState.value = state.copy(inputRoute = routeMonitor.state.value)
                if (state.status == RecordingStatus.STOPPED) {
                    serviceRunning = false
                }
                if (state.status == RecordingStatus.ERROR && coordinator.isActive && !stopRequested) {
                    onServiceStop()
                } else if (state.status == RecordingStatus.STOPPED) {
                    stopService()
                }
            }
        }
        scope.launch { routeMonitor.state.collect { route ->
            _liveState.value = _liveState.value.copy(inputRoute = route)
            engine.setPreferredDevice(route?.deviceId)
        } }
    }

    fun startRecording(activity: ComponentActivity, config: RecordingCaptureConfig): Boolean {
        if (_liveState.value.status.isActive || serviceRunning) return false
        val foreground = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !activity.isFinishing
        if (!foreground || ContextCompat.checkSelfPermission(activity, android.Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            _liveState.value = _liveState.value.copy(status = RecordingStatus.ERROR,
                errorMessage = activity.getString(com.audframe.app.R.string.recording_error_permission))
            return false
        }
        return try {
            routeMonitor.start()
            ContextCompat.startForegroundService(activity, RecordingForegroundService.startIntent(activity, config))
            serviceRunning = true
            _liveState.value = RecordingLiveState(status = RecordingStatus.STARTING, sessionId = config.sessionId,
                title = config.title, scenePresetId = config.scenePresetId, channelMode = config.channelMode,
                inputRoute = routeMonitor.state.value)
            true
        } catch (_: SecurityException) {
            serviceStartFailure(context.getString(com.audframe.app.R.string.recording_error_permission))
        }
        catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= 31 && e is android.app.ForegroundServiceStartNotAllowedException)
                serviceStartFailure(context.getString(com.audframe.app.R.string.recording_error_start)) else throw e
        }
    }

    fun pauseRecording() { if (serviceRunning) context.startService(RecordingForegroundService.actionIntent(context, RecordingForegroundService.ACTION_PAUSE)) }
    fun resumeRecording(activity: ComponentActivity) {
        if (!serviceRunning) return
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || activity.isFinishing) {
            reportControlError(context.getString(com.audframe.app.R.string.recording_error_resume_foreground))
            return
        }
        try {
            activity.startService(
                RecordingForegroundService.visibleActivityActionIntent(
                    activity,
                    RecordingForegroundService.ACTION_RESUME,
                ),
            )
        } catch (_: SecurityException) {
            reportControlError(context.getString(com.audframe.app.R.string.recording_error_resume_foreground))
        } catch (_: IllegalStateException) {
            reportControlError(context.getString(com.audframe.app.R.string.recording_error_resume_foreground))
        }
    }
    fun stopRecording() { if (serviceRunning) context.startService(RecordingForegroundService.actionIntent(context, RecordingForegroundService.ACTION_STOP)) }
    fun dismissRecoveryBanner() { _recoveryBannerVisible.value = false }

    internal fun onServiceStarted(config: RecordingCaptureConfig) {
        serviceRunning = true
        stopRequested = false
        pendingConfig = config
        coordinator.resetAfterDestroy()
        coordinator.dispatch(RecordingServiceAction.START)
    }
    internal fun onServicePause() {
        if (stopRequested) return
        coordinator.dispatch(RecordingServiceAction.PAUSE)
    }
    internal fun onServiceResume() {
        if (stopRequested) return
        coordinator.dispatch(RecordingServiceAction.RESUME)
    }
    internal fun onServiceStop() {
        if (stopRequested) return
        stopRequested = true
        coordinator.dispatch(RecordingServiceAction.STOP)
    }
    internal fun onServiceDestroyed(onFinalized: () -> Unit): Boolean {
        if (coordinator.isActive || engine.hasActiveSession) {
            stopRequested = true
            destroyedCallback = onFinalized
            val accepted = coordinator.dispatch(RecordingServiceAction.DESTROY)
            if (!accepted) destroyedCallback = null
            return accepted
        } else {
            routeMonitor.close()
            return false
        }
    }
    internal fun reportServiceError(message: String?) {
        _liveState.value = _liveState.value.copy(status = RecordingStatus.ERROR,
            errorMessage = message ?: context.getString(com.audframe.app.R.string.recording_error_failed))
        serviceRunning = false
    }
    private fun reportControlError(message: String) {
        _liveState.value = _liveState.value.copy(errorMessage = message)
    }
    internal fun showRecoveryBanner() { _recoveryBannerVisible.value = true }

    private fun serviceStartFailure(message: String): Boolean {
        reportServiceError(message)
        stopService()
        return false
    }

    private fun stopEngine() {
        try {
            engine.stop()
        } finally {
            routeMonitor.close()
            serviceRunning = false
        }
    }

    private fun stopService() {
        runCatching { context.stopService(Intent(context, RecordingForegroundService::class.java)) }
        serviceRunning = false
    }

    fun close() {
        routeMonitor.close()
        scope.cancel()
        workDispatcher.close()
    }

    @Volatile private var destroyedCallback: (() -> Unit)? = null

    private fun notifyDestroyedCleanupComplete() {
        destroyedCallback?.also { callback -> destroyedCallback = null; callback() }
    }
}
