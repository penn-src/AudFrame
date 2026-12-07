package com.audframe.app.feature.capture

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.audframe.app.R
import com.audframe.app.di.AppContainer
import com.audframe.core.data.db.BuiltInScenePresets
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.domain.model.MediaAnchor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class RecordingAnchorViewModel(private val container: AppContainer) : ViewModel() {
    private val _uiState = MutableStateFlow(RecordingAnchorUiState())
    val uiState: StateFlow<RecordingAnchorUiState> = _uiState.asStateFlow()
    private val _effects = MutableSharedFlow<RecordingAnchorUiEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<RecordingAnchorUiEffect> = _effects.asSharedFlow()

    private var observedTarget: Target? = null
    private var anchorsJob: Job? = null
    private var tagsJob: Job? = null

    fun onEvent(event: RecordingAnchorUiEvent) {
        when (event) {
            is RecordingAnchorUiEvent.ObserveTarget -> observeTarget(event.sessionId, event.scenePresetId)
            is RecordingAnchorUiEvent.BookmarkAt -> launchSave {
                container.recordingAnchorRepository.createBookmarkAnchor(event.sessionId, event.offsetMs)
            }
            is RecordingAnchorUiEvent.PhotoCaptured -> savePhoto(event)
            is RecordingAnchorUiEvent.ApplyQuickTag -> {
                val anchor = _uiState.value.anchors.firstOrNull { it.id == event.anchorId }
                    ?: _uiState.value.bannerAnchor?.takeIf { it.id == event.anchorId }
                if (anchor != null) updateAnnotation(anchor.id, event.tag, anchor.userNote)
            }
            is RecordingAnchorUiEvent.SaveAnnotation -> updateAnnotation(event.anchorId, event.tag, event.userNote)
            is RecordingAnchorUiEvent.Undo -> undo(event.anchorId)
            RecordingAnchorUiEvent.DismissBanner -> _uiState.update { it.copy(bannerAnchor = null) }
        }
    }

    private fun observeTarget(sessionId: String?, scenePresetId: String?) {
        val target = Target(sessionId, scenePresetId)
        if (target == observedTarget) return
        observedTarget = target
        anchorsJob?.cancel()
        tagsJob?.cancel()
        _uiState.update { it.copy(anchors = emptyList(), quickTags = emptyList(), bannerAnchor = null) }
        if (sessionId != null) {
            anchorsJob = viewModelScope.launch {
                container.recordingAnchorRepository.observeAnchors(sessionId).collect { anchors ->
                    _uiState.update { it.copy(anchors = anchors) }
                }
            }
        }
        if (scenePresetId != null) {
            tagsJob = viewModelScope.launch {
                container.database.scenePresetDao().observeById(scenePresetId).collect { entity ->
                    val tags = entity?.toDomain()?.quickTags
                        ?: BuiltInScenePresets.all.firstOrNull { it.id == scenePresetId }?.quickTags.orEmpty()
                    _uiState.update { it.copy(quickTags = tags) }
                }
            }
        }
    }

    private fun launchSave(save: suspend () -> MediaAnchor) {
        viewModelScope.launch {
            try {
                present(save())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _effects.tryEmit(RecordingAnchorUiEffect.ShowMessage(R.string.capture_toast_save_failed))
            }
        }
    }

    private fun savePhoto(event: RecordingAnchorUiEvent.PhotoCaptured) {
        viewModelScope.launch {
            var stored: StoredPhotoFiles? = null
            try {
                stored = container.photoFileStore.saveCapturedJpeg(
                    event.sessionId,
                    event.offsetMs,
                    event.jpegBytes,
                    event.rotationDegrees,
                )
                val anchor = container.recordingAnchorRepository.savePhotoAnchor(
                    event.sessionId,
                    event.offsetMs,
                    stored.photoRelativePath,
                )
                present(anchor)
            } catch (cancelled: CancellationException) {
                stored?.let { photo ->
                    withContext(NonCancellable) {
                        container.photoFileStore.deletePhotoFiles(event.sessionId, photo.photoRelativePath)
                    }
                }
                throw cancelled
            } catch (_: Exception) {
                stored?.let { container.photoFileStore.deletePhotoFiles(event.sessionId, it.photoRelativePath) }
                _effects.tryEmit(RecordingAnchorUiEffect.ShowMessage(R.string.capture_toast_save_failed))
            }
        }
    }

    private fun updateAnnotation(anchorId: String, tag: String?, userNote: String?) {
        viewModelScope.launch {
            try {
                val updated = container.recordingAnchorRepository.updateAnchorAnnotation(anchorId, tag, userNote)
                if (updated != null) present(updated)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _effects.tryEmit(RecordingAnchorUiEffect.ShowMessage(R.string.capture_toast_save_failed))
            }
        }
    }

    private fun undo(anchorId: String) {
        viewModelScope.launch {
            try {
                if (!container.recordingAnchorRepository.undoAnchor(anchorId)) {
                    _effects.tryEmit(RecordingAnchorUiEffect.ShowMessage(R.string.capture_toast_undo_failed))
                }
                _uiState.update { state ->
                    if (state.bannerAnchor?.id == anchorId) state.copy(bannerAnchor = null) else state
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _effects.tryEmit(RecordingAnchorUiEffect.ShowMessage(R.string.capture_toast_undo_failed))
            }
        }
    }

    private fun present(anchor: MediaAnchor) {
        _uiState.update { it.copy(bannerAnchor = anchor, bannerToken = it.bannerToken + 1L) }
    }

    private data class Target(val sessionId: String?, val scenePresetId: String?)
}

class RecordingAnchorViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = RecordingAnchorViewModel(container) as T
}
