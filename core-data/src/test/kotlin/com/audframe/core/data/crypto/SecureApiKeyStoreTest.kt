package com.audframe.core.data.crypto

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineStart
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.InvalidKeyException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureApiKeyStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private var scope: CoroutineScope? = null

    @After
    fun tearDown() {
        scope?.cancel()
    }

    @Test
    fun slotsAreIndependentlyEncryptedReadableClearableAndExposePresenceOnly() = runBlocking {
        val cipher = InMemoryTextCipher()
        val (store, file) = newStore(cipher)
        val asrKey = "asr-test-secret-123"
        val visionKey = "vision-test-secret-456"
        val llmKey = "llm-test-secret-789"

        store.saveApiKey(ApiKeySlot.ASR, asrKey)
        store.saveApiKey(ApiKeySlot.VISION, visionKey)
        store.saveApiKey(ApiKeySlot.LLM, llmKey)

        assertEquals(ApiKeyReadResult.Found(asrKey), store.getApiKey(ApiKeySlot.ASR))
        assertEquals(ApiKeyReadResult.Found(visionKey), store.getApiKey(ApiKeySlot.VISION))
        assertEquals(ApiKeyReadResult.Found(llmKey), store.getApiKey(ApiKeySlot.LLM))
        assertEquals(
            mapOf(ApiKeySlot.ASR to true, ApiKeySlot.VISION to true, ApiKeySlot.LLM to true),
            store.observeKeyPresence().first(),
        )

        val fileContents = file.readBytes().toString(Charsets.ISO_8859_1)
        listOf(asrKey, visionKey, llmKey).forEach { secret ->
            assertFalse("A plaintext key reached the DataStore file", fileContents.contains(secret))
        }
        assertEquals("SecureApiKeyStore", store.toString())
        assertFalse(store.getApiKey(ApiKeySlot.ASR).toString().contains(asrKey))

        store.clearApiKey(ApiKeySlot.ASR)
        assertEquals(ApiKeyReadResult.Empty, store.getApiKey(ApiKeySlot.ASR))
        assertEquals(ApiKeyReadResult.Found(visionKey), store.getApiKey(ApiKeySlot.VISION))
        store.clearAll()
        assertTrue(store.observeKeyPresence().first().values.none { it })
    }

    @Test
    fun corruptedCiphertextIsClearedAndCanBeReplaced() = runBlocking {
        val cipher = InMemoryTextCipher()
        val (store) = newStore(cipher)
        store.saveApiKey(ApiKeySlot.LLM, "key-before-corruption")
        cipher.failDecrypt = true
        val recoveryEvent = async(start = CoroutineStart.UNDISPATCHED) {
            store.recoveryRequiredEvents.first()
        }

        assertEquals(ApiKeyReadResult.CorruptedAndCleared(ApiKeySlot.LLM), store.getApiKey(ApiKeySlot.LLM))
        assertEquals(ApiKeySlot.LLM, recoveryEvent.await())
        assertEquals(ApiKeyReadResult.Empty, store.getApiKey(ApiKeySlot.LLM))
        assertFalse(store.observeKeyPresence().first().getValue(ApiKeySlot.LLM))

        cipher.failDecrypt = false
        store.saveApiKey(ApiKeySlot.LLM, "replacement-key")
        assertEquals(ApiKeyReadResult.Found("replacement-key"), store.getApiKey(ApiKeySlot.LLM))
    }

    @Test
    fun customSlotsAreIsolatedVisibleAndClearedWithTheirOwnIdentifier() = runBlocking {
        val (store) = newStore(InMemoryTextCipher())
        val customSlot = ApiKeySlot.custom("openrouter-asr")
        store.saveApiKey(customSlot, "custom-provider-secret")
        store.saveApiKey(ApiKeySlot.ASR, "asr-provider-secret")

        assertEquals(ApiKeyReadResult.Found("custom-provider-secret"), store.getApiKey(customSlot))
        assertEquals(ApiKeyReadResult.Found("asr-provider-secret"), store.getApiKey(ApiKeySlot.ASR))
        assertTrue(store.observeKeyPresence().first().getValue(customSlot))

        store.clearApiKey(customSlot)
        assertEquals(ApiKeyReadResult.Empty, store.getApiKey(customSlot))
        assertEquals(ApiKeyReadResult.Found("asr-provider-secret"), store.getApiKey(ApiKeySlot.ASR))

        store.saveApiKey(customSlot, "custom-provider-secret")
        store.clearAll()
        assertEquals(ApiKeyReadResult.Empty, store.getApiKey(customSlot))
        assertEquals(ApiKeyReadResult.Empty, store.getApiKey(ApiKeySlot.ASR))
    }

    @Test
    fun invalidatedEncryptionKeyIsResetAndSaveRetriesOnce() = runBlocking {
        val cipher = InMemoryTextCipher().apply { failNextEncrypt = true }
        val (store) = newStore(cipher)

        store.saveApiKey(ApiKeySlot.ASR, "replacement-after-reset")

        assertEquals(1, cipher.resetCount)
        assertEquals(ApiKeyReadResult.Found("replacement-after-reset"), store.getApiKey(ApiKeySlot.ASR))
    }

    @Test
    fun blankValueClearsAndConcurrentSlotWritesRemainConsistent() = runBlocking {
        val (store) = newStore(InMemoryTextCipher())
        store.saveApiKey(ApiKeySlot.ASR, "temporary")
        store.saveApiKey(ApiKeySlot.ASR, "   ")
        assertEquals(ApiKeyReadResult.Empty, store.getApiKey(ApiKeySlot.ASR))

        ApiKeySlot.builtIns.map { slot ->
            async(Dispatchers.IO) {
                repeat(12) { index -> store.saveApiKey(slot, "${slot.id}-value-$index") }
            }
        }.awaitAll()

        assertTrue(ApiKeySlot.builtIns.all { slot -> store.getApiKey(slot) is ApiKeyReadResult.Found })
    }

    private fun newStore(cipher: TextCipher): Pair<SecureApiKeyStore, java.io.File> {
        val taskScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = taskScope
        val file = temporaryFolder.root.resolve("preferences-${System.nanoTime()}.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = taskScope,
            produceFile = { file },
        )
        return SecureApiKeyStore(dataStore, cipher, Dispatchers.IO) to file
    }

    private class InMemoryTextCipher : TextCipher {
        private var key: SecretKey = newKey()
        var failDecrypt: Boolean = false
        var failNextEncrypt: Boolean = false
        var resetCount: Int = 0

        override fun encrypt(plainText: String): String {
            if (failNextEncrypt) {
                failNextEncrypt = false
                throw InvalidKeyException("injected invalidation")
            }
            val iv = ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            return Base64.getEncoder().encodeToString(iv + cipher.doFinal(plainText.toByteArray(Charsets.UTF_8)))
        }

        override fun decryptOrNull(encodedPayload: String): String? {
            if (failDecrypt) return null
            return runCatching {
                val payload = Base64.getDecoder().decode(encodedPayload)
                val iv = payload.copyOfRange(0, IV_BYTES)
                val encrypted = payload.copyOfRange(IV_BYTES, payload.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
                String(cipher.doFinal(encrypted), Charsets.UTF_8)
            }.getOrNull()
        }

        override fun resetKey() {
            resetCount += 1
            key = newKey()
        }

        override fun toString(): String = "InMemoryTextCipher"

        private companion object {
            const val TRANSFORMATION = "AES/GCM/NoPadding"
            const val IV_BYTES = 12
            const val TAG_BITS = 128

            fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
    }
}
