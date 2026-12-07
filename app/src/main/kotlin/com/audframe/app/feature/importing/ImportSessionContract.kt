package com.audframe.app.feature.importing

import androidx.annotation.StringRes
import com.audframe.core.data.db.BuiltInScenePresets
import com.audframe.core.domain.model.ScenePreset

data class ImportSessionUiState(
    val isVisible: Boolean = false,
    val isDecodingAudio: Boolean = false,
    val audioProgress: ImportAudioProgress? = null,
    val stagedAudio: StagedAudioImport? = null,
    val title: String = "",
    val selectedSceneId: String = "tutoring",
    val scenes: List<ScenePreset> = BuiltInScenePresets.all,
    val isStagingPhotos: Boolean = false,
    val photos: List<StagedImportPhoto> = emptyList(),
    val isCommitting: Boolean = false,
    @StringRes val errorMessageRes: Int? = null,
    val errorDetail: String? = null,
    val customAudioEndEpochMs: Long? = null,
) {
    val canConfirm: Boolean
        get() = stagedAudio != null && !isDecodingAudio && !isStagingPhotos && !isCommitting
}

sealed interface ImportSessionUiEvent {
    data object OpenSheet : ImportSessionUiEvent
    data object PickAudioClicked : ImportSessionUiEvent
    data object PickPhotosClicked : ImportSessionUiEvent
    data class AudioPicked(val uriString: String?) : ImportSessionUiEvent
    data class PhotosPicked(val uriStrings: List<String>) : ImportSessionUiEvent
    data class UpdateTitle(val title: String) : ImportSessionUiEvent
    data class SelectScene(val sceneId: String) : ImportSessionUiEvent
    data class UpdatePhotoOffset(val photoId: String, val offsetMs: Long) : ImportSessionUiEvent
    data class RemovePhoto(val photoId: String) : ImportSessionUiEvent
    data object ResetPhotosExifAlignment : ImportSessionUiEvent
    data object ConfirmImport : ImportSessionUiEvent
    data object Dismiss : ImportSessionUiEvent
}

sealed interface ImportSessionUiEffect {
    data object LaunchAudioPicker : ImportSessionUiEffect
    data object LaunchPhotoPicker : ImportSessionUiEffect
    data class ImportCompleted(val sessionId: String, val title: String) : ImportSessionUiEffect
    data class ShowMessage(@StringRes val messageRes: Int, val detail: String? = null) : ImportSessionUiEffect
}
