package com.audframe.core.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Non-sensitive endpoint configuration. Intentionally has no apiKey property. */
@Serializable
data class StoredEndpointSettings(
    val providerId: String = "custom",
    val displayName: String = "Custom OpenAI-Compatible",
    val baseUrl: String = "",
    val model: String = "",
    val maxContextTokens: Int = 128_000,
    val supportsVerboseTimestamps: Boolean = true,
    val inputUsdPerMillionTokens: Double = 0.0,
    val outputUsdPerMillionTokens: Double = 0.0,
    val audioUsdPerMinute: Double = 0.0,
)

@Serializable
data class StoredAiSettings(
    val aiModeName: String = "OFFLINE_FIXTURE",
    /** When true the Stage 0 pre-flight cost sheet is skipped and work is enqueued directly. */
    val skipPreFlightCostCheck: Boolean = false,
    /** Display-only USD → CNY rate for the billing dashboard; always finite and > 0. */
    val usdToCnyRate: Double = DEFAULT_USD_TO_CNY_RATE,
    /** Persisted UI appearance mode: SYSTEM, LIGHT, or DARK. */
    val themeMode: String = THEME_SYSTEM,
    /** When true, a single unified provider/model/key configuration is shared across ASR, Vision, and LLM. */
    val useUnifiedConfig: Boolean = false,
    /** Persisted ASR engine preference: LOCAL_SHERPA (free offline) or CLOUD_BYOK. */
    val asrEngine: String = ASR_ENGINE_LOCAL_SHERPA,
    val asr: StoredEndpointSettings = StoredEndpointSettings(providerId = "openai_whisper", displayName = "OpenAI", baseUrl = "https://api.openai.com/v1", model = ""),
    val vision: StoredEndpointSettings = StoredEndpointSettings(providerId = "openai", displayName = "OpenAI", baseUrl = "https://api.openai.com/v1", model = ""),
    val llm: StoredEndpointSettings = StoredEndpointSettings(providerId = "openai", displayName = "OpenAI", baseUrl = "https://api.openai.com/v1", model = ""),
    /** User-saved / bookmarked model IDs keyed by normalized baseUrl (or providerId fallback). */
    val savedModelsByProvider: Map<String, List<String>> = emptyMap(),
) {
    /** Guards against a corrupted persisted rate so the UI can never render NaN or Infinity. */
    val safeUsdToCnyRate: Double
        get() = if (usdToCnyRate.isFinite() && usdToCnyRate > 0.0) usdToCnyRate else DEFAULT_USD_TO_CNY_RATE

    /** Guards against invalid persisted theme values by falling back to system default. */
    val safeThemeMode: String
        get() = when (themeMode) {
            THEME_SYSTEM, THEME_LIGHT, THEME_DARK -> themeMode
            else -> THEME_SYSTEM
        }

    /** Guards against invalid persisted ASR engine values by falling back to local Sherpa. */
    val safeAsrEngine: String
        get() = when (asrEngine) {
            ASR_ENGINE_LOCAL_SHERPA, ASR_ENGINE_CLOUD_BYOK -> asrEngine
            else -> ASR_ENGINE_LOCAL_SHERPA
        }

    fun endpoint(slotId: String): StoredEndpointSettings = when (slotId) {
        "asr" -> asr; "vision" -> vision; "llm" -> llm
        else -> throw IllegalArgumentException("Unknown endpoint slot")
    }

    fun savedModelsFor(providerKey: String): List<String> {
        val normalized = normalizeProviderKey(providerKey)
        if (normalized.isEmpty()) return emptyList()
        return savedModelsByProvider[normalized].orEmpty()
    }

    companion object {
        const val DEFAULT_USD_TO_CNY_RATE: Double = 7.25
        const val THEME_SYSTEM: String = "SYSTEM"
        const val THEME_LIGHT: String = "LIGHT"
        const val THEME_DARK: String = "DARK"
        const val ASR_ENGINE_LOCAL_SHERPA: String = "LOCAL_SHERPA"
        const val ASR_ENGINE_CLOUD_BYOK: String = "CLOUD_BYOK"

        fun normalizeProviderKey(rawKey: String): String =
            rawKey.trim().trimEnd('/').lowercase()

        /** Derives a stable storage key from [baseUrl] when non-blank, falling back to [providerId]. */
        fun providerModelKey(providerId: String, baseUrl: String): String =
            normalizeProviderKey(baseUrl).ifEmpty { normalizeProviderKey(providerId) }
    }
}

/** Preferences DataStore contains JSON configuration only; secret key material lives elsewhere. */
class AiSettingsStore(private val dataStore: DataStore<Preferences>) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun observeSettings(): Flow<StoredAiSettings> = dataStore.data.map { prefs ->
        prefs[SETTINGS_KEY]?.let { encoded -> runCatching { json.decodeFromString<StoredAiSettings>(encoded) }.getOrNull() }
            ?: StoredAiSettings()
    }
    suspend fun setAiMode(modeName: String) {
        require(modeName == "OFFLINE_FIXTURE" || modeName == "LIVE_BYOK")
        update { it.copy(aiModeName = modeName) }
    }
    suspend fun saveEndpoint(slotId: String, settings: StoredEndpointSettings) {
        require(slotId in setOf("asr", "vision", "llm")) { "Unknown endpoint slot" }
        update {
            when (slotId) {
                "asr" -> it.copy(asr = settings)
                "vision" -> it.copy(vision = settings)
                else -> it.copy(llm = settings)
            }
        }
    }
    suspend fun setUseUnifiedConfig(enabled: Boolean) {
        update { it.copy(useUnifiedConfig = enabled) }
    }
    suspend fun saveAllEndpoints(settings: StoredEndpointSettings) {
        update { it.copy(asr = settings, vision = settings, llm = settings) }
    }
    suspend fun saveUnifiedEndpoints(
        asr: StoredEndpointSettings,
        vision: StoredEndpointSettings,
        llm: StoredEndpointSettings,
    ) {
        update { it.copy(asr = asr, vision = vision, llm = llm) }
    }
    suspend fun addSavedModel(providerKey: String, modelId: String) {
        val key = StoredAiSettings.normalizeProviderKey(providerKey)
        val trimmedModel = modelId.trim()
        if (key.isEmpty() || trimmedModel.isEmpty()) return
        update { current ->
            val existing = current.savedModelsByProvider[key].orEmpty()
            if (existing.any { it.equals(trimmedModel, ignoreCase = true) }) {
                current
            } else {
                current.copy(savedModelsByProvider = current.savedModelsByProvider + (key to (existing + trimmedModel)))
            }
        }
    }
    suspend fun removeSavedModel(providerKey: String, modelId: String) {
        val key = StoredAiSettings.normalizeProviderKey(providerKey)
        val trimmedModel = modelId.trim()
        if (key.isEmpty() || trimmedModel.isEmpty()) return
        update { current ->
            val existing = current.savedModelsByProvider[key] ?: return@update current
            val filtered = existing.filterNot { it.equals(trimmedModel, ignoreCase = true) }
            val nextMap = if (filtered.isEmpty()) {
                current.savedModelsByProvider - key
            } else {
                current.savedModelsByProvider + (key to filtered)
            }
            current.copy(savedModelsByProvider = nextMap)
        }
    }
    suspend fun replaceSavedModels(providerKey: String, models: List<String>) {
        val key = StoredAiSettings.normalizeProviderKey(providerKey)
        if (key.isEmpty()) return
        val cleaned = buildList {
            val seen = mutableSetOf<String>()
            for (raw in models) {
                val trimmed = raw.trim()
                if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase())) {
                    add(trimmed)
                }
            }
        }
        update { current ->
            val nextMap = if (cleaned.isEmpty()) {
                current.savedModelsByProvider - key
            } else {
                current.savedModelsByProvider + (key to cleaned)
            }
            current.copy(savedModelsByProvider = nextMap)
        }
    }
    suspend fun setSkipPreFlightCostCheck(skip: Boolean) { update { it.copy(skipPreFlightCostCheck = skip) } }

    /** Rejects non-positive and non-finite rates; the stored value is always a usable number. */
    suspend fun setUsdToCnyRate(rate: Double) {
        require(rate.isFinite() && rate > 0.0) { "usdToCnyRate must be a finite positive number" }
        update { it.copy(usdToCnyRate = rate) }
    }
    suspend fun setThemeMode(mode: String) {
        require(
            mode == StoredAiSettings.THEME_SYSTEM ||
                mode == StoredAiSettings.THEME_LIGHT ||
                mode == StoredAiSettings.THEME_DARK,
        ) { "Unknown theme mode: $mode" }
        update { it.copy(themeMode = mode) }
    }
    suspend fun setAsrEngine(engine: String) {
        require(
            engine == StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA ||
                engine == StoredAiSettings.ASR_ENGINE_CLOUD_BYOK,
        ) { "Unknown ASR engine: $engine" }
        update { it.copy(asrEngine = engine) }
    }
    suspend fun resetToDefaults() { dataStore.edit { it.remove(SETTINGS_KEY) } }
    private suspend fun update(transform: (StoredAiSettings) -> StoredAiSettings) {
        dataStore.edit { prefs ->
            val current = prefs[SETTINGS_KEY]?.let { runCatching { json.decodeFromString<StoredAiSettings>(it) }.getOrNull() } ?: StoredAiSettings()
            prefs[SETTINGS_KEY] = json.encodeToString(transform(current))
        }
    }
    private companion object { val SETTINGS_KEY = stringPreferencesKey("ai_settings_json") }
}
