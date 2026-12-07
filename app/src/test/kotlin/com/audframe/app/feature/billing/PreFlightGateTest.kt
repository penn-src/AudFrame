package com.audframe.app.feature.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreFlightGateTest {

    @Test
    fun `confirmation is shown unless the user persisted the skip flag`() {
        // OFFLINE_FIXTURE no longer bypasses the sheet: the 0-yuan breakdown and cached-step
        // reuse must stay visible in the default mode. Only the skip flag bypasses it.
        assertTrue(PreFlightGate.shouldConfirm(skipPreFlightCostCheck = false))
        assertFalse(PreFlightGate.shouldConfirm(skipPreFlightCostCheck = true))
    }

    @Test
    fun `pass through gate invokes the parked action exactly once`() {
        var calls = 0
        PreFlightGate.PassThrough.request("s1", summaryOnly = true, presetIdOverride = "lecture") { calls++ }
        assertEquals(1, calls)
    }

    @Test
    fun `recording debug view model routes both pipeline entry points through the gate`() {
        val requests = mutableListOf<Triple<String, Boolean, String?>>()
        var enqueued = 0
        val gate = PreFlightGate { sessionId, summaryOnly, presetId, proceed ->
            requests += Triple(sessionId, summaryOnly, presetId)
            if (summaryOnly) proceed() else Unit // full pipeline stays parked until confirmed
        }
        val source = object : com.audframe.app.feature.recording.RecordingDebugDataSource {
            override val liveState = kotlinx.coroutines.flow.MutableStateFlow(com.audframe.app.recording.RecordingLiveState())
            override val recoveryBannerVisible = kotlinx.coroutines.flow.MutableStateFlow(false)
            override val recoveryReport = kotlinx.coroutines.flow.MutableStateFlow<com.audframe.app.recording.CrashRecoveryReport?>(null)
            override val sessions = kotlinx.coroutines.flow.flowOf(emptyList<com.audframe.core.domain.model.RecordingSession>())
            override val scenes = kotlinx.coroutines.flow.flowOf(emptyList<com.audframe.core.domain.model.ScenePreset>())
            override fun chunksDirOf(sessionId: String) = java.io.File("chunks")
            override fun checkReliability() = throw UnsupportedOperationException()
            override fun openBatteryOptimizationSettings() = false
            override fun dismissRecoveryBanner() = Unit
            override fun startRecording(activity: androidx.activity.ComponentActivity, config: com.audframe.app.recording.RecordingCaptureConfig) = false
            override fun pauseRecording() = Unit
            override fun resumeRecording(activity: androidx.activity.ComponentActivity) = Unit
            override fun stopRecording() = Unit
            override fun runPipeline(sessionId: String) { enqueued++ }
            override fun regenerateSummaryWithLecture(sessionId: String) { enqueued++ }
            override fun cancelPipeline(sessionId: String) = Unit
            override suspend fun pipelineCardState(sessionId: String) = 0 to null
        }
        val vm = com.audframe.app.feature.recording.RecordingDebugViewModel(source, clock = { 0L }, preFlightGate = gate)
        vm.onEvent(com.audframe.app.feature.recording.RecordingDebugUiEvent.RunPipeline("s1"))
        vm.onEvent(com.audframe.app.feature.recording.RecordingDebugUiEvent.RegenerateSummaryWithLecture("s2"))

        assertEquals(listOf(Triple("s1", false, null), Triple("s2", true, "lecture")), requests)
        // Only the summary-only request was released by the fake gate; the full pipeline stayed parked.
        assertEquals(1, enqueued)
    }

    @Test
    fun `app gate parks one request and confirm runs it exactly once`() {
        val gate = AppPreFlightGate()
        var runs = 0
        gate.request("s1", summaryOnly = false, presetIdOverride = null) { runs++ }
        assertEquals("s1", gate.pending.value?.sessionId)
        assertFalse(gate.pending.value?.summaryOnly ?: true)

        gate.confirm()
        assertEquals(1, runs)
        assertNull(gate.pending.value)
        // Repeated confirm / cancel are no-ops and never run the action twice.
        gate.confirm()
        gate.cancel()
        assertEquals(1, runs)
    }

    @Test
    fun `app gate ignores a second request while one is parked`() {
        val gate = AppPreFlightGate()
        var first = 0
        var second = 0
        gate.request("s1", summaryOnly = false, presetIdOverride = null) { first++ }
        gate.request("s2", summaryOnly = true, presetIdOverride = "lecture") { second++ }
        assertEquals("s1", gate.pending.value?.sessionId)
        gate.confirm()
        assertEquals(1, first)
        assertEquals(0, second)
    }

    @Test
    fun `app gate cancel drops the parked action without running it`() {
        val gate = AppPreFlightGate()
        var runs = 0
        gate.request("s1", summaryOnly = true, presetIdOverride = null) { runs++ }
        gate.cancel()
        assertNull(gate.pending.value)
        gate.confirm()
        assertEquals(0, runs)
    }

    @Test
    fun `app gate survives a simulated configuration change`() {
        // The same instance is shared by ViewModels and the Activity across recreation; a parked
        // request stays observable, so the sheet can never be detached from its action.
        val gate = AppPreFlightGate()
        var runs = 0
        gate.request("s1", summaryOnly = false, presetIdOverride = null) { runs++ }
        val observedAfterRecreation = gate.pending.value
        assertEquals("s1", observedAfterRecreation?.sessionId)
        gate.confirm()
        assertEquals(1, runs)
    }
}
