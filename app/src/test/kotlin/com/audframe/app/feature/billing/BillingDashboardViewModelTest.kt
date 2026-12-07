package com.audframe.app.feature.billing

import com.audframe.core.data.db.CostLedgerEntryEntity
import com.audframe.core.data.settings.StoredAiSettings
import com.audframe.core.domain.model.PipelineStage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class BillingDashboardViewModelTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    // 2026-12-06 10:00 Shanghai == 2026-12-06T02:00:00Z
    private val nowMs = Instant.parse("2026-12-06T02:00:00Z").toEpochMilli()
    private val clock = Clock.fixed(Instant.parse("2026-12-06T02:00:00Z"), zone)

    private fun entry(id: String, sessionId: String, stage: PipelineStage, usd: Double, epochMs: Long,
                      prompt: Long = 0L, completion: Long = 0L, audioSeconds: Double = 0.0) =
        CostLedgerEntryEntity(
            id = id, sessionId = sessionId, stage = stage.name, providerName = "openai", modelName = "m",
            audioSeconds = audioSeconds, promptTokens = prompt, completionTokens = completion,
            estimatedUsd = usd, createdAtEpochMs = epochMs,
        )

    /** In-memory fake DAO surface; only the two observe queries the ViewModel uses. */
    private inner class FakeSource : BillingDataSource {
        val all = MutableStateFlow<List<CostLedgerEntryEntity>>(emptyList())
        val settings = MutableStateFlow(StoredAiSettings())
        var skipWrites = mutableListOf<Boolean>()
        var rateWrites = mutableListOf<Double>()
        override fun observeAllLedger(): Flow<List<CostLedgerEntryEntity>> = all
        override fun observeLedgerInRange(fromEpochMs: Long, toEpochMs: Long): Flow<List<CostLedgerEntryEntity>> =
            all.map { list -> list.filter { it.createdAtEpochMs in fromEpochMs until toEpochMs } }
        override fun observeSessionTitles(): Flow<Map<String, String>> = flowOf(
            mapOf("s1" to "微积分辅导", "s2" to "会议记录", "s3" to "访谈"),
        )
        override fun observeSettings(): Flow<StoredAiSettings> = settings
        override suspend fun setSkipPreFlightCostCheck(skip: Boolean) { skipWrites += skip }
        override suspend fun setUsdToCnyRate(rate: Double) { rateWrites += rate }
    }

    /**
     * Independent scope that shares the TestScope scheduler: `advanceUntilIdle` drives the VM's
     * collectors while `runTest` is not blocked waiting on them (they never complete).
     */
    private fun kotlinx.coroutines.test.TestScope.viewModel(
        source: FakeSource,
        clock: Clock = this@BillingDashboardViewModelTest.clock,
    ): BillingDashboardViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return BillingDashboardViewModel(
            dataSource = source,
            clock = clock,
            ioDispatcher = dispatcher,
            externalScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher),
        )
    }

    @Test
    fun `this month filter excludes older entries and all includes everything`() = runTest {
        val source = FakeSource()
        // 2026-11-15 (last month), 2026-12-01 and 2026-12-06 (this month)
        val nov = Instant.parse("2026-11-15T00:00:00Z").toEpochMilli()
        val dec1 = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli()
        val dec6 = nowMs
        source.all.value = listOf(
            entry("a-nov", "s1", PipelineStage.ASR, 0.50, nov, audioSeconds = 5_000.0),
            entry("a-dec", "s2", PipelineStage.ASR, 0.10, dec1, audioSeconds = 1_000.0),
            entry("v-dec", "s2", PipelineStage.VISION, 0.02, dec1, prompt = 300, completion = 60),
            entry("q-dec", "s3", PipelineStage.ASK_QA, 0.03, dec6, prompt = 400, completion = 80),
        )

        val vm = viewModel(source)
        val initial = vm.uiState.first { it.range == BillingRange.THIS_MONTH }
        assertEquals(BillingRange.THIS_MONTH, initial.range)
        assertEquals(0.15, initial.report.total.estimatedUsd, 1e-9)
        assertEquals(3, initial.report.total.callCount)
        assertEquals(listOf("s2", "s3"), initial.report.sessions.map { it.sessionId })
        assertEquals(1_000.0, initial.report.total.audioSeconds, 1e-9)

        vm.onEvent(BillingUiEvent.SelectRange(BillingRange.ALL))
        val allState = vm.uiState.first { it.range == BillingRange.ALL }
        assertEquals(0.65, allState.report.total.estimatedUsd, 1e-9)
        assertEquals(4, allState.report.total.callCount)
        assertEquals(listOf("s1", "s2", "s3"), allState.report.sessions.map { it.sessionId })
        assertEquals(6_000.0, allState.report.total.audioSeconds, 1e-9)

        vm.onEvent(BillingUiEvent.SelectRange(BillingRange.THIS_MONTH))
        assertEquals(BillingRange.THIS_MONTH, vm.uiState.value.range)
        assertEquals(0.15, vm.uiState.value.report.total.estimatedUsd, 1e-9)
    }

    @Test
    fun `asr vision and llm buckets are split and sessions ranked by spend`() = runTest {
        val source = FakeSource()
        source.all.value = listOf(
            entry("a1", "s1", PipelineStage.ASR, 0.06, nowMs, audioSeconds = 600.0),
            entry("v1", "s1", PipelineStage.VISION, 0.01, nowMs, prompt = 1_000, completion = 200),
            entry("a2", "s2", PipelineStage.ASR, 0.30, nowMs, audioSeconds = 3_000.0),
            entry("m2", "s2", PipelineStage.SUMMARY_MAP, 0.02, nowMs, prompt = 500, completion = 100),
            entry("r2", "s2", PipelineStage.SUMMARY_REDUCE, 0.03, nowMs, prompt = 700, completion = 150),
            entry("q3", "s3", PipelineStage.ASK_QA, 0.04, nowMs, prompt = 900, completion = 120),
        )
        val vm = viewModel(source)
        vm.onEvent(BillingUiEvent.SelectRange(BillingRange.ALL))
        val state = vm.uiState.first { it.range == BillingRange.ALL }

        assertEquals(0.36, state.report.asr.estimatedUsd, 1e-9)
        assertEquals(3_600.0, state.report.asr.audioSeconds, 1e-9)
        assertEquals(0.01, state.report.vision.estimatedUsd, 1e-9)
        assertEquals(1_000L, state.report.vision.promptTokens)
        assertEquals(200L, state.report.vision.completionTokens)
        assertEquals(0.09, state.report.llm.estimatedUsd, 1e-9)
        assertEquals(3, state.report.llm.callCount)
        assertEquals(2_100L, state.report.llm.promptTokens)
        assertEquals(370L, state.report.llm.completionTokens)
        assertEquals(listOf("s2", "s1", "s3"), state.report.sessions.map { it.sessionId })
        assertEquals("微积分辅导", state.report.sessions.first { it.sessionId == "s1" }.sessionTitle)
        assertEquals(0.35, state.report.sessions.first { it.sessionId == "s2" }.totalUsd, 1e-9)
        assertEquals(0.07, state.report.sessions.first { it.sessionId == "s1" }.totalUsd, 1e-9)
    }

    @Test
    fun `cny conversion uses the persisted fx rate and follows edits`() = runTest {
        val source = FakeSource()
        source.all.value = listOf(entry("a1", "s1", PipelineStage.ASR, 1.0, nowMs))
        val vm = viewModel(source)
        val initial = vm.uiState.first { it.report.total.callCount == 1 }
        assertEquals(7.25, initial.report.total.estimatedCny, 1e-9)

        vm.onEvent(BillingUiEvent.UpdateRate("7.0"))
        vm.onEvent(BillingUiEvent.SaveRate)
        assertEquals(listOf(7.0), source.rateWrites)
        source.settings.value = StoredAiSettings(usdToCnyRate = 7.0)
        val updated = vm.uiState.first { it.usdToCnyRate == 7.0 }
        assertEquals(7.0, updated.report.total.estimatedCny, 1e-9)
    }

    @Test
    fun `invalid or empty rate drafts are kept on screen and never persisted`() = runTest {
        val source = FakeSource()
        val vm = viewModel(source)
        // The field starts untouched: null means "show the persisted rate".
        assertNull(vm.uiState.value.rateDraft)

        // Clearing the field writes an empty draft and must never bounce back to the old value.
        vm.onEvent(BillingUiEvent.UpdateRate(""))
        assertEquals("", vm.uiState.value.rateDraft)
        vm.onEvent(BillingUiEvent.SaveRate)
        assertEquals(0, source.rateWrites.size)
        assertEquals("", vm.uiState.value.rateDraft)
        assertEquals(7.25, vm.uiState.value.usdToCnyRate, 0.0)

        // Non-numeric and non-positive drafts are kept verbatim so the red hint stays visible.
        vm.onEvent(BillingUiEvent.UpdateRate("abc"))
        vm.onEvent(BillingUiEvent.SaveRate)
        assertEquals(0, source.rateWrites.size)
        assertEquals("abc", vm.uiState.value.rateDraft)

        vm.onEvent(BillingUiEvent.UpdateRate("-2"))
        vm.onEvent(BillingUiEvent.SaveRate)
        assertEquals(0, source.rateWrites.size)
        assertEquals("-2", vm.uiState.value.rateDraft)

        // Infinite / NaN drafts are rejected too (toDoubleOrNull accepts "NaN" and "Infinity").
        vm.onEvent(BillingUiEvent.UpdateRate("NaN"))
        vm.onEvent(BillingUiEvent.SaveRate)
        assertEquals(0, source.rateWrites.size)
        vm.onEvent(BillingUiEvent.UpdateRate("Infinity"))
        vm.onEvent(BillingUiEvent.SaveRate)
        assertEquals(0, source.rateWrites.size)
        assertEquals("Infinity", vm.uiState.value.rateDraft)
        assertEquals(7.25, vm.uiState.value.usdToCnyRate, 0.0)
    }

    @Test
    fun `valid rate save persists once and resets the draft to untouched`() = runTest {
        val source = FakeSource()
        val vm = viewModel(source)
        vm.onEvent(BillingUiEvent.UpdateRate(" 7.0 "))
        assertEquals(" 7.0 ", vm.uiState.value.rateDraft)
        vm.onEvent(BillingUiEvent.SaveRate)
        assertEquals(listOf(7.0), source.rateWrites)
        assertNull(vm.uiState.value.rateDraft)
        // Saving again with no draft is a no-op (no duplicate write).
        vm.onEvent(BillingUiEvent.SaveRate)
        assertEquals(listOf(7.0), source.rateWrites)
    }

    @Test
    fun `skip confirmation toggle persists and reflects the stored flag`() = runTest {
        val source = FakeSource()
        val vm = viewModel(source)
        val initial = vm.uiState.first()
        assertFalse(initial.skipPreFlightCostCheck)

        vm.onEvent(BillingUiEvent.SetSkipPreFlightCostCheck(true))
        assertEquals(listOf(true), source.skipWrites)
        source.settings.value = StoredAiSettings(skipPreFlightCostCheck = true)
        assertTrue(vm.uiState.first { it.skipPreFlightCostCheck }.skipPreFlightCostCheck)

        vm.onEvent(BillingUiEvent.SetSkipPreFlightCostCheck(false))
        assertEquals(listOf(true, false), source.skipWrites)
    }

    @Test
    fun `empty ledger shows the empty state instead of a fake zero bill`() = runTest {
        val source = FakeSource()
        val vm = viewModel(source)
        val state = vm.uiState.first()
        assertTrue(state.isEmpty)
        assertEquals(0, state.report.total.callCount)
    }

    @Test
    fun `month range is computed in the device zone and is half open`() {
        val range = BillingRange.THIS_MONTH.window(clock, zone)
        val start = Instant.parse("2026-11-30T16:00:00Z").toEpochMilli() // 2026-12-01 00:00 +08
        val end = Instant.parse("2026-12-31T16:00:00Z").toEpochMilli() // 2027-01-01 00:00 +08
        assertEquals(start, range.fromEpochMs)
        assertEquals(end, range.toEpochMs)
        assertEquals(BillingWindow(0L, Long.MAX_VALUE), BillingRange.ALL.window(clock, zone))
    }
}
