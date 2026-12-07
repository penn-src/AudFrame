package com.audframe.app.feature.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.graphics.Color
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.audframe.app.R
import com.audframe.app.asr.LocalAsrModelManager
import com.audframe.app.asr.LocalAsrModelState
import com.audframe.app.asr.ModelFileSpec
import com.audframe.app.resolveDarkTheme
import com.audframe.app.shouldInterceptMissingLocalAsrModel
import com.audframe.core.ai.config.AiMode
import com.audframe.core.ai.config.EndpointRole
import com.audframe.core.ai.config.ProviderPresets
import com.audframe.core.ai.connectivity.ConnectivityFailureReason
import com.audframe.core.ai.connectivity.ConnectivityTestResult
import com.audframe.core.ai.connectivity.EndpointConnectivityTester
import com.audframe.core.ai.connectivity.ModelListFetchResult
import com.audframe.core.ai.connectivity.RemoteModelInfo
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.data.crypto.ApiKeyReadResult
import com.audframe.core.data.crypto.ApiKeySlot
import com.audframe.core.data.crypto.SecureApiKeyStore
import com.audframe.core.data.crypto.TextCipher
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.settings.AiSettingsStore
import com.audframe.core.data.settings.StoredAiSettings
import com.audframe.core.data.settings.StoredEndpointSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SettingsUiStateTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private var scope: CoroutineScope? = null
    private var database: AudFrameDatabase? = null

    @After
    fun tearDown() {
        scope?.cancel()
        database?.close()
    }

    @Test fun `repository refresh preserves drafts updates key presence and syncs theme mode`() {
        val savedAsr = StoredEndpointSettings(model = "whisper-1")
        val savedLlm = StoredEndpointSettings(model = "old-model")
        val editedLlm = savedLlm.copy(model = "draft-model")
        val state = SettingsUiState(
            selectedRole = EndpointRole.LLM,
            endpoints = mapOf(
                EndpointRole.ASR to ByokEndpointState(savedAsr, hasApiKey = true),
                EndpointRole.VISION to ByokEndpointState(StoredEndpointSettings(), hasApiKey = false),
                EndpointRole.LLM to ByokEndpointState(editedLlm, hasApiKey = false),
            ),
        )
        val refreshed = ByokState(
            aiMode = AiMode.LIVE_BYOK,
            endpoints = mapOf(
                EndpointRole.ASR to ByokEndpointState(savedAsr, hasApiKey = false),
                EndpointRole.VISION to ByokEndpointState(StoredEndpointSettings(model = "vision"), hasApiKey = false),
                EndpointRole.LLM to ByokEndpointState(savedLlm, hasApiKey = true),
            ),
            themeMode = StoredAiSettings.THEME_DARK,
        )

        val reconciled = state.reconcile(
            refreshed,
            mapOf(EndpointRole.ASR to savedAsr, EndpointRole.LLM to savedLlm),
        )

        assertEquals(AiMode.LIVE_BYOK, reconciled.aiMode)
        assertEquals(StoredAiSettings.THEME_DARK, reconciled.themeMode)
        assertFalse(reconciled.endpoints.getValue(EndpointRole.ASR).hasApiKey)
        assertEquals("vision", reconciled.endpoints.getValue(EndpointRole.VISION).settings.model)
        assertEquals("draft-model", reconciled.endpoints.getValue(EndpointRole.LLM).settings.model)
        assertTrue(reconciled.endpoints.getValue(EndpointRole.LLM).hasApiKey)
    }

    @Test fun `numeric drafts can be cleared and are applied when saving or testing`() {
        val settings = StoredEndpointSettings(maxContextTokens = 128000, inputUsdPerMillionTokens = 0.4)
        val state = SettingsUiState(
            selectedRole = EndpointRole.LLM,
            endpoints = EndpointRole.entries.associateWith { ByokEndpointState(settings, hasApiKey = false) },
            numericDrafts = mapOf("LLM.maxContext" to "", "LLM.inputPrice" to "1.25"),
        )

        val resolved = state.resolvedSettings()

        assertEquals(128000, resolved.maxContextTokens)
        assertEquals(1.25, resolved.inputUsdPerMillionTokens, 0.0)
    }

    @Test fun `applying a provider clears only current role numeric drafts`() {
        val settings = StoredEndpointSettings()
        val state = SettingsUiState(
            selectedRole = EndpointRole.LLM,
            endpoints = EndpointRole.entries.associateWith { ByokEndpointState(settings, hasApiKey = false) },
            numericDrafts = mapOf("LLM.maxContext" to "64000", "ASR.audioPrice" to "0.02"),
        )

        val applied = state.applyProvider(settings.copy(baseUrl = "https://api.openai.com/v1"))

        assertEquals(mapOf("ASR.audioPrice" to "0.02"), applied.numericDrafts)
    }

    @Test fun `single role apply updates only active role and handles unsupported role fallback safely`() = runBlocking {
        val (viewModel, _, _) = createSettingsViewModel("single_apply")
        withTimeout(5_000) { viewModel.uiState.first { it.endpoints.isNotEmpty() } }

        val initialVision = viewModel.uiState.value.endpoints.getValue(EndpointRole.VISION).settings
        val initialLlm = viewModel.uiState.value.endpoints.getValue(EndpointRole.LLM).settings

        // Select ASR (unsupported by DeepSeek natively) and apply DeepSeek: fills baseUrl, clears model, emits check-model effect
        val fallbackEffect = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.ApplyProvider("deepseek"))
        val effect1 = withTimeout(5_000) { fallbackEffect.await() }
        assertEquals(
            SettingsUiEffect.ProviderApplied("deepseek", EndpointRole.ASR, needsModelCheck = true),
            effect1,
        )
        val asrSettings = viewModel.uiState.value.endpoints.getValue(EndpointRole.ASR).settings
        assertEquals("https://api.deepseek.com/v1", asrSettings.baseUrl)
        assertEquals("", asrSettings.model)
        assertEquals(initialVision, viewModel.uiState.value.endpoints.getValue(EndpointRole.VISION).settings)
        assertEquals(initialLlm, viewModel.uiState.value.endpoints.getValue(EndpointRole.LLM).settings)

        // Select LLM and apply Kimi natively: updates only LLM without touching ASR or Vision, leaving model blank for user /models fetch
        viewModel.onEvent(SettingsUiEvent.SelectRole(EndpointRole.LLM))
        val nativeEffect = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.ApplyProvider("kimi"))
        val effect2 = withTimeout(5_000) { nativeEffect.await() }
        assertEquals(
            SettingsUiEffect.ProviderApplied("kimi", EndpointRole.LLM, needsModelCheck = true),
            effect2,
        )
        assertEquals("https://api.moonshot.cn/v1", viewModel.uiState.value.endpoints.getValue(EndpointRole.LLM).settings.baseUrl)
        assertEquals("", viewModel.uiState.value.endpoints.getValue(EndpointRole.LLM).settings.model)
        assertEquals(initialVision, viewModel.uiState.value.endpoints.getValue(EndpointRole.VISION).settings)
    }

    @Test fun `batch apply updates and persists all compatible roles without touching incompatible roles`() = runBlocking {
        val (viewModel, settingsStore, _) = createSettingsViewModel("batch_apply")
        withTimeout(5_000) { viewModel.uiState.first { it.endpoints.isNotEmpty() } }

        val originalAsr = viewModel.uiState.value.endpoints.getValue(EndpointRole.ASR).settings
        val effectDeferred = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.ApplyProviderToAllCompatibleRoles("kimi"))
        val effect = withTimeout(5_000) { effectDeferred.await() }
        assertEquals(SettingsUiEffect.ProviderAppliedAllRoles("kimi", appliedCount = 2), effect)

        val persisted = withTimeout(5_000) {
            settingsStore.observeSettings().first { it.llm.providerId == "kimi" && it.vision.providerId == "kimi" }
        }
        assertEquals("", persisted.vision.model)
        assertEquals(32_768, persisted.vision.maxContextTokens)
        assertEquals("", persisted.llm.model)
        assertEquals(128_000, persisted.llm.maxContextTokens)
        assertEquals(originalAsr.baseUrl, persisted.asr.baseUrl)
        assertEquals(originalAsr.model, persisted.asr.model)
    }

    @Test fun `sync api key only copies to same baseUrl roles and never overwrites other providers`() = runBlocking {
        val (viewModel, settingsStore, apiKeyStore) = createSettingsViewModel("sync_key")
        withTimeout(5_000) { viewModel.uiState.first { it.endpoints.isNotEmpty() } }

        // Configure ASR & LLM on SiliconFlow, Vision on Gemini (different provider)
        settingsStore.saveEndpoint(
            "asr",
            StoredEndpointSettings(providerId = "siliconflow", baseUrl = "https://api.siliconflow.cn/v1/", model = "FunAudioLLM/SenseVoiceSmall"),
        )
        settingsStore.saveEndpoint(
            "vision",
            StoredEndpointSettings(providerId = "gemini_compat", baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai", model = "gemini-2.5-flash"),
        )
        settingsStore.saveEndpoint(
            "llm",
            StoredEndpointSettings(providerId = "siliconflow", baseUrl = "https://api.siliconflow.cn/v1", model = "Qwen/Qwen2.5-72B-Instruct"),
        )
        apiKeyStore.saveApiKey(ApiKeySlot.LLM, "sk-siliconflow-secret")
        apiKeyStore.saveApiKey(ApiKeySlot.VISION, "sk-gemini-distinct")

        withTimeout(5_000) {
            viewModel.uiState.first {
                it.endpoints[EndpointRole.LLM]?.hasApiKey == true &&
                    it.endpoints[EndpointRole.ASR]?.settings?.providerId == "siliconflow" &&
                    it.endpoints[EndpointRole.VISION]?.settings?.providerId == "gemini_compat"
            }
        }

        viewModel.onEvent(SettingsUiEvent.SelectRole(EndpointRole.LLM))
        val syncedEffect = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.SyncApiKeyToSameProvider)
        assertEquals(SettingsUiEffect.ApiKeySynced(syncedCount = 1), withTimeout(5_000) { syncedEffect.await() })

        assertEquals(ApiKeyReadResult.Found("sk-siliconflow-secret"), apiKeyStore.getApiKey(ApiKeySlot.ASR))
        assertEquals(ApiKeyReadResult.Found("sk-siliconflow-secret"), apiKeyStore.getApiKey(ApiKeySlot.LLM))
        assertEquals(ApiKeyReadResult.Found("sk-gemini-distinct"), apiKeyStore.getApiKey(ApiKeySlot.VISION))
    }

    @Test fun `provider catalog search and role filter preserve fixed priority order`() {
        val catalog = ProviderPresets.catalog()

        val allDefault = filterProviderCatalog(catalog, query = "", selectedRole = EndpointRole.ASR, onlyRecommendedForRole = false)
        assertEquals(
            listOf("deepseek", "kimi", "glm", "openai", "gemini_compat"),
            allDefault.map { it.catalogId }.take(5),
        )

        val recommendedVision = filterProviderCatalog(catalog, query = "", selectedRole = EndpointRole.VISION, onlyRecommendedForRole = true)
        assertEquals(
            listOf("kimi", "glm", "openai", "gemini_compat", "siliconflow", "aihubmix", "openrouter", "custom"),
            recommendedVision.map { it.catalogId },
        )

        val byAlias = filterProviderCatalog(catalog, query = "sensevoice", selectedRole = EndpointRole.ASR, onlyRecommendedForRole = false)
        assertEquals(listOf("siliconflow"), byAlias.map { it.catalogId })

        val byChineseAlias = filterProviderCatalog(catalog, query = "智谱", selectedRole = EndpointRole.LLM, onlyRecommendedForRole = false)
        assertEquals(listOf("glm"), byChineseAlias.map { it.catalogId })

        val byLocalizedDesc = filterProviderCatalog(
            catalog = catalog,
            query = "128K",
            selectedRole = EndpointRole.LLM,
            onlyRecommendedForRole = false,
            localizedTextProvider = { entry ->
                if (entry.catalogId == "kimi") listOf("Kimi (月之暗面)", "128K 长上下文纪要") else emptyList()
            },
        )
        assertEquals(listOf("kimi"), byLocalizedDesc.map { it.catalogId })
    }

    @Test fun `providerBrandVisual maps all 9 preset providers to official logos and custom to tune icon`() {
        val colorLogos = mapOf(
            "deepseek" to R.drawable.ic_provider_deepseek,
            "glm" to R.drawable.ic_provider_glm,
            "gemini_compat" to R.drawable.ic_provider_gemini,
            "siliconflow" to R.drawable.ic_provider_siliconflow,
            "aihubmix" to R.drawable.ic_provider_aihubmix,
        )
        colorLogos.forEach { (catalogId, expectedRes) ->
            val visual = providerBrandVisual(catalogId)
            assertEquals("logoRes for $catalogId", expectedRes, visual.logoRes)
            assertFalse("tintableMonoLogo for $catalogId", visual.tintableMonoLogo)
            assertNull("monoTintOverride for $catalogId", visual.monoTintOverride)
            assertNull("icon for $catalogId", visual.icon)
        }

        val monoLogos = mapOf(
            "openai" to (R.drawable.ic_provider_openai to null),
            "kimi" to (R.drawable.ic_provider_kimi to null),
            "openrouter" to (R.drawable.ic_provider_openrouter to null),
            "groq" to (R.drawable.ic_provider_groq to Color(0xFFF55036)),
        )
        monoLogos.forEach { (catalogId, spec) ->
            val (expectedRes, expectedTint) = spec
            val visual = providerBrandVisual(catalogId)
            assertEquals("logoRes for $catalogId", expectedRes, visual.logoRes)
            assertTrue("tintableMonoLogo for $catalogId", visual.tintableMonoLogo)
            assertEquals("monoTintOverride for $catalogId", expectedTint, visual.monoTintOverride)
            assertNull("icon for $catalogId", visual.icon)
        }

        val customVisual = providerBrandVisual("custom")
        assertNull(customVisual.logoRes)
        assertFalse(customVisual.tintableMonoLogo)
        assertEquals(Icons.Rounded.Tune, customVisual.icon)

        ProviderPresets.catalog().forEach { entry ->
            val visual = providerBrandVisual(entry.catalogId)
            assertTrue(
                "catalog entry ${entry.catalogId} must have logoRes or icon",
                visual.logoRes != null || visual.icon != null,
            )
        }
    }

    @Test fun `resolveDarkTheme maps light dark and system modes deterministically`() {
        assertFalse(resolveDarkTheme(StoredAiSettings.THEME_LIGHT, systemDarkTheme = true))
        assertFalse(resolveDarkTheme(StoredAiSettings.THEME_LIGHT, systemDarkTheme = false))
        assertTrue(resolveDarkTheme(StoredAiSettings.THEME_DARK, systemDarkTheme = false))
        assertTrue(resolveDarkTheme(StoredAiSettings.THEME_DARK, systemDarkTheme = true))
        assertTrue(resolveDarkTheme(StoredAiSettings.THEME_SYSTEM, systemDarkTheme = true))
        assertFalse(resolveDarkTheme(StoredAiSettings.THEME_SYSTEM, systemDarkTheme = false))
        assertTrue(resolveDarkTheme("UNKNOWN", systemDarkTheme = true))
    }

    @Test fun `settings view model persists and emits theme mode changes`() = runBlocking {
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        val configFile = File(temporaryFolder.root, "vm_config.preferences_pb")
        val keyFile = File(temporaryFolder.root, "vm_keys.preferences_pb")
        val settingsStore = AiSettingsStore(PreferenceDataStoreFactory.create(scope = newScope, produceFile = { configFile }))
        val apiKeyStore = SecureApiKeyStore(
            PreferenceDataStoreFactory.create(scope = newScope, produceFile = { keyFile }),
            PassThroughCipher,
        )
        val byokRepo = ByokSettingsRepository(settingsStore, apiKeyStore, EndpointConnectivityTester())
        val db = AudFrameDatabase.createInMemory().also { database = it }
        val sceneRepo = ScenePresetRepository(db.scenePresetDao())
        val viewModel = SettingsViewModel(byokRepo, sceneRepo, externalScope = newScope)

        withTimeout(5_000) {
            viewModel.uiState.first { it.endpoints.isNotEmpty() }
        }
        assertEquals(StoredAiSettings.THEME_SYSTEM, viewModel.uiState.value.themeMode)

        viewModel.onEvent(SettingsUiEvent.SetThemeMode(StoredAiSettings.THEME_DARK))
        val darkState = withTimeout(5_000) {
            viewModel.uiState.first { it.themeMode == StoredAiSettings.THEME_DARK }
        }
        assertEquals(StoredAiSettings.THEME_DARK, darkState.themeMode)
        assertEquals(StoredAiSettings.THEME_DARK, settingsStore.observeSettings().first().themeMode)

        viewModel.onEvent(SettingsUiEvent.SetThemeMode(StoredAiSettings.THEME_LIGHT))
        val lightState = withTimeout(5_000) {
            viewModel.uiState.first { it.themeMode == StoredAiSettings.THEME_LIGHT }
        }
        assertEquals(StoredAiSettings.THEME_LIGHT, lightState.themeMode)
        assertEquals(StoredAiSettings.THEME_LIGHT, settingsStore.observeSettings().first().themeMode)
    }

    @Test fun `diagnostics text includes version package api and device without secrets`() {
        val text = buildSettingsDiagnosticsText(
            versionName = "1.0.0",
            versionCode = 1,
            applicationId = "com.audframe.app",
            androidRelease = "15",
            sdkInt = 35,
            manufacturer = "Google",
            model = "Pixel 9",
        )
        assertTrue(text.contains("AudFrame v1.0.0 (Build 1)"))
        assertTrue(text.contains("com.audframe.app"))
        assertTrue(text.contains("Android: 15 (API 35)"))
        assertTrue(text.contains("Google Pixel 9"))
        assertFalse(text.contains("apiKey", ignoreCase = true))
    }

    @Test fun `unified config mode flow toggles aligns role applies preset saves clears and tests without leaking key`() = runBlocking {
        val (viewModel, settingsStore, apiKeyStore) = createSettingsViewModel("unified_flow")
        withTimeout(5_000) { viewModel.uiState.first { it.endpoints.isNotEmpty() } }

        assertFalse(viewModel.uiState.value.useUnifiedConfig)
        assertEquals(EndpointRole.ASR, viewModel.uiState.value.selectedRole)

        // Toggle to unified mode: persists and aligns selectedRole to LLM.
        viewModel.onEvent(SettingsUiEvent.SetUseUnifiedConfig(true))
        val unifiedState = withTimeout(5_000) { viewModel.uiState.first { it.useUnifiedConfig } }
        assertTrue(unifiedState.useUnifiedConfig)
        assertEquals(EndpointRole.LLM, unifiedState.selectedRole)
        assertTrue(settingsStore.observeSettings().first().useUnifiedConfig)

        // Applying DeepSeek in unified mode populates unified (LLM) draft only without persisting yet, with blank model.
        val originalPersistedAsr = settingsStore.observeSettings().first().asr
        val applyEffectDeferred = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.ApplyProvider("deepseek"))
        assertEquals(
            SettingsUiEffect.UnifiedProviderApplied("deepseek", needsModelCheck = true),
            withTimeout(5_000) { applyEffectDeferred.await() },
        )
        val draftLlm = viewModel.uiState.value.endpoints.getValue(EndpointRole.LLM).settings
        assertEquals("https://api.deepseek.com/v1", draftLlm.baseUrl)
        assertEquals("", draftLlm.model)
        assertEquals(64_000, draftLlm.maxContextTokens)
        assertEquals(originalPersistedAsr, settingsStore.observeSettings().first().asr)

        // User selects or enters a model ID, edits numeric draft & API key draft; verify toString redacts secret.
        viewModel.onEvent(SettingsUiEvent.SelectModel("deepseek-chat"))
        val secret = "sk-unified-vm-secret"
        viewModel.onEvent(SettingsUiEvent.UpdateNumericField("LLM.maxContext", "96000"))
        viewModel.onEvent(SettingsUiEvent.UpdateNumericField("LLM.inputPrice", "0.30"))
        viewModel.onEvent(SettingsUiEvent.UpdateApiKey(secret))
        assertFalse(viewModel.uiState.value.toString().contains(secret))

        // SaveUnifiedEndpoint persists to all 3 endpoints and all 3 keystore slots and clears apiKeyDraft.
        val saveEffectDeferred = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.SaveUnifiedEndpoint)
        assertEquals(
            SettingsUiEffect.ShowMessage(R.string.settings_unified_saved),
            withTimeout(5_000) { saveEffectDeferred.await() },
        )
        val persisted = settingsStore.observeSettings().first()
        assertEquals("https://api.deepseek.com/v1", persisted.asr.baseUrl)
        assertEquals("deepseek-chat", persisted.asr.model)
        assertEquals(96_000, persisted.asr.maxContextTokens)
        assertEquals(0.30, persisted.asr.inputUsdPerMillionTokens, 0.0)
        assertEquals(persisted.asr, persisted.vision)
        assertEquals(persisted.asr, persisted.llm)
        assertEquals(ApiKeyReadResult.Found(secret), apiKeyStore.getApiKey(ApiKeySlot.ASR))
        assertEquals(ApiKeyReadResult.Found(secret), apiKeyStore.getApiKey(ApiKeySlot.VISION))
        assertEquals(ApiKeyReadResult.Found(secret), apiKeyStore.getApiKey(ApiKeySlot.LLM))
        assertEquals("", viewModel.uiState.value.apiKeyDraft)

        // TestUnifiedConnectivity runs in offline fixture mode and surfaces result.
        viewModel.onEvent(SettingsUiEvent.TestUnifiedConnectivity)
        val testedState = withTimeout(5_000) { viewModel.uiState.first { it.testResult != null && !it.isTesting } }
        assertEquals(ConnectivityTestResult.OfflineFixtureReady, testedState.testResult)

        // ClearUnifiedApiKey clears all 3 slots and emits snackbar message.
        val clearEffectDeferred = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.ClearUnifiedApiKey)
        assertEquals(
            SettingsUiEffect.ShowMessage(R.string.settings_unified_keys_cleared),
            withTimeout(5_000) { clearEffectDeferred.await() },
        )
        assertEquals(ApiKeyReadResult.Empty, apiKeyStore.getApiKey(ApiKeySlot.ASR))
        assertEquals(ApiKeyReadResult.Empty, apiKeyStore.getApiKey(ApiKeySlot.VISION))
        assertEquals(ApiKeyReadResult.Empty, apiKeyStore.getApiKey(ApiKeySlot.LLM))
    }

    @Test fun `validateEndpointForSave reports all missing and invalid fields and passes valid configs`() {
        val valid = StoredEndpointSettings(
            baseUrl = "https://api.openai.com/v1",
            model = "gpt-4o-mini",
            maxContextTokens = 128_000,
            inputUsdPerMillionTokens = 0.15,
            outputUsdPerMillionTokens = 0.60,
            audioUsdPerMinute = 0.006,
        )

        // Complete configuration passes in both Live BYOK and Offline Fixture modes.
        assertEquals(
            emptyList<EndpointValidationIssue>(),
            validateEndpointForSave(
                role = EndpointRole.LLM,
                unified = false,
                settings = valid,
                numericDrafts = emptyMap(),
                aiMode = AiMode.LIVE_BYOK,
                hasSavedApiKey = true,
                apiKeyDraft = "",
            ),
        )
        assertEquals(
            emptyList<EndpointValidationIssue>(),
            validateEndpointForSave(
                role = EndpointRole.ASR,
                unified = false,
                settings = valid.copy(model = "whisper-1"),
                numericDrafts = emptyMap(),
                aiMode = AiMode.OFFLINE_FIXTURE,
                hasSavedApiKey = false,
                apiKeyDraft = "",
            ),
        )

        // Missing Base URL.
        assertEquals(
            listOf(EndpointValidationIssue.EMPTY_BASE_URL),
            validateEndpointForSave(
                role = EndpointRole.LLM,
                unified = false,
                settings = valid.copy(baseUrl = "   "),
                numericDrafts = emptyMap(),
                aiMode = AiMode.OFFLINE_FIXTURE,
                hasSavedApiKey = false,
                apiKeyDraft = "",
            ),
        )

        // Invalid Base URL protocol.
        assertEquals(
            listOf(EndpointValidationIssue.INVALID_BASE_URL_PROTOCOL),
            validateEndpointForSave(
                role = EndpointRole.LLM,
                unified = false,
                settings = valid.copy(baseUrl = "ftp://api.openai.com/v1"),
                numericDrafts = emptyMap(),
                aiMode = AiMode.OFFLINE_FIXTURE,
                hasSavedApiKey = false,
                apiKeyDraft = "",
            ),
        )

        // Missing Model only.
        assertEquals(
            listOf(EndpointValidationIssue.EMPTY_MODEL),
            validateEndpointForSave(
                role = EndpointRole.LLM,
                unified = false,
                settings = valid.copy(model = ""),
                numericDrafts = emptyMap(),
                aiMode = AiMode.LIVE_BYOK,
                hasSavedApiKey = true,
                apiKeyDraft = "",
            ),
        )

        // Missing API Key in Live BYOK mode when neither saved nor drafted.
        assertEquals(
            listOf(EndpointValidationIssue.EMPTY_API_KEY),
            validateEndpointForSave(
                role = EndpointRole.LLM,
                unified = false,
                settings = valid,
                numericDrafts = emptyMap(),
                aiMode = AiMode.LIVE_BYOK,
                hasSavedApiKey = false,
                apiKeyDraft = "   ",
            ),
        )

        // Multiple missing and invalid core fields return the complete diagnostic list;
        // price fields no longer block saving.
        val multiIssues = validateEndpointForSave(
            role = EndpointRole.LLM,
            unified = true,
            settings = valid.copy(baseUrl = "api.deepseek.com/v1", model = ""),
            numericDrafts = mapOf(
                "LLM.maxContext" to "0",
                "LLM.inputPrice" to "-1.5",
                "LLM.outputPrice" to "abc",
            ),
            aiMode = AiMode.LIVE_BYOK,
            hasSavedApiKey = false,
            apiKeyDraft = "",
        )
        assertEquals(
            listOf(
                EndpointValidationIssue.INVALID_BASE_URL_PROTOCOL,
                EndpointValidationIssue.EMPTY_MODEL,
                EndpointValidationIssue.EMPTY_API_KEY,
                EndpointValidationIssue.INVALID_MAX_CONTEXT,
            ),
            multiIssues,
        )

        // Price fields never block saving even if malformed drafts are present.
        assertEquals(
            emptyList<EndpointValidationIssue>(),
            validateEndpointForSave(
                role = EndpointRole.ASR,
                unified = false,
                settings = valid,
                numericDrafts = mapOf("ASR.audioPrice" to "-0.01"),
                aiMode = AiMode.OFFLINE_FIXTURE,
                hasSavedApiKey = false,
                apiKeyDraft = "",
            ),
        )
    }

    @Test fun `validateEndpointForConnectivity enforces url model and live api key`() {
        val valid = StoredEndpointSettings(baseUrl = "https://api.openai.com/v1", model = "gpt-4o-mini")
        assertEquals(
            emptyList<EndpointValidationIssue>(),
            validateEndpointForConnectivity(valid, AiMode.LIVE_BYOK, hasSavedApiKey = false, apiKeyDraft = "sk-test"),
        )
        assertEquals(
            listOf(
                EndpointValidationIssue.EMPTY_BASE_URL,
                EndpointValidationIssue.EMPTY_MODEL,
                EndpointValidationIssue.EMPTY_API_KEY,
            ),
            validateEndpointForConnectivity(
                settings = valid.copy(baseUrl = "", model = " "),
                aiMode = AiMode.LIVE_BYOK,
                hasSavedApiKey = false,
                apiKeyDraft = "",
            ),
        )
        // Offline fixture mode does not require API Key.
        assertEquals(
            emptyList<EndpointValidationIssue>(),
            validateEndpointForConnectivity(valid, AiMode.OFFLINE_FIXTURE, hasSavedApiKey = false, apiKeyDraft = ""),
        )
    }

    @Test fun `invalid save and connectivity test emit ShowFeedback without persisting or making network calls`() = runBlocking {
        val networkCalls = AtomicInteger(0)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                networkCalls.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("""{"error":"invalid_api_key"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val (viewModel, settingsStore, _) = createSettingsViewModel("validation_guard", mockClient)
        withTimeout(5_000) { viewModel.uiState.first { it.endpoints.isNotEmpty() } }

        // Switch to Live BYOK mode so API key requirement is active.
        viewModel.onEvent(SettingsUiEvent.SetMode(offline = false))
        withTimeout(5_000) { viewModel.uiState.first { it.aiMode == AiMode.LIVE_BYOK } }

        val originalAsr = settingsStore.observeSettings().first().asr
        val originalLlm = settingsStore.observeSettings().first().llm

        // 1) Independent SaveEndpoint with invalid fields emits ShowFeedback and does not persist.
        viewModel.onEvent(SettingsUiEvent.SelectRole(EndpointRole.ASR))
        viewModel.onEvent(SettingsUiEvent.UpdateEndpoint(originalAsr.copy(baseUrl = "", model = "")))
        viewModel.onEvent(SettingsUiEvent.UpdateNumericField("ASR.maxContext", "0"))
        val saveFeedbackDeferred = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.SaveEndpoint)
        val saveEffect = withTimeout(5_000) { saveFeedbackDeferred.await() }
        assertEquals(
            SettingsUiEffect.ShowFeedback(
                SettingsFeedback.ValidationFailed(
                    forConnectivityTest = false,
                    unified = false,
                    role = EndpointRole.ASR,
                    issues = listOf(
                        EndpointValidationIssue.EMPTY_BASE_URL,
                        EndpointValidationIssue.EMPTY_MODEL,
                        EndpointValidationIssue.EMPTY_API_KEY,
                        EndpointValidationIssue.INVALID_MAX_CONTEXT,
                    ),
                ),
            ),
            saveEffect,
        )
        assertEquals(originalAsr, settingsStore.observeSettings().first().asr)
        assertEquals(0, networkCalls.get())

        // 2) Independent TestConnectivity with missing fields emits ShowFeedback and makes 0 HTTP requests.
        val testValidationDeferred = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.TestConnectivity)
        val testValidationEffect = withTimeout(5_000) { testValidationDeferred.await() }
        assertEquals(
            SettingsUiEffect.ShowFeedback(
                SettingsFeedback.ValidationFailed(
                    forConnectivityTest = true,
                    unified = false,
                    role = EndpointRole.ASR,
                    issues = listOf(
                        EndpointValidationIssue.EMPTY_BASE_URL,
                        EndpointValidationIssue.EMPTY_MODEL,
                        EndpointValidationIssue.EMPTY_API_KEY,
                    ),
                ),
            ),
            testValidationEffect,
        )
        assertFalse(viewModel.uiState.value.isTesting)
        assertEquals(0, networkCalls.get())

        // 3) Unified SaveUnifiedEndpoint with bad protocol + missing key emits ShowFeedback and does not persist.
        viewModel.onEvent(SettingsUiEvent.SetUseUnifiedConfig(true))
        withTimeout(5_000) { viewModel.uiState.first { it.useUnifiedConfig } }
        viewModel.onEvent(SettingsUiEvent.UpdateEndpoint(originalLlm.copy(baseUrl = "invalid-url", model = "")))
        val unifiedSaveDeferred = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.SaveUnifiedEndpoint)
        val unifiedSaveEffect = withTimeout(5_000) { unifiedSaveDeferred.await() }
        assertEquals(
            SettingsUiEffect.ShowFeedback(
                SettingsFeedback.ValidationFailed(
                    forConnectivityTest = false,
                    unified = true,
                    role = EndpointRole.LLM,
                    issues = listOf(
                        EndpointValidationIssue.INVALID_BASE_URL_PROTOCOL,
                        EndpointValidationIssue.EMPTY_MODEL,
                        EndpointValidationIssue.EMPTY_API_KEY,
                    ),
                ),
            ),
            unifiedSaveEffect,
        )
        assertEquals(originalLlm, settingsStore.observeSettings().first().llm)
        assertEquals(0, networkCalls.get())

        // 4) Valid inputs that get HTTP 401 from provider emit ConnectivityFailed feedback.
        viewModel.onEvent(SettingsUiEvent.UpdateEndpoint(originalLlm.copy(baseUrl = "https://api.openai.com/v1", model = "gpt-4o-mini")))
        viewModel.onEvent(SettingsUiEvent.UpdateApiKey("sk-invalid-for-test"))
        val connectivityFailDeferred = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.TestUnifiedConnectivity)
        val connectivityFailEffect = withTimeout(5_000) { connectivityFailDeferred.await() }
        assertEquals(
            SettingsUiEffect.ShowFeedback(
                SettingsFeedback.ConnectivityFailed(
                    unified = true,
                    role = EndpointRole.LLM,
                    failure = ConnectivityTestResult.Failure(ConnectivityFailureReason.UNAUTHORIZED, httpCode = 401),
                ),
            ),
            connectivityFailEffect,
        )
        assertEquals(1, networkCalls.get())
    }

    @Test fun `unified save keeps user chosen model across roles without injecting hardcoded ASR overrides`() = runBlocking {
        val openaiUserModel = StoredEndpointSettings(
            providerId = "openai",
            displayName = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            model = "gpt-5-mini",
            maxContextTokens = 128_000,
            inputUsdPerMillionTokens = 0.25,
            outputUsdPerMillionTokens = 1.00,
        )
        val openaiRouted = resolveUnifiedEndpointSettings(openaiUserModel)
        assertEquals("gpt-5-mini", openaiRouted.getValue(EndpointRole.ASR).model)
        assertEquals("gpt-5-mini", openaiRouted.getValue(EndpointRole.VISION).model)
        assertEquals("gpt-5-mini", openaiRouted.getValue(EndpointRole.LLM).model)
        assertEquals(UnifiedAsrRoutingPreview("gpt-5-mini", isAutoMapped = false), resolveUnifiedAsrPreview(openaiUserModel))

        val custom = StoredEndpointSettings(
            providerId = "custom",
            displayName = "Custom",
            baseUrl = "https://my-gateway.example/v1",
            model = "my-custom-model",
        )
        assertEquals("my-custom-model", resolveUnifiedEndpointSettings(custom).getValue(EndpointRole.ASR).model)
        assertEquals(UnifiedAsrRoutingPreview("my-custom-model", isAutoMapped = false), resolveUnifiedAsrPreview(custom))

        // End-to-end ViewModel saveUnifiedEndpoint persists the user's chosen model while sharing URL & API key.
        val (viewModel, settingsStore, apiKeyStore) = createSettingsViewModel("unified_asr_route")
        withTimeout(5_000) { viewModel.uiState.first { it.endpoints.isNotEmpty() } }

        viewModel.onEvent(SettingsUiEvent.SetUseUnifiedConfig(true))
        withTimeout(5_000) { viewModel.uiState.first { it.useUnifiedConfig } }
        viewModel.onEvent(SettingsUiEvent.ApplyProvider("openai"))
        viewModel.onEvent(SettingsUiEvent.SelectModel("gpt-5-mini"))
        viewModel.onEvent(SettingsUiEvent.UpdateApiKey("sk-openai-unified-route-key"))

        val saveEffect = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.SaveUnifiedEndpoint)
        assertEquals(SettingsUiEffect.ShowMessage(R.string.settings_unified_saved), withTimeout(5_000) { saveEffect.await() })

        val persisted = settingsStore.observeSettings().first()
        assertEquals("https://api.openai.com/v1", persisted.asr.baseUrl)
        assertEquals("openai", persisted.asr.providerId)
        assertEquals("gpt-5-mini", persisted.asr.model)
        assertEquals("gpt-5-mini", persisted.vision.model)
        assertEquals("gpt-5-mini", persisted.llm.model)
        assertEquals(ApiKeyReadResult.Found("sk-openai-unified-route-key"), apiKeyStore.getApiKey(ApiKeySlot.ASR))
        assertEquals(ApiKeyReadResult.Found("sk-openai-unified-route-key"), apiKeyStore.getApiKey(ApiKeySlot.VISION))
        assertEquals(ApiKeyReadResult.Found("sk-openai-unified-route-key"), apiKeyStore.getApiKey(ApiKeySlot.LLM))
    }

    @Test fun `asr engine switches persist reconcile and map cellular wifi download and delete states`() = runBlocking {
        // Pure state mapping and helper checks.
        assertEquals("0.0", formatModelSizeMb(0L))
        assertEquals("226.4", formatModelSizeMb(237_431_441L))
        assertEquals(0, computeDownloadPercent(0L, 0L))
        assertEquals(50, computeDownloadPercent(500L, 1_000L))
        assertEquals(100, computeDownloadPercent(2_000L, 1_000L))

        val deepseek = StoredEndpointSettings(providerId = "deepseek", baseUrl = "https://api.deepseek.com/v1", model = "deepseek-chat")
        val openai = StoredEndpointSettings(providerId = "openai", baseUrl = "https://api.openai.com/v1", model = "gpt-4.1-mini")
        val gemini = StoredEndpointSettings(providerId = "gemini_compat", baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai", model = "gemini-2.5-flash")
        assertFalse(shouldShowCloudAsrTextOnlyHint(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA, deepseek))
        assertTrue(shouldShowCloudAsrTextOnlyHint(StoredAiSettings.ASR_ENGINE_CLOUD_BYOK, deepseek))
        assertFalse(shouldShowCloudAsrTextOnlyHint(StoredAiSettings.ASR_ENGINE_CLOUD_BYOK, openai))
        assertFalse(shouldShowCloudAsrTextOnlyHint(StoredAiSettings.ASR_ENGINE_CLOUD_BYOK, gemini))

        // Reconcile preserves asrEngine updates from ByokState.
        val baseState = SettingsUiState()
        val cloudByok = ByokState(
            aiMode = AiMode.LIVE_BYOK,
            endpoints = EndpointRole.entries.associateWith { ByokEndpointState(StoredEndpointSettings(), false) },
            asrEngine = StoredAiSettings.ASR_ENGINE_CLOUD_BYOK,
        )
        assertEquals(
            StoredAiSettings.ASR_ENGINE_CLOUD_BYOK,
            baseState.reconcile(cloudByok, emptyMap()).asrEngine,
        )

        // End-to-end ViewModel checks: engine switch, cellular confirm gate, download & delete with engine close.
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        val configFile = File(temporaryFolder.root, "asr_engine_config.preferences_pb")
        val keyFile = File(temporaryFolder.root, "asr_engine_keys.preferences_pb")
        val settingsStore = AiSettingsStore(PreferenceDataStoreFactory.create(scope = newScope, produceFile = { configFile }))
        val apiKeyStore = SecureApiKeyStore(
            PreferenceDataStoreFactory.create(scope = newScope, produceFile = { keyFile }),
            PassThroughCipher,
        )
        val byokRepo = ByokSettingsRepository(settingsStore, apiKeyStore, EndpointConnectivityTester())
        val db = AudFrameDatabase.createInMemory().also { database = it }
        val sceneRepo = ScenePresetRepository(db.scenePresetDao())

        val onWifiFlag = AtomicBoolean(false)
        val engineClosed = AtomicBoolean(false)
        val modelBytes = "onnx-bytes".toByteArray()
        val tokensBytes = "0 <blank>\n".toByteArray()
        val mockDownloadClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val bodyBytes = if (chain.request().url.encodedPath.endsWith(LocalAsrModelManager.MODEL_FILE_NAME)) {
                    modelBytes
                } else {
                    tokensBytes
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyBytes.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()
        val modelManager = LocalAsrModelManager(
            modelsRootDir = File(temporaryFolder.root, "asr_models_vm"),
            okHttpClient = mockDownloadClient,
            mirrorBaseUrls = listOf("https://mirror.example/"),
            modelFiles = listOf(
                ModelFileSpec(LocalAsrModelManager.MODEL_FILE_NAME, modelBytes.size.toLong()),
                ModelFileSpec(LocalAsrModelManager.TOKENS_FILE_NAME, tokensBytes.size.toLong()),
            ),
            wifiChecker = { onWifiFlag.get() },
        )

        val viewModel = SettingsViewModel(
            repository = byokRepo,
            scenes = sceneRepo,
            localAsrModelManager = modelManager,
            onReleaseLocalAsrEngine = { engineClosed.set(true) },
            localAsrDownloadScope = newScope,
            externalScope = newScope,
        )
        withTimeout(5_000) { viewModel.uiState.first { it.endpoints.isNotEmpty() } }

        // Default engine is LOCAL_SHERPA and model is NotInstalled.
        assertEquals(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA, viewModel.uiState.value.asrEngine)
        assertEquals(LocalAsrModelState.NotInstalled, viewModel.uiState.value.localAsrModelState)

        // Pre-flight intercept guard only triggers for full pipeline + LIVE_BYOK + LOCAL_SHERPA + missing model.
        assertTrue(
            shouldInterceptMissingLocalAsrModel(
                summaryOnly = false,
                aiMode = AiMode.LIVE_BYOK,
                asrEngine = StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA,
                isModelReady = false,
            ),
        )
        assertFalse(
            shouldInterceptMissingLocalAsrModel(
                summaryOnly = true,
                aiMode = AiMode.LIVE_BYOK,
                asrEngine = StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA,
                isModelReady = false,
            ),
        )
        assertFalse(
            shouldInterceptMissingLocalAsrModel(
                summaryOnly = false,
                aiMode = AiMode.OFFLINE_FIXTURE,
                asrEngine = StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA,
                isModelReady = false,
            ),
        )
        assertFalse(
            shouldInterceptMissingLocalAsrModel(
                summaryOnly = false,
                aiMode = AiMode.LIVE_BYOK,
                asrEngine = StoredAiSettings.ASR_ENGINE_CLOUD_BYOK,
                isModelReady = false,
            ),
        )
        assertFalse(
            shouldInterceptMissingLocalAsrModel(
                summaryOnly = false,
                aiMode = AiMode.LIVE_BYOK,
                asrEngine = StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA,
                isModelReady = true,
            ),
        )

        // Toggle to CLOUD_BYOK and back to LOCAL_SHERPA.
        viewModel.onEvent(SettingsUiEvent.SetAsrEngine(StoredAiSettings.ASR_ENGINE_CLOUD_BYOK))
        withTimeout(5_000) { viewModel.uiState.first { it.asrEngine == StoredAiSettings.ASR_ENGINE_CLOUD_BYOK } }
        assertEquals(StoredAiSettings.ASR_ENGINE_CLOUD_BYOK, settingsStore.observeSettings().first().asrEngine)

        viewModel.onEvent(SettingsUiEvent.SetAsrEngine(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA))
        withTimeout(5_000) { viewModel.uiState.first { it.asrEngine == StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA } }

        // On cellular (isOnWifi = false): RequestDownload opens confirmation instead of downloading immediately.
        viewModel.onEvent(SettingsUiEvent.RequestDownloadLocalAsrModel)
        assertTrue(viewModel.uiState.value.showCellularDownloadConfirm)
        assertFalse(modelManager.isModelReady())

        // Confirm cellular download completes and transitions localAsrModelState to Ready.
        val downloadedEffect = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.ConfirmCellularDownloadLocalAsrModel)
        assertFalse(viewModel.uiState.value.showCellularDownloadConfirm)
        val readyState = withTimeout(5_000) { viewModel.uiState.first { it.localAsrModelState is LocalAsrModelState.Ready } }
        assertTrue(readyState.localAsrModelState is LocalAsrModelState.Ready)
        assertEquals(SettingsUiEffect.ShowMessage(R.string.settings_asr_local_downloaded), withTimeout(5_000) { downloadedEffect.await() })

        // Delete confirmation closes native engine and removes files.
        viewModel.onEvent(SettingsUiEvent.RequestDeleteLocalAsrModel)
        assertTrue(viewModel.uiState.value.showDeleteLocalAsrModelConfirm)
        val deletedEffect = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.ConfirmDeleteLocalAsrModel)
        withTimeout(5_000) { viewModel.uiState.first { it.localAsrModelState == LocalAsrModelState.NotInstalled } }
        assertTrue(engineClosed.get())
        assertFalse(modelManager.isModelReady())
        assertEquals(SettingsUiEffect.ShowMessage(R.string.settings_asr_local_deleted), withTimeout(5_000) { deletedEffect.await() })
    }

    @Test fun `fetchAvailableModels validates locally fetches live catalog filters selects and manages custom models`() = runBlocking {
        val secret = "sk-live-fetch-secret-never-leak"
        val httpCalls = AtomicInteger(0)
        val shouldFail401 = AtomicBoolean(false)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                httpCalls.incrementAndGet()
                if (shouldFail401.get()) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(401)
                        .message("Unauthorized")
                        .body("""{"error":"bad key $secret"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"data":[{"id":"deepseek-reasoner","owned_by":"deepseek"},{"id":"deepseek-chat","owned_by":"deepseek"}]}"""
                                .toResponseBody("application/json".toMediaType()),
                        )
                        .build()
                }
            }
            .build()

        val (viewModel, settingsStore, _) = createSettingsViewModel("fetch_models", mockClient)
        withTimeout(5_000) { viewModel.uiState.first { it.endpoints.isNotEmpty() } }

        // Pure filter test.
        val sampleModels = listOf(
            RemoteModelInfo("deepseek-chat", "deepseek"),
            RemoteModelInfo("gpt-5-mini", "openai"),
        )
        assertEquals(listOf(sampleModels[0]), filterRemoteModels(sampleModels, "chat"))
        assertEquals(listOf(sampleModels[1]), filterRemoteModels(sampleModels, "openai mini"))

        viewModel.onEvent(SettingsUiEvent.SetUseUnifiedConfig(true))
        withTimeout(5_000) { viewModel.uiState.first { it.useUnifiedConfig } }
        viewModel.onEvent(SettingsUiEvent.ApplyProvider("deepseek"))

        // Missing API key is caught locally with 0 HTTP requests (model does NOT need to be filled).
        val validationDeferred = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.FetchAvailableModels)
        assertEquals(
            SettingsUiEffect.ShowFeedback(
                SettingsFeedback.ModelFetchValidationFailed(
                    unified = true,
                    role = EndpointRole.LLM,
                    issues = listOf(EndpointValidationIssue.EMPTY_API_KEY),
                ),
            ),
            withTimeout(5_000) { validationDeferred.await() },
        )
        assertEquals(0, httpCalls.get())

        // HTTP 401 emits sanitized ModelFetchFailed feedback.
        viewModel.onEvent(SettingsUiEvent.UpdateApiKey(secret))
        shouldFail401.set(true)
        val failDeferred = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.FetchAvailableModels)
        val failEffect = withTimeout(5_000) { failDeferred.await() }
        assertEquals(
            SettingsUiEffect.ShowFeedback(
                SettingsFeedback.ModelFetchFailed(
                    unified = true,
                    role = EndpointRole.LLM,
                    failure = ModelListFetchResult.Failure(ConnectivityFailureReason.UNAUTHORIZED, httpCode = 401),
                ),
            ),
            failEffect,
        )
        assertFalse(failEffect.toString().contains(secret))
        assertEquals(1, httpCalls.get())

        // Successful fetch opens ModelPickerSheetState with sorted models.
        shouldFail401.set(false)
        viewModel.onEvent(SettingsUiEvent.FetchAvailableModels)
        val pickedState = withTimeout(5_000) { viewModel.uiState.first { it.modelPicker != null } }
        assertEquals(
            listOf("deepseek-chat", "deepseek-reasoner"),
            pickedState.modelPicker!!.models.map { it.id },
        )
        assertEquals("https://api.deepseek.com/v1", pickedState.modelPicker!!.providerKey)

        // Selecting a fetched model fills endpoint model, closes picker, and bookmarks it into savedModelsByProvider.
        viewModel.onEvent(SettingsUiEvent.SelectModel("deepseek-reasoner", saveToFavorites = true))
        val afterSelect = withTimeout(5_000) {
            viewModel.uiState.first {
                it.modelPicker == null &&
                    it.endpoints[EndpointRole.LLM]?.settings?.model == "deepseek-reasoner" &&
                    it.savedModelsForActiveProvider().contains("deepseek-reasoner")
            }
        }
        assertEquals(listOf("deepseek-reasoner"), afterSelect.savedModelsForActiveProvider())

        // Manual AddCustomModel adds to provider list, selects it, and emits snackbar message.
        val addEffect = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.AddCustomModel("deepseek-v3.5", selectImmediately = true))
        assertEquals(SettingsUiEffect.ShowMessage(R.string.settings_model_added), withTimeout(5_000) { addEffect.await() })
        withTimeout(5_000) {
            viewModel.uiState.first {
                it.endpoints[EndpointRole.LLM]?.settings?.model == "deepseek-v3.5" &&
                    it.savedModelsForActiveProvider() == listOf("deepseek-reasoner", "deepseek-v3.5")
            }
        }
        assertEquals(
            listOf("deepseek-reasoner", "deepseek-v3.5"),
            settingsStore.observeSettings().first().savedModelsFor("https://api.deepseek.com/v1"),
        )

        // RemoveSavedModel removes the chosen model from the provider list.
        viewModel.onEvent(SettingsUiEvent.RemoveSavedModel("deepseek-reasoner"))
        val afterRemove = withTimeout(5_000) {
            viewModel.uiState.first { it.savedModelsForActiveProvider() == listOf("deepseek-v3.5") }
        }
        assertEquals(listOf("deepseek-v3.5"), afterRemove.savedModelsForActiveProvider())
    }

    @Test fun `custom scene editor validates blank name saves persists duplicates and deletes custom template`() = runBlocking {
        val (viewModel, _, _) = createSettingsViewModel("custom_scene")
        withTimeout(5_000) { viewModel.uiState.first { it.endpoints.isNotEmpty() } }

        viewModel.onEvent(SettingsUiEvent.NewScene)
        assertTrue(viewModel.uiState.value.editor != null)

        // Saving blank name sets showNameError and keeps editor open without persisting.
        viewModel.onEvent(SettingsUiEvent.SaveEditor)
        val errored = withTimeout(5_000) { viewModel.uiState.first { it.editor?.showNameError == true } }
        assertTrue(errored.editor!!.showNameError)

        // Filling custom scene fields and saving persists to Room and closes editor.
        viewModel.onEvent(
            SettingsUiEvent.UpdateEditor(
                SceneEditorState(
                    name = "项目周会",
                    description = "聚焦里程碑进展与阻塞项",
                    channelMode = ChannelMode.STEREO_ENERGY_DIARIZATION,
                    summaryPrompt = "按目标进展、风险阻塞、下周计划输出纪要",
                    visionPrompt = "",
                    quickTags = "重点，待办, 阻塞",
                ),
            ),
        )
        val savedEffect = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.SaveEditor)
        assertEquals(SettingsUiEffect.ShowMessage(R.string.settings_scene_saved), withTimeout(5_000) { savedEffect.await() })

        val stateWithCustom = withTimeout(5_000) {
            viewModel.uiState.first { state ->
                state.editor == null && state.scenes.any { !it.isBuiltIn && it.name == "项目周会" }
            }
        }
        val created = stateWithCustom.scenes.first { !it.isBuiltIn && it.name == "项目周会" }
        assertEquals("聚焦里程碑进展与阻塞项", created.description)
        assertEquals(ChannelMode.STEREO_ENERGY_DIARIZATION, created.recommendedChannelMode)
        assertEquals("按目标进展、风险阻塞、下周计划输出纪要", created.summarySystemPrompt)
        assertEquals("", created.visionSystemPrompt)
        assertEquals(listOf("重点", "待办", "阻塞"), created.quickTags)

        // Delete custom template works after confirmation.
        viewModel.onEvent(SettingsUiEvent.RequestDelete(created))
        assertEquals(created.id, viewModel.uiState.value.deleteCandidate?.id)
        val deletedEffect = async(start = CoroutineStart.UNDISPATCHED) { viewModel.effects.first() }
        viewModel.onEvent(SettingsUiEvent.ConfirmDelete)
        assertEquals(SettingsUiEffect.ShowMessage(R.string.settings_scene_deleted), withTimeout(5_000) { deletedEffect.await() })
        val afterDelete = withTimeout(5_000) {
            viewModel.uiState.first { state -> state.scenes.none { it.id == created.id } }
        }
        assertTrue(afterDelete.scenes.none { it.id == created.id })
    }

    @Test fun `extractEndpointHost parses standard custom and invalid URLs safely`() {
        assertEquals("api.deepseek.com", extractEndpointHost("https://api.deepseek.com/v1"))
        assertEquals("generativelanguage.googleapis.com", extractEndpointHost("https://generativelanguage.googleapis.com/v1beta/openai"))
        assertEquals("localhost:11434", extractEndpointHost("http://localhost:11434/v1"))
        assertEquals("api.moonshot.cn", extractEndpointHost("api.moonshot.cn/v1"))
        assertNull(extractEndpointHost(""))
        assertNull(extractEndpointHost("   "))
        assertNull(extractEndpointHost("://bad url"))
    }

    @Test fun `shouldShowSavedModelQuickSwitch hides single duplicate active model and shows when alternatives exist`() {
        assertFalse(shouldShowSavedModelQuickSwitch(emptyList(), "deepseek-flash"))
        assertFalse(shouldShowSavedModelQuickSwitch(listOf("deepseek-flash"), "deepseek-flash"))
        assertFalse(shouldShowSavedModelQuickSwitch(listOf("DeepSeek-Flash"), "deepseek-flash"))
        assertTrue(shouldShowSavedModelQuickSwitch(listOf("deepseek-flash"), ""))
        assertTrue(shouldShowSavedModelQuickSwitch(listOf("deepseek-flash", "deepseek-reasoner"), "deepseek-flash"))
        assertTrue(shouldShowSavedModelQuickSwitch(listOf("gpt-4o-mini"), "deepseek-flash"))
    }

    private fun createSettingsViewModel(
        prefix: String,
        httpClient: OkHttpClient? = null,
    ): Triple<SettingsViewModel, AiSettingsStore, SecureApiKeyStore> {
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        val configFile = File(temporaryFolder.root, "${prefix}_config.preferences_pb")
        val keyFile = File(temporaryFolder.root, "${prefix}_keys.preferences_pb")
        val settingsStore = AiSettingsStore(PreferenceDataStoreFactory.create(scope = newScope, produceFile = { configFile }))
        val apiKeyStore = SecureApiKeyStore(
            PreferenceDataStoreFactory.create(scope = newScope, produceFile = { keyFile }),
            PassThroughCipher,
        )
        val byokRepo = ByokSettingsRepository(settingsStore, apiKeyStore, EndpointConnectivityTester(client = httpClient))
        val db = AudFrameDatabase.createInMemory().also { database = it }
        val sceneRepo = ScenePresetRepository(db.scenePresetDao())
        return Triple(SettingsViewModel(byokRepo, sceneRepo, externalScope = newScope), settingsStore, apiKeyStore)
    }

    private object PassThroughCipher : TextCipher {
        override fun encrypt(plainText: String): String = plainText
        override fun decryptOrNull(encodedPayload: String): String = encodedPayload
        override fun resetKey() = Unit
    }
}
