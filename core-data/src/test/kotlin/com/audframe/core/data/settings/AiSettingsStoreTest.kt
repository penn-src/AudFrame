package com.audframe.core.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AiSettingsStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private var scope: CoroutineScope? = null
    @After fun tearDown() { scope?.cancel() }

    @Test fun `defaults are offline and endpoints persist independently`() = runBlocking {
        val (store, file) = newStore()
        assertEquals("OFFLINE_FIXTURE", store.observeSettings().first().aiModeName)
        store.setAiMode("LIVE_BYOK")
        store.saveEndpoint("asr", StoredEndpointSettings(baseUrl = "https://asr.example/v1", model = "whisper"))
        store.saveEndpoint("vision", StoredEndpointSettings(baseUrl = "https://vision.example/v1", model = "vision"))
        store.saveEndpoint("llm", StoredEndpointSettings(baseUrl = "https://llm.example/v1", model = "llm"))
        val settings = store.observeSettings().first()
        assertEquals("whisper", settings.asr.model)
        assertEquals("vision", settings.vision.model)
        assertEquals("llm", settings.llm.model)
        assertEquals("LIVE_FIXTURE".replace("FIXTURE", "BYOK"), settings.aiModeName)
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("apiKey"))
        store.resetToDefaults()
        assertEquals("OFFLINE_FIXTURE", store.observeSettings().first().aiModeName)
    }

    @Test fun `corrupted json self heals and can be overwritten`() = runBlocking {
        val file = File(temporaryFolder.root, "corrupt.preferences_pb")
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        val dataStore = PreferenceDataStoreFactory.create(scope = newScope, produceFile = { file })
        dataStore.edit { it[stringPreferencesKey("ai_settings_json")] = "{ definitely not json" }
        val store = AiSettingsStore(dataStore)
        assertEquals(StoredAiSettings(), store.observeSettings().first())
        store.saveEndpoint("asr", StoredEndpointSettings(model = "recovered"))
        assertEquals("recovered", store.observeSettings().first().asr.model)
    }

    @Test fun `pre-flight skip flag defaults off and round trips`() = runBlocking {
        val (store, _) = newStore()
        val defaults = store.observeSettings().first()
        assertFalse(defaults.skipPreFlightCostCheck)
        assertEquals(7.25, defaults.usdToCnyRate, 0.0)

        store.setSkipPreFlightCostCheck(true)
        assertTrue(store.observeSettings().first().skipPreFlightCostCheck)
        store.setSkipPreFlightCostCheck(false)
        assertFalse(store.observeSettings().first().skipPreFlightCostCheck)
    }

    @Test fun `usd to cny rate validates positivity and finiteness`() = runBlocking {
        val (store, _) = newStore()
        store.setUsdToCnyRate(7.1)
        assertEquals(7.1, store.observeSettings().first().usdToCnyRate, 0.0)
        // Non-positive / non-finite values are rejected instead of poisoning the ledger projection.
        for (bad in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            try {
                store.setUsdToCnyRate(bad)
                org.junit.Assert.fail("expected IllegalArgumentException for $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(7.1, store.observeSettings().first().usdToCnyRate, 0.0)
        // Corrupted persisted values self-heal to the default rather than crash the reader.
        assertEquals(7.25, StoredAiSettings(usdToCnyRate = Double.NaN).safeUsdToCnyRate, 0.0)
        assertEquals(7.25, StoredAiSettings(usdToCnyRate = -3.0).safeUsdToCnyRate, 0.0)
    }

    @Test fun `legacy json without billing fields decodes with defaults`() = runBlocking {
        val file = File(temporaryFolder.root, "legacy.preferences_pb")
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        val dataStore = PreferenceDataStoreFactory.create(scope = newScope, produceFile = { file })
        dataStore.edit { it[stringPreferencesKey("ai_settings_json")] = """{"aiModeName":"LIVE_BYOK"}""" }
        val store = AiSettingsStore(dataStore)
        val settings = store.observeSettings().first()
        assertEquals("LIVE_BYOK", settings.aiModeName)
        assertFalse(settings.skipPreFlightCostCheck)
        assertEquals(7.25, settings.usdToCnyRate, 0.0)
        assertEquals(StoredAiSettings.THEME_SYSTEM, settings.themeMode)
        assertEquals(StoredAiSettings.THEME_SYSTEM, settings.safeThemeMode)
        assertFalse(settings.useUnifiedConfig)
        assertEquals(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA, settings.asrEngine)
        assertEquals(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA, settings.safeAsrEngine)
    }

    @Test fun `theme mode defaults to system persists valid values and guards invalid inputs`() = runBlocking {
        val (store, _) = newStore()
        assertEquals(StoredAiSettings.THEME_SYSTEM, store.observeSettings().first().themeMode)

        store.setThemeMode(StoredAiSettings.THEME_DARK)
        assertEquals(StoredAiSettings.THEME_DARK, store.observeSettings().first().themeMode)
        assertEquals(StoredAiSettings.THEME_DARK, store.observeSettings().first().safeThemeMode)

        store.setThemeMode(StoredAiSettings.THEME_LIGHT)
        assertEquals(StoredAiSettings.THEME_LIGHT, store.observeSettings().first().themeMode)

        store.setThemeMode(StoredAiSettings.THEME_SYSTEM)
        assertEquals(StoredAiSettings.THEME_SYSTEM, store.observeSettings().first().themeMode)

        for (bad in listOf("", "AUTO", "dark", "NEON")) {
            try {
                store.setThemeMode(bad)
                org.junit.Assert.fail("expected IllegalArgumentException for $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(StoredAiSettings.THEME_SYSTEM, store.observeSettings().first().themeMode)
        assertEquals(StoredAiSettings.THEME_SYSTEM, StoredAiSettings(themeMode = "INVALID").safeThemeMode)
    }

    @Test fun `unified config defaults false toggles and saveAllEndpoints writes all three slots atomically`() = runBlocking {
        val (store, _) = newStore()
        assertFalse(store.observeSettings().first().useUnifiedConfig)

        store.setUseUnifiedConfig(true)
        assertTrue(store.observeSettings().first().useUnifiedConfig)

        val unified = StoredEndpointSettings(
            providerId = "deepseek",
            displayName = "DeepSeek",
            baseUrl = "https://api.deepseek.com/v1",
            model = "deepseek-chat",
            maxContextTokens = 64_000,
            inputUsdPerMillionTokens = 0.27,
            outputUsdPerMillionTokens = 1.10,
        )
        store.saveAllEndpoints(unified)
        val persisted = store.observeSettings().first()
        assertTrue(persisted.useUnifiedConfig)
        assertEquals(unified, persisted.asr)
        assertEquals(unified, persisted.vision)
        assertEquals(unified, persisted.llm)

        store.setUseUnifiedConfig(false)
        assertFalse(store.observeSettings().first().useUnifiedConfig)
    }

    @Test fun `asr engine defaults to local sherpa persists valid values and guards invalid inputs`() = runBlocking {
        val (store, _) = newStore()
        val defaults = store.observeSettings().first()
        assertEquals(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA, defaults.asrEngine)
        assertEquals(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA, defaults.safeAsrEngine)

        store.setAsrEngine(StoredAiSettings.ASR_ENGINE_CLOUD_BYOK)
        val cloud = store.observeSettings().first()
        assertEquals(StoredAiSettings.ASR_ENGINE_CLOUD_BYOK, cloud.asrEngine)
        assertEquals(StoredAiSettings.ASR_ENGINE_CLOUD_BYOK, cloud.safeAsrEngine)

        store.setAsrEngine(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA)
        assertEquals(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA, store.observeSettings().first().asrEngine)

        for (bad in listOf("", "LOCAL", "WHISPER", "cloud_byok")) {
            try {
                store.setAsrEngine(bad)
                org.junit.Assert.fail("expected IllegalArgumentException for $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA, store.observeSettings().first().asrEngine)
        assertEquals(
            StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA,
            StoredAiSettings(asrEngine = "UNKNOWN_ENGINE").safeAsrEngine,
        )
    }

    @Test fun `default endpoints leave model blank while legacy saved models stay intact`() = runBlocking {
        val (freshStore, _) = newStore()
        val defaults = freshStore.observeSettings().first()
        assertEquals("", defaults.asr.model)
        assertEquals("", defaults.vision.model)
        assertEquals("", defaults.llm.model)
        assertEquals(emptyMap<String, List<String>>(), defaults.savedModelsByProvider)

        val file = File(temporaryFolder.root, "legacy_with_model.preferences_pb")
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        val dataStore = PreferenceDataStoreFactory.create(scope = newScope, produceFile = { file })
        dataStore.edit {
            it[stringPreferencesKey("ai_settings_json")] =
                """{"aiModeName":"LIVE_BYOK","llm":{"providerId":"deepseek","displayName":"DeepSeek","baseUrl":"https://api.deepseek.com/v1","model":"deepseek-chat"}}"""
        }
        val legacyStore = AiSettingsStore(dataStore)
        val decoded = legacyStore.observeSettings().first()
        assertEquals("deepseek-chat", decoded.llm.model)
        assertEquals(emptyMap<String, List<String>>(), decoded.savedModelsByProvider)
    }

    @Test fun `savedModelsByProvider supports add remove replace deduplication and key normalization`() = runBlocking {
        val (store, _) = newStore()
        val keyWithSlash = "https://api.openai.com/v1/"
        val keyNormalized = "https://api.openai.com/v1"

        store.addSavedModel(keyWithSlash, "  gpt-5-mini  ")
        store.addSavedModel(keyNormalized, "GPT-5-MINI")
        store.addSavedModel(keyNormalized, "o4-mini")
        store.addSavedModel(keyNormalized, "   ")
        store.addSavedModel("  ", "ignored")

        val afterAdd = store.observeSettings().first()
        assertEquals(listOf("gpt-5-mini", "o4-mini"), afterAdd.savedModelsFor(keyWithSlash))
        assertEquals(listOf("gpt-5-mini", "o4-mini"), afterAdd.savedModelsFor(keyNormalized))

        store.removeSavedModel(keyWithSlash, "GPT-5-MINI")
        assertEquals(listOf("o4-mini"), store.observeSettings().first().savedModelsFor(keyNormalized))

        store.replaceSavedModels(keyNormalized, listOf(" model-a ", "MODEL-A", "", "model-b"))
        assertEquals(listOf("model-a", "model-b"), store.observeSettings().first().savedModelsFor(keyNormalized))

        store.replaceSavedModels(keyNormalized, emptyList())
        assertEquals(emptyList<String>(), store.observeSettings().first().savedModelsFor(keyNormalized))
        assertFalse(store.observeSettings().first().savedModelsByProvider.containsKey(keyNormalized))

        assertEquals(
            "https://my-gateway.example/v1",
            StoredAiSettings.providerModelKey("custom", " https://My-Gateway.Example/v1/ "),
        )
        assertEquals(
            "custom",
            StoredAiSettings.providerModelKey("custom", "  "),
        )
    }

    private fun newStore(): Pair<AiSettingsStore, File> {
        val file = File(temporaryFolder.root, "ai_settings.preferences_pb")
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        val dataStore = PreferenceDataStoreFactory.create(scope = newScope, produceFile = { file })
        return AiSettingsStore(dataStore) to file
    }
}
