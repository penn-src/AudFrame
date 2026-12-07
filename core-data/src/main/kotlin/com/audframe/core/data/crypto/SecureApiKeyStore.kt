package com.audframe.core.data.crypto

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.GeneralSecurityException

/** Independent BYOK endpoint slots. Never log or render the stored key material. */
@JvmInline
value class ApiKeySlot private constructor(val id: String) {
    companion object {
        val ASR = ApiKeySlot("asr")
        val VISION = ApiKeySlot("vision")
        val LLM = ApiKeySlot("llm")
        val builtIns = listOf(ASR, VISION, LLM)

        /** Creates an isolated slot for a custom provider using a stable, preference-safe id. */
        fun custom(id: String): ApiKeySlot {
            require(CUSTOM_ID_PATTERN.matches(id)) {
                "Custom API key slot id must be 1-64 ASCII letters, digits, dots, underscores, or hyphens"
            }
            return ApiKeySlot("$CUSTOM_SLOT_PREFIX$id")
        }

        internal fun fromPreferenceName(name: String): ApiKeySlot? {
            if (!name.startsWith(CUSTOM_KEY_PREFIX) || !name.endsWith(KEY_SUFFIX)) return null
            val id = name.removePrefix(CUSTOM_KEY_PREFIX).removeSuffix(KEY_SUFFIX)
            return runCatching { custom(id) }.getOrNull()
        }

        private const val CUSTOM_SLOT_PREFIX = "custom:"
        private const val CUSTOM_KEY_PREFIX = "api_key_custom_"
        private const val KEY_SUFFIX = "_cipher"
        private val CUSTOM_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    }

    internal fun preferenceName(): String = when (this) {
        ASR -> "api_key_asr_cipher"
        VISION -> "api_key_vision_cipher"
        LLM -> "api_key_llm_cipher"
        else -> "api_key_custom_${id.removePrefix("custom:")}_cipher"
    }
}

/** Sealed read result so the UI never has to handle a null-or-throw ambiguity. */
sealed interface ApiKeyReadResult {
    data class Found(val key: String) : ApiKeyReadResult {
        override fun toString(): String = "Found([REDACTED])"
    }
    data object Empty : ApiKeyReadResult
    data class CorruptedAndCleared(val slot: ApiKeySlot) : ApiKeyReadResult
}

/**
 * Stores API keys encrypted with Android Keystore AES-256-GCM inside Jetpack Preferences DataStore.
 * No plaintext ever reaches disk, logs, exceptions or `toString()`.
 *
 * Self-healing: when a stored ciphertext can no longer be decrypted (corrupted file, Keystore
 * key invalidated by an OS update), the slot is wiped, [ApiKeyReadResult.CorruptedAndCleared] is
 * returned and the slot is emitted on [recoveryRequiredEvents] so the UI can ask the user to
 * re-enter the key. Nothing here throws.
 */
class SecureApiKeyStore(
    private val dataStore: DataStore<Preferences>,
    private val cipher: TextCipher,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val writeMutex = Mutex()
    private val _recoveryRequiredEvents = MutableSharedFlow<ApiKeySlot>(extraBufferCapacity = 8)
    val recoveryRequiredEvents: SharedFlow<ApiKeySlot> = _recoveryRequiredEvents

    /**
     * Saves [apiKey] for [slot]. A blank value clears the slot. If the Keystore key is
     * permanently invalid, it is reset before re-encrypting so the new key can be stored.
     */
    suspend fun saveApiKey(slot: ApiKeySlot, apiKey: String) = withContext(ioDispatcher) {
        if (apiKey.isBlank()) {
            clearApiKey(slot)
            return@withContext
        }
        writeMutex.withLock {
            // A permanently invalidated Keystore key makes encrypt() throw; reset and retry once.
            val encrypted = try {
                cipher.encrypt(apiKey)
            } catch (e: GeneralSecurityException) {
                cipher.resetKey()
                cipher.encrypt(apiKey)
            } catch (e: IllegalStateException) {
                cipher.resetKey()
                cipher.encrypt(apiKey)
            }
            dataStore.edit { prefs -> prefs[keyFor(slot)] = encrypted }
        }
    }

    suspend fun getApiKey(slot: ApiKeySlot): ApiKeyReadResult = withContext(ioDispatcher) {
        writeMutex.withLock {
            val encrypted = dataStore.data.first()[keyFor(slot)]
            if (encrypted.isNullOrBlank()) return@withLock ApiKeyReadResult.Empty
            val plain = cipher.decryptOrNull(encrypted)
            if (plain != null) return@withLock ApiKeyReadResult.Found(plain)
            // Keep read/cleanup under the same lock so a concurrent save cannot be cleared.
            dataStore.edit { prefs -> prefs.remove(keyFor(slot)) }
            _recoveryRequiredEvents.tryEmit(slot)
            ApiKeyReadResult.CorruptedAndCleared(slot)
        }
    }

    /** Presence only: the settings list never needs the plaintext key in memory. */
    fun observeKeyPresence(): Flow<Map<ApiKeySlot, Boolean>> = dataStore.data.map { prefs ->
        slotsIn(prefs).associateWith { !prefs[keyFor(it)].isNullOrBlank() }
    }

    suspend fun clearApiKey(slot: ApiKeySlot) = withContext(ioDispatcher) {
        writeMutex.withLock { dataStore.edit { prefs -> prefs.remove(keyFor(slot)) } }
    }

    suspend fun clearAll() = withContext(ioDispatcher) {
        writeMutex.withLock {
            dataStore.edit { prefs ->
                slotsIn(prefs).forEach { slot -> prefs.remove(keyFor(slot)) }
            }
        }
    }

    private fun slotsIn(prefs: Preferences): List<ApiKeySlot> = buildList {
        addAll(ApiKeySlot.builtIns)
        prefs.asMap().keys.mapNotNullTo(this) { key -> ApiKeySlot.fromPreferenceName(key.name) }
    }.distinct()

    private fun keyFor(slot: ApiKeySlot): Preferences.Key<String> =
        stringPreferencesKey(slot.preferenceName())

    /** Never carries key material into a string. */
    override fun toString(): String = "SecureApiKeyStore"

}
