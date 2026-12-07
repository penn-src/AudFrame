package com.audframe.app.feature.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.audframe.app.R
import com.audframe.app.asr.LocalAsrModelManager
import com.audframe.app.asr.LocalAsrModelState
import com.audframe.core.ai.config.AiEndpointConfig
import com.audframe.core.ai.config.AiMode
import com.audframe.core.ai.config.EndpointRole
import com.audframe.core.ai.config.ProviderCatalogEntry
import com.audframe.core.ai.config.ProviderPresets
import com.audframe.core.ai.connectivity.ConnectivityFailureReason
import com.audframe.core.ai.connectivity.ConnectivityTestResult
import com.audframe.core.ai.connectivity.ModelListFetchResult
import com.audframe.core.ai.connectivity.RemoteModelInfo
import com.audframe.core.data.settings.StoredAiSettings
import com.audframe.core.data.settings.StoredEndpointSettings
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.ScenePreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

data class SceneEditorState(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val channelMode: ChannelMode = ChannelMode.MONO,
    val visionPrompt: String = "",
    val summaryPrompt: String = "",
    val quickTags: String = "",
    val isBuiltIn: Boolean = false,
    val showNameError: Boolean = false,
)

data class ModelPickerSheetState(
    val providerKey: String,
    val models: List<RemoteModelInfo>,
    val latencyMs: Long,
    val searchQuery: String = "",
)

data class SettingsUiState(
    val aiMode: AiMode = AiMode.OFFLINE_FIXTURE,
    val themeMode: String = StoredAiSettings.THEME_SYSTEM,
    val useUnifiedConfig: Boolean = false,
    val asrEngine: String = StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA,
    val localAsrModelState: LocalAsrModelState = LocalAsrModelState.NotInstalled,
    val isOnWifi: Boolean = false,
    val showCellularDownloadConfirm: Boolean = false,
    val showDeleteLocalAsrModelConfirm: Boolean = false,
    val selectedRole: EndpointRole = EndpointRole.ASR,
    val endpoints: Map<EndpointRole, ByokEndpointState> = emptyMap(),
    val savedModelsByProvider: Map<String, List<String>> = emptyMap(),
    val apiKeyDraft: String = "",
    val numericDrafts: Map<String, String> = emptyMap(),
    val showApiKey: Boolean = false,
    val isTesting: Boolean = false,
    val testResult: ConnectivityTestResult? = null,
    val isFetchingModels: Boolean = false,
    val modelPicker: ModelPickerSheetState? = null,
    val showAddCustomModelDialog: Boolean = false,
    val scenes: List<ScenePreset> = emptyList(),
    val editor: SceneEditorState? = null,
    val deleteCandidate: ScenePreset? = null,
) {
    fun activeEndpointRole(): EndpointRole = if (useUnifiedConfig) EndpointRole.LLM else selectedRole

    fun activeProviderModelKey(): String {
        val settings = endpoints[activeEndpointRole()]?.settings ?: return ""
        return StoredAiSettings.providerModelKey(settings.providerId, settings.baseUrl)
    }

    fun savedModelsForActiveProvider(): List<String> {
        val key = activeProviderModelKey()
        if (key.isEmpty()) return emptyList()
        return savedModelsByProvider[key].orEmpty()
    }

    /** Never expose raw API key draft in logs or state snapshots. */
    override fun toString(): String =
        "SettingsUiState(aiMode=$aiMode, themeMode=$themeMode, useUnifiedConfig=$useUnifiedConfig, asrEngine=$asrEngine, localAsrModelState=$localAsrModelState, isOnWifi=$isOnWifi, showCellularDownloadConfirm=$showCellularDownloadConfirm, showDeleteLocalAsrModelConfirm=$showDeleteLocalAsrModelConfirm, selectedRole=$selectedRole, endpoints=$endpoints, savedModelsByProvider=${savedModelsByProvider.size}, apiKeyDraft=[REDACTED], numericDrafts=$numericDrafts, showApiKey=$showApiKey, isTesting=$isTesting, testResult=$testResult, isFetchingModels=$isFetchingModels, modelPicker=${modelPicker?.models?.size}, showAddCustomModelDialog=$showAddCustomModelDialog, scenes=${scenes.size}, editor=${editor != null}, deleteCandidate=${deleteCandidate?.id})"
}

sealed interface SettingsUiEvent {
    data class SetMode(val offline: Boolean) : SettingsUiEvent
    data class SetThemeMode(val mode: String) : SettingsUiEvent
    data class SetUseUnifiedConfig(val unified: Boolean) : SettingsUiEvent
    data class SetAsrEngine(val engine: String) : SettingsUiEvent
    data object RequestDownloadLocalAsrModel : SettingsUiEvent
    data object ConfirmCellularDownloadLocalAsrModel : SettingsUiEvent
    data object DismissCellularDownloadConfirm : SettingsUiEvent
    data object CancelLocalAsrModelDownload : SettingsUiEvent
    data object RequestDeleteLocalAsrModel : SettingsUiEvent
    data object ConfirmDeleteLocalAsrModel : SettingsUiEvent
    data object DismissDeleteLocalAsrModelConfirm : SettingsUiEvent
    data object RefreshLocalAsrNetworkState : SettingsUiEvent
    data class SelectRole(val role: EndpointRole) : SettingsUiEvent
    data class UpdateEndpoint(val settings: StoredEndpointSettings) : SettingsUiEvent
    data class ApplyProvider(val providerId: String) : SettingsUiEvent
    data class ApplyProviderToAllCompatibleRoles(val catalogId: String) : SettingsUiEvent
    data class UpdateApiKey(val value: String) : SettingsUiEvent
    data class UpdateNumericField(val key: String, val value: String) : SettingsUiEvent
    data object ToggleApiKeyVisibility : SettingsUiEvent
    data object ClearApiKey : SettingsUiEvent
    data object ClearUnifiedApiKey : SettingsUiEvent
    data object SyncApiKeyToSameProvider : SettingsUiEvent
    data object FetchAvailableModels : SettingsUiEvent
    data object DismissModelPicker : SettingsUiEvent
    data class UpdateModelPickerSearch(val query: String) : SettingsUiEvent
    data class SelectModel(val modelId: String, val saveToFavorites: Boolean = false) : SettingsUiEvent
    data class ToggleSavedModel(val modelId: String) : SettingsUiEvent
    data object OpenAddCustomModelDialog : SettingsUiEvent
    data object DismissAddCustomModelDialog : SettingsUiEvent
    data class AddCustomModel(val modelId: String, val selectImmediately: Boolean = true) : SettingsUiEvent
    data class RemoveSavedModel(val modelId: String) : SettingsUiEvent
    data object SaveEndpoint : SettingsUiEvent
    data object SaveUnifiedEndpoint : SettingsUiEvent
    data object TestConnectivity : SettingsUiEvent
    data object TestUnifiedConnectivity : SettingsUiEvent
    data object NewScene : SettingsUiEvent
    data class EditScene(val scene: ScenePreset) : SettingsUiEvent
    data class UpdateEditor(val editor: SceneEditorState) : SettingsUiEvent
    data object SaveEditor : SettingsUiEvent
    data object DismissEditor : SettingsUiEvent
    data class DuplicateScene(val scene: ScenePreset, val copyNameSuffix: String) : SettingsUiEvent
    data class RequestDelete(val scene: ScenePreset) : SettingsUiEvent
    data object ConfirmDelete : SettingsUiEvent
    data object DismissDelete : SettingsUiEvent
}

enum class EndpointValidationIssue {
    EMPTY_BASE_URL,
    INVALID_BASE_URL_PROTOCOL,
    EMPTY_MODEL,
    EMPTY_API_KEY,
    INVALID_MAX_CONTEXT,
    INVALID_INPUT_PRICE,
    INVALID_OUTPUT_PRICE,
    INVALID_AUDIO_PRICE,
}

sealed interface SettingsFeedback {
    data class ValidationFailed(
        val forConnectivityTest: Boolean,
        val unified: Boolean,
        val role: EndpointRole,
        val issues: List<EndpointValidationIssue>,
    ) : SettingsFeedback

    data class ConnectivityFailed(
        val unified: Boolean,
        val role: EndpointRole,
        val failure: ConnectivityTestResult.Failure,
    ) : SettingsFeedback

    data class ModelFetchValidationFailed(
        val unified: Boolean,
        val role: EndpointRole,
        val issues: List<EndpointValidationIssue>,
    ) : SettingsFeedback

    data class ModelFetchFailed(
        val unified: Boolean,
        val role: EndpointRole,
        val failure: ModelListFetchResult.Failure,
    ) : SettingsFeedback

    data object KeystoreRecoveryRequired : SettingsFeedback
}

sealed interface SettingsUiEffect {
    data class ShowMessage(@StringRes val messageRes: Int) : SettingsUiEffect
    data class ShowFeedback(val feedback: SettingsFeedback) : SettingsUiEffect
    data class ProviderApplied(val catalogId: String, val role: EndpointRole, val needsModelCheck: Boolean) : SettingsUiEffect
    data class UnifiedProviderApplied(val catalogId: String, val needsModelCheck: Boolean) : SettingsUiEffect
    data class ProviderAppliedAllRoles(val catalogId: String, val appliedCount: Int) : SettingsUiEffect
    data class ApiKeySynced(val syncedCount: Int) : SettingsUiEffect
}

class SettingsViewModel(
    private val repository: ByokSettingsRepository,
    private val scenes: ScenePresetRepository,
    private val localAsrModelManager: LocalAsrModelManager? = null,
    private val onReleaseLocalAsrEngine: () -> Unit = {},
    private val localAsrDownloadScope: CoroutineScope? = null,
    private val externalScope: CoroutineScope? = null,
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        SettingsUiState(
            localAsrModelState = localAsrModelManager?.state?.value ?: LocalAsrModelState.NotInstalled,
            isOnWifi = localAsrModelManager?.isOnWifi() == true,
        ),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()
    private val _effects = MutableSharedFlow<SettingsUiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<SettingsUiEffect> = _effects.asSharedFlow()
    private var persistedSettings: Map<EndpointRole, StoredEndpointSettings> = emptyMap()
    private var localAsrDownloadJob: Job? = null

    init {
        launch {
            repository.observeByokState().collect { byok ->
                _uiState.update { it.reconcile(byok, persistedSettings) }
                persistedSettings = EndpointRole.entries.associateWith(byok::endpoint)
                    .mapValues { it.value.settings }
            }
        }
        launch { scenes.observeAll().collect { list -> _uiState.update { it.copy(scenes = list) } } }
        launch {
            repository.recoveryRequiredEvents.collect {
                _effects.tryEmit(SettingsUiEffect.ShowFeedback(SettingsFeedback.KeystoreRecoveryRequired))
            }
        }
        localAsrModelManager?.let { manager ->
            launch {
                manager.state.collect { modelState ->
                    _uiState.update { it.copy(localAsrModelState = modelState) }
                }
            }
        }
    }

    fun onEvent(event: SettingsUiEvent) {
        when (event) {
            is SettingsUiEvent.SetMode -> launch { repository.setMode(if (event.offline) AiMode.OFFLINE_FIXTURE else AiMode.LIVE_BYOK) }
            is SettingsUiEvent.SetThemeMode -> launch { repository.setThemeMode(event.mode) }
            is SettingsUiEvent.SetUseUnifiedConfig -> setUseUnifiedConfig(event.unified)
            is SettingsUiEvent.SetAsrEngine -> launch { repository.setAsrEngine(event.engine) }
            SettingsUiEvent.RequestDownloadLocalAsrModel -> requestDownloadLocalAsrModel()
            SettingsUiEvent.ConfirmCellularDownloadLocalAsrModel -> confirmCellularDownloadLocalAsrModel()
            SettingsUiEvent.DismissCellularDownloadConfirm -> _uiState.update { it.copy(showCellularDownloadConfirm = false) }
            SettingsUiEvent.CancelLocalAsrModelDownload -> cancelLocalAsrModelDownload()
            SettingsUiEvent.RequestDeleteLocalAsrModel -> _uiState.update { it.copy(showDeleteLocalAsrModelConfirm = true) }
            SettingsUiEvent.ConfirmDeleteLocalAsrModel -> confirmDeleteLocalAsrModel()
            SettingsUiEvent.DismissDeleteLocalAsrModelConfirm -> _uiState.update { it.copy(showDeleteLocalAsrModelConfirm = false) }
            SettingsUiEvent.RefreshLocalAsrNetworkState -> refreshLocalAsrNetworkState()
            is SettingsUiEvent.SelectRole -> _uiState.update { it.copy(selectedRole = event.role, apiKeyDraft = "", testResult = null) }
            is SettingsUiEvent.UpdateEndpoint -> updateEndpoint(event.settings)
            is SettingsUiEvent.ApplyProvider -> applyProviderToCurrentRole(event.providerId)
            is SettingsUiEvent.ApplyProviderToAllCompatibleRoles -> applyProviderToAllCompatibleRoles(event.catalogId)
            is SettingsUiEvent.UpdateApiKey -> _uiState.update { it.copy(apiKeyDraft = event.value) }
            is SettingsUiEvent.UpdateNumericField -> _uiState.update {
                it.copy(numericDrafts = it.numericDrafts + (event.key to event.value), testResult = null)
            }
            SettingsUiEvent.ToggleApiKeyVisibility -> _uiState.update { it.copy(showApiKey = !it.showApiKey) }
            SettingsUiEvent.ClearApiKey -> launch { repository.clearApiKey(currentRole()); _uiState.update { it.copy(apiKeyDraft = "") } }
            SettingsUiEvent.ClearUnifiedApiKey -> clearUnifiedApiKey()
            SettingsUiEvent.SyncApiKeyToSameProvider -> syncApiKeyToSameProvider()
            SettingsUiEvent.FetchAvailableModels -> fetchAvailableModels()
            SettingsUiEvent.DismissModelPicker -> _uiState.update { it.copy(modelPicker = null) }
            is SettingsUiEvent.UpdateModelPickerSearch -> _uiState.update { state ->
                state.copy(modelPicker = state.modelPicker?.copy(searchQuery = event.query))
            }
            is SettingsUiEvent.SelectModel -> selectModel(event.modelId, event.saveToFavorites)
            is SettingsUiEvent.ToggleSavedModel -> toggleSavedModel(event.modelId)
            SettingsUiEvent.OpenAddCustomModelDialog -> _uiState.update { it.copy(showAddCustomModelDialog = true) }
            SettingsUiEvent.DismissAddCustomModelDialog -> _uiState.update { it.copy(showAddCustomModelDialog = false) }
            is SettingsUiEvent.AddCustomModel -> addCustomModel(event.modelId, event.selectImmediately)
            is SettingsUiEvent.RemoveSavedModel -> removeSavedModel(event.modelId)
            SettingsUiEvent.SaveEndpoint -> saveEndpoint()
            SettingsUiEvent.SaveUnifiedEndpoint -> saveUnifiedEndpoint()
            SettingsUiEvent.TestConnectivity -> testConnectivity()
            SettingsUiEvent.TestUnifiedConnectivity -> testUnifiedConnectivity()
            SettingsUiEvent.NewScene -> _uiState.update { it.copy(editor = SceneEditorState()) }
            is SettingsUiEvent.EditScene -> _uiState.update { it.copy(editor = event.scene.editor()) }
            is SettingsUiEvent.UpdateEditor -> _uiState.update {
                it.copy(editor = event.editor.copy(showNameError = if (event.editor.name.isNotBlank()) false else event.editor.showNameError))
            }
            SettingsUiEvent.SaveEditor -> saveEditor()
            SettingsUiEvent.DismissEditor -> _uiState.update { it.copy(editor = null) }
            is SettingsUiEvent.DuplicateScene -> launch {
                scenes.duplicateAsCustom(event.scene.id, event.copyNameSuffix)
                _effects.tryEmit(SettingsUiEffect.ShowMessage(R.string.settings_scene_duplicated))
            }
            is SettingsUiEvent.RequestDelete -> if (!event.scene.isBuiltIn) _uiState.update { it.copy(deleteCandidate = event.scene) }
            SettingsUiEvent.ConfirmDelete -> launch {
                _uiState.value.deleteCandidate?.let {
                    if (scenes.deleteCustom(it.id)) {
                        _effects.tryEmit(SettingsUiEffect.ShowMessage(R.string.settings_scene_deleted))
                    }
                }
                _uiState.update { it.copy(deleteCandidate = null) }
            }
            SettingsUiEvent.DismissDelete -> _uiState.update { it.copy(deleteCandidate = null) }
        }
    }

    private fun setUseUnifiedConfig(unified: Boolean) {
        _uiState.update { state ->
            state.copy(
                selectedRole = if (unified) EndpointRole.LLM else state.selectedRole,
                apiKeyDraft = if (unified && state.selectedRole != EndpointRole.LLM) "" else state.apiKeyDraft,
                testResult = null,
            )
        }
        launch { repository.setUseUnifiedConfig(unified) }
    }

    private fun updateEndpoint(settings: StoredEndpointSettings) = _uiState.update { state ->
        val role = if (state.useUnifiedConfig) EndpointRole.LLM else state.selectedRole
        val existing = state.endpoints[role] ?: return@update state
        state.copy(endpoints = state.endpoints + (role to existing.copy(settings = settings)), testResult = null)
    }

    private fun applyProviderToCurrentRole(providerId: String) {
        val state = _uiState.value
        val entry = ProviderPresets.catalogEntry(providerId) ?: return
        if (state.useUnifiedConfig) {
            val config = entry.unifiedDefaultConfig()
            val needsModelCheck = config.model.isBlank()
            _uiState.update {
                it.copy(selectedRole = EndpointRole.LLM).applyProvider(config.toStored())
            }
            _effects.tryEmit(SettingsUiEffect.UnifiedProviderApplied(entry.catalogId, needsModelCheck))
            return
        }
        val role = state.selectedRole
        val nativeConfig = entry.configFor(role)
        val config = nativeConfig ?: entry.configForOrFallback(role)
        val needsModelCheck = nativeConfig == null || config.model.isBlank()
        _uiState.update { it.applyProvider(config.toStored()) }
        _effects.tryEmit(SettingsUiEffect.ProviderApplied(entry.catalogId, role, needsModelCheck))
    }

    private fun applyProviderToAllCompatibleRoles(catalogId: String) = launch {
        val entry = ProviderPresets.catalogEntry(catalogId) ?: return@launch
        val updates = entry.roleConfigs.mapValues { (_, config) -> config.toStored() }
        if (updates.isEmpty()) return@launch
        repository.saveEndpoints(updates)
        persistedSettings = persistedSettings + updates
        _uiState.update { it.applyProviders(updates) }
        _effects.tryEmit(SettingsUiEffect.ProviderAppliedAllRoles(entry.catalogId, updates.size))
    }

    private fun syncApiKeyToSameProvider() = launch {
        val state = _uiState.value
        val sourceRole = state.selectedRole
        val sourceEndpoint = state.endpoints[sourceRole] ?: return@launch
        if (!sourceEndpoint.hasApiKey) return@launch
        val targets = findSameProviderTargetRoles(sourceRole, state.endpoints)
        if (targets.isEmpty()) return@launch
        val synced = repository.syncApiKeyToRoles(sourceRole, targets)
        if (synced > 0) {
            _effects.tryEmit(SettingsUiEffect.ApiKeySynced(synced))
        }
    }

    private fun saveEndpoint() = launch {
        val state = _uiState.value
        val role = state.selectedRole
        val endpoint = state.endpoints[role] ?: return@launch
        val issues = validateEndpointForSave(
            role = role,
            unified = false,
            settings = endpoint.settings,
            numericDrafts = state.numericDrafts,
            aiMode = state.aiMode,
            hasSavedApiKey = endpoint.hasApiKey,
            apiKeyDraft = state.apiKeyDraft,
        )
        if (issues.isNotEmpty()) {
            _effects.tryEmit(
                SettingsUiEffect.ShowFeedback(
                    SettingsFeedback.ValidationFailed(
                        forConnectivityTest = false,
                        unified = false,
                        role = role,
                        issues = issues,
                    ),
                ),
            )
            return@launch
        }
        val resolved = state.resolvedSettings()
        val settings = resolved.copy(
            baseUrl = resolved.baseUrl.trim(),
            model = resolved.model.trim(),
        )
        repository.saveEndpoint(role, settings, state.apiKeyDraft.takeIf { it.isNotBlank() })
        persistedSettings = persistedSettings + (role to settings)
        _uiState.update { it.copy(apiKeyDraft = "", numericDrafts = it.numericDrafts - role.numericFieldKeys()) }
        _effects.tryEmit(SettingsUiEffect.ShowMessage(R.string.settings_saved))
    }

    private fun saveUnifiedEndpoint() = launch {
        val state = _uiState.value
        val endpoint = state.endpoints[EndpointRole.LLM] ?: return@launch
        val allKeysSaved = EndpointRole.entries.all { state.endpoints[it]?.hasApiKey == true }
        val issues = validateEndpointForSave(
            role = EndpointRole.LLM,
            unified = true,
            settings = endpoint.settings,
            numericDrafts = state.numericDrafts,
            aiMode = state.aiMode,
            hasSavedApiKey = allKeysSaved,
            apiKeyDraft = state.apiKeyDraft,
        )
        if (issues.isNotEmpty()) {
            _effects.tryEmit(
                SettingsUiEffect.ShowFeedback(
                    SettingsFeedback.ValidationFailed(
                        forConnectivityTest = false,
                        unified = true,
                        role = EndpointRole.LLM,
                        issues = issues,
                    ),
                ),
            )
            return@launch
        }
        val resolved = state.resolvedSettingsFor(EndpointRole.LLM) ?: return@launch
        val settings = resolved.copy(
            baseUrl = resolved.baseUrl.trim(),
            model = resolved.model.trim(),
        )
        val routedEndpoints = resolveUnifiedEndpointSettings(settings)
        val asrSettings = routedEndpoints.getValue(EndpointRole.ASR)
        val newApiKey = state.apiKeyDraft.takeIf { it.isNotBlank() }
        repository.saveUnifiedEndpoint(settings, newApiKey, asrSettings = asrSettings)
        persistedSettings = persistedSettings + routedEndpoints
        _uiState.update { current ->
            current.copy(
                endpoints = EndpointRole.entries.associateWith { role ->
                    val existing = current.endpoints[role]
                    ByokEndpointState(
                        settings = routedEndpoints.getValue(role),
                        hasApiKey = existing?.hasApiKey == true || newApiKey != null,
                    )
                },
                apiKeyDraft = "",
                numericDrafts = emptyMap(),
                testResult = null,
            )
        }
        _effects.tryEmit(SettingsUiEffect.ShowMessage(R.string.settings_unified_saved))
    }

    private fun clearUnifiedApiKey() = launch {
        repository.clearAllApiKeys()
        _uiState.update { state ->
            state.copy(
                apiKeyDraft = "",
                endpoints = state.endpoints.mapValues { (_, endpoint) -> endpoint.copy(hasApiKey = false) },
                testResult = null,
            )
        }
        _effects.tryEmit(SettingsUiEffect.ShowMessage(R.string.settings_unified_keys_cleared))
    }

    private fun testConnectivity() {
        val state = _uiState.value
        if (state.isTesting) return
        val requestedRole = state.selectedRole
        val endpoint = state.endpoints[requestedRole] ?: return
        val issues = validateEndpointForConnectivity(
            settings = endpoint.settings,
            aiMode = state.aiMode,
            hasSavedApiKey = endpoint.hasApiKey,
            apiKeyDraft = state.apiKeyDraft,
        )
        if (issues.isNotEmpty()) {
            _effects.tryEmit(
                SettingsUiEffect.ShowFeedback(
                    SettingsFeedback.ValidationFailed(
                        forConnectivityTest = true,
                        unified = false,
                        role = requestedRole,
                        issues = issues,
                    ),
                ),
            )
            return
        }
        _uiState.update { it.copy(isTesting = true, testResult = null) }
        launch {
            val latest = _uiState.value
            val resolved = latest.resolvedSettings()
            val settings = resolved.copy(baseUrl = resolved.baseUrl.trim(), model = resolved.model.trim())
            val result = repository.testConnectivity(requestedRole, settings, latest.apiKeyDraft)
            _uiState.update {
                it.copy(isTesting = false, testResult = if (it.selectedRole == requestedRole) result else it.testResult)
            }
            if (result is ConnectivityTestResult.Failure) {
                _effects.tryEmit(
                    SettingsUiEffect.ShowFeedback(
                        SettingsFeedback.ConnectivityFailed(
                            unified = false,
                            role = requestedRole,
                            failure = result,
                        ),
                    ),
                )
            }
        }
    }

    private fun testUnifiedConnectivity() {
        val state = _uiState.value
        if (state.isTesting) return
        val endpoint = state.endpoints[EndpointRole.LLM] ?: return
        val issues = validateEndpointForConnectivity(
            settings = endpoint.settings,
            aiMode = state.aiMode,
            hasSavedApiKey = endpoint.hasApiKey,
            apiKeyDraft = state.apiKeyDraft,
        )
        if (issues.isNotEmpty()) {
            _effects.tryEmit(
                SettingsUiEffect.ShowFeedback(
                    SettingsFeedback.ValidationFailed(
                        forConnectivityTest = true,
                        unified = true,
                        role = EndpointRole.LLM,
                        issues = issues,
                    ),
                ),
            )
            return
        }
        _uiState.update { it.copy(isTesting = true, testResult = null) }
        launch {
            val latest = _uiState.value
            val resolved = latest.resolvedSettingsFor(EndpointRole.LLM) ?: run {
                _uiState.update { it.copy(isTesting = false) }
                return@launch
            }
            val settings = resolved.copy(baseUrl = resolved.baseUrl.trim(), model = resolved.model.trim())
            val result = repository.testConnectivity(EndpointRole.LLM, settings, latest.apiKeyDraft)
            _uiState.update {
                it.copy(isTesting = false, testResult = if (it.useUnifiedConfig) result else it.testResult)
            }
            if (result is ConnectivityTestResult.Failure) {
                _effects.tryEmit(
                    SettingsUiEffect.ShowFeedback(
                        SettingsFeedback.ConnectivityFailed(
                            unified = true,
                            role = EndpointRole.LLM,
                            failure = result,
                        ),
                    ),
                )
            }
        }
    }

    private fun fetchAvailableModels() {
        val state = _uiState.value
        if (state.isFetchingModels) return
        val unified = state.useUnifiedConfig
        val role = state.activeEndpointRole()
        val endpoint = state.endpoints[role] ?: return
        val hasSavedKey = if (unified) {
            EndpointRole.entries.any { state.endpoints[it]?.hasApiKey == true }
        } else {
            endpoint.hasApiKey
        }
        val issues = validateEndpointForModelFetch(
            baseUrl = endpoint.settings.baseUrl,
            hasSavedApiKey = hasSavedKey,
            apiKeyDraft = state.apiKeyDraft,
        )
        if (issues.isNotEmpty()) {
            _effects.tryEmit(
                SettingsUiEffect.ShowFeedback(
                    SettingsFeedback.ModelFetchValidationFailed(
                        unified = unified,
                        role = role,
                        issues = issues,
                    ),
                ),
            )
            return
        }
        val providerKey = StoredAiSettings.providerModelKey(endpoint.settings.providerId, endpoint.settings.baseUrl)
        val trimmedUrl = endpoint.settings.baseUrl.trim()
        val keyDraft = state.apiKeyDraft
        _uiState.update { it.copy(isFetchingModels = true) }
        launch {
            val result = repository.fetchAvailableModels(
                role = role,
                baseUrl = trimmedUrl,
                draftApiKey = keyDraft,
                unified = unified,
            )
            when (result) {
                is ModelListFetchResult.Success -> {
                    _uiState.update { current ->
                        current.copy(
                            isFetchingModels = false,
                            modelPicker = ModelPickerSheetState(
                                providerKey = providerKey,
                                models = result.models,
                                latencyMs = result.latencyMs,
                            ),
                        )
                    }
                }
                is ModelListFetchResult.Failure -> {
                    _uiState.update { it.copy(isFetchingModels = false) }
                    _effects.tryEmit(
                        SettingsUiEffect.ShowFeedback(
                            SettingsFeedback.ModelFetchFailed(
                                unified = unified,
                                role = role,
                                failure = result,
                            ),
                        ),
                    )
                }
            }
        }
    }

    private fun selectModel(modelId: String, saveToFavorites: Boolean) {
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return
        val state = _uiState.value
        val role = state.activeEndpointRole()
        val existing = state.endpoints[role] ?: return
        val providerKey = state.modelPicker?.providerKey?.takeIf { it.isNotBlank() }
            ?: StoredAiSettings.providerModelKey(existing.settings.providerId, existing.settings.baseUrl)
        _uiState.update { current ->
            val currentEndpoint = current.endpoints[role] ?: return@update current
            current.copy(
                endpoints = current.endpoints + (role to currentEndpoint.copy(settings = currentEndpoint.settings.copy(model = trimmed))),
                testResult = null,
                modelPicker = null,
            )
        }
        if (saveToFavorites && providerKey.isNotEmpty()) {
            launch { repository.addSavedModel(providerKey, trimmed) }
        }
    }

    private fun toggleSavedModel(modelId: String) {
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return
        val state = _uiState.value
        val providerKey = state.modelPicker?.providerKey?.takeIf { it.isNotBlank() }
            ?: state.activeProviderModelKey()
        if (providerKey.isEmpty()) return
        val saved = state.savedModelsByProvider[providerKey].orEmpty()
        launch {
            if (saved.any { it.equals(trimmed, ignoreCase = true) }) {
                repository.removeSavedModel(providerKey, trimmed)
            } else {
                repository.addSavedModel(providerKey, trimmed)
            }
        }
    }

    private fun addCustomModel(modelId: String, selectImmediately: Boolean) {
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return
        val state = _uiState.value
        val role = state.activeEndpointRole()
        val providerKey = state.activeProviderModelKey()
        _uiState.update { current ->
            val updatedEndpoints = if (selectImmediately) {
                val existing = current.endpoints[role]
                if (existing != null) {
                    current.endpoints + (role to existing.copy(settings = existing.settings.copy(model = trimmed)))
                } else {
                    current.endpoints
                }
            } else {
                current.endpoints
            }
            current.copy(
                endpoints = updatedEndpoints,
                showAddCustomModelDialog = false,
                testResult = if (selectImmediately) null else current.testResult,
            )
        }
        if (providerKey.isNotEmpty()) {
            launch { repository.addSavedModel(providerKey, trimmed) }
        }
        _effects.tryEmit(SettingsUiEffect.ShowMessage(R.string.settings_model_added))
    }

    private fun removeSavedModel(modelId: String) {
        val trimmed = modelId.trim()
        val providerKey = _uiState.value.activeProviderModelKey()
        if (trimmed.isEmpty() || providerKey.isEmpty()) return
        launch { repository.removeSavedModel(providerKey, trimmed) }
    }

    private fun saveEditor() = launch {
        val editor = _uiState.value.editor ?: return@launch
        if (editor.name.trim().isEmpty()) {
            _uiState.update { it.copy(editor = editor.copy(showNameError = true)) }
            return@launch
        }
        scenes.saveCustomOrEdit(buildScenePresetFromEditor(editor))
        _uiState.update { it.copy(editor = null) }
        _effects.tryEmit(SettingsUiEffect.ShowMessage(R.string.settings_scene_saved))
    }

    private fun refreshLocalAsrNetworkState() {
        val manager = localAsrModelManager ?: return
        val onWifi = manager.isOnWifi()
        if (localAsrDownloadJob?.isActive != true && manager.state.value !is LocalAsrModelState.Downloading) {
            manager.refreshState()
        }
        _uiState.update { it.copy(isOnWifi = onWifi, localAsrModelState = manager.state.value) }
    }

    private fun requestDownloadLocalAsrModel() {
        val manager = localAsrModelManager ?: return
        if (localAsrDownloadJob?.isActive == true || manager.state.value is LocalAsrModelState.Downloading) return
        if (manager.isModelReady()) {
            manager.refreshState()
            return
        }
        val onWifi = manager.isOnWifi()
        _uiState.update { it.copy(isOnWifi = onWifi) }
        if (onWifi) {
            startLocalAsrModelDownload(manager)
        } else {
            _uiState.update { it.copy(showCellularDownloadConfirm = true) }
        }
    }

    private fun confirmCellularDownloadLocalAsrModel() {
        _uiState.update { it.copy(showCellularDownloadConfirm = false) }
        val manager = localAsrModelManager ?: return
        if (localAsrDownloadJob?.isActive == true || manager.state.value is LocalAsrModelState.Downloading) return
        startLocalAsrModelDownload(manager)
    }

    private fun startLocalAsrModelDownload(manager: LocalAsrModelManager) {
        val scope = downloadScope()
        localAsrDownloadJob = scope.launch {
            val result = manager.downloadModel()
            if (result.isSuccess) {
                _effects.tryEmit(SettingsUiEffect.ShowMessage(R.string.settings_asr_local_downloaded))
            }
        }
    }

    private fun cancelLocalAsrModelDownload() {
        localAsrDownloadJob?.cancel()
        localAsrDownloadJob = null
        localAsrModelManager?.cancelDownload()
    }

    private fun confirmDeleteLocalAsrModel() {
        _uiState.update { it.copy(showDeleteLocalAsrModelConfirm = false) }
        val manager = localAsrModelManager ?: return
        localAsrDownloadJob?.cancel()
        localAsrDownloadJob = null
        downloadScope().launch {
            onReleaseLocalAsrEngine()
            manager.deleteModel()
            _effects.tryEmit(SettingsUiEffect.ShowMessage(R.string.settings_asr_local_deleted))
        }
    }

    private fun downloadScope(): CoroutineScope = localAsrDownloadScope ?: externalScope ?: viewModelScope

    private fun currentRole() = _uiState.value.selectedRole
    private fun launch(block: suspend CoroutineScope.() -> Unit): Job = (externalScope ?: viewModelScope).launch(block = block)
    private fun ScenePreset.editor() = SceneEditorState(id, name, description, recommendedChannelMode, visionSystemPrompt, summarySystemPrompt, quickTags.joinToString("，"), isBuiltIn)
}

class SettingsViewModelFactory(
    private val byok: ByokSettingsRepository,
    private val scenes: ScenePresetRepository,
    private val localAsrModelManager: LocalAsrModelManager? = null,
    private val onReleaseLocalAsrEngine: () -> Unit = {},
    private val localAsrDownloadScope: CoroutineScope? = null,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = SettingsViewModel(
        repository = byok,
        scenes = scenes,
        localAsrModelManager = localAsrModelManager,
        onReleaseLocalAsrEngine = onReleaseLocalAsrEngine,
        localAsrDownloadScope = localAsrDownloadScope,
    ) as T
}

/** Refreshes persisted values without discarding unsaved edits on any endpoint. */
internal fun SettingsUiState.reconcile(
    byok: ByokState,
    persistedSettings: Map<EndpointRole, StoredEndpointSettings>,
): SettingsUiState = copy(
    aiMode = byok.aiMode,
    themeMode = byok.themeMode,
    useUnifiedConfig = byok.useUnifiedConfig,
    asrEngine = byok.asrEngine,
    savedModelsByProvider = byok.savedModelsByProvider,
    selectedRole = if (endpoints.isEmpty() && byok.useUnifiedConfig) EndpointRole.LLM else selectedRole,
    endpoints = EndpointRole.entries.associateWith { role ->
        val persisted = byok.endpoint(role)
        val displayed = endpoints[role]
        val savedBaseline = persistedSettings[role] ?: displayed?.settings
        if (displayed == null || displayed.settings == savedBaseline) persisted
        else displayed.copy(hasApiKey = persisted.hasApiKey)
    },
)

internal fun SettingsUiState.resolvedSettings(): StoredEndpointSettings =
    resolvedSettingsFor(selectedRole) ?: endpoints.getValue(selectedRole).settings

internal fun SettingsUiState.resolvedSettingsFor(role: EndpointRole): StoredEndpointSettings? {
    val settings = endpoints[role]?.settings ?: return null
    fun value(field: String): String? = numericDrafts["${role.name}.$field"]
    return settings.copy(
        maxContextTokens = value("maxContext")?.toIntOrNull()?.coerceAtLeast(1) ?: settings.maxContextTokens,
        inputUsdPerMillionTokens = value("inputPrice")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: settings.inputUsdPerMillionTokens,
        outputUsdPerMillionTokens = value("outputPrice")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: settings.outputUsdPerMillionTokens,
        audioUsdPerMinute = value("audioPrice")?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: settings.audioUsdPerMinute,
    )
}

internal fun ProviderCatalogEntry.unifiedDefaultConfig(): AiEndpointConfig =
    configFor(EndpointRole.LLM)
        ?: configFor(EndpointRole.VISION)
        ?: configFor(EndpointRole.ASR)
        ?: configForOrFallback(EndpointRole.LLM)

internal data class UnifiedAsrRoutingPreview(
    val effectiveAsrModel: String,
    val isAutoMapped: Boolean,
)

/**
 * Computes which ASR model will actually be persisted in unified mode so the card can inform the user
 * before saving. No hardcoded legacy model override is applied.
 */
internal fun resolveUnifiedAsrPreview(settings: StoredEndpointSettings): UnifiedAsrRoutingPreview =
    UnifiedAsrRoutingPreview(
        effectiveAsrModel = settings.model.trim(),
        isAutoMapped = false,
    )

/**
 * Resolves per-role endpoint settings when saving unified config:
 * All 3 roles share the user's configured `baseUrl`, `providerId`, `displayName`, and `model`
 * without injecting hardcoded legacy model names. When local offline ASR is active, the ASR
 * stage runs locally via Sherpa-ONNX and does not require a cloud ASR model.
 */
internal fun resolveUnifiedEndpointSettings(settings: StoredEndpointSettings): Map<EndpointRole, StoredEndpointSettings> {
    val normalized = settings.copy(
        baseUrl = settings.baseUrl.trim(),
        model = settings.model.trim(),
    )
    return mapOf(
        EndpointRole.ASR to normalized,
        EndpointRole.VISION to normalized,
        EndpointRole.LLM to normalized,
    )
}

internal fun isAsrOrAudioModel(model: String): Boolean {
    val normalized = model.trim().lowercase()
    if (normalized.isEmpty()) return false
    val shortName = normalized.substringAfterLast('/')
    return shortName.startsWith("gemini-") ||
        shortName.startsWith("gemini.") ||
        shortName.contains("-audio") ||
        shortName.contains("audio-") ||
        shortName.contains("-omni") ||
        shortName.contains("omni-") ||
        shortName.contains("whisper") ||
        shortName.contains("sensevoice") ||
        shortName.contains("paraformer") ||
        shortName.contains("funasr") ||
        shortName.contains("transcribe") ||
        shortName.contains("speech") ||
        shortName.contains("voxtral") ||
        shortName.contains("chirp") ||
        ASR_TOKEN_REGEX.containsMatchIn(shortName)
}

private val ASR_TOKEN_REGEX = Regex("""(^|[-_/])(asr|stt)($|[-_/])""")

/**
 * Returns true when the user explicitly selected Cloud API ASR while configuring a unified
 * text-only provider (e.g. DeepSeek / Kimi / GLM) that has no native ASR endpoint.
 */
internal fun shouldShowCloudAsrTextOnlyHint(
    asrEngine: String,
    settings: StoredEndpointSettings,
): Boolean {
    if (asrEngine != StoredAiSettings.ASR_ENGINE_CLOUD_BYOK) return false
    val entry = ProviderPresets.resolveCatalogEntry(settings.providerId, settings.baseUrl)
    if (entry.catalogId == "custom") return false
    if (entry.supports(EndpointRole.ASR)) return false
    return !isAsrOrAudioModel(settings.model)
}

internal fun formatModelSizeMb(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val mb = safe.toDouble() / 1_048_576.0
    return String.format(Locale.US, "%.1f", mb)
}

internal fun computeDownloadPercent(downloadedBytes: Long, totalBytes: Long): Int {
    if (totalBytes <= 0L) return 0
    return ((downloadedBytes.coerceAtLeast(0L) * 100L) / totalBytes).toInt().coerceIn(0, 100)
}

internal fun SettingsUiState.applyProvider(settings: StoredEndpointSettings): SettingsUiState {
    val current = endpoints[selectedRole] ?: ByokEndpointState(settings, hasApiKey = false)
    return copy(
        endpoints = endpoints + (selectedRole to current.copy(settings = settings)),
        numericDrafts = numericDrafts - selectedRole.numericFieldKeys(),
        testResult = null,
    )
}

internal fun SettingsUiState.applyProviders(updates: Map<EndpointRole, StoredEndpointSettings>): SettingsUiState {
    val updatedEndpoints = endpoints.toMutableMap()
    val keysToRemove = mutableSetOf<String>()
    updates.forEach { (role, settings) ->
        val current = updatedEndpoints[role] ?: ByokEndpointState(settings, hasApiKey = false)
        updatedEndpoints[role] = current.copy(settings = settings)
        keysToRemove += role.numericFieldKeys()
    }
    return copy(
        endpoints = updatedEndpoints,
        numericDrafts = numericDrafts - keysToRemove,
        testResult = null,
    )
}

internal fun normalizeBaseUrlForMatching(url: String): String =
    url.trim().trimEnd('/').lowercase()

internal fun findSameProviderTargetRoles(
    sourceRole: EndpointRole,
    endpoints: Map<EndpointRole, ByokEndpointState>,
): List<EndpointRole> {
    val sourceUrl = endpoints[sourceRole]?.settings?.baseUrl?.let(::normalizeBaseUrlForMatching).orEmpty()
    if (sourceUrl.isBlank()) return emptyList()
    return EndpointRole.entries.filter { role ->
        role != sourceRole &&
            normalizeBaseUrlForMatching(endpoints[role]?.settings?.baseUrl.orEmpty()) == sourceUrl
    }
}

internal fun EndpointRole.numericFieldKeys(): Set<String> =
    setOf("maxContext", "inputPrice", "outputPrice", "audioPrice").mapTo(mutableSetOf()) { "$name.$it" }

/**
 * Pure validation for saving an endpoint (either unified or per-role).
 * Returns all detected issues in deterministic order so the bottom sheet lists every missing/invalid item.
 */
internal fun validateEndpointForSave(
    role: EndpointRole,
    unified: Boolean,
    settings: StoredEndpointSettings,
    numericDrafts: Map<String, String>,
    aiMode: AiMode,
    hasSavedApiKey: Boolean,
    apiKeyDraft: String,
): List<EndpointValidationIssue> = buildList {
    addBaseUrlIssues(settings.baseUrl)
    if (settings.model.trim().isEmpty()) {
        add(EndpointValidationIssue.EMPTY_MODEL)
    }
    if (aiMode == AiMode.LIVE_BYOK && !hasValidApiKey(hasSavedApiKey, apiKeyDraft)) {
        add(EndpointValidationIssue.EMPTY_API_KEY)
    }

    val maxContextKey = "${role.name}.maxContext"
    val maxContextValid = if (maxContextKey in numericDrafts) {
        val parsed = numericDrafts[maxContextKey]?.trim()?.toIntOrNull()
        parsed != null && parsed > 0
    } else {
        settings.maxContextTokens > 0
    }
    if (!maxContextValid) {
        add(EndpointValidationIssue.INVALID_MAX_CONTEXT)
    }
}

/**
 * Pure pre-flight validation before invoking connectivity test.
 * Checks Base URL, Model, and (in Live BYOK mode) API Key.
 */
internal fun validateEndpointForConnectivity(
    settings: StoredEndpointSettings,
    aiMode: AiMode,
    hasSavedApiKey: Boolean,
    apiKeyDraft: String,
): List<EndpointValidationIssue> = buildList {
    addBaseUrlIssues(settings.baseUrl)
    if (settings.model.trim().isEmpty()) {
        add(EndpointValidationIssue.EMPTY_MODEL)
    }
    if (aiMode == AiMode.LIVE_BYOK && !hasValidApiKey(hasSavedApiKey, apiKeyDraft)) {
        add(EndpointValidationIssue.EMPTY_API_KEY)
    }
}

/**
 * Pure pre-flight validation before invoking `GET /models` to fetch available cloud models.
 * Requires only a valid Base URL and a non-empty API Key (does not require a pre-filled model).
 */
internal fun validateEndpointForModelFetch(
    baseUrl: String,
    hasSavedApiKey: Boolean,
    apiKeyDraft: String,
): List<EndpointValidationIssue> = buildList {
    addBaseUrlIssues(baseUrl)
    if (!hasValidApiKey(hasSavedApiKey, apiKeyDraft)) {
        add(EndpointValidationIssue.EMPTY_API_KEY)
    }
}

internal fun buildScenePresetFromEditor(editor: SceneEditorState): ScenePreset = ScenePreset(
    id = editor.id,
    name = editor.name.trim(),
    description = editor.description.trim(),
    recommendedChannelMode = editor.channelMode,
    visionSystemPrompt = editor.visionPrompt.trim(),
    summarySystemPrompt = editor.summaryPrompt.trim(),
    quickTags = editor.quickTags
        .split(',', '，', '、')
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct(),
    isBuiltIn = editor.isBuiltIn,
)

private fun MutableList<EndpointValidationIssue>.addBaseUrlIssues(rawBaseUrl: String) {
    val trimmed = rawBaseUrl.trim()
    if (trimmed.isEmpty()) {
        add(EndpointValidationIssue.EMPTY_BASE_URL)
        return
    }
    val remainder = when {
        trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(8)
        trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(7)
        else -> null
    }
    if (remainder == null || remainder.isEmpty() || remainder.any(Char::isWhitespace)) {
        add(EndpointValidationIssue.INVALID_BASE_URL_PROTOCOL)
    }
}

private fun hasValidApiKey(hasSavedApiKey: Boolean, apiKeyDraft: String): Boolean {
    if (apiKeyDraft.any { it == '\r' || it == '\n' }) return false
    return hasSavedApiKey || apiKeyDraft.isNotBlank()
}

@StringRes fun EndpointValidationIssue.messageRes(): Int = when (this) {
    EndpointValidationIssue.EMPTY_BASE_URL -> R.string.feedback_api_issue_empty_base_url
    EndpointValidationIssue.INVALID_BASE_URL_PROTOCOL -> R.string.feedback_api_issue_invalid_base_url
    EndpointValidationIssue.EMPTY_MODEL -> R.string.feedback_api_issue_empty_model
    EndpointValidationIssue.EMPTY_API_KEY -> R.string.feedback_api_issue_empty_api_key
    EndpointValidationIssue.INVALID_MAX_CONTEXT -> R.string.feedback_api_issue_invalid_max_context
    EndpointValidationIssue.INVALID_INPUT_PRICE -> R.string.feedback_api_issue_invalid_input_price
    EndpointValidationIssue.INVALID_OUTPUT_PRICE -> R.string.feedback_api_issue_invalid_output_price
    EndpointValidationIssue.INVALID_AUDIO_PRICE -> R.string.feedback_api_issue_invalid_audio_price
}

@StringRes fun ConnectivityFailureReason.troubleshootingHintRes(): Int = when (this) {
    ConnectivityFailureReason.UNAUTHORIZED -> R.string.feedback_connectivity_hint_unauthorized
    ConnectivityFailureReason.FORBIDDEN -> R.string.feedback_connectivity_hint_forbidden
    ConnectivityFailureReason.BASE_URL_MISSING_V1 -> R.string.feedback_connectivity_hint_missing_v1
    ConnectivityFailureReason.ENDPOINT_NOT_FOUND,
    ConnectivityFailureReason.ENDPOINT_OR_MODEL_NOT_FOUND,
    -> R.string.feedback_connectivity_hint_endpoint_not_found
    ConnectivityFailureReason.MODEL_NOT_FOUND -> R.string.feedback_connectivity_hint_model_not_found
    ConnectivityFailureReason.RATE_LIMITED -> R.string.feedback_connectivity_hint_rate_limited
    ConnectivityFailureReason.SERVER_ERROR -> R.string.feedback_connectivity_hint_server_error
    ConnectivityFailureReason.TIMEOUT -> R.string.feedback_connectivity_hint_timeout
    ConnectivityFailureReason.NETWORK_UNREACHABLE -> R.string.feedback_connectivity_hint_network
    ConnectivityFailureReason.SSL_ERROR -> R.string.feedback_connectivity_hint_ssl
    ConnectivityFailureReason.EMPTY_BASE_URL,
    ConnectivityFailureReason.INVALID_BASE_URL,
    ConnectivityFailureReason.EMPTY_API_KEY,
    ConnectivityFailureReason.EMPTY_MODEL,
    ConnectivityFailureReason.UNKNOWN,
    -> R.string.feedback_connectivity_hint_unknown
}

@StringRes fun ConnectivityFailureReason.messageRes(): Int = when (this) {
    ConnectivityFailureReason.EMPTY_BASE_URL -> R.string.connectivity_empty_url
    ConnectivityFailureReason.INVALID_BASE_URL -> R.string.connectivity_invalid_url
    ConnectivityFailureReason.BASE_URL_MISSING_V1 -> R.string.connectivity_missing_v1
    ConnectivityFailureReason.EMPTY_API_KEY -> R.string.connectivity_empty_key
    ConnectivityFailureReason.EMPTY_MODEL -> R.string.connectivity_empty_model
    ConnectivityFailureReason.UNAUTHORIZED -> R.string.connectivity_unauthorized
    ConnectivityFailureReason.FORBIDDEN -> R.string.connectivity_forbidden
    ConnectivityFailureReason.ENDPOINT_NOT_FOUND, ConnectivityFailureReason.ENDPOINT_OR_MODEL_NOT_FOUND -> R.string.connectivity_endpoint_missing
    ConnectivityFailureReason.MODEL_NOT_FOUND -> R.string.connectivity_model_missing
    ConnectivityFailureReason.RATE_LIMITED -> R.string.connectivity_rate_limited
    ConnectivityFailureReason.SERVER_ERROR -> R.string.connectivity_server
    ConnectivityFailureReason.TIMEOUT -> R.string.connectivity_timeout
    ConnectivityFailureReason.NETWORK_UNREACHABLE -> R.string.connectivity_network
    ConnectivityFailureReason.SSL_ERROR -> R.string.connectivity_ssl
    ConnectivityFailureReason.UNKNOWN -> R.string.connectivity_unknown
}

@StringRes fun ConnectivityTestResult.messageRes(): Int = when (this) {
    ConnectivityTestResult.OfflineFixtureReady -> R.string.connectivity_offline
    is ConnectivityTestResult.Success -> if (modelVerified) R.string.connectivity_success_verified else R.string.connectivity_success_unverified
    is ConnectivityTestResult.Failure -> reason.messageRes()
}
