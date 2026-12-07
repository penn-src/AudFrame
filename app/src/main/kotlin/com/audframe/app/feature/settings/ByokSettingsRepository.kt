package com.audframe.app.feature.settings

import com.audframe.core.ai.config.AiEndpointConfig
import com.audframe.core.ai.config.AiMode
import com.audframe.core.ai.config.EndpointRole
import com.audframe.core.ai.config.ModelPricing
import com.audframe.core.ai.config.ProviderCatalogEntry
import com.audframe.core.ai.config.ProviderPresets
import com.audframe.core.ai.config.recommendedFor
import com.audframe.core.ai.connectivity.ConnectivityTestResult
import com.audframe.core.ai.connectivity.EndpointConnectivityTester
import com.audframe.core.ai.connectivity.ModelListFetchResult
import com.audframe.core.data.crypto.ApiKeyReadResult
import com.audframe.core.data.crypto.ApiKeySlot
import com.audframe.core.data.crypto.SecureApiKeyStore
import com.audframe.core.data.settings.AiSettingsStore
import com.audframe.core.data.settings.StoredAiSettings
import com.audframe.core.data.settings.StoredEndpointSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

data class ByokEndpointState(val settings: StoredEndpointSettings, val hasApiKey: Boolean)
data class ByokState(
    val aiMode: AiMode,
    val endpoints: Map<EndpointRole, ByokEndpointState>,
    val themeMode: String = StoredAiSettings.THEME_SYSTEM,
    val useUnifiedConfig: Boolean = false,
    val asrEngine: String = StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA,
    val savedModelsByProvider: Map<String, List<String>> = emptyMap(),
) {
    fun endpoint(role: EndpointRole): ByokEndpointState = endpoints.getValue(role)
}

class ByokSettingsRepository(
    private val settingsStore: AiSettingsStore,
    private val apiKeyStore: SecureApiKeyStore,
    private val tester: EndpointConnectivityTester,
    private val onModeChanged: (AiMode) -> Unit = {},
) {
    val recoveryRequiredEvents: SharedFlow<ApiKeySlot> = apiKeyStore.recoveryRequiredEvents
    fun observeByokState(): Flow<ByokState> = combine(settingsStore.observeSettings(), apiKeyStore.observeKeyPresence()) { settings, keys ->
        ByokState(
            aiMode = runCatching { AiMode.valueOf(settings.aiModeName) }.getOrDefault(AiMode.OFFLINE_FIXTURE),
            endpoints = EndpointRole.entries.associateWith { role ->
                val slot = role.slot()
                ByokEndpointState(settings.endpoint(slot.id), keys[slot] == true)
            },
            themeMode = settings.safeThemeMode,
            useUnifiedConfig = settings.useUnifiedConfig,
            asrEngine = settings.safeAsrEngine,
            savedModelsByProvider = settings.savedModelsByProvider,
        )
    }
    suspend fun currentMode(): AiMode = runCatching { AiMode.valueOf(settingsStore.observeSettings().first().aiModeName) }.getOrDefault(AiMode.OFFLINE_FIXTURE)
    suspend fun setMode(mode: AiMode) {
        settingsStore.setAiMode(mode.name)
        onModeChanged(mode)
    }
    suspend fun setThemeMode(mode: String) {
        settingsStore.setThemeMode(mode)
    }
    suspend fun setUseUnifiedConfig(enabled: Boolean) {
        settingsStore.setUseUnifiedConfig(enabled)
    }
    suspend fun setAsrEngine(engine: String) {
        settingsStore.setAsrEngine(engine)
    }
    suspend fun saveEndpoint(role: EndpointRole, settings: StoredEndpointSettings, newApiKey: String?) {
        settingsStore.saveEndpoint(role.slot().id, settings)
        if (newApiKey != null) apiKeyStore.saveApiKey(role.slot(), newApiKey)
    }
    suspend fun saveUnifiedEndpoint(
        settings: StoredEndpointSettings,
        newApiKey: String?,
        asrSettings: StoredEndpointSettings = settings,
    ) {
        settingsStore.saveUnifiedEndpoints(asr = asrSettings, vision = settings, llm = settings)
        if (newApiKey != null) {
            ApiKeySlot.builtIns.forEach { slot -> apiKeyStore.saveApiKey(slot, newApiKey) }
        }
    }
    suspend fun clearAllApiKeys() {
        ApiKeySlot.builtIns.forEach { slot -> apiKeyStore.clearApiKey(slot) }
    }
    suspend fun saveEndpoints(updates: Map<EndpointRole, StoredEndpointSettings>) {
        updates.forEach { (role, settings) ->
            settingsStore.saveEndpoint(role.slot().id, settings)
        }
    }
    /**
     * Copies the encrypted API key from [sourceRole] into [targetRoles] (never touching roles
     * outside [targetRoles] and never exposing plaintext to callers or logs).
     * Returns the number of target roles updated.
     */
    suspend fun syncApiKeyToRoles(sourceRole: EndpointRole, targetRoles: Collection<EndpointRole>): Int {
        val targets = targetRoles.filter { it != sourceRole }.distinct()
        if (targets.isEmpty()) return 0
        val key = when (val result = apiKeyStore.getApiKey(sourceRole.slot())) {
            is ApiKeyReadResult.Found -> result.key
            else -> return 0
        }
        targets.forEach { target ->
            apiKeyStore.saveApiKey(target.slot(), key)
        }
        return targets.size
    }
    suspend fun clearApiKey(role: EndpointRole) = apiKeyStore.clearApiKey(role.slot())
    fun providerCatalog(): List<ProviderCatalogEntry> = ProviderPresets.catalog()
    fun providerPresets(role: EndpointRole): List<AiEndpointConfig> = ProviderPresets.recommendedFor(role)
    suspend fun testConnectivity(role: EndpointRole, settings: StoredEndpointSettings, draftApiKey: String): ConnectivityTestResult {
        val key = draftApiKey.ifBlank {
            when (val result = apiKeyStore.getApiKey(role.slot())) {
                is ApiKeyReadResult.Found -> result.key
                else -> ""
            }
        }
        return tester.test(currentMode(), role, settings.toConfig(), key)
    }

    suspend fun fetchAvailableModels(
        role: EndpointRole,
        baseUrl: String,
        draftApiKey: String,
        unified: Boolean = false,
    ): ModelListFetchResult {
        val key = resolveApiKey(role, draftApiKey, unified)
        return tester.fetchAvailableModels(baseUrl, key)
    }

    suspend fun addSavedModel(providerKey: String, modelId: String) {
        settingsStore.addSavedModel(providerKey, modelId)
    }

    suspend fun removeSavedModel(providerKey: String, modelId: String) {
        settingsStore.removeSavedModel(providerKey, modelId)
    }

    suspend fun replaceSavedModels(providerKey: String, models: List<String>) {
        settingsStore.replaceSavedModels(providerKey, models)
    }

    private suspend fun resolveApiKey(role: EndpointRole, draftApiKey: String, unified: Boolean): String {
        if (draftApiKey.isNotBlank()) return draftApiKey
        val primary = apiKeyStore.getApiKey(role.slot())
        if (primary is ApiKeyReadResult.Found) return primary.key
        if (unified) {
            for (slot in ApiKeySlot.builtIns) {
                if (slot == role.slot()) continue
                val fallback = apiKeyStore.getApiKey(slot)
                if (fallback is ApiKeyReadResult.Found) return fallback.key
            }
        }
        return ""
    }
}

fun EndpointRole.slot(): ApiKeySlot = when (this) {
    EndpointRole.ASR -> ApiKeySlot.ASR
    EndpointRole.VISION -> ApiKeySlot.VISION
    EndpointRole.LLM -> ApiKeySlot.LLM
}
fun StoredEndpointSettings.toConfig() = AiEndpointConfig(providerId, displayName, baseUrl, model, maxContextTokens, supportsVerboseTimestamps, ModelPricing(inputUsdPerMillionTokens, outputUsdPerMillionTokens, audioUsdPerMinute))
fun AiEndpointConfig.toStored() = StoredEndpointSettings(providerId, displayName, baseUrl, model, maxContextTokens, supportsVerboseTimestamps, pricing.inputUsdPerMillionTokens, pricing.outputUsdPerMillionTokens, pricing.audioUsdPerMinute)
