package com.audframe.app.feature.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.audframe.app.R
import com.audframe.app.pipeline.SessionPipelineWork
import com.audframe.core.domain.markdown.NoteMarkdownParser
import com.audframe.core.domain.timeline.TranscriptPlaybackLocator
import com.audframe.core.domain.timeline.TranscriptTimelineMerger
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.QaMessage
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.app.di.AppContainer
import com.audframe.app.feature.export.ExportDirectorySink
import com.audframe.app.feature.recording.PipelineCardState
import com.audframe.app.feature.storage.ArchiveConfirmationState
import com.audframe.app.feature.storage.AudioArchiveBlockedException
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.storage.ArchiveBlockReason
import com.audframe.core.domain.storage.ArchiveEligibility
import com.audframe.core.domain.storage.AudioArchivePolicy
import com.audframe.app.playback.PlaybackState
import com.audframe.app.playback.SessionPlaybackController
import com.audframe.core.ai.http.AiClientException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MVI ViewModel for the session detail screen. One instance lives in the Activity's ViewModelStore
 * for the whole process; [openSession] retargets it, and `flatMapLatest` cancels the previous
 * session's Room / WorkManager subscriptions the moment the target changes or clears.
 *
 * Pure state derivation lives in [SessionDetailReducer]; side effects (Room writes, seeks, analysis)
 * are launched from [onEvent] only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionDetailViewModel(
    private val dataSourceFactory: SessionDetailDataSourceFactory,
    playbackState: StateFlow<PlaybackState>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val seekController: SessionDetailSeekController = NoOpSessionDetailSeekController,
    /** Injected in tests so launched work shares the TestScope scheduler; production uses viewModelScope. */
    private val externalScope: kotlinx.coroutines.CoroutineScope? = null,
    /** Stage 0 cost confirmation; defaults to pass-through so existing tests enqueue immediately. */
    private val preFlightGate: com.audframe.app.feature.billing.PreFlightGate = com.audframe.app.feature.billing.PreFlightGate.PassThrough,
) : ViewModel() {

    /**
     * Every launched coroutine runs here. In production this is `viewModelScope`; tests inject a
     * TestScope-bound dispatcher so `advanceUntilIdle` observes the work deterministically.
     */
    private fun launch(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): Job {
        val scope = externalScope ?: viewModelScope
        return scope.launch { block() }
    }

    private val _uiState = MutableStateFlow(SessionDetailUiState())
    val uiState: StateFlow<SessionDetailUiState> = _uiState.asStateFlow()
    private val _effects = MutableSharedFlow<SessionDetailUiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<SessionDetailUiEffect> = _effects.asSharedFlow()

    /** `null` = closed. Switching targets cancels the previous session's collectors automatically. */
    private val targetSessionId = MutableStateFlow<String?>(null)
    private var latestPlayback: PlaybackState = PlaybackState()
    private var qaJob: Job? = null
    private var exportJob: Job? = null
    private var archiveJob: Job? = null

    init {
        launch {
            targetSessionId
                .flatMapLatest { id -> if (id == null) flowOf(null) else dataSourceFactory.create(id).observeDetail(id) }
                .collect { snapshot ->
                    if (snapshot == null) {
                        _uiState.update { SessionDetailReducer.missing(it) }
                    } else {
                        _uiState.update { SessionDetailReducer.loaded(it, snapshot, latestPlayback) }
                    }
                }
        }
        launch {
            targetSessionId
                .flatMapLatest { id -> if (id == null) flowOf(null) else dataSourceFactory.create(id).pipelineState }
                .collect { pipeline -> _uiState.update { it.copy(pipelineState = pipeline) } }
        }
        launch {
            playbackState.collect { playback ->
                latestPlayback = playback
                val id = targetSessionId.value ?: return@collect
                _uiState.update { SessionDetailReducer.reducePlayback(it, playback, id) }
            }
        }
        launch {
            targetSessionId.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else dataSourceFactory.create(id).observeQaHistory(id) }
                .collect { messages -> _uiState.update { it.copy(qaMessages = messages) } }
        }
    }

    /** Opens a session or closes the page (`null`); resets transient UI and cancels stale collectors. */
    fun openSession(sessionId: String?, initialTab: SessionDetailTab = SessionDetailTab.NOTE,
                    seekMs: Long? = null, photoAnchorId: String? = null) {
        if (targetSessionId.value != sessionId) {
            qaJob?.cancel()
            qaJob = null
            exportJob?.cancel()
            exportJob = null
            archiveJob?.cancel()
            archiveJob = null
        }
        if (targetSessionId.value == sessionId) {
            _uiState.update { it.copy(selectedTab = initialTab, viewerAnchorId = photoAnchorId ?: it.viewerAnchorId) }
            if (seekMs != null && sessionId != null) seek { seekController.seekToCitation(sessionId, seekMs) }
            return
        }
        // Reset transient state FIRST: with an unconfined dispatcher the new target's first emission
        // can land synchronously, and a later reset would wipe it.
        _uiState.value = SessionDetailUiState(autoScrollTranscript = _uiState.value.autoScrollTranscript,
            selectedTab = initialTab, viewerAnchorId = photoAnchorId)
        targetSessionId.value = sessionId
        if (seekMs != null && sessionId != null) seek { seekController.seekToCitation(sessionId, seekMs) }
    }

    val currentSessionId: String? get() = targetSessionId.value

    fun onEvent(event: SessionDetailUiEvent) {
        val sessionId = targetSessionId.value ?: return
        when (event) {
            is SessionDetailUiEvent.SelectTab -> _uiState.update { it.copy(selectedTab = event.tab) }
            is SessionDetailUiEvent.SwitchNote -> switchNote(sessionId, event.noteId)
            SessionDetailUiEvent.OpenRegenerateDialog -> _uiState.update { it.copy(showRegenerateDialog = true) }
            SessionDetailUiEvent.DismissRegenerateDialog -> _uiState.update { it.copy(showRegenerateDialog = false) }
            is SessionDetailUiEvent.ConfirmRegenerate -> regenerate(sessionId, event.presetId)
            SessionDetailUiEvent.StartGenerateFirstNote -> _uiState.update { it.copy(showRegenerateDialog = true) }
            is SessionDetailUiEvent.SeekToCitation -> seek { seekController.seekToCitation(sessionId, event.targetMs) }
            is SessionDetailUiEvent.SeekToPhoto -> seek { seekController.seekToPhotoAnchor(sessionId, event.anchor.offsetMs) }
            is SessionDetailUiEvent.StartEditSegment -> _uiState.update { it.copy(editingSegment = event.segment) }
            SessionDetailUiEvent.CancelEditSegment -> _uiState.update { it.copy(editingSegment = null) }
            is SessionDetailUiEvent.SaveSegmentEdit -> saveSegmentEdit(sessionId, event.newText)
            is SessionDetailUiEvent.OpenPhotoViewer -> _uiState.update { it.copy(viewerAnchorId = event.anchorId) }
            SessionDetailUiEvent.ClosePhotoViewer -> _uiState.update { it.copy(viewerAnchorId = null) }
            is SessionDetailUiEvent.AnalyzePhoto -> analyzePhoto(sessionId, event.anchorId)
            SessionDetailUiEvent.OpenInsertPhotoDialog -> _uiState.update { it.copy(insertPhotoDialogVisible = true) }
            SessionDetailUiEvent.DismissInsertPhotoDialog -> _uiState.update { it.copy(insertPhotoDialogVisible = false) }
            is SessionDetailUiEvent.AdjustInsertPhotoOffset -> _uiState.update { it.copy(insertPhotoOffsetMs = event.offsetMs.coerceAtLeast(0L)) }
            is SessionDetailUiEvent.InsertPhotoBytes -> insertPhoto(sessionId, event.jpegBytes, event.offsetMs)
            is SessionDetailUiEvent.SetAutoScroll -> {
                seekController.setAutoScrollTranscript(event.enabled)
                _uiState.update { it.copy(autoScrollTranscript = event.enabled) }
            }
            is SessionDetailUiEvent.UpdateQaInput -> _uiState.update { it.copy(qaInput = event.text) }
            SessionDetailUiEvent.SubmitQaQuestion -> submitQa(sessionId)
            is SessionDetailUiEvent.SelectQaQuickPrompt -> {
                _uiState.update { it.copy(qaInput = event.prompt) }
                submitQa(sessionId)
            }
            SessionDetailUiEvent.NavigateBack -> _effects.tryEmit(SessionDetailUiEffect.NavigateBack)
            SessionDetailUiEvent.OpenExportDialog -> if (_uiState.value.session?.id == sessionId) {
                _uiState.update { it.copy(showExportDialog = true) }
            }
            SessionDetailUiEvent.DismissExportDialog -> if (canStartExport()) {
                _uiState.update { it.copy(showExportDialog = false) }
            }
            is SessionDetailUiEvent.SetExportIncludeTranscript -> if (canStartExport()) {
                _uiState.update { it.copy(exportIncludeTranscript = event.include) }
            }
            SessionDetailUiEvent.PickExportDirectory -> if (canStartExport()) {
                val requestId = UUID.randomUUID().toString()
                _uiState.update { it.copy(exportPickerRequestId = requestId) }
                if (!_effects.tryEmit(SessionDetailUiEffect.OpenExportDirectoryPicker(requestId))) {
                    _uiState.update { it.copy(exportPickerRequestId = null) }
                }
            }
            is SessionDetailUiEvent.ExportDirectoryPicked -> if (_uiState.value.exportPickerRequestId == event.requestId) {
                _uiState.update { it.copy(exportPickerRequestId = null) }
                event.sink?.let { sink ->
                    runExport(sessionId) { source, include ->
                        val outcome = source.exportToDirectory(sessionId, include, sink).getOrThrow()
                        SessionDetailUiEffect.ExportSucceeded(sessionId, outcome.folderName, outcome.assetCount, outcome.missingAssetCount)
                    }
                }
            }
            SessionDetailUiEvent.ExportZip -> runExport(sessionId) { source, include ->
                val outcome = source.exportToZip(sessionId, include).getOrThrow()
                SessionDetailUiEffect.ExportSucceeded(
                    sessionId, outcome.folderName, outcome.assetCount, outcome.missingAssetCount, outcome.zipFile,
                )
            }
            SessionDetailUiEvent.RequestArchiveAudio -> requestArchiveAudio(sessionId)
            SessionDetailUiEvent.DismissArchiveDialog -> if (!_uiState.value.isArchivingAudio) {
                _uiState.update { it.copy(archiveConfirm = null) }
            }
            SessionDetailUiEvent.ConfirmArchiveAudio -> confirmArchiveAudio(sessionId)
            SessionDetailUiEvent.CancelPipeline -> cancelPipeline(sessionId)
        }
    }

    private fun requestArchiveAudio(sessionId: String) {
        val current = _uiState.value
        val session = current.session ?: return
        if (session.id != sessionId || current.isInspectingArchive || current.isArchivingAudio || current.archiveConfirm != null) {
            return
        }
        when {
            session.isAudioDeleted -> {
                _effects.tryEmit(SessionDetailUiEffect.ArchiveBlocked(ArchiveBlockReason.ALREADY_ARCHIVED))
                return
            }
            session.status == SessionStatus.RECORDING ||
                session.status == SessionStatus.PAUSED ||
                session.status == SessionStatus.RECOVERING -> {
                _effects.tryEmit(SessionDetailUiEffect.ArchiveBlocked(ArchiveBlockReason.RECORDING_ACTIVE))
                return
            }
            session.status == SessionStatus.PROCESSING -> {
                _effects.tryEmit(SessionDetailUiEffect.ArchiveBlocked(ArchiveBlockReason.PIPELINE_PROCESSING))
                return
            }
        }
        _uiState.update { it.copy(isInspectingArchive = true) }
        archiveJob = launch {
            try {
                val result = dataSourceFactory.create(sessionId).inspectArchiveAudio(sessionId)
                ensureActive()
                if (targetSessionId.value != sessionId) return@launch
                result.fold(
                    onSuccess = { inspection ->
                        when (val eligibility = inspection.eligibility) {
                            is ArchiveEligibility.Eligible -> _uiState.update {
                                it.copy(
                                    isInspectingArchive = false,
                                    archiveConfirm = ArchiveConfirmationState(
                                        sessionId = inspection.session.id,
                                        sessionTitle = inspection.session.title,
                                        reclaimableBytes = eligibility.reclaimableBytes,
                                        audioFileCount = eligibility.audioFileCount,
                                    ),
                                )
                            }
                            is ArchiveEligibility.Blocked -> {
                                _uiState.update { it.copy(isInspectingArchive = false) }
                                _effects.tryEmit(SessionDetailUiEffect.ArchiveBlocked(eligibility.reason))
                            }
                        }
                    },
                    onFailure = {
                        _uiState.update { it.copy(isInspectingArchive = false) }
                        _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.archive_inspect_failed))
                    },
                )
            } catch (e: CancellationException) {
                if (targetSessionId.value == sessionId && coroutineContext[Job]?.isActive == true) {
                    _uiState.update { it.copy(isInspectingArchive = false) }
                }
                throw e
            } catch (_: Exception) {
                ensureActive()
                _uiState.update { it.copy(isInspectingArchive = false) }
                _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.archive_inspect_failed))
            }
        }
    }

    private fun confirmArchiveAudio(sessionId: String) {
        val confirm = _uiState.value.archiveConfirm ?: return
        if (confirm.sessionId != sessionId || _uiState.value.isArchivingAudio) return
        _uiState.update { it.copy(isArchivingAudio = true) }
        archiveJob = launch {
            try {
                val result = dataSourceFactory.create(sessionId).archiveSessionAudio(sessionId)
                ensureActive()
                if (targetSessionId.value != sessionId) return@launch
                result.fold(
                    onSuccess = { outcome ->
                        _uiState.update { it.copy(isArchivingAudio = false, archiveConfirm = null) }
                        _effects.tryEmit(
                            SessionDetailUiEffect.ArchiveSucceeded(
                                AudioArchivePolicy.formatReclaimableSize(outcome.freedBytes),
                            ),
                        )
                    },
                    onFailure = { error ->
                        val blocked = error as? AudioArchiveBlockedException
                        _uiState.update {
                            it.copy(
                                isArchivingAudio = false,
                                archiveConfirm = if (blocked != null) null else it.archiveConfirm,
                            )
                        }
                        if (blocked != null) {
                            _effects.tryEmit(SessionDetailUiEffect.ArchiveBlocked(blocked.reason))
                        } else {
                            _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.archive_failed))
                        }
                    },
                )
            } catch (e: CancellationException) {
                if (targetSessionId.value == sessionId && coroutineContext[Job]?.isActive == true) {
                    _uiState.update { it.copy(isArchivingAudio = false) }
                }
                throw e
            } catch (_: Exception) {
                ensureActive()
                _uiState.update { it.copy(isArchivingAudio = false) }
                _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.archive_failed))
            }
        }
    }

    private fun canStartExport(): Boolean = with(_uiState.value) {
        showExportDialog && !isExporting && exportPickerRequestId == null
    }

    private fun runExport(
        sessionId: String,
        export: suspend (SessionDetailDataSource, Boolean) -> SessionDetailUiEffect.ExportSucceeded,
    ) {
        if (!canStartExport()) return
        val includeTranscript = _uiState.value.exportIncludeTranscript
        _uiState.update { it.copy(isExporting = true) }
        exportJob = launch {
            try {
                val outcome = export(dataSourceFactory.create(sessionId), includeTranscript)
                ensureActive()
                _uiState.update { it.copy(showExportDialog = false, isExporting = false) }
                _effects.tryEmit(outcome)
            } catch (error: CancellationException) {
                if (targetSessionId.value == sessionId && coroutineContext[kotlinx.coroutines.Job]?.isActive == true) {
                    _uiState.update { it.copy(isExporting = false) }
                }
                throw error
            } catch (_: Exception) {
                ensureActive()
                _uiState.update { it.copy(isExporting = false) }
                _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.detail_export_failed))
            }
        }
    }

    private fun submitQa(sessionId: String) {
        if (_uiState.value.isAskingQa || _uiState.value.qaInput.isBlank()) return
        val question = _uiState.value.qaInput.trim()
        _uiState.update { it.copy(isAskingQa = true, qaInput = "") }
        qaJob = launch {
            try {
                val result = withContext(ioDispatcher) { dataSourceFactory.create(sessionId).askQuestion(listOf(sessionId), question) }
                if (targetSessionId.value != sessionId) return@launch
                _uiState.update { it.copy(isAskingQa = false) }
                result.onFailure { error ->
                    _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.qa_failed, sanitizeErrorDetail(error)))
                }
            } catch (e: CancellationException) {
                if (targetSessionId.value == sessionId) _uiState.update { it.copy(isAskingQa = false) }
                throw e
            } catch (e: Exception) {
                if (targetSessionId.value != sessionId) return@launch
                _uiState.update { it.copy(isAskingQa = false) }
                _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.qa_failed, sanitizeErrorDetail(e)))
            }
        }
    }

    private fun switchNote(sessionId: String, noteId: String) {
        launch {
            try {
                dataSourceFactory.create(sessionId).switchActiveNote(sessionId, noteId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.detail_message_note_switch_failed))
            }
        }
    }

    /**
     * No transcript yet → full pipeline (ASR + vision + summary), otherwise Stage 3 only so every
     * completed vision / ASR node is reused and never re-billed.
     */
    private fun regenerate(sessionId: String, presetId: String) {
        _uiState.update { it.copy(showRegenerateDialog = false) }
        val hasTranscript = _uiState.value.segments.isNotEmpty()
        preFlightGate.request(sessionId, summaryOnly = hasTranscript, presetIdOverride = presetId) {
            enqueueRegeneration(sessionId, presetId, hasTranscript)
        }
    }

    private fun enqueueRegeneration(sessionId: String, presetId: String, hasTranscript: Boolean) {
        try {
            val source = dataSourceFactory.create(sessionId)
            if (hasTranscript) {
                source.regenerateSummary(sessionId, presetId)
            } else {
                launch {
                    try {
                        source.runFullPipeline(sessionId, presetId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _effects.tryEmit(
                            SessionDetailUiEffect.ShowMessage(
                                R.string.detail_message_regenerate_failed,
                                sanitizeErrorDetail(e),
                            ),
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _effects.tryEmit(
                SessionDetailUiEffect.ShowMessage(
                    R.string.detail_message_regenerate_failed,
                    sanitizeErrorDetail(e),
                ),
            )
        }
    }

    private fun cancelPipeline(sessionId: String) {
        val source = dataSourceFactory.create(sessionId)
        source.cancelPipeline(sessionId)
        val currentSession = _uiState.value.session
        if (currentSession?.id == sessionId && currentSession.status == SessionStatus.PROCESSING) {
            val restoredStatus = if (currentSession.activeNoteId != null || _uiState.value.notes.isNotEmpty()) {
                SessionStatus.COMPLETED
            } else {
                SessionStatus.RECORDED
            }
            _uiState.update { state ->
                state.copy(
                    session = state.session?.takeIf { it.id == sessionId }?.copy(status = restoredStatus),
                )
            }
        }
        launch {
            try {
                withContext(ioDispatcher) {
                    source.restoreStatusAfterPipelineCancel(sessionId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort status recovery after cancelling a queued/running pipeline.
            }
        }
    }

    private fun sanitizeErrorDetail(error: Throwable): String? =
        error.message?.let(AiClientException::sanitize)?.takeIf(String::isNotBlank)

    private fun saveSegmentEdit(sessionId: String, newText: String) {
        val segment = _uiState.value.editingSegment ?: return
        val trimmed = newText.trim()
        if (trimmed.isEmpty()) {
            _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.detail_message_blank_segment))
            return
        }
        launch {
            try {
                dataSourceFactory.create(sessionId).updateTranscriptSegmentText(segment.id, trimmed)
                _uiState.update { it.copy(editingSegment = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.detail_message_segment_save_failed))
            }
        }
    }

    private fun seek(block: suspend () -> Unit) {
        launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.playback_error_engine_generic))
            }
        }
    }

    private fun analyzePhoto(sessionId: String, anchorId: String) {
        if (anchorId in _uiState.value.analyzingPhotoIds) return
        _uiState.update { it.copy(analyzingPhotoIds = it.analyzingPhotoIds + anchorId) }
        launch {
            try {
                // Vision runtime resolution, temp-file preparation and cleanup must stay off main.
                val result = withContext(ioDispatcher) {
                    dataSourceFactory.create(sessionId).analyzeSinglePhoto(sessionId, anchorId)
                }
                _uiState.update { it.copy(analyzingPhotoIds = it.analyzingPhotoIds - anchorId) }
                result.fold(
                    onSuccess = { },
                    onFailure = { error ->
                        _effects.tryEmit(
                            SessionDetailUiEffect.ShowMessage(
                                R.string.detail_message_photo_analysis_failed,
                                sanitizeErrorDetail(error),
                            ),
                        )
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(analyzingPhotoIds = it.analyzingPhotoIds - anchorId) }
                _effects.tryEmit(
                    SessionDetailUiEffect.ShowMessage(
                        R.string.detail_message_photo_analysis_failed,
                        sanitizeErrorDetail(e),
                    ),
                )
            }
        }
    }

    private fun insertPhoto(sessionId: String, jpegBytes: ByteArray, offsetMs: Long) {
        launch {
            try {
                withContext(ioDispatcher) {
                    dataSourceFactory.create(sessionId).insertPhotoFromBytes(sessionId, offsetMs.coerceAtLeast(0L), jpegBytes)
                }
                _uiState.update { it.copy(insertPhotoDialogVisible = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _effects.tryEmit(SessionDetailUiEffect.ShowMessage(R.string.detail_message_photo_insert_failed))
            }
        }
    }
}

/** Pure state transitions; trivially unit-testable and free of Android types except the R constants. */
internal object SessionDetailReducer {

    fun missing(state: SessionDetailUiState): SessionDetailUiState = state.copy(session = null)

    /**
     * Re-parses the note only when its identity or body actually changed, then recomputes the
     * playback-derived indices against the latest playback snapshot so opening the page while
     * paused still highlights the current sentence.
     */
    fun loaded(
        state: SessionDetailUiState,
        snapshot: SessionDetailSnapshot,
        playback: PlaybackState = PlaybackState(),
    ): SessionDetailUiState {
        val activeNote = snapshot.activeNote
        val noteChanged = activeNote?.id != state.activeNote?.id || activeNote?.markdownBody != state.activeNote?.markdownBody
        val blocks = if (noteChanged || state.parsedNoteBlocks.isEmpty()) {
            activeNote?.let { NoteMarkdownParser.parse(it.markdownBody) }.orEmpty()
        } else {
            state.parsedNoteBlocks
        }
        val timeline = TranscriptTimelineMerger.merge(snapshot.segments, snapshot.anchors, sessionId = snapshot.session.id)
        return reducePlayback(
            state.copy(
                session = snapshot.session,
                notes = snapshot.notes,
                activeNote = activeNote,
                parsedNoteBlocks = blocks,
                timelineEntries = timeline,
                segments = snapshot.segments,
                photoAnchors = snapshot.photoAnchors,
                scenePresets = snapshot.scenePresets,
            ),
            playback,
            snapshot.session.id,
        )
    }

    fun reducePlayback(state: SessionDetailUiState, playback: PlaybackState, sessionId: String): SessionDetailUiState {
        if (playback.sessionId != sessionId) {
            return state.copy(activeSegmentIndex = -1, activeTimelineIndex = -1)
        }
        val activeSegment = TranscriptPlaybackLocator.findActiveSegmentIndex(state.segments, playback.currentSessionMs)
        return state.copy(
            activeSegmentIndex = activeSegment,
            activeTimelineIndex = TranscriptTimelineMerger.timelineIndexForSegment(state.timelineEntries, activeSegment),
        )
    }
}

/** Creates a per-session data source; one VM instance retargets through this instead of being re-created. */
fun interface SessionDetailDataSourceFactory {
    fun create(sessionId: String): SessionDetailDataSource
}

/** Bridges [AppContainer] into the ViewModel without any DI framework. */
class DefaultSessionDetailDataSource(
    private val container: AppContainer,
    private val sessionId: String,
) : SessionDetailDataSource {
    private val repository get() = container.sessionDetailRepository
    override fun observeDetail(sessionId: String): Flow<SessionDetailSnapshot?> = repository.observeDetail(sessionId)
    override suspend fun switchActiveNote(sessionId: String, noteId: String) { repository.switchActiveNote(sessionId, noteId) }
    override fun regenerateSummary(sessionId: String, presetId: String) = repository.regenerateSummary(sessionId, presetId)
    override suspend fun runFullPipeline(sessionId: String, presetId: String) = repository.runFullPipeline(sessionId, presetId)
    override suspend fun updateTranscriptSegmentText(segmentId: String, newText: String) {
        repository.updateTranscriptSegmentText(segmentId, newText)
    }
    override suspend fun insertPhotoFromBytes(sessionId: String, offsetMs: Long, jpegBytes: ByteArray, rotationDegrees: Int): MediaAnchor =
        repository.insertPhotoFromBytes(sessionId, offsetMs, jpegBytes, rotationDegrees)
    override suspend fun analyzeSinglePhoto(sessionId: String, anchorId: String): Result<MediaAnchor> =
        repository.analyzeSinglePhoto(sessionId, anchorId)

    override fun observeQaHistory(sessionId: String): Flow<List<QaMessage>> = container.askAudioUseCase.observeHistory(sessionId)
    override suspend fun askQuestion(sessionIds: List<String>, question: String): Result<QaMessage> = container.askAudioUseCase.ask(sessionIds, question)

    override suspend fun exportToDirectory(sessionId: String, includeTranscript: Boolean, sink: ExportDirectorySink) =
        container.sessionExportUseCase.exportToDirectory(sessionId, includeTranscript, sink)

    override suspend fun exportToZip(sessionId: String, includeTranscript: Boolean) =
        container.sessionExportUseCase.exportToZip(sessionId, includeTranscript, container.exportCacheDirectory)

    override suspend fun inspectArchiveAudio(sessionId: String) =
        container.audioArchiveUseCase.inspectSession(sessionId)

    override suspend fun archiveSessionAudio(sessionId: String) =
        container.audioArchiveUseCase.archiveSessionAudio(sessionId)

    override fun cancelPipeline(sessionId: String) {
        container.sessionPipelineManager.cancel(sessionId)
    }

    override suspend fun restoreStatusAfterPipelineCancel(sessionId: String) {
        val session = container.database.sessionDao().getById(sessionId) ?: return
        if (session.status == SessionStatus.PROCESSING.name) {
            val hasNotes = session.activeNoteId != null ||
                container.database.noteDocumentDao().getBySession(sessionId).isNotEmpty()
            val restored = if (hasNotes) SessionStatus.COMPLETED else SessionStatus.RECORDED
            container.database.sessionDao().updateStatus(sessionId, restored.name)
        }
    }

    override val pipelineState: Flow<PipelineCardSnapshot?> =
        container.sessionPipelineManager.observeWorkState(sessionId).map { info ->
            val progress = info.progress
            val error = com.audframe.app.feature.recording.resolvePipelineError(
                workState = info.state.name,
                outputError = info.outputData.getString(SessionPipelineWork.KEY_ERROR),
                progressError = progress.getString(SessionPipelineWork.KEY_ERROR),
                readChunkAsrError = {
                    withContext(Dispatchers.IO) {
                        container.database.audioChunkDao().getBySession(sessionId)
                            .firstNotNullOfOrNull { it.asrError?.takeIf(String::isNotBlank) }
                    }
                },
            )
            PipelineCardState(
                state = info.state.name,
                stageLabelRes = progress.getString(SessionPipelineWork.KEY_PROGRESS_STAGE)?.let(::stageLabelRes),
                completed = progress.getInt(SessionPipelineWork.KEY_PROGRESS_COMPLETED, 0),
                total = progress.getInt(SessionPipelineWork.KEY_PROGRESS_TOTAL, 0),
                error = error,
            )
        }

    private fun stageLabelRes(stageName: String): Int = when (stageName) {
        "VISION" -> R.string.pipeline_stage_vision
        "ASR" -> R.string.pipeline_stage_asr
        "SUMMARY_MAP" -> R.string.pipeline_stage_summary_map
        "SUMMARY_REDUCE" -> R.string.pipeline_stage_summary
        else -> R.string.pipeline_stage_summary
    }
}

/** Inert controller used by unit tests that never assert playback. */
private object NoOpSessionDetailSeekController : SessionDetailSeekController {
    override suspend fun seekToCitation(sessionId: String, targetMs: Long) = Unit
    override suspend fun seekToPhotoAnchor(sessionId: String, photoOffsetMs: Long) = Unit
    override fun setAutoScrollTranscript(enabled: Boolean) = Unit
}

/** Adapts the process-wide playback controller to the narrow seek interface. */
class PlaybackControllerSeekAdapter(private val controller: SessionPlaybackController) : SessionDetailSeekController {
    override suspend fun seekToCitation(sessionId: String, targetMs: Long) = controller.seekToCitation(sessionId, targetMs)
    override suspend fun seekToPhotoAnchor(sessionId: String, photoOffsetMs: Long) = controller.seekToPhotoAnchor(sessionId, photoOffsetMs)
    override fun setAutoScrollTranscript(enabled: Boolean) = controller.setAutoScrollTranscript(enabled)
}

/** Single Activity-scoped VM; retarget with [SessionDetailViewModel.openSession] instead of creating more. */
class SessionDetailViewModelFactory(
    private val container: AppContainer,
    private val preFlightGate: com.audframe.app.feature.billing.PreFlightGate = container.preFlightGate,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val factory = SessionDetailDataSourceFactory { id -> DefaultSessionDetailDataSource(container, id) }
        return SessionDetailViewModel(
            dataSourceFactory = factory,
            playbackState = container.sessionPlaybackController.state,
            seekController = PlaybackControllerSeekAdapter(container.sessionPlaybackController),
            preFlightGate = preFlightGate,
        ) as T
    }
}

/** Convenience for the host shell: reports whether the detail screen should keep the mini player. */
fun SessionDetailUiState.hasPlayableAudio(): Boolean = session?.let { !it.isAudioDeleted } ?: false
