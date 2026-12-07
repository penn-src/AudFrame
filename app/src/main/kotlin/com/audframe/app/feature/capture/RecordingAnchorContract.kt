package com.audframe.app.feature.capture

import androidx.annotation.StringRes
import com.audframe.core.domain.model.MediaAnchor

data class RecordingAnchorUiState(
    val anchors: List<MediaAnchor> = emptyList(),
    val quickTags: List<String> = emptyList(),
    val bannerAnchor: MediaAnchor? = null,
    val bannerToken: Long = 0L,
)

sealed interface RecordingAnchorUiEvent {
    data class ObserveTarget(val sessionId: String?, val scenePresetId: String?) : RecordingAnchorUiEvent
    data class BookmarkAt(val sessionId: String, val offsetMs: Long) : RecordingAnchorUiEvent
    data class PhotoCaptured(
        val sessionId: String,
        val offsetMs: Long,
        val jpegBytes: ByteArray,
        val rotationDegrees: Int = 0,
    ) : RecordingAnchorUiEvent
    data class ApplyQuickTag(val anchorId: String, val tag: String) : RecordingAnchorUiEvent
    data class SaveAnnotation(val anchorId: String, val tag: String?, val userNote: String?) : RecordingAnchorUiEvent
    data class Undo(val anchorId: String) : RecordingAnchorUiEvent
    data object DismissBanner : RecordingAnchorUiEvent
}

sealed interface RecordingAnchorUiEffect {
    data class ShowMessage(@StringRes val messageRes: Int) : RecordingAnchorUiEffect
}
