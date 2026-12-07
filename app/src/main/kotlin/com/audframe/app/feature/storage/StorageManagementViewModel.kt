package com.audframe.app.feature.storage

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.audframe.app.R
import com.audframe.core.domain.storage.ArchiveBlockReason
import com.audframe.core.domain.storage.ArchiveEligibility
import com.audframe.core.domain.storage.AudioArchivePolicy
import com.audframe.core.domain.storage.StorageOverview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

interface StorageManagementDataSource {
    suspend fun inspectOverview(): StorageOverview
    suspend fun inspectSession(sessionId: String): Result<SessionAudioInspection>
    suspend fun archiveSessionAudio(sessionId: String): Result<ArchiveAudioOutcome>
}

class DefaultStorageManagementDataSource(
    private val useCase: AudioArchiveUseCase,
) : StorageManagementDataSource {
    override suspend fun inspectOverview(): StorageOverview = useCase.inspectOverview()
    override suspend fun inspectSession(sessionId: String): Result<SessionAudioInspection> = useCase.inspectSession(sessionId)
    override suspend fun archiveSessionAudio(sessionId: String): Result<ArchiveAudioOutcome> = useCase.archiveSessionAudio(sessionId)
}

data class StorageManagementUiState(
    val overview: StorageOverview = StorageOverview(0L, 0, 0, emptyList()),
    val isLoading: Boolean = true,
    val isInspectingSessionId: String? = null,
    val pendingConfirmation: ArchiveConfirmationState? = null,
    val isArchiving: Boolean = false,
)

sealed interface StorageManagementUiEvent {
    data object Refresh : StorageManagementUiEvent
    data class RequestArchive(val sessionId: String) : StorageManagementUiEvent
    data object DismissConfirm : StorageManagementUiEvent
    data object ConfirmArchive : StorageManagementUiEvent
}

sealed interface StorageManagementUiEffect {
    data class ShowMessage(@StringRes val messageRes: Int) : StorageManagementUiEffect
    data class ArchiveBlocked(val reason: ArchiveBlockReason) : StorageManagementUiEffect
    data class ArchiveSucceeded(val freedSizeFormatted: String) : StorageManagementUiEffect
}

class StorageManagementViewModel(
    private val dataSource: StorageManagementDataSource,
    private val externalScope: CoroutineScope? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(StorageManagementUiState())
    val uiState: StateFlow<StorageManagementUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<StorageManagementUiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<StorageManagementUiEffect> = _effects.asSharedFlow()

    private var refreshJob: Job? = null
    private var actionJob: Job? = null

    init {
        refresh()
    }

    private fun launch(block: suspend CoroutineScope.() -> Unit): Job =
        (externalScope ?: viewModelScope).launch(block = block)

    fun onEvent(event: StorageManagementUiEvent) {
        when (event) {
            StorageManagementUiEvent.Refresh -> refresh()
            is StorageManagementUiEvent.RequestArchive -> requestArchive(event.sessionId)
            StorageManagementUiEvent.DismissConfirm -> if (!_uiState.value.isArchiving) {
                _uiState.update { it.copy(pendingConfirmation = null) }
            }
            StorageManagementUiEvent.ConfirmArchive -> confirmArchive()
        }
    }

    private fun refresh() {
        refreshJob?.cancel()
        _uiState.update { it.copy(isLoading = true) }
        refreshJob = launch {
            try {
                val overview = dataSource.inspectOverview()
                ensureActive()
                _uiState.update { it.copy(overview = overview, isLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    private fun requestArchive(sessionId: String) {
        val current = _uiState.value
        if (current.isInspectingSessionId != null || current.isArchiving) return
        _uiState.update { it.copy(isInspectingSessionId = sessionId) }
        actionJob = launch {
            try {
                val result = dataSource.inspectSession(sessionId)
                ensureActive()
                result.fold(
                    onSuccess = { inspection ->
                        when (val eligibility = inspection.eligibility) {
                            is ArchiveEligibility.Eligible -> _uiState.update {
                                it.copy(
                                    isInspectingSessionId = null,
                                    pendingConfirmation = ArchiveConfirmationState(
                                        sessionId = inspection.session.id,
                                        sessionTitle = inspection.session.title,
                                        reclaimableBytes = eligibility.reclaimableBytes,
                                        audioFileCount = eligibility.audioFileCount,
                                    ),
                                )
                            }
                            is ArchiveEligibility.Blocked -> {
                                _uiState.update { it.copy(isInspectingSessionId = null) }
                                _effects.tryEmit(StorageManagementUiEffect.ArchiveBlocked(eligibility.reason))
                                refresh()
                            }
                        }
                    },
                    onFailure = {
                        _uiState.update { it.copy(isInspectingSessionId = null) }
                        _effects.tryEmit(StorageManagementUiEffect.ShowMessage(R.string.archive_inspect_failed))
                    },
                )
            } catch (e: CancellationException) {
                _uiState.update { it.copy(isInspectingSessionId = null) }
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isInspectingSessionId = null) }
                _effects.tryEmit(StorageManagementUiEffect.ShowMessage(R.string.archive_inspect_failed))
            }
        }
    }

    private fun confirmArchive() {
        val confirm = _uiState.value.pendingConfirmation ?: return
        if (_uiState.value.isArchiving) return
        _uiState.update { it.copy(isArchiving = true) }
        actionJob = launch {
            try {
                val result = dataSource.archiveSessionAudio(confirm.sessionId)
                ensureActive()
                result.fold(
                    onSuccess = { outcome ->
                        _uiState.update { it.copy(isArchiving = false, pendingConfirmation = null) }
                        _effects.tryEmit(
                            StorageManagementUiEffect.ArchiveSucceeded(
                                AudioArchivePolicy.formatReclaimableSize(outcome.freedBytes),
                            ),
                        )
                        refresh()
                    },
                    onFailure = { error ->
                        val blocked = error as? AudioArchiveBlockedException
                        _uiState.update {
                            it.copy(
                                isArchiving = false,
                                pendingConfirmation = if (blocked != null) null else it.pendingConfirmation,
                            )
                        }
                        if (blocked != null) {
                            _effects.tryEmit(StorageManagementUiEffect.ArchiveBlocked(blocked.reason))
                            refresh()
                        } else {
                            _effects.tryEmit(StorageManagementUiEffect.ShowMessage(R.string.archive_failed))
                        }
                    },
                )
            } catch (e: CancellationException) {
                _uiState.update { it.copy(isArchiving = false) }
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isArchiving = false) }
                _effects.tryEmit(StorageManagementUiEffect.ShowMessage(R.string.archive_failed))
            }
        }
    }
}

class StorageManagementViewModelFactory(
    private val dataSource: StorageManagementDataSource,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        StorageManagementViewModel(dataSource) as T
}
