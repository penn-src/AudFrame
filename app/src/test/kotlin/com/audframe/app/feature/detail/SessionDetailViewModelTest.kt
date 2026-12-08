package com.audframe.app.feature.detail

import com.audframe.app.R
import com.audframe.app.feature.export.ZipExportOutcome
import com.audframe.app.feature.export.ExportDirectorySink
import com.audframe.app.feature.export.ExportOutcome
import com.audframe.app.feature.storage.ArchiveAudioOutcome
import com.audframe.app.feature.storage.AudioArchiveBlockedException
import com.audframe.app.feature.storage.SessionAudioInspection
import com.audframe.core.domain.storage.ArchiveBlockReason
import com.audframe.core.domain.storage.ArchiveEligibility
import com.audframe.core.domain.storage.AudioArchivePolicy
import java.io.File
import com.audframe.app.playback.PlaybackState
import com.audframe.core.domain.markdown.NoteBlock
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.timeline.TimelineEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionDetailViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    private val session = RecordingSession(
        id = "s1", title = "微积分辅导", scenePresetId = "tutoring", createdAtEpochMs = 1L, totalDurationMs = 60_000L,
    )
    private val noteA = NoteDocument(
        id = "note-a", sessionId = "s1", presetId = "tutoring", modelUsed = "fixture-llm",
        createdAtEpochMs = 100L, suggestedTitle = "A", markdownBody = "# A\n\n见 [00:10](audframe://seek?ms=10000)",
    )
    private val noteB = NoteDocument(
        id = "note-b", sessionId = "s1", presetId = "lecture", modelUsed = "fixture-llm",
        createdAtEpochMs = 200L, suggestedTitle = "B", markdownBody = "## B\n\n" + DOLLAR + DOLLAR + "x^2" + DOLLAR + DOLLAR,
    )
    private val segments = listOf(
        TranscriptSegment("seg-1", "s1", "c0", 0L, 5_000L, "老师", "第一句"),
        TranscriptSegment("seg-2", "s1", "c0", 5_000L, 10_000L, "学生", "第二句"),
    )
    private val photo = MediaAnchor(
        id = "p1", sessionId = "s1", type = AnchorType.PHOTO, offsetMs = 6_000L,
        photoRelativePath = "photos/p1.jpg", visionStatus = StepStatus.PENDING,
    )
    private val analyzedPhoto = photo

    /** One fake per session id so retargeting can be observed. */
    private inner class FakeDataSource(private val initial: SessionDetailSnapshot) : SessionDetailDataSource {
        val detail = MutableStateFlow<SessionDetailSnapshot?>(initial)
        val subscribers = java.util.concurrent.atomic.AtomicInteger(0)
        override fun observeDetail(sessionId: String) = detail
            .onStart { subscribers.incrementAndGet() }
            .onCompletion { subscribers.decrementAndGet() }
            .transform { emit(it) }
        var switchedTo: String? = null
        override suspend fun switchActiveNote(sessionId: String, noteId: String) { switchedTo = noteId }
        var regenerated: Pair<String, String>? = null
        override fun regenerateSummary(sessionId: String, presetId: String) { regenerated = sessionId to presetId }
        var fullPipeline: Pair<String, String>? = null
        var fullPipelineFailure: Exception? = null
        override suspend fun runFullPipeline(sessionId: String, presetId: String) {
            fullPipelineFailure?.let { throw it }
            fullPipeline = sessionId to presetId
        }
        var edited: Pair<String, String>? = null
        override suspend fun updateTranscriptSegmentText(segmentId: String, newText: String) { edited = segmentId to newText }
        var analyzed: String? = null
        var analyzePhotoResult: Result<MediaAnchor>? = null
        var analyzePhotoException: Exception? = null
        override suspend fun analyzeSinglePhoto(sessionId: String, anchorId: String): Result<MediaAnchor> {
            analyzed = anchorId
            analyzePhotoException?.let { throw it }
            return analyzePhotoResult ?: Result.success(analyzedPhoto.copy(id = anchorId, visionStatus = StepStatus.COMPLETED))
        }
        var cancelledPipelineSessionId: String? = null
        var restoredStatusSessionId: String? = null
        override fun cancelPipeline(sessionId: String) {
            cancelledPipelineSessionId = sessionId
        }
        override suspend fun restoreStatusAfterPipelineCancel(sessionId: String) {
            restoredStatusSessionId = sessionId
        }
        override suspend fun insertPhotoFromBytes(sessionId: String, offsetMs: Long, jpegBytes: ByteArray, rotationDegrees: Int): MediaAnchor =
            analyzedPhoto.copy(id = "p-new", offsetMs = offsetMs)
        val qaHistory = MutableStateFlow<List<com.audframe.core.domain.model.QaMessage>>(emptyList())
        var qaResult: Result<com.audframe.core.domain.model.QaMessage>? = null
        var qaGate: CompletableDeferred<Unit>? = null
        var qaCancelled = false
        override fun observeQaHistory(sessionId: String) = qaHistory
        override suspend fun askQuestion(sessionIds: List<String>, question: String): Result<com.audframe.core.domain.model.QaMessage> {
            qaGate?.let { gate ->
                try { gate.await() }
                catch (_: kotlinx.coroutines.CancellationException) { qaCancelled = true; throw kotlinx.coroutines.CancellationException("cancelled") }
            }
            return qaResult ?: Result.success(com.audframe.core.domain.model.QaMessage("answer", sessionIds,
                com.audframe.core.domain.model.QaRole.ASSISTANT, "回答", createdAtEpochMs = 2))
        }
        override val pipelineState = MutableStateFlow<PipelineCardSnapshot?>(null)
        var exportZip: suspend (Boolean) -> Result<ZipExportOutcome> = { error("No test export") }
        override suspend fun exportToZip(sessionId: String, includeTranscript: Boolean) = exportZip(includeTranscript)
        override suspend fun exportToDirectory(sessionId: String, includeTranscript: Boolean, sink: ExportDirectorySink): Result<ExportOutcome> =
            error("No test export")

        var archiveInspectionResult: Result<SessionAudioInspection>? = null
        var archiveInspectGate: CompletableDeferred<Unit>? = null
        var archiveCallCount = 0
        var archiveOutcomeResult: Result<ArchiveAudioOutcome>? = null
        override suspend fun inspectArchiveAudio(sessionId: String): Result<SessionAudioInspection> {
            archiveInspectGate?.await()
            val currentSession = detail.value?.session ?: session.copy(id = sessionId)
            return archiveInspectionResult ?: Result.success(
                SessionAudioInspection(
                    session = currentSession,
                    eligibility = AudioArchivePolicy.evaluate(currentSession, 3_145_728L, 2),
                    reclaimableBytes = 3_145_728L,
                    audioFileCount = 2,
                ),
            )
        }
        override suspend fun archiveSessionAudio(sessionId: String): Result<ArchiveAudioOutcome> {
            archiveCallCount++
            return archiveOutcomeResult ?: run {
                detail.value = detail.value?.let { snap ->
                    snap.copy(session = snap.session.copy(isAudioDeleted = true))
                }
                Result.success(ArchiveAudioOutcome(sessionId, deletedFileCount = 2, freedBytes = 3_145_728L))
            }
        }

    }

    /** Factory that hands out one fake per session id (created lazily, reused afterwards). */
    private inner class FakeFactory : SessionDetailDataSourceFactory {
        val sources = LinkedHashMap<String, FakeDataSource>()
        override fun create(sessionId: String): FakeDataSource {
            return sources.getOrPut(sessionId) {
            FakeDataSource(
                SessionDetailSnapshot(
                    session.copy(id = sessionId),
                    listOf(noteB, noteA),
                    segments.map { it.copy(sessionId = sessionId) },
                    listOf(photo.copy(sessionId = sessionId)),
                    emptyList(),
                ),
            )
        }
        }
    }

    private class FakeSeekController(
        val citationSeeks: MutableList<Pair<String, Long>> = mutableListOf(),
        val photoSeeks: MutableList<Pair<String, Long>> = mutableListOf(),
        private val onAutoScroll: (Boolean) -> Unit = {},
    ) : SessionDetailSeekController {
        override suspend fun seekToCitation(sessionId: String, targetMs: Long) { citationSeeks += sessionId to targetMs }
        override suspend fun seekToPhotoAnchor(sessionId: String, photoOffsetMs: Long) { photoSeeks += sessionId to photoOffsetMs }
        override fun setAutoScrollTranscript(enabled: Boolean) = onAutoScroll(enabled)
    }

    /**
     * Independent scope that shares the TestScope scheduler: `advanceUntilIdle` can drive the VM's
     * collectors, while `runTest` is not blocked waiting on them (they never complete).
     */
    private fun kotlinx.coroutines.test.TestScope.vm(
        factory: FakeFactory,
        playback: MutableStateFlow<PlaybackState> = MutableStateFlow(PlaybackState()),
        controller: FakeSeekController = FakeSeekController(),
    ): SessionDetailViewModel = SessionDetailViewModel(
        dataSourceFactory = factory,
        playbackState = playback,
        seekController = controller,
        ioDispatcher = dispatcher,
        externalScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher),
    )

    @Test fun `opening a session reduces tab state note blocks and timeline`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        assertTrue(vm.uiState.value.isLoading)

        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(SessionDetailTab.NOTE, vm.uiState.value.selectedTab)
        assertTrue(vm.uiState.value.parsedNoteBlocks.any { it is NoteBlock.Heading })
        assertTrue(vm.uiState.value.timelineEntries.any { it is TimelineEntry.SegmentEntry })
        assertTrue(vm.uiState.value.timelineEntries.any { it is TimelineEntry.AnchorEntry })

        vm.onEvent(SessionDetailUiEvent.SelectTab(SessionDetailTab.TRANSCRIPT))
        assertEquals(SessionDetailTab.TRANSCRIPT, vm.uiState.value.selectedTab)
    }

    @Test fun `retargeting cancels the previous session subscription and clears transient state`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)

        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()
        val first = factory.sources.getValue("s1")
        assertEquals(1, first.subscribers.get())
        vm.onEvent(SessionDetailUiEvent.OpenPhotoViewer("p1"))
        assertEquals("p1", vm.uiState.value.viewerAnchorId)

        vm.openSession("s2")
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals("old session's Room/WorkManager collectors must be cancelled", 0, first.subscribers.get())
        assertEquals(1, factory.sources.getValue("s2").subscribers.get())
        assertNull("transient UI state resets on retarget", vm.uiState.value.viewerAnchorId)
        assertEquals("s2", vm.uiState.value.session?.id)

        vm.openSession(null)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, factory.sources.getValue("s2").subscribers.get())
        assertTrue(vm.uiState.value.isLoading)
    }

    @Test fun `switching note version forwards to the active data source`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()

        vm.onEvent(SessionDetailUiEvent.SwitchNote("note-b"))
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals("note-b", factory.sources.getValue("s1").switchedTo)
    }

    @Test fun `regenerate with existing transcript reuses summary-only and never the full pipeline`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()

        vm.onEvent(SessionDetailUiEvent.OpenRegenerateDialog)
        assertTrue(vm.uiState.value.showRegenerateDialog)
        vm.onEvent(SessionDetailUiEvent.ConfirmRegenerate("lecture"))
        dispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.showRegenerateDialog)
        assertEquals("s1" to "lecture", factory.sources.getValue("s1").regenerated)
        assertNull(factory.sources.getValue("s1").fullPipeline)
    }

    @Test fun `regenerate without transcript enqueues the full pipeline`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        vm.openSession("empty")
        // Make the "empty" session have no transcript at all.
        factory.sources.getValue("empty").detail.value = SessionDetailSnapshot(
            session.copy(id = "empty"), emptyList(), emptyList(), emptyList(), emptyList(),
        )
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.segments.isEmpty())

        vm.onEvent(SessionDetailUiEvent.ConfirmRegenerate("tutoring"))
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals("empty" to "tutoring", factory.sources.getValue("empty").fullPipeline)
        assertNull(factory.sources.getValue("empty").regenerated)
    }

    @Test fun `full pipeline failure emits regenerate error without crashing`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        vm.openSession("empty")
        factory.sources.getValue("empty").detail.value = SessionDetailSnapshot(
            session.copy(id = "empty"), emptyList(), emptyList(), emptyList(), emptyList(),
        )
        factory.sources.getValue("empty").fullPipelineFailure = IllegalStateException("enqueue failed")
        val effects = mutableListOf<SessionDetailUiEffect>()
        val collector = backgroundScope.launch { vm.effects.collect { effects += it } }

        vm.onEvent(SessionDetailUiEvent.ConfirmRegenerate("tutoring"))
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            listOf<SessionDetailUiEffect>(
                SessionDetailUiEffect.ShowMessage(R.string.detail_message_regenerate_failed, "enqueue failed"),
            ),
            effects,
        )
        assertNull(factory.sources.getValue("empty").fullPipeline)
        collector.cancel()
    }

    @Test fun `segment edit saves trimmed text and blank edit is rejected`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()
        val source = factory.sources.getValue("s1")

        vm.onEvent(SessionDetailUiEvent.StartEditSegment(segments.first().copy(sessionId = "s1")))
        assertEquals("seg-1", vm.uiState.value.editingSegment?.id)
        vm.onEvent(SessionDetailUiEvent.SaveSegmentEdit("  改正后的句子  "))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("seg-1" to "改正后的句子", source.edited)
        assertNull(vm.uiState.value.editingSegment)

        vm.onEvent(SessionDetailUiEvent.StartEditSegment(segments.first().copy(sessionId = "s1")))
        vm.onEvent(SessionDetailUiEvent.SaveSegmentEdit("   "))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("blank edit keeps the dialog open", "seg-1", vm.uiState.value.editingSegment?.id)
    }

    @Test fun `photo viewer and analysis state are tracked`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()

        vm.onEvent(SessionDetailUiEvent.OpenPhotoViewer("p1"))
        assertEquals("p1", vm.uiState.value.viewerAnchorId)
        vm.onEvent(SessionDetailUiEvent.ClosePhotoViewer)
        assertNull(vm.uiState.value.viewerAnchorId)

        vm.onEvent(SessionDetailUiEvent.AnalyzePhoto("p1"))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("p1", factory.sources.getValue("s1").analyzed)
        assertTrue(vm.uiState.value.analyzingPhotoIds.isEmpty())
    }

    @Test fun `seek events carry the active session id`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val controller = FakeSeekController()
        val vm = vm(factory, controller = controller)
        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()

        vm.onEvent(SessionDetailUiEvent.SeekToCitation(10_000L))
        vm.onEvent(SessionDetailUiEvent.SeekToPhoto(photo))
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("s1" to 10_000L), controller.citationSeeks)
        assertEquals(listOf("s1" to 6_000L), controller.photoSeeks)
    }

    @Test fun `paused playback for this session highlights the current sentence on open`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val playback = MutableStateFlow(PlaybackState(sessionId = "s1", currentSessionMs = 6_000L, isPlaying = false))
        val vm = vm(factory, playback = playback)

        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, vm.uiState.value.activeSegmentIndex)
        // merged order: seg-1(0), seg-2(1), p1(2) — the photo starts inside seg-2's span.
        assertEquals(1, vm.uiState.value.activeTimelineIndex)
    }

    @Test fun `reducer reuses parsed blocks when note identity and body are unchanged`() = runTest(dispatcher) {
        val snapshot = SessionDetailSnapshot(session, listOf(noteA), segments, listOf(photo), emptyList())
        val first = SessionDetailReducer.loaded(SessionDetailUiState(), snapshot)
        val blocks = first.parsedNoteBlocks
        assertTrue(blocks.isNotEmpty())

        // Only the photo's vision status changes; the note is byte-identical.
        val next = snapshot.copy(anchors = listOf(photo.copy(visionStatus = StepStatus.COMPLETED)))
        val second = SessionDetailReducer.loaded(first, next)

        assertSame(blocks, second.parsedNoteBlocks)

        val changed = SessionDetailReducer.loaded(first, snapshot.copy(notes = listOf(noteB)))
        assertFalse(changed.parsedNoteBlocks === blocks)
        assertTrue(changed.parsedNoteBlocks.any { it is NoteBlock.MathBlock })
    }

    @Test fun `auto scroll toggle is forwarded and reflected`() = runTest(dispatcher) {
        val factory = FakeFactory()
        var autoScroll: Boolean? = null
        val vm = vm(factory, controller = FakeSeekController(onAutoScroll = { autoScroll = it }))
        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()

        vm.onEvent(SessionDetailUiEvent.SetAutoScroll(false))

        assertEquals(false, autoScroll)
        assertFalse(vm.uiState.value.autoScrollTranscript)
    }

    @Test fun `export dialog opens dismisses and resets its transcript option on retarget`() = runTest(dispatcher) {
        val vm = vm(FakeFactory())
        vm.openSession("s1")
        vm.onEvent(SessionDetailUiEvent.OpenExportDialog)
        assertTrue(vm.uiState.value.showExportDialog)
        assertTrue(vm.uiState.value.exportIncludeTranscript)
        vm.onEvent(SessionDetailUiEvent.SetExportIncludeTranscript(false))
        assertFalse(vm.uiState.value.exportIncludeTranscript)
        vm.onEvent(SessionDetailUiEvent.DismissExportDialog)
        assertFalse(vm.uiState.value.showExportDialog)
        vm.onEvent(SessionDetailUiEvent.OpenExportDialog)
        vm.openSession("s2")
        assertFalse(vm.uiState.value.showExportDialog)
        assertTrue(vm.uiState.value.exportIncludeTranscript)
    }

    @Test fun `switching sessions cancels an export and clears its busy state`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        vm.openSession("s1")
        var cancelled = false
        var starts = 0
        factory.create("s1").exportZip = {
            starts++
            try { kotlinx.coroutines.awaitCancellation() }
            finally { cancelled = true }
        }
        vm.onEvent(SessionDetailUiEvent.OpenExportDialog)
        vm.onEvent(SessionDetailUiEvent.ExportZip)
        vm.onEvent(SessionDetailUiEvent.ExportZip)
        assertTrue(vm.uiState.value.isExporting)
        assertEquals(1, starts)
        vm.openSession("s2")
        dispatcher.scheduler.runCurrent()
        assertTrue(cancelled)
        assertFalse(vm.uiState.value.isExporting)
        assertFalse(vm.uiState.value.showExportDialog)
    }

    @Test fun `zip outcome emits share details and export failure keeps the dialog retryable`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        val effects = mutableListOf<SessionDetailUiEffect>()
        backgroundScope.launch { vm.effects.collect { effects += it } }
        val zip = File("fixture.zip")
        vm.openSession("s1")
        val source = factory.create("s1")
        source.exportZip = { include -> Result.success(ZipExportOutcome(zip, "fixture", 2, 1, include)) }
        vm.onEvent(SessionDetailUiEvent.OpenExportDialog)
        vm.onEvent(SessionDetailUiEvent.SetExportIncludeTranscript(false))
        vm.onEvent(SessionDetailUiEvent.ExportZip)
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(SessionDetailUiEffect.ExportSucceeded("s1", "fixture", 2, 1, zip)), effects)
        assertFalse(vm.uiState.value.showExportDialog)
        assertFalse(vm.uiState.value.isExporting)

        source.exportZip = { Result.failure(IllegalStateException()) }
        vm.onEvent(SessionDetailUiEvent.OpenExportDialog)
        vm.onEvent(SessionDetailUiEvent.ExportZip)
        dispatcher.scheduler.runCurrent()
        assertEquals(SessionDetailUiEffect.ShowMessage(R.string.detail_export_failed), effects.last())
        assertTrue(vm.uiState.value.showExportDialog)
        assertFalse(vm.uiState.value.isExporting)
    }

    @Test fun `cancelling the folder picker clears pending state and ignores stale results`() = runTest(dispatcher) {
        val vm = vm(FakeFactory())
        val effects = mutableListOf<SessionDetailUiEffect>()
        backgroundScope.launch { vm.effects.collect { effects += it } }
        vm.openSession("s1")
        vm.onEvent(SessionDetailUiEvent.OpenExportDialog)
        vm.onEvent(SessionDetailUiEvent.PickExportDirectory)
        dispatcher.scheduler.runCurrent()
        val oldRequest = (effects.single() as SessionDetailUiEffect.OpenExportDirectoryPicker).requestId
        vm.onEvent(SessionDetailUiEvent.ExportDirectoryPicked(oldRequest, null))
        assertNull(vm.uiState.value.exportPickerRequestId)
        assertTrue(vm.uiState.value.showExportDialog)
        assertFalse(vm.uiState.value.isExporting)

        vm.openSession("s2")
        vm.onEvent(SessionDetailUiEvent.OpenExportDialog)
        vm.onEvent(SessionDetailUiEvent.PickExportDirectory)
        val newRequest = vm.uiState.value.exportPickerRequestId
        vm.onEvent(SessionDetailUiEvent.ExportDirectoryPicked(oldRequest, null))
        assertEquals(newRequest, vm.uiState.value.exportPickerRequestId)
    }

    private companion object {
        const val DOLLAR = "$"
    }
    @Test fun `qa submit success failure and retarget reset transient state`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()
        vm.onEvent(SessionDetailUiEvent.UpdateQaInput("重点"))
        assertEquals("重点", vm.uiState.value.qaInput)
        vm.onEvent(SessionDetailUiEvent.SubmitQaQuestion)
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.isAskingQa)
        assertEquals("", vm.uiState.value.qaInput)

        vm.onEvent(SessionDetailUiEvent.UpdateQaInput("未提交"))
        vm.openSession("s2", initialTab = SessionDetailTab.TRANSCRIPT, seekMs = 8_000)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("", vm.uiState.value.qaInput)
        assertFalse(vm.uiState.value.isAskingQa)
        assertEquals(SessionDetailTab.TRANSCRIPT, vm.uiState.value.selectedTab)

        factory.sources.getValue("s2").qaResult = Result.failure(IllegalStateException("offline"))
        vm.onEvent(SessionDetailUiEvent.UpdateQaInput("失败"))
        vm.onEvent(SessionDetailUiEvent.SubmitQaQuestion)
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.isAskingQa)
    }


    @Test fun `retarget cancels pending qa and stale completion cannot affect new session`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()
        val oldSource = factory.sources.getValue("s1")
        oldSource.qaGate = CompletableDeferred()
        vm.onEvent(SessionDetailUiEvent.UpdateQaInput("旧会话问题"))
        vm.onEvent(SessionDetailUiEvent.SubmitQaQuestion)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.isAskingQa)

        vm.openSession("s2")
        dispatcher.scheduler.runCurrent()
        assertFalse(vm.uiState.value.isAskingQa)
        oldSource.qaResult = Result.failure(IllegalStateException("stale failure"))
        oldSource.qaGate!!.complete(Unit)
        vm.onEvent(SessionDetailUiEvent.UpdateQaInput("新会话输入"))
        dispatcher.scheduler.runCurrent()

        assertTrue("pending QA work must be cancelled on retarget", oldSource.qaCancelled)
        assertEquals("新会话输入", vm.uiState.value.qaInput)
        assertFalse(vm.uiState.value.isAskingQa)
    }

    @Test fun `archive confirmation shows exact size cancel deletes nothing and confirm frees space`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        val effects = mutableListOf<SessionDetailUiEffect>()
        backgroundScope.launch { vm.effects.collect { effects += it } }

        vm.openSession("s1")
        factory.sources.getValue("s1").detail.let { flow ->
            flow.value = flow.value!!.copy(session = flow.value!!.session.copy(status = SessionStatus.COMPLETED))
        }
        dispatcher.scheduler.advanceUntilIdle()

        vm.onEvent(SessionDetailUiEvent.RequestArchiveAudio)
        dispatcher.scheduler.advanceUntilIdle()
        val confirm = vm.uiState.value.archiveConfirm
        assertEquals("s1", confirm?.sessionId)
        assertEquals(3_145_728L, confirm?.reclaimableBytes)
        assertEquals(2, confirm?.audioFileCount)

        vm.onEvent(SessionDetailUiEvent.DismissArchiveDialog)
        assertNull(vm.uiState.value.archiveConfirm)
        assertEquals(0, factory.sources.getValue("s1").archiveCallCount)
        assertFalse(vm.uiState.value.session!!.isAudioDeleted)

        vm.onEvent(SessionDetailUiEvent.RequestArchiveAudio)
        dispatcher.scheduler.advanceUntilIdle()
        vm.onEvent(SessionDetailUiEvent.ConfirmArchiveAudio)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, factory.sources.getValue("s1").archiveCallCount)
        assertNull(vm.uiState.value.archiveConfirm)
        assertTrue(vm.uiState.value.session!!.isAudioDeleted)
        assertEquals(listOf(SessionDetailUiEffect.ArchiveSucceeded("3.0 MB")), effects)
    }

    @Test fun `switching sessions resets archive dialog and cancels pending inspection`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        vm.openSession("s1")
        factory.sources.getValue("s1").detail.let { flow ->
            flow.value = flow.value!!.copy(session = flow.value!!.session.copy(status = SessionStatus.COMPLETED))
        }
        dispatcher.scheduler.advanceUntilIdle()

        val s1Source = factory.sources.getValue("s1")
        s1Source.archiveInspectGate = CompletableDeferred()
        vm.onEvent(SessionDetailUiEvent.RequestArchiveAudio)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.isInspectingArchive)

        vm.openSession("s2")
        factory.sources.getValue("s2").detail.let { flow ->
            flow.value = flow.value!!.copy(session = flow.value!!.session.copy(status = SessionStatus.COMPLETED))
        }
        dispatcher.scheduler.runCurrent()
        assertFalse(vm.uiState.value.isInspectingArchive)
        assertNull(vm.uiState.value.archiveConfirm)

        s1Source.archiveInspectGate!!.complete(Unit)
        dispatcher.scheduler.runCurrent()
        assertNull(vm.uiState.value.archiveConfirm)

        vm.onEvent(SessionDetailUiEvent.RequestArchiveAudio)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("s2", vm.uiState.value.archiveConfirm?.sessionId)

        vm.openSession("s1")
        dispatcher.scheduler.runCurrent()
        assertNull(vm.uiState.value.archiveConfirm)
    }

    @Test fun `archive fails safely when blocked and leaves session unarchived`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        val effects = mutableListOf<SessionDetailUiEffect>()
        backgroundScope.launch { vm.effects.collect { effects += it } }

        // RECORDING state emits ArchiveBlocked(RECORDING_ACTIVE) instead of opening confirm dialog.
        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()
        vm.onEvent(SessionDetailUiEvent.RequestArchiveAudio)
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.archiveConfirm)
        assertEquals(listOf(SessionDetailUiEffect.ArchiveBlocked(ArchiveBlockReason.RECORDING_ACTIVE)), effects)

        // PROCESSING state emits ArchiveBlocked(PIPELINE_PROCESSING) instead of opening confirm dialog.
        effects.clear()
        val source = factory.sources.getValue("s1")
        source.detail.value = source.detail.value!!.copy(session = source.detail.value!!.session.copy(status = SessionStatus.PROCESSING))
        dispatcher.scheduler.advanceUntilIdle()
        vm.onEvent(SessionDetailUiEvent.RequestArchiveAudio)
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.archiveConfirm)
        assertEquals(listOf(SessionDetailUiEffect.ArchiveBlocked(ArchiveBlockReason.PIPELINE_PROCESSING)), effects)

        // COMPLETED with no audio files emits ArchiveBlocked(NO_AUDIO_FILES).
        effects.clear()
        source.detail.value = source.detail.value!!.copy(session = source.detail.value!!.session.copy(status = SessionStatus.COMPLETED))
        source.archiveInspectionResult = Result.success(
            SessionAudioInspection(
                session = session.copy(id = "s1", status = SessionStatus.COMPLETED),
                eligibility = ArchiveEligibility.Blocked(ArchiveBlockReason.NO_AUDIO_FILES),
                reclaimableBytes = 0L,
                audioFileCount = 0,
            ),
        )

        vm.onEvent(SessionDetailUiEvent.RequestArchiveAudio)
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.uiState.value.archiveConfirm)
        assertEquals(listOf(SessionDetailUiEffect.ArchiveBlocked(ArchiveBlockReason.NO_AUDIO_FILES)), effects)
    }

    @Test fun `analyzePhoto failure emits ShowMessage with sanitized detail`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        val effects = mutableListOf<SessionDetailUiEffect>()
        backgroundScope.launch { vm.effects.collect { effects += it } }

        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()
        val source = factory.sources.getValue("s1")
        source.analyzePhotoResult = Result.failure(
            IllegalStateException("HTTP 401: invalid Bearer sk-secret-99887766"),
        )

        vm.onEvent(SessionDetailUiEvent.AnalyzePhoto("p1"))
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.analyzingPhotoIds.isEmpty())
        val firstEffect = effects.last() as SessionDetailUiEffect.ShowMessage
        assertEquals(R.string.detail_message_photo_analysis_failed, firstEffect.messageRes)
        assertEquals("HTTP 401: invalid Bearer [REDACTED]", firstEffect.detail)

        source.analyzePhotoResult = null
        source.analyzePhotoException = IllegalStateException("Network failure: SocketTimeoutException")
        vm.onEvent(SessionDetailUiEvent.AnalyzePhoto("p1"))
        dispatcher.scheduler.advanceUntilIdle()

        val secondEffect = effects.last() as SessionDetailUiEffect.ShowMessage
        assertEquals(R.string.detail_message_photo_analysis_failed, secondEffect.messageRes)
        assertEquals("Network failure: SocketTimeoutException", secondEffect.detail)
    }

    @Test fun `qa failure emits ShowMessage with sanitized detail`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)
        val effects = mutableListOf<SessionDetailUiEffect>()
        backgroundScope.launch { vm.effects.collect { effects += it } }

        vm.openSession("s1")
        dispatcher.scheduler.advanceUntilIdle()
        factory.sources.getValue("s1").qaResult = Result.failure(
            IllegalStateException("HTTP 429: rate limit exceeded sk-test-12345678"),
        )

        vm.onEvent(SessionDetailUiEvent.UpdateQaInput("总结要点"))
        vm.onEvent(SessionDetailUiEvent.SubmitQaQuestion)
        dispatcher.scheduler.advanceUntilIdle()

        val effect = effects.last() as SessionDetailUiEffect.ShowMessage
        assertEquals(R.string.qa_failed, effect.messageRes)
        assertEquals("HTTP 429: rate limit exceeded [REDACTED]", effect.detail)
    }

    @Test fun `cancel pipeline cancels work and restores processing status`() = runTest(dispatcher) {
        val factory = FakeFactory()
        val vm = vm(factory)

        // Session with notes: PROCESSING -> COMPLETED
        vm.openSession("s1")
        val source1 = factory.sources.getValue("s1")
        source1.detail.value = source1.detail.value!!.copy(
            session = source1.detail.value!!.session.copy(status = SessionStatus.PROCESSING),
        )
        dispatcher.scheduler.advanceUntilIdle()

        vm.onEvent(SessionDetailUiEvent.CancelPipeline)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals("s1", source1.cancelledPipelineSessionId)
        assertEquals("s1", source1.restoredStatusSessionId)
        assertEquals(SessionStatus.COMPLETED, vm.uiState.value.session?.status)

        // Session without notes: PROCESSING -> RECORDED
        vm.openSession("s2")
        val source2 = factory.sources.getValue("s2")
        source2.detail.value = SessionDetailSnapshot(
            session = session.copy(id = "s2", status = SessionStatus.PROCESSING, activeNoteId = null),
            notes = emptyList(),
            segments = emptyList(),
            anchors = emptyList(),
            scenePresets = emptyList(),
        )
        dispatcher.scheduler.advanceUntilIdle()

        vm.onEvent(SessionDetailUiEvent.CancelPipeline)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals("s2", source2.cancelledPipelineSessionId)
        assertEquals("s2", source2.restoredStatusSessionId)
        assertEquals(SessionStatus.RECORDED, vm.uiState.value.session?.status)
    }

}
