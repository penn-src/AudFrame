package com.audframe.app.feature.recording

import androidx.annotation.StringRes
import com.audframe.app.R
import com.audframe.app.feature.export.ExportDirectorySink
import com.audframe.app.feature.storage.ArchiveConfirmationState
import com.audframe.app.feature.storage.DeleteAllSessionsOutcome
import com.audframe.app.recording.CrashRecoveryReport
import com.audframe.app.recording.RecordingLiveState
import com.audframe.app.recording.RecordingReliabilityReport
import com.audframe.app.recording.RecordingStatus
import com.audframe.core.data.db.BuiltInScenePresets
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.storage.ArchiveBlockReason
import com.audframe.core.domain.storage.SessionDeleteBlockReason
import java.io.File

/** Built-in fallback used only until Room emits its seeded scene list. */
enum class SceneOption(val presetId: String, @StringRes val labelRes: Int, @StringRes val hintRes: Int, val recommendedChannelMode: ChannelMode) {
    TUTORING("tutoring", R.string.scene_tutoring, R.string.scene_hint_tutoring, ChannelMode.STEREO_ENERGY_DIARIZATION),
    LECTURE("lecture", R.string.scene_lecture, R.string.scene_hint_lecture, ChannelMode.MONO),
    MEETING("meeting", R.string.scene_meeting, R.string.scene_hint_meeting, ChannelMode.MONO),
    INTERVIEW("interview", R.string.scene_interview, R.string.scene_hint_interview, ChannelMode.STEREO_ENERGY_DIARIZATION);
    companion object { val DEFAULT = TUTORING }
}
data class WaveformSample(val left: Float, val right: Float)
/** Per-session AI pipeline status for the library card; `null` when no work exists. */
data class PipelineCardState(
    val state: String,
    val stageLabelRes: Int?,
    val completed: Int,
    val total: Int,
    val error: String?,
)

data class RecordedSessionSummary(
    val session: RecordingSession,
    val chunkFileNames: List<String>,
    val totalChunkBytes: Long,
    val noteCount: Int = 0,
    val pipeline: PipelineCardState? = null,
)

data class RenameSessionDialogState(
    val sessionId: String,
    val currentTitle: String,
    val input: String,
    val isSaving: Boolean = false,
    val showBlankError: Boolean = false,
)

data class LibraryExportDialogState(
    val sessionId: String,
    val includeTranscript: Boolean = false,
    val isExporting: Boolean = false,
    val pickerRequestId: String? = null,
)

data class DeleteSessionConfirmState(
    val sessionId: String,
    val sessionTitle: String,
)

data class DeleteAllConfirmState(
    val deletableCount: Int,
    val activeSkippedCount: Int,
)

data class RecordingDebugUiState(
    val scenes: List<ScenePreset> = BuiltInScenePresets.all,
    val selectedSceneId: String = "tutoring",
    val selectedChannelMode: ChannelMode = ChannelMode.STEREO_ENERGY_DIARIZATION,
    val live: RecordingLiveState = RecordingLiveState(),
    val waveform: List<WaveformSample> = emptyList(),
    val recoveryBannerVisible: Boolean = false,
    val recoveryReport: CrashRecoveryReport? = null,
    val reliability: RecordingReliabilityReport? = null,
    val recordedSessions: List<RecordedSessionSummary> = emptyList(),
    val actionSheetSessionId: String? = null,
    val renameDialog: RenameSessionDialogState? = null,
    val libraryExportDialog: LibraryExportDialogState? = null,
    val isInspectingArchive: Boolean = false,
    val archiveConfirm: ArchiveConfirmationState? = null,
    val isArchivingAudio: Boolean = false,
    val isInspectingDelete: Boolean = false,
    val deleteConfirm: DeleteSessionConfirmState? = null,
    val isDeletingSession: Boolean = false,
    val deleteAllDialogState: DeleteAllConfirmState? = null,
    val isDeletingAllSessions: Boolean = false,
) {
    val selectedScene: ScenePreset get() = scenes.firstOrNull { it.id == selectedSceneId } ?: scenes.first()
    val isSessionActive: Boolean get() = live.status.isActive
    val isRecording: Boolean get() = live.status == RecordingStatus.RECORDING
    val isPaused: Boolean get() = live.status == RecordingStatus.PAUSED
    val isStereo: Boolean get() = selectedChannelMode != ChannelMode.MONO
    val actionSheetSummary: RecordedSessionSummary?
        get() = actionSheetSessionId?.let { id -> recordedSessions.firstOrNull { it.session.id == id } }
}
sealed interface RecordingDebugUiEvent {
    data class SelectScene(val sceneId: String) : RecordingDebugUiEvent
    data class SelectChannelMode(val mode: ChannelMode) : RecordingDebugUiEvent
    data object StartClicked : RecordingDebugUiEvent
    data object PauseClicked : RecordingDebugUiEvent
    data object ResumeClicked : RecordingDebugUiEvent
    data object StopClicked : RecordingDebugUiEvent
    data object DismissRecoveryBanner : RecordingDebugUiEvent
    data object RefreshReliability : RecordingDebugUiEvent
    data object OpenAppPermissionSettings : RecordingDebugUiEvent
    data object OpenBatterySettings : RecordingDebugUiEvent
    data object RefreshRecordedSessions : RecordingDebugUiEvent
    data class RunPipeline(val sessionId: String) : RecordingDebugUiEvent
    data class RegenerateSummaryWithLecture(val sessionId: String) : RecordingDebugUiEvent
    data class CancelPipeline(val sessionId: String) : RecordingDebugUiEvent
    data class OpenSessionActions(val sessionId: String) : RecordingDebugUiEvent
    data object DismissSessionActions : RecordingDebugUiEvent
    data class OpenLibraryExport(val sessionId: String) : RecordingDebugUiEvent
    data object DismissLibraryExport : RecordingDebugUiEvent
    data class SetLibraryExportIncludeTranscript(val include: Boolean) : RecordingDebugUiEvent
    data object PickLibraryExportDirectory : RecordingDebugUiEvent
    data class LibraryExportDirectoryPicked(val requestId: String, val sink: ExportDirectorySink?) : RecordingDebugUiEvent
    data object ExportLibraryZip : RecordingDebugUiEvent
    data class OpenRenameDialog(val sessionId: String) : RecordingDebugUiEvent
    data class UpdateRenameInput(val text: String) : RecordingDebugUiEvent
    data object DismissRenameDialog : RecordingDebugUiEvent
    data object ConfirmRenameSession : RecordingDebugUiEvent
    data class RequestArchiveSessionAudio(val sessionId: String) : RecordingDebugUiEvent
    data object DismissArchiveDialog : RecordingDebugUiEvent
    data object ConfirmArchiveSessionAudio : RecordingDebugUiEvent
    data class RequestDeleteSession(val sessionId: String) : RecordingDebugUiEvent
    data object DismissDeleteDialog : RecordingDebugUiEvent
    data object ConfirmDeleteSession : RecordingDebugUiEvent
    data object RequestDeleteAllSessions : RecordingDebugUiEvent
    data object DismissDeleteAllDialog : RecordingDebugUiEvent
    data object ConfirmDeleteAllSessions : RecordingDebugUiEvent
}
sealed interface RecordingDebugUiEffect {
    data object RequestPermissionsAndStart : RecordingDebugUiEffect
    data object OpenBatteryOptimizationSettings : RecordingDebugUiEffect
    data object OpenAppPermissionSettings : RecordingDebugUiEffect
    data class ShowToast(@StringRes val messageRes: Int) : RecordingDebugUiEffect
    data class ShowPipelineError(val message: String) : RecordingDebugUiEffect
    data class ShowSnackbar(@StringRes val messageRes: Int, val arg: String? = null) : RecordingDebugUiEffect
    data class ShowActionError(@StringRes val titleRes: Int, @StringRes val messageRes: Int) : RecordingDebugUiEffect
    data class OpenLibraryExportDirectoryPicker(val requestId: String) : RecordingDebugUiEffect
    data class LibraryExportSucceeded(
        val sessionId: String,
        val folderName: String,
        val assetCount: Int,
        val missingAssetCount: Int,
        val zipFile: File? = null,
    ) : RecordingDebugUiEffect
    data class ArchiveBlocked(val reason: ArchiveBlockReason) : RecordingDebugUiEffect
    data class ArchiveSucceeded(val freedSizeFormatted: String) : RecordingDebugUiEffect
    data class DeleteBlocked(val reason: SessionDeleteBlockReason) : RecordingDebugUiEffect
    data class SessionDeleted(val sessionId: String, val sessionTitle: String) : RecordingDebugUiEffect
    data class AllSessionsDeleted(val outcome: DeleteAllSessionsOutcome) : RecordingDebugUiEffect
}
