package com.audframe.app.feature.search

import com.audframe.core.data.search.SearchSourceType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GlobalSearchViewModelTest {
    private fun hit(source: SearchSourceType) = GlobalSearchHit("s1", "微积分", "tutoring", 60_000, false, source, "target", 8_000, "错题")

    @Test fun `150ms debounce cancels stale work and clear resets results`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val calls = mutableListOf<String>()
        val gate = CompletableDeferred<List<GlobalSearchHit>>()
        val vm = GlobalSearchViewModel({ query ->
            calls += query
            if (query == "old") gate.await() else listOf(hit(SearchSourceType.TITLE))
        }, externalScope = CoroutineScope(SupervisorJob() + dispatcher))
        vm.onEvent(GlobalSearchUiEvent.UpdateQuery("微"))
        testScheduler.advanceTimeBy(100)
        vm.onEvent(GlobalSearchUiEvent.UpdateQuery("微积分"))
        testScheduler.advanceTimeBy(149)
        assertTrue(calls.isEmpty())
        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()
        assertEquals(listOf("微积分"), calls)
        assertEquals(1, vm.uiState.value.results.size)

        vm.onEvent(GlobalSearchUiEvent.UpdateQuery("old"))
        testScheduler.advanceTimeBy(150)
        testScheduler.runCurrent()
        vm.onEvent(GlobalSearchUiEvent.UpdateQuery("new"))
        testScheduler.advanceTimeBy(150)
        testScheduler.runCurrent()
        assertEquals("new", vm.uiState.value.query)
        assertEquals(1, vm.uiState.value.results.size)

        vm.onEvent(GlobalSearchUiEvent.Clear)
        assertEquals(GlobalSearchUiState(), vm.uiState.value)
    }

    @Test fun `each source emits its hit and routes to the precise detail tab`() = runTest {
        val vmScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val vm = GlobalSearchViewModel({ emptyList() }, externalScope = vmScope)
        val effects = mutableListOf<GlobalSearchUiEffect>()
        vmScope.launch { vm.effects.collect { effects += it } }
        testScheduler.runCurrent()
        SearchSourceType.entries.forEach { source ->
            val value = hit(source)
            vm.onEvent(GlobalSearchUiEvent.OpenHit(value))
            testScheduler.runCurrent()
            assertEquals(GlobalSearchUiEffect.OpenSearchHit(value), effects.last())
        }
        assertEquals(com.audframe.app.feature.detail.SessionDetailTab.PHOTOS, GlobalSearchNavigation.targetTab(SearchSourceType.VISION))
        assertEquals(com.audframe.app.feature.detail.SessionDetailTab.TRANSCRIPT, GlobalSearchNavigation.targetTab(SearchSourceType.ANCHOR_NOTE))
        vmScope.cancel()
    }
    @Test fun `stale result never restores old query or results while user types`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val oldResult = CompletableDeferred<Unit>()
        val staleHit = hit(SearchSourceType.TRANSCRIPT)
        val vm = GlobalSearchViewModel({ query ->
            if (query == "old") {
                // Simulate a provider that returns even while its obsolete query is being cancelled.
                withContext(NonCancellable) { oldResult.await() }
                listOf(staleHit)
            } else listOf(hit(SearchSourceType.TITLE).copy(snippet = query))
        }, externalScope = scope)

        vm.onEvent(GlobalSearchUiEvent.UpdateQuery("old"))
        testScheduler.advanceTimeBy(150)
        testScheduler.runCurrent()
        vm.onEvent(GlobalSearchUiEvent.UpdateQuery("newer"))
        oldResult.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals("newer", vm.uiState.value.query)
        assertTrue(vm.uiState.value.results.none { it == staleHit })
        assertEquals("newer", vm.uiState.value.results.single().snippet)

        vm.onEvent(GlobalSearchUiEvent.UpdateQuery("pending"))
        testScheduler.advanceTimeBy(150)
        vm.onEvent(GlobalSearchUiEvent.Close)
        assertEquals(GlobalSearchUiState(), vm.uiState.value)
        scope.cancel()
    }

}
