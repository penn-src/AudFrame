package com.audframe.app.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.audframe.app.di.AppContainer
import com.audframe.core.data.search.SearchSourceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GlobalSearchUiState(
    val query: String = "",
    val results: List<GlobalSearchHit> = emptyList(),
    val isLoading: Boolean = false,
) {
    val isEmptyResult: Boolean get() = query.isNotBlank() && !isLoading && results.isEmpty()
}

sealed interface GlobalSearchUiEvent {
    data class UpdateQuery(val value: String) : GlobalSearchUiEvent
    data object Clear : GlobalSearchUiEvent
    data class OpenHit(val hit: GlobalSearchHit) : GlobalSearchUiEvent
    data object Close : GlobalSearchUiEvent
}

sealed interface GlobalSearchUiEffect {
    data class OpenSearchHit(val hit: GlobalSearchHit) : GlobalSearchUiEffect
    data object Close : GlobalSearchUiEffect
}

/** Pure routing policy shared by UI and tests. TITLE/NOTE open the note; VISION opens its photo. */
object GlobalSearchNavigation {
    fun targetTab(source: SearchSourceType) = when (source) {
        SearchSourceType.VISION -> com.audframe.app.feature.detail.SessionDetailTab.PHOTOS
        SearchSourceType.TRANSCRIPT, SearchSourceType.ANCHOR_NOTE -> com.audframe.app.feature.detail.SessionDetailTab.TRANSCRIPT
        SearchSourceType.TITLE, SearchSourceType.NOTE -> com.audframe.app.feature.detail.SessionDetailTab.NOTE
    }
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class GlobalSearchViewModel(
    private val queryRunner: GlobalSearchQueryRunner,
    private val debounceMs: Long = 150L,
    private val externalScope: kotlinx.coroutines.CoroutineScope? = null,
) : ViewModel() {
    private val _uiState = MutableStateFlow(GlobalSearchUiState())
    val uiState: StateFlow<GlobalSearchUiState> = _uiState.asStateFlow()
    private val _effects = MutableSharedFlow<GlobalSearchUiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<GlobalSearchUiEffect> = _effects.asSharedFlow()
    private sealed interface QueryCommand {
        data class Search(val value: String) : QueryCommand
        data object Reset : QueryCommand
    }

    private val queries = MutableSharedFlow<QueryCommand>(extraBufferCapacity = 32)

    init {
        (externalScope ?: viewModelScope).launch {
            queries.debounce { if (it is QueryCommand.Reset) 0L else debounceMs }
                .distinctUntilChanged().flatMapLatest { command ->
                flow<Unit> {
                    val query = (command as? QueryCommand.Search)?.value.orEmpty()
                    if (query.isBlank()) return@flow
                    _uiState.update { state ->
                        if (state.query == query) state.copy(isLoading = true) else state
                    }
                    val results = try { queryRunner.search(query.trim()) } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { emptyList() }
                    _uiState.update { state ->
                        if (state.query == query) state.copy(results = results, isLoading = false) else state
                    }
                }
            }.collect { _ -> }
        }
    }

    fun onEvent(event: GlobalSearchUiEvent) {
        when (event) {
            is GlobalSearchUiEvent.UpdateQuery -> {
                if (event.value.isBlank()) reset() else {
                    _uiState.update { it.copy(query = event.value, isLoading = true) }
                    queries.tryEmit(QueryCommand.Search(event.value))
                }
            }
            GlobalSearchUiEvent.Clear, GlobalSearchUiEvent.Close -> {
                reset()
                if (event is GlobalSearchUiEvent.Close) _effects.tryEmit(GlobalSearchUiEffect.Close)
            }
            is GlobalSearchUiEvent.OpenHit -> {
                reset()
                _effects.tryEmit(GlobalSearchUiEffect.OpenSearchHit(event.hit))
            }
        }
    }

    /** A blank immediate command cancels flatMapLatest work, even after its debounce has elapsed. */
    private fun reset() {
        queries.tryEmit(QueryCommand.Reset)
        _uiState.value = GlobalSearchUiState()
    }
}

class GlobalSearchViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = GlobalSearchViewModel(
        RepositoryGlobalSearchQueryRunner(container.globalSearchRepository),
    ) as T
}
