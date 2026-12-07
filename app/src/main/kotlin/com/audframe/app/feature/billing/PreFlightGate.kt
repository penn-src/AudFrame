package com.audframe.app.feature.billing

/**
 * Stage 0 gate (SPEC 4.2). Every AI-processing entry point calls [request] before enqueueing work.
 *
 * - [PassThrough] invokes the action immediately and is the default for JVM tests.
 * - [AppPreFlightGate] (production, container-scoped) parks the action; the host renders
 *   [PreFlightCostSheet] and only "Confirm" runs it. "Cancel" never enqueues anything.
 */
fun interface PreFlightGate {
    /**
     * @param summaryOnly true when only Stage 3 re-runs (template switch / first note over a transcript).
     * @param proceed invoked exactly once when the user confirmed (or the check is skipped).
     */
    fun request(sessionId: String, summaryOnly: Boolean, presetIdOverride: String?, proceed: () -> Unit)

    /** Default that never blocks: used when the check is skipped or in unit tests. */
    object PassThrough : PreFlightGate {
        override fun request(sessionId: String, summaryOnly: Boolean, presetIdOverride: String?, proceed: () -> Unit) = proceed()
    }

    companion object {
        /**
         * Decision helper shared by the host and tests. Only the persisted skip flag bypasses the
         * sheet: OFFLINE_FIXTURE still shows it so the user sees the 0-yuan breakdown, model
         * combination, cached-step reuse and the "skip next time" switch.
         */
        fun shouldConfirm(skipPreFlightCostCheck: Boolean): Boolean = !skipPreFlightCostCheck
    }
}
