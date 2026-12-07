package com.audframe.app

import android.app.Application
import com.audframe.app.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AudFrameApplication : Application() {
    lateinit var container: AppContainer
        private set
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        applicationScope.launch { container.aiMode = container.byokSettingsRepository.currentMode() }
        applicationScope.launch {
            try {
                val report = container.crashRecoveryManager.recoverAll()
                if (report.recoveredSessions > 0 || report.failures.isNotEmpty()) {
                    container.recordingController.showRecoveryBanner()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                // Per-session failures are already contained in the observable recovery report.
            }
        }
    }
}
