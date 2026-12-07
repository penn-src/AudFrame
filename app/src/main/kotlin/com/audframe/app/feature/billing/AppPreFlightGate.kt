package com.audframe.app.feature.billing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Production [PreFlightGate] owned by the `AppContainer` as a single process-wide instance.
 *
 * ViewModels capture it at construction time and the Activity observes [pending]; because it lives
 * outside the composition, a configuration change (rotation, dark/light theme switch) can never
 * detach a parked request from the UI that must render it. `pending` holds at most one request —
 * a second tap while a sheet is up is ignored rather than stacked.
 */
class AppPreFlightGate : PreFlightGate {

    private val _pending = MutableStateFlow<PendingRequest?>(null)
    val pending: StateFlow<PendingRequest?> = _pending.asStateFlow()

    override fun request(sessionId: String, summaryOnly: Boolean, presetIdOverride: String?, proceed: () -> Unit) {
        _pending.update { current ->
            if (current != null) current else PendingRequest(sessionId, summaryOnly, presetIdOverride, proceed)
        }
    }

    /** Runs the parked action exactly once; safe to call repeatedly (subsequent calls are no-ops). */
    fun confirm() {
        val request = _pending.value ?: return
        _pending.value = null
        request.proceed()
    }

    /** Drops the parked action without running it; cancel never enqueues anything. */
    fun cancel() {
        _pending.value = null
    }

    data class PendingRequest(
        val sessionId: String,
        val summaryOnly: Boolean,
        val presetIdOverride: String?,
        val proceed: () -> Unit,
    )
}
