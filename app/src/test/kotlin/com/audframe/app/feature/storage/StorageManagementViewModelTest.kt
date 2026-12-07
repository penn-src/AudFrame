package com.audframe.app.feature.storage

import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.storage.ArchiveBlockReason
import com.audframe.core.domain.storage.ArchiveEligibility
import com.audframe.core.domain.storage.AudioArchivePolicy
import com.audframe.core.domain.storage.SessionAudioUsage
import com.audframe.core.domain.storage.StorageOverview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StorageManagementViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    private class FakeStorageDataSource : StorageManagementDataSource {
        var sessions = mutableListOf(
            SessionAudioUsage(
                session = RecordingSession("s1", "高数辅导", "tutoring", status = SessionStatus.COMPLETED, createdAtEpochMs = 100L),
                audioBytes = 5_242_880L,
                audioFileCount = 2,
            ),
            SessionAudioUsage(
                session = RecordingSession("s2", "物理实验", "lecture", status = SessionStatus.RECORDED, createdAtEpochMs = 200L),
                audioBytes = 2_097_152L,
                audioFileCount = 1,
            ),
            SessionAudioUsage(
                session = RecordingSession("s3", "已归档会议", "meeting", status = SessionStatus.COMPLETED, createdAtEpochMs = 300L, isAudioDeleted = true),
                audioBytes = 0L,
                audioFileCount = 0,
            ),
        )
        var archiveCallCount = 0
        var nextArchiveFailure: Throwable? = null

        override suspend fun inspectOverview(): StorageOverview = AudioArchivePolicy.summarizeStorage(sessions)

        override suspend fun inspectSession(sessionId: String): Result<SessionAudioInspection> {
            val item = sessions.firstOrNull { it.session.id == sessionId }
                ?: return Result.failure(NoSuchElementException("missing"))
            return Result.success(
                SessionAudioInspection(
                    session = item.session,
                    eligibility = AudioArchivePolicy.evaluate(item.session, item.audioBytes, item.audioFileCount),
                    reclaimableBytes = item.audioBytes,
                    audioFileCount = item.audioFileCount,
                ),
            )
        }

        override suspend fun archiveSessionAudio(sessionId: String): Result<ArchiveAudioOutcome> {
            archiveCallCount++
            nextArchiveFailure?.let { return Result.failure(it) }
            val index = sessions.indexOfFirst { it.session.id == sessionId }
            val current = sessions[index]
            val freed = current.audioBytes
            val count = current.audioFileCount
            sessions[index] = current.copy(
                session = current.session.copy(isAudioDeleted = true),
                audioBytes = 0L,
                audioFileCount = 0,
            )
            return Result.success(ArchiveAudioOutcome(sessionId, count, freed))
        }
    }

    private fun StorageManagementViewModelTest.createVm(source: FakeStorageDataSource): StorageManagementViewModel =
        StorageManagementViewModel(
            dataSource = source,
            externalScope = CoroutineScope(SupervisorJob() + dispatcher),
        )

    @Test
    fun `initial load populates storage overview and cancelling confirmation performs zero deletion`() = runTest(dispatcher) {
        val source = FakeStorageDataSource()
        val vm = createVm(source)
        dispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals(7_340_032L, vm.uiState.value.overview.totalAudioBytes)
        assertEquals(2, vm.uiState.value.overview.archivableSessionCount)
        assertEquals(1, vm.uiState.value.overview.archivedSessionCount)

        vm.onEvent(StorageManagementUiEvent.RequestArchive("s1"))
        dispatcher.scheduler.advanceUntilIdle()
        val confirm = vm.uiState.value.pendingConfirmation
        assertNotNull(confirm)
        assertEquals("s1", confirm!!.sessionId)
        assertEquals(5_242_880L, confirm.reclaimableBytes)
        assertEquals(2, confirm.audioFileCount)

        vm.onEvent(StorageManagementUiEvent.DismissConfirm)
        assertNull(vm.uiState.value.pendingConfirmation)
        assertEquals(0, source.archiveCallCount)
        assertEquals(2, vm.uiState.value.overview.archivableSessionCount)
    }

    @Test
    fun `confirming archive deletes audio refreshes overview and emits formatted size effect`() = runTest(dispatcher) {
        val source = FakeStorageDataSource()
        val vm = createVm(source)
        val effects = mutableListOf<StorageManagementUiEffect>()
        backgroundScope.launch { vm.effects.collect { effects += it } }
        dispatcher.scheduler.advanceUntilIdle()

        vm.onEvent(StorageManagementUiEvent.RequestArchive("s1"))
        dispatcher.scheduler.advanceUntilIdle()
        vm.onEvent(StorageManagementUiEvent.ConfirmArchive)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, source.archiveCallCount)
        assertNull(vm.uiState.value.pendingConfirmation)
        assertFalse(vm.uiState.value.isArchiving)
        assertEquals(2_097_152L, vm.uiState.value.overview.totalAudioBytes)
        assertEquals(1, vm.uiState.value.overview.archivableSessionCount)
        assertEquals(2, vm.uiState.value.overview.archivedSessionCount)
        assertEquals(listOf(StorageManagementUiEffect.ArchiveSucceeded("5.0 MB")), effects)
    }

    @Test
    fun `blocked session inspection emits reason effect and opens no confirmation`() = runTest(dispatcher) {
        val source = FakeStorageDataSource()
        source.sessions[0] = source.sessions[0].copy(
            session = source.sessions[0].session.copy(status = SessionStatus.RECORDING),
        )
        val vm = createVm(source)
        val effects = mutableListOf<StorageManagementUiEffect>()
        backgroundScope.launch { vm.effects.collect { effects += it } }
        dispatcher.scheduler.advanceUntilIdle()

        vm.onEvent(StorageManagementUiEvent.RequestArchive("s1"))
        dispatcher.scheduler.advanceUntilIdle()

        assertNull(vm.uiState.value.pendingConfirmation)
        assertEquals(listOf(StorageManagementUiEffect.ArchiveBlocked(ArchiveBlockReason.RECORDING_ACTIVE)), effects)

        effects.clear()
        source.sessions[0] = source.sessions[0].copy(
            session = source.sessions[0].session.copy(status = SessionStatus.PROCESSING),
        )
        vm.onEvent(StorageManagementUiEvent.RequestArchive("s1"))
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.pendingConfirmation)
        assertEquals(listOf(StorageManagementUiEffect.ArchiveBlocked(ArchiveBlockReason.PIPELINE_PROCESSING)), effects)
    }
}
