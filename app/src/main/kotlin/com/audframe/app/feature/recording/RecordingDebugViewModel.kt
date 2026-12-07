package com.audframe.app.feature.recording

import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.audframe.app.R
import com.audframe.app.di.AppContainer
import com.audframe.app.feature.export.ExportDirectorySink
import com.audframe.app.feature.export.ExportOutcome
import com.audframe.app.feature.export.ZipExportOutcome
import com.audframe.app.feature.storage.ArchiveAudioOutcome
import com.audframe.app.feature.storage.ArchiveConfirmationState
import com.audframe.app.feature.storage.AudioArchiveBlockedException
import com.audframe.app.feature.storage.DeleteAllSessionsOutcome
import com.audframe.app.feature.storage.DeleteSessionOutcome
import com.audframe.app.feature.storage.SessionAudioInspection
import com.audframe.app.feature.storage.SessionDeleteBlockedException
import com.audframe.app.recording.CrashRecoveryReport
import com.audframe.app.recording.RecordingCaptureConfig
import com.audframe.app.recording.RecordingController
import com.audframe.app.recording.RecordingLiveState
import com.audframe.app.recording.RecordingReliabilityReport
import com.audframe.app.recording.RecordingStatus
import com.audframe.core.ai.config.AiMode
import com.audframe.app.pipeline.SessionPipelineWork
import com.audframe.core.data.db.SessionEntity
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionSourceType
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.storage.ArchiveBlockReason
import com.audframe.core.domain.storage.ArchiveEligibility
import com.audframe.core.domain.storage.AudioArchivePolicy
import com.audframe.core.domain.storage.SessionDeleteEligibility
import com.audframe.core.domain.storage.SessionDeletionPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Data sources the debug screen depends on. Production wiring is [AppContainer]; tests inject
 * fakes to exercise the reduction logic without Android media services.
 */
interface RecordingDebugDataSource {
    val liveState: StateFlow<RecordingLiveState>
    val recoveryBannerVisible: StateFlow<Boolean>
    val recoveryReport: StateFlow<CrashRecoveryReport?>
    val sessions: Flow<List<RecordingSession>>
    val scenes: Flow<List<ScenePreset>>
    fun chunksDirOf(sessionId: String): File
    fun checkReliability(): RecordingReliabilityReport
    fun openBatteryOptimizationSettings(): Boolean
    fun dismissRecoveryBanner()
    fun startRecording(activity: ComponentActivity, config: RecordingCaptureConfig): Boolean
    fun pauseRecording()
    fun resumeRecording(activity: ComponentActivity)
    fun stopRecording()
    /** Enqueues the full pipeline (Stage 1→3) for a recorded session. */
    fun runPipeline(sessionId: String)
    /** Re-runs only Stage 3 with the "lecture" preset; reuses cached vision + transcript. */
    fun regenerateSummaryWithLecture(sessionId: String)
    fun cancelPipeline(sessionId: String)
    /** Note version count + live WorkInfo progress for one session, or nulls when none exists. */
    suspend fun pipelineCardState(sessionId: String): Pair<Int, PipelineCardState?>

    suspend fun exportToDirectory(
        sessionId: String,
        includeTranscript: Boolean,
        sink: ExportDirectorySink,
    ): Result<ExportOutcome> = Result.failure(UnsupportedOperationException())

    suspend fun exportToZip(
        sessionId: String,
        includeTranscript: Boolean,
    ): Result<ZipExportOutcome> = Result.failure(UnsupportedOperationException())

    suspend fun inspectArchiveAudio(sessionId: String): Result<SessionAudioInspection> =
        Result.failure(UnsupportedOperationException())

    suspend fun archiveSessionAudio(sessionId: String): Result<ArchiveAudioOutcome> =
        Result.failure(UnsupportedOperationException())

    suspend fun inspectDeleteSession(sessionId: String): Result<SessionDeleteEligibility> =
        Result.failure(UnsupportedOperationException())

    suspend fun deleteSession(sessionId: String): Result<DeleteSessionOutcome> =
        Result.failure(UnsupportedOperationException())

    suspend fun deleteAllDeletableSessions(): Result<DeleteAllSessionsOutcome> =
        Result.failure(UnsupportedOperationException())

    suspend fun renameSession(sessionId: String, newTitle: String): Result<String> =
        Result.failure(UnsupportedOperationException())
}

/** Bridges [AppContainer] into the ViewModel without any DI framework. */
class DefaultRecordingDebugDataSource(private val container: AppContainer) : RecordingDebugDataSource {
    private val controller: RecordingController get() = container.recordingController
    private val layout: SessionFileLayout get() = container.sessionFileLayout

    override val liveState: StateFlow<RecordingLiveState> get() = controller.liveState
    override val recoveryBannerVisible: StateFlow<Boolean> get() = controller.recoveryBannerVisible
    override val recoveryReport: StateFlow<CrashRecoveryReport?> get() = container.crashRecoveryManager.report
    override val scenes: Flow<List<ScenePreset>> = container.scenePresetRepository.observeAll()
    override val sessions: Flow<List<RecordingSession>> =
        container.database.sessionDao().observeAll().map { list -> list.map(SessionEntity::toDomain) }

    // Read-only: never call `layout.chunksDir()` here because it has the side effect of mkdirs.
    override fun chunksDirOf(sessionId: String): File = File(layout.sessionDir(sessionId), "chunks")

    override fun checkReliability(): RecordingReliabilityReport = container.recordingReliabilityChecker.check()

    override fun openBatteryOptimizationSettings(): Boolean =
        container.recordingReliabilityChecker.openBatteryOptimizationSettings()

    override fun dismissRecoveryBanner() = controller.dismissRecoveryBanner()

    override fun startRecording(activity: ComponentActivity, config: RecordingCaptureConfig): Boolean =
        container.recordingController.startRecording(activity, config)

    override fun pauseRecording() = controller.pauseRecording()

    override fun resumeRecording(activity: ComponentActivity) = controller.resumeRecording(activity)

    override fun stopRecording() = controller.stopRecording()

    override fun runPipeline(sessionId: String) {
        val requiresNetwork = container.aiMode == AiMode.LIVE_BYOK
        container.sessionPipelineManager.enqueueFullPipeline(sessionId, requiresNetwork)
    }

    override fun regenerateSummaryWithLecture(sessionId: String) {
        val requiresNetwork = container.aiMode == AiMode.LIVE_BYOK
        container.sessionPipelineManager.enqueueSummaryRegeneration(sessionId, "lecture", requiresNetwork)
    }

    override fun cancelPipeline(sessionId: String) = container.sessionPipelineManager.cancel(sessionId)

    override suspend fun pipelineCardState(sessionId: String): Pair<Int, PipelineCardState?> =
        resolvePipelineCardState(
            readNoteCount = {
                withContext(Dispatchers.IO) {
                    container.database.noteDocumentDao().getBySession(sessionId).size
                }
            },
            readPipelineState = {
                val info = container.sessionPipelineManager.observeWorkStateOrNull(sessionId).firstOrNull()
                    ?: return@resolvePipelineCardState null
                val progress = info.progress
                val error = resolvePipelineError(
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
            },
        )

    private fun stageLabelRes(stageName: String): Int? = when (stageName) {
        "VISION" -> R.string.pipeline_stage_vision
        "ASR" -> R.string.pipeline_stage_asr
        "SUMMARY_MAP" -> R.string.pipeline_stage_summary_map
        "SUMMARY_REDUCE" -> R.string.pipeline_stage_summary
        else -> null
    }

    override suspend fun exportToDirectory(
        sessionId: String,
        includeTranscript: Boolean,
        sink: ExportDirectorySink,
    ): Result<ExportOutcome> = container.sessionExportUseCase.exportToDirectory(sessionId, includeTranscript, sink)

    override suspend fun exportToZip(
        sessionId: String,
        includeTranscript: Boolean,
    ): Result<ZipExportOutcome> =
        container.sessionExportUseCase.exportToZip(sessionId, includeTranscript, container.exportCacheDirectory)

    override suspend fun inspectArchiveAudio(sessionId: String): Result<SessionAudioInspection> =
        container.audioArchiveUseCase.inspectSession(sessionId)

    override suspend fun archiveSessionAudio(sessionId: String): Result<ArchiveAudioOutcome> =
        container.audioArchiveUseCase.archiveSessionAudio(sessionId)

    override suspend fun inspectDeleteSession(sessionId: String): Result<SessionDeleteEligibility> =
        container.deleteSessionUseCase.inspectDeleteEligibility(sessionId)

    override suspend fun deleteSession(sessionId: String): Result<DeleteSessionOutcome> =
        container.deleteSessionUseCase.deleteSession(sessionId)

    override suspend fun deleteAllDeletableSessions(): Result<DeleteAllSessionsOutcome> =
        container.deleteSessionUseCase.deleteAllDeletableSessions()

    override suspend fun renameSession(sessionId: String, newTitle: String): Result<String> =
        container.deleteSessionUseCase.renameSession(sessionId, newTitle)
}

/** Room row → domain model. Unknown enum strings fall back to safe defaults instead of crashing. */
internal fun SessionEntity.toDomain(): RecordingSession = RecordingSession(
    id = id,
    title = title,
    scenePresetId = scenePresetId,
    sourceType = enumOrDefault(sourceType, SessionSourceType.NATIVE_RECORDING),
    channelMode = enumOrDefault(channelMode, ChannelMode.MONO),
    status = enumOrDefault(status, SessionStatus.RECORDED),
    createdAtEpochMs = createdAtEpochMs,
    totalDurationMs = totalDurationMs,
    speechDurationMs = speechDurationMs,
    isAudioDeleted = isAudioDeleted,
    activeNoteId = activeNoteId,
)

private inline fun <reified T : Enum<T>> enumOrDefault(value: String, default: T): T =
    runCatching { enumValueOf<T>(value) }.getOrDefault(default)

/**
 * Isolates database note-count reads from WorkManager state lookups so a missing or failing
 * WorkInfo query never zeroes out an already-persisted note count.
 */
internal suspend fun resolvePipelineCardState(
    readNoteCount: suspend () -> Int,
    readPipelineState: suspend () -> PipelineCardState?,
): Pair<Int, PipelineCardState?> {
    val noteCount = runCatching { readNoteCount() }
        .onFailure { if (it is CancellationException) throw it }
        .getOrDefault(0)
    val pipeline = runCatching { readPipelineState() }
        .onFailure { if (it is CancellationException) throw it }
        .getOrNull()
    return noteCount to pipeline
}

/**
 * Resolves the user-facing pipeline failure reason:
 * 1) `WorkInfo.outputData` (`Result.failure(workDataOf(KEY_ERROR to ...))`)
 * 2) `WorkInfo.progress` (legacy/in-flight fallback)
 * 3) First non-blank `AudioChunkEntity.asrError` when `workState == "FAILED"`.
 */
internal suspend fun resolvePipelineError(
    workState: String,
    outputError: String?,
    progressError: String?,
    readChunkAsrError: suspend () -> String?,
): String? {
    val fromWork = outputError?.takeIf(String::isNotBlank)
        ?: progressError?.takeIf(String::isNotBlank)
    if (fromWork != null) return fromWork
    if (workState != "FAILED") return null
    return runCatching { readChunkAsrError()?.takeIf(String::isNotBlank) }
        .onFailure { if (it is CancellationException) throw it }
        .getOrNull()
}

class RecordingDebugViewModel(
    private val dataSource: RecordingDebugDataSource,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Stage 0 cost confirmation; pass-through by default so existing tests enqueue immediately. */
    private val preFlightGate: com.audframe.app.feature.billing.PreFlightGate = com.audframe.app.feature.billing.PreFlightGate.PassThrough,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _uiState = MutableStateFlow(RecordingDebugReducer.initial())
    val uiState: StateFlow<RecordingDebugUiState> = _uiState.asStateFlow()
    private val _effects = MutableSharedFlow<RecordingDebugUiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<RecordingDebugUiEffect> = _effects.asSharedFlow()
    private var refreshJob: Job? = null
    private var pipelineRefreshJob: Job? = null
    private var exportJob: Job? = null
    private var archiveJob: Job? = null
    private var deleteJob: Job? = null
    private var deleteAllJob: Job? = null
    private var renameJob: Job? = null
    private var pendingSceneSelectionId: String? = null
    private val watchedPipelineSessions = mutableSetOf<String>()
    private val shownPipelineErrors = mutableMapOf<String, String>()
    private val previousPipelineStates = mutableMapOf<String, String?>()

    init {
        viewModelScope.launch {
            dataSource.liveState.collect { live ->
                _uiState.update { RecordingDebugReducer.reduceLive(it, live) }
                if (live.status == RecordingStatus.STOPPED || live.status == RecordingStatus.ERROR) refreshRecordedSessions()
            }
        }
        viewModelScope.launch {
            dataSource.recoveryBannerVisible.collect { visible ->
                _uiState.update { RecordingDebugReducer.setRecoveryBanner(it, visible) }
            }
        }
        viewModelScope.launch {
            dataSource.recoveryReport.collect { report -> _uiState.update { RecordingDebugReducer.setRecoveryReport(it, report) } }
        }
        viewModelScope.launch {
            dataSource.scenes.collect { scenes ->
                _uiState.update { current ->
                    val updated = RecordingDebugReducer.setScenes(current, scenes)
                    val pendingId = pendingSceneSelectionId
                    if (pendingId != null && scenes.any { it.id == pendingId }) {
                        pendingSceneSelectionId = null
                        RecordingDebugReducer.selectScene(updated, pendingId)
                    } else {
                        updated
                    }
                }
            }
        }
        viewModelScope.launch {
            dataSource.sessions.distinctUntilChanged().collectLatest { sessions ->
                val enriched = enrichSessions(sessions)
                _uiState.update { RecordingDebugReducer.setRecordedSessions(it, enriched) }
                notifyPipelineErrors(enriched)
            }
        }
        refreshReliability()
    }

    /**
     * Reduces one user intent. [activity] is only required by RESUME, which the controller
     * refuses unless the host Activity is RESUMED (foreground-service mic restriction).
     */
    fun onEvent(event: RecordingDebugUiEvent, activity: ComponentActivity? = null) {
        when (event) {
            is RecordingDebugUiEvent.SelectScene -> {
                if (_uiState.value.scenes.any { it.id == event.sceneId }) {
                    pendingSceneSelectionId = null
                    _uiState.update { RecordingDebugReducer.selectScene(it, event.sceneId) }
                } else {
                    pendingSceneSelectionId = event.sceneId
                }
            }
            is RecordingDebugUiEvent.SelectChannelMode -> _uiState.update { RecordingDebugReducer.selectChannelMode(it, event.mode) }
            RecordingDebugUiEvent.StartClicked -> onStartClicked()
            RecordingDebugUiEvent.PauseClicked -> dataSource.pauseRecording()
            RecordingDebugUiEvent.ResumeClicked -> activity?.let(::resumeWith)
            RecordingDebugUiEvent.StopClicked -> dataSource.stopRecording()
            RecordingDebugUiEvent.DismissRecoveryBanner -> dataSource.dismissRecoveryBanner()
            RecordingDebugUiEvent.RefreshReliability -> refreshReliability()
            RecordingDebugUiEvent.OpenBatterySettings -> openBatterySettings()
            RecordingDebugUiEvent.OpenAppPermissionSettings ->
                _effects.tryEmit(RecordingDebugUiEffect.OpenAppPermissionSettings)
            RecordingDebugUiEvent.RefreshRecordedSessions -> refreshRecordedSessions()
            is RecordingDebugUiEvent.RunPipeline -> preFlightGate.request(event.sessionId, summaryOnly = false, presetIdOverride = null) {
                watchedPipelineSessions += event.sessionId
                shownPipelineErrors.remove(event.sessionId)
                dataSource.runPipeline(event.sessionId)
                requestPipelineRefresh()
            }
            is RecordingDebugUiEvent.RegenerateSummaryWithLecture -> preFlightGate.request(event.sessionId, summaryOnly = true, presetIdOverride = "lecture") {
                watchedPipelineSessions += event.sessionId
                shownPipelineErrors.remove(event.sessionId)
                dataSource.regenerateSummaryWithLecture(event.sessionId)
                requestPipelineRefresh()
            }
            is RecordingDebugUiEvent.CancelPipeline -> {
                watchedPipelineSessions.remove(event.sessionId)
                dataSource.cancelPipeline(event.sessionId)
                requestPipelineRefresh()
            }
            is RecordingDebugUiEvent.OpenSessionActions -> {
                _uiState.update { it.copy(actionSheetSessionId = event.sessionId) }
            }
            RecordingDebugUiEvent.DismissSessionActions -> {
                _uiState.update { it.copy(actionSheetSessionId = null) }
            }
            is RecordingDebugUiEvent.OpenLibraryExport -> {
                _uiState.update {
                    it.copy(
                        actionSheetSessionId = null,
                        libraryExportDialog = LibraryExportDialogState(sessionId = event.sessionId),
                    )
                }
            }
            RecordingDebugUiEvent.DismissLibraryExport -> {
                if (canStartLibraryExport()) {
                    _uiState.update { it.copy(libraryExportDialog = null) }
                }
            }
            is RecordingDebugUiEvent.SetLibraryExportIncludeTranscript -> {
                if (canStartLibraryExport()) {
                    _uiState.update { state ->
                        state.copy(
                            libraryExportDialog = state.libraryExportDialog?.copy(includeTranscript = event.include),
                        )
                    }
                }
            }
            RecordingDebugUiEvent.PickLibraryExportDirectory -> {
                if (canStartLibraryExport()) {
                    val requestId = UUID.randomUUID().toString()
                    _uiState.update { state ->
                        state.copy(
                            libraryExportDialog = state.libraryExportDialog?.copy(pickerRequestId = requestId),
                        )
                    }
                    if (!_effects.tryEmit(RecordingDebugUiEffect.OpenLibraryExportDirectoryPicker(requestId))) {
                        _uiState.update { state ->
                            state.copy(
                                libraryExportDialog = state.libraryExportDialog?.copy(pickerRequestId = null),
                            )
                        }
                    }
                }
            }
            is RecordingDebugUiEvent.LibraryExportDirectoryPicked -> {
                val dialog = _uiState.value.libraryExportDialog
                if (dialog != null && dialog.pickerRequestId == event.requestId) {
                    _uiState.update { state ->
                        state.copy(libraryExportDialog = state.libraryExportDialog?.copy(pickerRequestId = null))
                    }
                    event.sink?.let { sink ->
                        runLibraryExport(dialog.sessionId) { include ->
                            val outcome = dataSource.exportToDirectory(dialog.sessionId, include, sink).getOrThrow()
                            RecordingDebugUiEffect.LibraryExportSucceeded(
                                sessionId = dialog.sessionId,
                                folderName = outcome.folderName,
                                assetCount = outcome.assetCount,
                                missingAssetCount = outcome.missingAssetCount,
                            )
                        }
                    }
                }
            }
            RecordingDebugUiEvent.ExportLibraryZip -> {
                val dialog = _uiState.value.libraryExportDialog
                if (dialog != null) {
                    runLibraryExport(dialog.sessionId) { include ->
                        val outcome = dataSource.exportToZip(dialog.sessionId, include).getOrThrow()
                        RecordingDebugUiEffect.LibraryExportSucceeded(
                            sessionId = dialog.sessionId,
                            folderName = outcome.folderName,
                            assetCount = outcome.assetCount,
                            missingAssetCount = outcome.missingAssetCount,
                            zipFile = outcome.zipFile,
                        )
                    }
                }
            }
            is RecordingDebugUiEvent.OpenRenameDialog -> {
                val summary = _uiState.value.recordedSessions.firstOrNull { it.session.id == event.sessionId }
                _uiState.update {
                    it.copy(
                        actionSheetSessionId = null,
                        renameDialog = summary?.let { s ->
                            RenameSessionDialogState(
                                sessionId = s.session.id,
                                currentTitle = s.session.title,
                                input = s.session.title,
                            )
                        },
                    )
                }
            }
            is RecordingDebugUiEvent.UpdateRenameInput -> {
                _uiState.update { state ->
                    state.copy(
                        renameDialog = state.renameDialog?.copy(
                            input = event.text,
                            showBlankError = false,
                        ),
                    )
                }
            }
            RecordingDebugUiEvent.DismissRenameDialog -> {
                if (_uiState.value.renameDialog?.isSaving != true) {
                    _uiState.update { it.copy(renameDialog = null) }
                }
            }
            RecordingDebugUiEvent.ConfirmRenameSession -> confirmRenameSession()
            is RecordingDebugUiEvent.RequestArchiveSessionAudio -> requestArchiveSessionAudio(event.sessionId)
            RecordingDebugUiEvent.DismissArchiveDialog -> {
                if (!_uiState.value.isArchivingAudio) {
                    _uiState.update { it.copy(archiveConfirm = null) }
                }
            }
            RecordingDebugUiEvent.ConfirmArchiveSessionAudio -> confirmArchiveSessionAudio()
            is RecordingDebugUiEvent.RequestDeleteSession -> requestDeleteSession(event.sessionId)
            RecordingDebugUiEvent.DismissDeleteDialog -> {
                if (!_uiState.value.isDeletingSession) {
                    _uiState.update { it.copy(deleteConfirm = null) }
                }
            }
            RecordingDebugUiEvent.ConfirmDeleteSession -> confirmDeleteSession()
            RecordingDebugUiEvent.RequestDeleteAllSessions -> requestDeleteAllSessions()
            RecordingDebugUiEvent.DismissDeleteAllDialog -> {
                if (!_uiState.value.isDeletingAllSessions) {
                    _uiState.update { it.copy(deleteAllDialogState = null) }
                }
            }
            RecordingDebugUiEvent.ConfirmDeleteAllSessions -> confirmDeleteAllSessions()
        }
    }

    private fun canStartLibraryExport(): Boolean {
        val dialog = _uiState.value.libraryExportDialog ?: return false
        return !dialog.isExporting && dialog.pickerRequestId == null
    }

    private fun runLibraryExport(
        sessionId: String,
        export: suspend (includeTranscript: Boolean) -> RecordingDebugUiEffect.LibraryExportSucceeded,
    ) {
        if (!canStartLibraryExport()) return
        val includeTranscript = _uiState.value.libraryExportDialog?.includeTranscript ?: false
        _uiState.update { state ->
            state.copy(libraryExportDialog = state.libraryExportDialog?.copy(isExporting = true))
        }
        exportJob = viewModelScope.launch {
            try {
                val effect = export(includeTranscript)
                ensureActive()
                _uiState.update { it.copy(libraryExportDialog = null) }
                _effects.tryEmit(effect)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                _uiState.update { state ->
                    state.copy(
                        libraryExportDialog = state.libraryExportDialog
                            ?.takeIf { it.sessionId == sessionId }
                            ?.copy(isExporting = false),
                    )
                }
                _effects.tryEmit(
                    RecordingDebugUiEffect.ShowActionError(
                        titleRes = R.string.feedback_export_error_title,
                        messageRes = R.string.detail_export_failed,
                    ),
                )
            }
        }
    }

    private fun confirmRenameSession() {
        val dialog = _uiState.value.renameDialog ?: return
        if (dialog.isSaving) return
        val trimmed = dialog.input.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { state ->
                state.copy(renameDialog = state.renameDialog?.copy(showBlankError = true))
            }
            return
        }
        _uiState.update { state ->
            state.copy(renameDialog = state.renameDialog?.copy(isSaving = true, showBlankError = false))
        }
        renameJob = viewModelScope.launch {
            try {
                val result = dataSource.renameSession(dialog.sessionId, trimmed)
                ensureActive()
                result.fold(
                    onSuccess = { savedTitle ->
                        _uiState.update { it.copy(renameDialog = null) }
                        _effects.tryEmit(
                            RecordingDebugUiEffect.ShowSnackbar(
                                messageRes = R.string.session_rename_success,
                                arg = savedTitle,
                            ),
                        )
                        refreshRecordedSessions()
                    },
                    onFailure = {
                        _uiState.update { state ->
                            state.copy(renameDialog = state.renameDialog?.copy(isSaving = false))
                        }
                        _effects.tryEmit(
                            RecordingDebugUiEffect.ShowActionError(
                                titleRes = R.string.feedback_rename_error_title,
                                messageRes = R.string.session_rename_failed,
                            ),
                        )
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                _uiState.update { state ->
                    state.copy(renameDialog = state.renameDialog?.copy(isSaving = false))
                }
                _effects.tryEmit(
                    RecordingDebugUiEffect.ShowActionError(
                        titleRes = R.string.feedback_rename_error_title,
                        messageRes = R.string.session_rename_failed,
                    ),
                )
            }
        }
    }

    private fun requestArchiveSessionAudio(sessionId: String) {
        val current = _uiState.value
        _uiState.update { it.copy(actionSheetSessionId = null) }
        if (current.isInspectingArchive || current.isArchivingAudio || current.archiveConfirm != null) return
        val summary = current.recordedSessions.firstOrNull { it.session.id == sessionId }
        if (summary != null) {
            val session = summary.session
            when {
                session.isAudioDeleted -> {
                    _effects.tryEmit(RecordingDebugUiEffect.ArchiveBlocked(ArchiveBlockReason.ALREADY_ARCHIVED))
                    return
                }
                session.status == SessionStatus.RECORDING ||
                    session.status == SessionStatus.PAUSED ||
                    session.status == SessionStatus.RECOVERING -> {
                    _effects.tryEmit(RecordingDebugUiEffect.ArchiveBlocked(ArchiveBlockReason.RECORDING_ACTIVE))
                    return
                }
                session.status == SessionStatus.PROCESSING ||
                    summary.pipeline?.state == "ENQUEUED" ||
                    summary.pipeline?.state == "RUNNING" -> {
                    _effects.tryEmit(RecordingDebugUiEffect.ArchiveBlocked(ArchiveBlockReason.PIPELINE_PROCESSING))
                    return
                }
            }
        }
        _uiState.update { it.copy(isInspectingArchive = true) }
        archiveJob = viewModelScope.launch {
            try {
                val result = dataSource.inspectArchiveAudio(sessionId)
                ensureActive()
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
                                _effects.tryEmit(RecordingDebugUiEffect.ArchiveBlocked(eligibility.reason))
                            }
                        }
                    },
                    onFailure = {
                        _uiState.update { it.copy(isInspectingArchive = false) }
                        _effects.tryEmit(
                            RecordingDebugUiEffect.ShowActionError(
                                titleRes = R.string.feedback_archive_error_title,
                                messageRes = R.string.archive_inspect_failed,
                            ),
                        )
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                _uiState.update { it.copy(isInspectingArchive = false) }
                _effects.tryEmit(
                    RecordingDebugUiEffect.ShowActionError(
                        titleRes = R.string.feedback_archive_error_title,
                        messageRes = R.string.archive_inspect_failed,
                    ),
                )
            }
        }
    }

    private fun confirmArchiveSessionAudio() {
        val confirm = _uiState.value.archiveConfirm ?: return
        if (_uiState.value.isArchivingAudio) return
        _uiState.update { it.copy(isArchivingAudio = true) }
        archiveJob = viewModelScope.launch {
            try {
                val result = dataSource.archiveSessionAudio(confirm.sessionId)
                ensureActive()
                result.fold(
                    onSuccess = { outcome ->
                        _uiState.update { it.copy(isArchivingAudio = false, archiveConfirm = null) }
                        _effects.tryEmit(
                            RecordingDebugUiEffect.ArchiveSucceeded(
                                AudioArchivePolicy.formatReclaimableSize(outcome.freedBytes),
                            ),
                        )
                        refreshRecordedSessions()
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
                            _effects.tryEmit(RecordingDebugUiEffect.ArchiveBlocked(blocked.reason))
                            refreshRecordedSessions()
                        } else {
                            _effects.tryEmit(
                                RecordingDebugUiEffect.ShowActionError(
                                    titleRes = R.string.feedback_archive_error_title,
                                    messageRes = R.string.archive_failed,
                                ),
                            )
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                _uiState.update { it.copy(isArchivingAudio = false) }
                _effects.tryEmit(
                    RecordingDebugUiEffect.ShowActionError(
                        titleRes = R.string.feedback_archive_error_title,
                        messageRes = R.string.archive_failed,
                    ),
                )
            }
        }
    }

    private fun requestDeleteSession(sessionId: String) {
        val current = _uiState.value
        _uiState.update { it.copy(actionSheetSessionId = null) }
        if (current.isInspectingDelete || current.isDeletingSession || current.deleteConfirm != null) return
        val summary = current.recordedSessions.firstOrNull { it.session.id == sessionId }
        if (summary != null) {
            val workActive = summary.pipeline?.state == "ENQUEUED" || summary.pipeline?.state == "RUNNING"
            val preCheck = SessionDeletionPolicy.evaluate(summary.session, workActive = workActive)
            if (preCheck is SessionDeleteEligibility.Blocked) {
                _effects.tryEmit(RecordingDebugUiEffect.DeleteBlocked(preCheck.reason))
                return
            }
        }
        _uiState.update { it.copy(isInspectingDelete = true) }
        deleteJob = viewModelScope.launch {
            try {
                val result = dataSource.inspectDeleteSession(sessionId)
                ensureActive()
                result.fold(
                    onSuccess = { eligibility ->
                        when (eligibility) {
                            SessionDeleteEligibility.Eligible -> {
                                val title = _uiState.value.recordedSessions
                                    .firstOrNull { it.session.id == sessionId }
                                    ?.session?.title
                                    ?: summary?.session?.title
                                    ?: ""
                                _uiState.update {
                                    it.copy(
                                        isInspectingDelete = false,
                                        deleteConfirm = DeleteSessionConfirmState(
                                            sessionId = sessionId,
                                            sessionTitle = title,
                                        ),
                                    )
                                }
                            }
                            is SessionDeleteEligibility.Blocked -> {
                                _uiState.update { it.copy(isInspectingDelete = false) }
                                _effects.tryEmit(RecordingDebugUiEffect.DeleteBlocked(eligibility.reason))
                            }
                        }
                    },
                    onFailure = {
                        _uiState.update { it.copy(isInspectingDelete = false) }
                        _effects.tryEmit(
                            RecordingDebugUiEffect.ShowActionError(
                                titleRes = R.string.feedback_delete_error_title,
                                messageRes = R.string.session_delete_failed,
                            ),
                        )
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                _uiState.update { it.copy(isInspectingDelete = false) }
                _effects.tryEmit(
                    RecordingDebugUiEffect.ShowActionError(
                        titleRes = R.string.feedback_delete_error_title,
                        messageRes = R.string.session_delete_failed,
                    ),
                )
            }
        }
    }

    private fun confirmDeleteSession() {
        val confirm = _uiState.value.deleteConfirm ?: return
        if (_uiState.value.isDeletingSession) return
        _uiState.update { it.copy(isDeletingSession = true) }
        deleteJob = viewModelScope.launch {
            try {
                val result = dataSource.deleteSession(confirm.sessionId)
                ensureActive()
                result.fold(
                    onSuccess = { outcome ->
                        _uiState.update {
                            it.copy(
                                isDeletingSession = false,
                                deleteConfirm = null,
                                actionSheetSessionId = if (it.actionSheetSessionId == outcome.sessionId) null else it.actionSheetSessionId,
                            )
                        }
                        _effects.tryEmit(
                            RecordingDebugUiEffect.SessionDeleted(
                                sessionId = outcome.sessionId,
                                sessionTitle = outcome.sessionTitle,
                            ),
                        )
                        refreshRecordedSessions()
                    },
                    onFailure = { error ->
                        val blocked = error as? SessionDeleteBlockedException
                        _uiState.update {
                            it.copy(
                                isDeletingSession = false,
                                deleteConfirm = if (blocked != null) null else it.deleteConfirm,
                            )
                        }
                        if (blocked != null) {
                            _effects.tryEmit(RecordingDebugUiEffect.DeleteBlocked(blocked.reason))
                            refreshRecordedSessions()
                        } else {
                            _effects.tryEmit(
                                RecordingDebugUiEffect.ShowActionError(
                                    titleRes = R.string.feedback_delete_error_title,
                                    messageRes = R.string.session_delete_failed,
                                ),
                            )
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                _uiState.update { it.copy(isDeletingSession = false) }
                _effects.tryEmit(
                    RecordingDebugUiEffect.ShowActionError(
                        titleRes = R.string.feedback_delete_error_title,
                        messageRes = R.string.session_delete_failed,
                    ),
                )
            }
        }
    }

    private fun requestDeleteAllSessions() {
        val current = _uiState.value
        if (current.isDeletingAllSessions || current.deleteAllDialogState != null) return
        var deletableCount = 0
        var activeSkippedCount = 0
        current.recordedSessions.forEach { summary ->
            val workActive = summary.pipeline?.state == "ENQUEUED" || summary.pipeline?.state == "RUNNING"
            when (SessionDeletionPolicy.evaluate(summary.session, workActive = workActive)) {
                SessionDeleteEligibility.Eligible -> deletableCount++
                is SessionDeleteEligibility.Blocked -> activeSkippedCount++
            }
        }
        if (deletableCount == 0) {
            val messageRes = if (activeSkippedCount > 0) {
                R.string.library_delete_all_all_active
            } else {
                R.string.library_delete_all_empty
            }
            _effects.tryEmit(RecordingDebugUiEffect.ShowSnackbar(messageRes))
            return
        }
        _uiState.update {
            it.copy(
                actionSheetSessionId = null,
                deleteAllDialogState = DeleteAllConfirmState(
                    deletableCount = deletableCount,
                    activeSkippedCount = activeSkippedCount,
                ),
            )
        }
    }

    private fun confirmDeleteAllSessions() {
        val current = _uiState.value
        if (current.deleteAllDialogState == null || current.isDeletingAllSessions) return
        _uiState.update { it.copy(isDeletingAllSessions = true) }
        deleteAllJob = viewModelScope.launch {
            try {
                val result = dataSource.deleteAllDeletableSessions()
                ensureActive()
                result.fold(
                    onSuccess = { outcome ->
                        _uiState.update {
                            it.copy(
                                isDeletingAllSessions = false,
                                deleteAllDialogState = null,
                                actionSheetSessionId = null,
                            )
                        }
                        _effects.tryEmit(RecordingDebugUiEffect.AllSessionsDeleted(outcome))
                        refreshRecordedSessions()
                    },
                    onFailure = {
                        _uiState.update {
                            it.copy(
                                isDeletingAllSessions = false,
                                deleteAllDialogState = null,
                            )
                        }
                        _effects.tryEmit(
                            RecordingDebugUiEffect.ShowActionError(
                                titleRes = R.string.feedback_delete_all_error_title,
                                messageRes = R.string.library_delete_all_failed,
                            ),
                        )
                        refreshRecordedSessions()
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                _uiState.update {
                    it.copy(
                        isDeletingAllSessions = false,
                        deleteAllDialogState = null,
                    )
                }
                _effects.tryEmit(
                    RecordingDebugUiEffect.ShowActionError(
                        titleRes = R.string.feedback_delete_all_error_title,
                        messageRes = R.string.library_delete_all_failed,
                    ),
                )
                refreshRecordedSessions()
            }
        }
    }

    /** Polls a few times so WorkInfo progress and the note version count become visible on the card. */
    private fun requestPipelineRefresh() {
        pipelineRefreshJob?.cancel()
        pipelineRefreshJob = viewModelScope.launch {
            repeat(6) {
                refreshRecordedSessions()
                kotlinx.coroutines.delay(2_000)
            }
        }
    }

    private fun onStartClicked() {
        if (_uiState.value.isSessionActive) return
        _effects.tryEmit(RecordingDebugUiEffect.RequestPermissionsAndStart)
    }

    /**
     * Called by the screen once RECORD_AUDIO (+ POST_NOTIFICATIONS on API 33+) are granted.
     * The default title is "scene label + yyyy-MM-dd HH:mm" at start time.
     */
    fun startWithPermissions(activity: ComponentActivity) {
        val state = _uiState.value
        if (state.isSessionActive) return
        val started = dataSource.startRecording(
            activity,
            RecordingCaptureConfig(
                title = RecordingDebugReducer.defaultTitle(state.selectedScene.name, clock()),
                scenePresetId = state.selectedScene.id,
                channelMode = state.selectedChannelMode,
            ),
        )
        if (!started) {
            refreshReliability()
            _effects.tryEmit(RecordingDebugUiEffect.ShowToast(R.string.recording_toast_start_failed))
        }
    }

    /** Called by the screen when the user taps "resume" (the controller needs the foreground Activity). */
    fun resumeWith(activity: ComponentActivity) = dataSource.resumeRecording(activity)

    private fun refreshReliability() {
        _uiState.update { RecordingDebugReducer.setReliability(it, runCatching { dataSource.checkReliability() }.getOrNull()) }
    }

    private fun openBatterySettings() {
        // Always route through the Activity Result API so returning from system settings refreshes UI.
        _effects.tryEmit(RecordingDebugUiEffect.OpenBatteryOptimizationSettings)
    }

    private fun refreshRecordedSessions() {
        // Disk scan of chunks/*.m4a can be slow on long sessions; keep it off the main thread.
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val sessions = withContext(ioDispatcher) {
                dataSource.sessions.firstOrNull()
            } ?: return@launch
            val enriched = enrichSessions(sessions)
            _uiState.update { RecordingDebugReducer.setRecordedSessions(it, enriched) }
            notifyPipelineErrors(enriched)
        }
    }

    private fun notifyPipelineErrors(enriched: List<RecordedSessionSummary>) {
        enriched.forEach { summary ->
            val sessionId = summary.session.id
            val pipeline = summary.pipeline
            val currentState = pipeline?.state
            val previousState = previousPipelineStates[sessionId]
            val error = pipeline?.error?.takeIf(String::isNotBlank)

            if (currentState == "ENQUEUED" || currentState == "RUNNING" || currentState == "SUCCEEDED") {
                shownPipelineErrors.remove(sessionId)
                if (currentState == "SUCCEEDED") {
                    watchedPipelineSessions.remove(sessionId)
                }
            }

            val transitionedToFailed = previousState != null && previousState != "FAILED" && currentState == "FAILED"
            val watchedFailed = sessionId in watchedPipelineSessions && currentState == "FAILED"

            if ((watchedFailed || transitionedToFailed) && error != null && shownPipelineErrors[sessionId] != error) {
                shownPipelineErrors[sessionId] = error
                watchedPipelineSessions.remove(sessionId)
                _effects.tryEmit(RecordingDebugUiEffect.ShowPipelineError(error))
            }

            previousPipelineStates[sessionId] = currentState
        }
    }

    private suspend fun enrichSessions(sessions: List<RecordingSession>): List<RecordedSessionSummary> {
        val summaries = withContext(ioDispatcher) {
            RecordedChunkScanner.summarize(sessions, dataSource::chunksDirOf)
        }
        return summaries.map { summary ->
            val (noteCount, pipeline) = runCatching { dataSource.pipelineCardState(summary.session.id) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(0 to null)
            summary.copy(noteCount = noteCount, pipeline = pipeline)
        }
    }

}

/** Manual `ViewModelProvider.Factory`; no Hilt/Dagger. */
class RecordingDebugViewModelFactory(
    private val dataSource: RecordingDebugDataSource,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val preFlightGate: com.audframe.app.feature.billing.PreFlightGate = com.audframe.app.feature.billing.PreFlightGate.PassThrough,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = RecordingDebugViewModel(dataSource, clock, preFlightGate) as T
}
