package com.audframe.app.feature.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.audframe.core.ai.config.AiMode
import com.audframe.core.ai.config.EndpointRole
import com.audframe.core.ai.connectivity.ConnectivityTestResult
import com.audframe.core.ai.connectivity.EndpointConnectivityTester
import com.audframe.core.data.crypto.ApiKeyReadResult
import com.audframe.core.data.crypto.ApiKeySlot
import com.audframe.core.data.crypto.SecureApiKeyStore
import com.audframe.core.data.crypto.TextCipher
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

class ByokSettingsRepositoryTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private var scope: CoroutineScope? = null
    @After fun tearDown() { scope?.cancel() }

    @Test fun `offline test performs zero requests and plaintext only goes to encrypted store`() = runBlocking {
        val secret = "sk-plaintext-must-not-hit-config"
        val cipher = TestCipher()
        val (repository, settingsStore, apiKeyStore, configFile) = repository(cipher)
        var containerMode = AiMode.OFFLINE_FIXTURE
        val modeAware = ByokSettingsRepository(settingsStore, apiKeyStore, EndpointConnectivityTester()) { containerMode = it }
        assertEquals(ConnectivityTestResult.OfflineFixtureReady, modeAware.testConnectivity(EndpointRole.LLM, StoredEndpointSettings(), secret))
        modeAware.saveEndpoint(EndpointRole.LLM, StoredEndpointSettings(baseUrl = "https://example.com/v1", model = "test"), secret)
        assertEquals(ApiKeyReadResult.Found(secret), apiKeyStore.getApiKey(ApiKeySlot.LLM))
        assertFalse(configFile.readBytes().toString(Charsets.ISO_8859_1).contains(secret))
        assertTrue(modeAware.observeByokState().first().endpoint(EndpointRole.LLM).hasApiKey)
        modeAware.setMode(AiMode.LIVE_BYOK)
        assertEquals(AiMode.LIVE_BYOK, containerMode)
        modeAware.clearApiKey(EndpointRole.LLM)
        assertFalse(modeAware.observeByokState().first().endpoint(EndpointRole.LLM).hasApiKey)
        assertEquals(AiMode.LIVE_BYOK, repository.currentMode())
    }

    @Test fun `corrupted key emits recovery and clears presence`() = runBlocking {
        val cipher = TestCipher()
        val (repository, _, keys, _) = repository(cipher)
        keys.saveApiKey(ApiKeySlot.ASR, "recover-me")
        repository.setMode(AiMode.LIVE_BYOK)
        cipher.fail = true
        val event = async(start = CoroutineStart.UNDISPATCHED) { repository.recoveryRequiredEvents.first() }
        val result = repository.testConnectivity(
            EndpointRole.ASR,
            StoredEndpointSettings(baseUrl = "https://example.invalid/v1", model = "test-model"),
            "",
        )
        assertTrue(result is ConnectivityTestResult.Failure)
        assertEquals(
            com.audframe.core.ai.connectivity.ConnectivityFailureReason.EMPTY_API_KEY,
            (result as ConnectivityTestResult.Failure).reason,
        )
        assertEquals(ApiKeySlot.ASR, event.await())
        assertFalse(repository.observeByokState().first().endpoint(EndpointRole.ASR).hasApiKey)
    }

    @Test fun `theme mode persists through repository and streams in byok state`() = runBlocking {
        val cipher = TestCipher()
        val (repository, _, _, _) = repository(cipher)
        assertEquals(StoredAiSettings.THEME_SYSTEM, repository.observeByokState().first().themeMode)

        repository.setThemeMode(StoredAiSettings.THEME_DARK)
        assertEquals(StoredAiSettings.THEME_DARK, repository.observeByokState().first().themeMode)

        repository.setThemeMode(StoredAiSettings.THEME_LIGHT)
        assertEquals(StoredAiSettings.THEME_LIGHT, repository.observeByokState().first().themeMode)
    }

    @Test fun `syncApiKeyToRoles copies encrypted key only to specified target roles without leaking plaintext`() = runBlocking {
        val cipher = TestCipher()
        val (repository, _, keys, configFile) = repository(cipher)
        val secret = "sk-shared-provider-secret"
        val otherSecret = "sk-distinct-provider-secret"
        keys.saveApiKey(ApiKeySlot.LLM, secret)
        keys.saveApiKey(ApiKeySlot.VISION, otherSecret)

        val syncedCount = repository.syncApiKeyToRoles(
            sourceRole = EndpointRole.LLM,
            targetRoles = listOf(EndpointRole.ASR, EndpointRole.LLM),
        )

        assertEquals(1, syncedCount)
        assertEquals(ApiKeyReadResult.Found(secret), keys.getApiKey(ApiKeySlot.ASR))
        assertEquals(ApiKeyReadResult.Found(secret), keys.getApiKey(ApiKeySlot.LLM))
        assertEquals(ApiKeyReadResult.Found(otherSecret), keys.getApiKey(ApiKeySlot.VISION))
        assertFalse(configFile.exists() && configFile.readBytes().toString(Charsets.ISO_8859_1).contains(secret))
    }

    @Test fun `unified config saves all endpoints and keystore slots and clears all keys`() = runBlocking {
        val cipher = TestCipher()
        val (repository, settingsStore, keys, configFile) = repository(cipher)
        val secret = "sk-unified-secret-must-stay-encrypted"
        val unified = StoredEndpointSettings(
            providerId = "gemini_compat",
            displayName = "Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            model = "gemini-2.5-flash",
            maxContextTokens = 1_000_000,
            inputUsdPerMillionTokens = 0.15,
            outputUsdPerMillionTokens = 0.60,
        )

        assertFalse(repository.observeByokState().first().useUnifiedConfig)
        repository.setUseUnifiedConfig(true)
        assertTrue(repository.observeByokState().first().useUnifiedConfig)

        repository.saveUnifiedEndpoint(unified, secret)
        val persisted = settingsStore.observeSettings().first()
        assertEquals(unified, persisted.asr)
        assertEquals(unified, persisted.vision)
        assertEquals(unified, persisted.llm)
        assertEquals(ApiKeyReadResult.Found(secret), keys.getApiKey(ApiKeySlot.ASR))
        assertEquals(ApiKeyReadResult.Found(secret), keys.getApiKey(ApiKeySlot.VISION))
        assertEquals(ApiKeyReadResult.Found(secret), keys.getApiKey(ApiKeySlot.LLM))
        assertFalse(configFile.readBytes().toString(Charsets.ISO_8859_1).contains(secret))

        val stateAfterSave = repository.observeByokState().first()
        assertTrue(stateAfterSave.useUnifiedConfig)
        EndpointRole.entries.forEach { role ->
            assertEquals(unified, stateAfterSave.endpoint(role).settings)
            assertTrue(stateAfterSave.endpoint(role).hasApiKey)
        }

        // Updating unified settings with null apiKey preserves existing encrypted keys across all slots.
        val updatedModel = unified.copy(model = "gemini-2.5-pro")
        repository.saveUnifiedEndpoint(updatedModel, newApiKey = null)
        assertEquals("gemini-2.5-pro", settingsStore.observeSettings().first().asr.model)
        assertEquals(ApiKeyReadResult.Found(secret), keys.getApiKey(ApiKeySlot.ASR))
        assertEquals(ApiKeyReadResult.Found(secret), keys.getApiKey(ApiKeySlot.VISION))
        assertEquals(ApiKeyReadResult.Found(secret), keys.getApiKey(ApiKeySlot.LLM))

        repository.clearAllApiKeys()
        val stateAfterClear = repository.observeByokState().first()
        EndpointRole.entries.forEach { role ->
            assertFalse(stateAfterClear.endpoint(role).hasApiKey)
        }
        assertEquals(ApiKeyReadResult.Empty, keys.getApiKey(ApiKeySlot.ASR))
        assertEquals(ApiKeyReadResult.Empty, keys.getApiKey(ApiKeySlot.VISION))
        assertEquals(ApiKeyReadResult.Empty, keys.getApiKey(ApiKeySlot.LLM))
    }

    private fun repository(cipher: TestCipher): Fixture {
        val configFile = File(temporaryFolder.root, "config.preferences_pb")
        val keyFile = File(temporaryFolder.root, "keys.preferences_pb")
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        val settings = AiSettingsStore(PreferenceDataStoreFactory.create(scope = newScope, produceFile = { configFile }))
        val keys = SecureApiKeyStore(PreferenceDataStoreFactory.create(scope = newScope, produceFile = { keyFile }), cipher)
        return Fixture(ByokSettingsRepository(settings, keys, EndpointConnectivityTester()), settings, keys, configFile)
    }
    private data class Fixture(val repository: ByokSettingsRepository, val settings: AiSettingsStore, val keys: SecureApiKeyStore, val file: File)
    private class TestCipher(var fail: Boolean = false) : TextCipher {
        private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun encrypt(plainText: String): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(plainText.toByteArray()))
        }
        override fun decryptOrNull(encodedPayload: String): String? {
            if (fail) return null
            val bytes = Base64.getDecoder().decode(encodedPayload)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOf(12))) }
            return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)))
        }
        override fun resetKey() = Unit
    }
}
