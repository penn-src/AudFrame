package com.audframe.app.feature.importing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.audframe.app.R
import com.audframe.app.di.AppContainer
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.timeline.ExifTimelineAligner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

interface ImportSessionDataSource {
    val scenes: Flow<List<ScenePreset>>
    suspend fun stageAudio(uriString: String, onProgress: (ImportAudioProgress) -> Unit): AudioImportResult
    suspend fun stagePhotos(
        stagedAudio: StagedAudioImport,
        photoUris: List<String>,
        audioEndEpochMsOverride: Long?,
    ): List<StagedImportPhoto>

    fun realignPhotosWithWindow(
        stagedAudio: StagedAudioImport,
        photos: List<StagedImportPhoto>,
        audioEndEpochMsOverride: Long?,
    ): List<StagedImportPhoto>

    suspend fun commitImport(
        stagedAudio: StagedAudioImport,
        title: String,
        scenePresetId: String,
        photos: List<StagedImportPhoto>,
    ): Result<CommittedImportSession>

    suspend fun discardStagedImport(stagedAudio: StagedAudioImport?)
    suspend fun removeStagedPhotoFiles(photo: StagedImportPhoto)
}

class DefaultImportSessionDataSource(
    private val container: AppContainer,
) : ImportSessionDataSource {
    override val scenes: Flow<List<ScenePreset>>
        get() = container.scenePresetRepository.observeAll()

    override suspend fun stageAudio(
        uriString: String,
        onProgress: (ImportAudioProgress) -> Unit,
    ): AudioImportResult = container.importSessionUseCase.stageAudio(uriString, onProgress)

    override suspend fun stagePhotos(
        stagedAudio: StagedAudioImport,
        photoUris: List<String>,
        audioEndEpochMsOverride: Long?,
    ): List<StagedImportPhoto> =
        container.importSessionUseCase.stagePhotos(stagedAudio, photoUris, audioEndEpochMsOverride)

    override fun realignPhotosWithWindow(
        stagedAudio: StagedAudioImport,
        photos: List<StagedImportPhoto>,
        audioEndEpochMsOverride: Long?,
    ): List<StagedImportPhoto> =
        container.importSessionUseCase.realignPhotosWithWindow(stagedAudio, photos, audioEndEpochMsOverride)

    override suspend fun commitImport(
        stagedAudio: StagedAudioImport,
        title: String,
        scenePresetId: String,
        photos: List<StagedImportPhoto>,
    ): Result<CommittedImportSession> =
        container.importSessionUseCase.commitImport(stagedAudio, title, scenePresetId, photos)

    override suspend fun discardStagedImport(stagedAudio: StagedAudioImport?) =
        container.importSessionUseCase.discardStagedImport(stagedAudio)

    override suspend fun removeStagedPhotoFiles(photo: StagedImportPhoto) =
        container.importSessionUseCase.removeStagedPhotoFiles(photo)
}

class ImportSessionViewModel(
    private val dataSource: ImportSessionDataSource,
    externalScope: CoroutineScope? = null,
) : ViewModel() {

    private val scope: CoroutineScope = externalScope ?: viewModelScope

    private val _uiState = MutableStateFlow(ImportSessionUiState())
    val uiState: StateFlow<ImportSessionUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<ImportSessionUiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<ImportSessionUiEffect> = _effects.asSharedFlow()

    private var audioJob: Job? = null
    private var photoJob: Job? = null
    private var commitJob: Job? = null

    init {
        scope.launch {
            dataSource.scenes.collect { scenes ->
                if (scenes.isNotEmpty()) {
                    _uiState.update { state ->
                        val selected = if (scenes.any { it.id == state.selectedSceneId }) {
                            state.selectedSceneId
                        } else {
                            scenes.first().id
                        }
                        state.copy(scenes = scenes, selectedSceneId = selected)
                    }
                }
            }
        }
    }

    fun onEvent(event: ImportSessionUiEvent) {
        when (event) {
            ImportSessionUiEvent.OpenSheet -> {
                _uiState.update { it.copy(isVisible = true, errorMessageRes = null, errorDetail = null) }
            }

            ImportSessionUiEvent.PickAudioClicked -> {
                if (_uiState.value.isDecodingAudio || _uiState.value.isCommitting) return
                _effects.tryEmit(ImportSessionUiEffect.LaunchAudioPicker)
            }

            ImportSessionUiEvent.PickPhotosClicked -> {
                if (_uiState.value.stagedAudio == null || _uiState.value.isCommitting) return
                _effects.tryEmit(ImportSessionUiEffect.LaunchPhotoPicker)
            }

            is ImportSessionUiEvent.AudioPicked -> handleAudioPicked(event.uriString)
            is ImportSessionUiEvent.PhotosPicked -> handlePhotosPicked(event.uriStrings)

            is ImportSessionUiEvent.UpdateTitle -> {
                _uiState.update { it.copy(title = event.title) }
            }

            is ImportSessionUiEvent.SelectScene -> {
                _uiState.update { it.copy(selectedSceneId = event.sceneId) }
            }

            is ImportSessionUiEvent.UpdatePhotoOffset -> {
                val durationMs = _uiState.value.stagedAudio?.totalDurationMs ?: 0L
                val clamped = ExifTimelineAligner.clampManualOffset(event.offsetMs, durationMs)
                _uiState.update { state ->
                    state.copy(
                        photos = state.photos.map { photo ->
                            if (photo.id == event.photoId) {
                                photo.copy(offsetMs = clamped, manuallyAdjusted = true)
                            } else {
                                photo
                            }
                        },
                    )
                }
            }

            is ImportSessionUiEvent.RemovePhoto -> {
                val removed = _uiState.value.photos.firstOrNull { it.id == event.photoId }
                _uiState.update { state ->
                    state.copy(photos = state.photos.filterNot { it.id == event.photoId })
                }
                if (removed != null) {
                    scope.launch(Dispatchers.IO) { dataSource.removeStagedPhotoFiles(removed) }
                }
            }

            ImportSessionUiEvent.ResetPhotosExifAlignment -> {
                val state = _uiState.value
                val staged = state.stagedAudio ?: return
                val resetList = state.photos.map { it.copy(manuallyAdjusted = false) }
                val aligned = dataSource.realignPhotosWithWindow(staged, resetList, state.customAudioEndEpochMs)
                _uiState.update { it.copy(photos = aligned) }
            }

            ImportSessionUiEvent.ConfirmImport -> handleConfirmImport()
            ImportSessionUiEvent.Dismiss -> handleDismiss()
        }
    }

    private fun handleAudioPicked(uriString: String?) {
        if (uriString.isNullOrBlank()) return
        audioJob?.cancel()
        photoJob?.cancel()
        val previousStaged = _uiState.value.stagedAudio

        audioJob = scope.launch {
            if (previousStaged != null) {
                dataSource.discardStagedImport(previousStaged)
            }
            _uiState.update {
                it.copy(
                    isVisible = true,
                    isDecodingAudio = true,
                    audioProgress = ImportAudioProgress(0f, 0L, 0),
                    stagedAudio = null,
                    photos = emptyList(),
                    errorMessageRes = null,
                    errorDetail = null,
                    customAudioEndEpochMs = null,
                )
            }

            when (val result = dataSource.stageAudio(uriString) { progress ->
                _uiState.update { current ->
                    if (current.isDecodingAudio) current.copy(audioProgress = progress) else current
                }
            }) {
                is AudioImportResult.Success -> {
                    val staged = result.staged
                    _uiState.update {
                        it.copy(
                            isDecodingAudio = false,
                            audioProgress = ImportAudioProgress(1f, staged.totalDurationMs, staged.chunks.size),
                            stagedAudio = staged,
                            title = staged.sourceMetadata.defaultTitle("导入音频"),
                            customAudioEndEpochMs = staged.sourceMetadata.lastModifiedEpochMs,
                            errorMessageRes = null,
                            errorDetail = null,
                        )
                    }
                }

                is AudioImportResult.Failure -> {
                    val errRes = failureMessageRes(result.reason)
                    _uiState.update {
                        it.copy(
                            isDecodingAudio = false,
                            audioProgress = null,
                            stagedAudio = null,
                            errorMessageRes = errRes,
                            errorDetail = result.message,
                        )
                    }
                    _effects.tryEmit(ImportSessionUiEffect.ShowMessage(errRes, result.message))
                }
            }
        }
    }

    private fun handlePhotosPicked(uriStrings: List<String>) {
        if (uriStrings.isEmpty()) return
        val state = _uiState.value
        val staged = state.stagedAudio ?: return

        photoJob?.cancel()
        photoJob = scope.launch {
            _uiState.update { it.copy(isStagingPhotos = true, errorMessageRes = null, errorDetail = null) }
            try {
                val added = dataSource.stagePhotos(staged, uriStrings, _uiState.value.customAudioEndEpochMs)
                _uiState.update { current ->
                    // Guard against audio being re-picked while photos were staging.
                    if (current.stagedAudio?.sessionId == staged.sessionId) {
                        current.copy(isStagingPhotos = false, photos = current.photos + added)
                    } else {
                        current.copy(isStagingPhotos = false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isStagingPhotos = false,
                        errorMessageRes = R.string.import_error_photo_failed,
                        errorDetail = t.message,
                    )
                }
                _effects.tryEmit(ImportSessionUiEffect.ShowMessage(R.string.import_error_photo_failed, t.message))
            }
        }
    }

    private fun handleConfirmImport() {
        val state = _uiState.value
        val staged = state.stagedAudio ?: return
        if (!state.canConfirm) return

        commitJob = scope.launch {
            _uiState.update { it.copy(isCommitting = true, errorMessageRes = null, errorDetail = null) }
            val result = try {
                dataSource.commitImport(
                    stagedAudio = staged,
                    title = state.title,
                    scenePresetId = state.selectedSceneId,
                    photos = state.photos,
                )
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    _uiState.update { it.copy(isCommitting = false) }
                }
                throw e
            }

            result.fold(
                onSuccess = { committed ->
                    _uiState.update { current ->
                        ImportSessionUiState(
                            isVisible = false,
                            scenes = current.scenes,
                            selectedSceneId = current.selectedSceneId,
                        )
                    }
                    _effects.tryEmit(
                        ImportSessionUiEffect.ImportCompleted(
                            sessionId = committed.session.id,
                            title = committed.session.title,
                        ),
                    )
                },
                onFailure = { error ->
                    // Rollback inside commitImport deletes staged files/session dir; clear stagedAudio.
                    _uiState.update {
                        it.copy(
                            isCommitting = false,
                            stagedAudio = null,
                            photos = emptyList(),
                            errorMessageRes = R.string.import_error_commit_failed,
                            errorDetail = error.message,
                        )
                    }
                    _effects.tryEmit(ImportSessionUiEffect.ShowMessage(R.string.import_error_commit_failed, error.message))
                },
            )
        }
    }

    private fun handleDismiss() {
        audioJob?.cancel()
        photoJob?.cancel()
        commitJob?.cancel()
        val staged = _uiState.value.stagedAudio
        val scenes = _uiState.value.scenes
        val selectedScene = _uiState.value.selectedSceneId
        _uiState.value = ImportSessionUiState(
            isVisible = false,
            scenes = scenes,
            selectedSceneId = selectedScene,
        )
        if (staged != null) {
            scope.launch(NonCancellable) {
                dataSource.discardStagedImport(staged)
            }
        }
    }

    override fun onCleared() {
        val staged = _uiState.value.stagedAudio
        if (staged != null) {
            // Synchronous recursive cleanup of uncommitted temp directories when VM is cleared.
            runCatching { staged.stagingImportDir.deleteRecursively() }
        }
        super.onCleared()
    }

    private fun failureMessageRes(reason: ImportFailureReason): Int = when (reason) {
        ImportFailureReason.UNSUPPORTED_FORMAT -> R.string.import_error_unsupported_format
        ImportFailureReason.READ_FAILED -> R.string.import_error_read_failed
        ImportFailureReason.NO_AUDIO_FRAMES -> R.string.import_error_no_audio_frames
        ImportFailureReason.DECODE_FAILED,
        ImportFailureReason.ENCODE_FAILED,
        -> R.string.import_error_decode_failed
    }
}

/** Manual ViewModelProvider.Factory (no Hilt/Dagger, never constructed inside remember{}). */
class ImportSessionViewModelFactory(
    private val dataSource: ImportSessionDataSource,
) : ViewModelProvider.Factory {
    constructor(container: AppContainer) : this(DefaultImportSessionDataSource(container))

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = ImportSessionViewModel(dataSource) as T
}
