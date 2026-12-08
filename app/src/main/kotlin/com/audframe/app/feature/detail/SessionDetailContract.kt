package com.audframe.app.feature.detail

import androidx.annotation.StringRes
import com.audframe.app.feature.export.ExportDirectorySink
import com.audframe.app.feature.export.ExportOutcome
import com.audframe.app.feature.export.ZipExportOutcome
import com.audframe.app.feature.storage.ArchiveAudioOutcome
import com.audframe.app.feature.storage.ArchiveConfirmationState
import com.audframe.app.feature.storage.SessionAudioInspection
import com.audframe.core.domain.markdown.NoteBlock
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.QaMessage
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.storage.ArchiveBlockReason
import com.audframe.core.domain.timeline.TimelineEntry
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Segmented-capsule tabs of the detail screen (SPEC 6.2). */
enum class SessionDetailTab { NOTE, TRANSCRIPT, PHOTOS, QA }

/** Reuses the library card's WorkInfo projection so the note tab shows live regeneration progress. */
typealias PipelineCardSnapshot = com.audframe.app.feature.recording.PipelineCardState

data class SessionDetailUiState(
    val session: RecordingSession? = null,
    val notes: List<NoteDocument> = emptyList(),
    val activeNote: NoteDocument? = null,
    val parsedNoteBlocks: List<NoteBlock> = emptyList(),
    val timelineEntries: List<TimelineEntry> = emptyList(),
    val segments: List<TranscriptSegment> = emptyList(),
    val photoAnchors: List<MediaAnchor> = emptyList(),
    val scenePresets: List<ScenePreset> = emptyList(),
    val selectedTab: SessionDetailTab = SessionDetailTab.NOTE,
    val analyzingPhotoIds: Set<String> = emptySet(),
    val viewerAnchorId: String? = null,
    val editingSegment: TranscriptSegment? = null,
    val showRegenerateDialog: Boolean = false,
    val pipelineState: PipelineCardSnapshot? = null,
    val autoScrollTranscript: Boolean = true,
    val activeSegmentIndex: Int = -1,
    val activeTimelineIndex: Int = -1,
    val insertPhotoOffsetMs: Long = 0L,
    val insertPhotoDialogVisible: Boolean = false,
    val qaMessages: List<QaMessage> = emptyList(),
    val qaInput: String = "",
    val isAskingQa: Boolean = false,
    val showExportDialog: Boolean = false,
    val exportIncludeTranscript: Boolean = true,
    val isExporting: Boolean = false,
    val exportPickerRequestId: String? = null,
    val isInspectingArchive: Boolean = false,
    val archiveConfirm: ArchiveConfirmationState? = null,
    val isArchivingAudio: Boolean = false,
) {
    val isLoading: Boolean get() = session == null
}

sealed interface SessionDetailUiEvent {
    data class SelectTab(val tab: SessionDetailTab) : SessionDetailUiEvent
    data class SwitchNote(val noteId: String) : SessionDetailUiEvent
    data object OpenRegenerateDialog : SessionDetailUiEvent
    data object DismissRegenerateDialog : SessionDetailUiEvent
    data class ConfirmRegenerate(val presetId: String) : SessionDetailUiEvent
    data object StartGenerateFirstNote : SessionDetailUiEvent
    data class SeekToCitation(val targetMs: Long) : SessionDetailUiEvent
    data class SeekToPhoto(val anchor: MediaAnchor) : SessionDetailUiEvent
    data class StartEditSegment(val segment: TranscriptSegment) : SessionDetailUiEvent
    data object CancelEditSegment : SessionDetailUiEvent
    data class SaveSegmentEdit(val newText: String) : SessionDetailUiEvent
    data class OpenPhotoViewer(val anchorId: String) : SessionDetailUiEvent
    data object ClosePhotoViewer : SessionDetailUiEvent
    data class AnalyzePhoto(val anchorId: String) : SessionDetailUiEvent
    data object OpenInsertPhotoDialog : SessionDetailUiEvent
    data object DismissInsertPhotoDialog : SessionDetailUiEvent
    data class AdjustInsertPhotoOffset(val offsetMs: Long) : SessionDetailUiEvent
    /** Gallery bytes have been picked; the VM inserts at [offsetMs]. */
    data class InsertPhotoBytes(val jpegBytes: ByteArray, val offsetMs: Long) : SessionDetailUiEvent {
        // ByteArray identity semantics would make data class equals() misleading; compare by payload.
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }
    data class SetAutoScroll(val enabled: Boolean) : SessionDetailUiEvent
    data class UpdateQaInput(val text: String) : SessionDetailUiEvent
    data object SubmitQaQuestion : SessionDetailUiEvent
    data class SelectQaQuickPrompt(val prompt: String) : SessionDetailUiEvent
    data object NavigateBack : SessionDetailUiEvent
    data object OpenExportDialog : SessionDetailUiEvent
    data object DismissExportDialog : SessionDetailUiEvent
    data class SetExportIncludeTranscript(val include: Boolean) : SessionDetailUiEvent
    data object PickExportDirectory : SessionDetailUiEvent
    data class ExportDirectoryPicked(val requestId: String, val sink: ExportDirectorySink?) : SessionDetailUiEvent
    data object ExportZip : SessionDetailUiEvent
    data object RequestArchiveAudio : SessionDetailUiEvent
    data object DismissArchiveDialog : SessionDetailUiEvent
    data object ConfirmArchiveAudio : SessionDetailUiEvent
    data object CancelPipeline : SessionDetailUiEvent
}

sealed interface SessionDetailUiEffect {
    data class ShowMessage(@StringRes val messageRes: Int, val detail: String? = null) : SessionDetailUiEffect
    data object NavigateBack : SessionDetailUiEffect
    data class OpenExportDirectoryPicker(val requestId: String) : SessionDetailUiEffect
    data class ExportSucceeded(
        val sessionId: String,
        val folderName: String,
        val assetCount: Int,
        val missingAssetCount: Int,
        val zipFile: File? = null,
    ) : SessionDetailUiEffect
    data class ArchiveBlocked(val reason: ArchiveBlockReason) : SessionDetailUiEffect
    data class ArchiveSucceeded(val freedSizeFormatted: String) : SessionDetailUiEffect
}

/** Abstraction over [com.audframe.app.playback.SessionPlaybackController] for testability. */
interface SessionDetailSeekController {
    suspend fun seekToCitation(sessionId: String, targetMs: Long)
    suspend fun seekToPhotoAnchor(sessionId: String, photoOffsetMs: Long)
    fun setAutoScrollTranscript(enabled: Boolean)
}

/** Data facade consumed by the ViewModel; implemented by [SessionDetailRepository] in production. */
interface SessionDetailDataSource {
    fun observeDetail(sessionId: String): Flow<SessionDetailSnapshot?>
    suspend fun switchActiveNote(sessionId: String, noteId: String)
    fun regenerateSummary(sessionId: String, presetId: String)
    /** Runs Stage 1→3; used only when no transcript exists yet (never re-bills completed nodes). */
    suspend fun runFullPipeline(sessionId: String, presetId: String)
    suspend fun updateTranscriptSegmentText(segmentId: String, newText: String)
    suspend fun insertPhotoFromBytes(sessionId: String, offsetMs: Long, jpegBytes: ByteArray, rotationDegrees: Int = 0): MediaAnchor
    suspend fun analyzeSinglePhoto(sessionId: String, anchorId: String): Result<MediaAnchor>
    val pipelineState: Flow<PipelineCardSnapshot?>
    fun observeQaHistory(sessionId: String): Flow<List<QaMessage>>
    suspend fun askQuestion(sessionIds: List<String>, question: String): Result<QaMessage>
    suspend fun exportToDirectory(sessionId: String, includeTranscript: Boolean, sink: ExportDirectorySink): Result<ExportOutcome>
    suspend fun exportToZip(sessionId: String, includeTranscript: Boolean): Result<ZipExportOutcome>
    suspend fun inspectArchiveAudio(sessionId: String): Result<SessionAudioInspection>
    suspend fun archiveSessionAudio(sessionId: String): Result<ArchiveAudioOutcome>
    fun cancelPipeline(sessionId: String) = Unit
    suspend fun restoreStatusAfterPipelineCancel(sessionId: String) = Unit
}
