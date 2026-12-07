package com.audframe.core.data.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encryption primitive used by `SecureApiKeyStore`. Abstracted so the store can be unit tested
 * on the JVM with an in-memory AES-GCM cipher and with fault injection.
 */
interface TextCipher {
    fun encrypt(plainText: String): String

    /** Returns null (never throws) when the payload is corrupted or the key is unavailable. */
    fun decryptOrNull(encodedPayload: String): String?

    /** Deletes the underlying key; the next [encrypt] mints a fresh one. */
    fun resetKey()
}

/**
 * Lightweight AES-256-GCM encryption helper backed by Android Keystore.
 * Replaces deprecated EncryptedSharedPreferences and pairs with Jetpack DataStore.
 */
class KeystoreCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : TextCipher {

    override fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val payload = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, payload, 0, iv.size)
        System.arraycopy(cipherBytes, 0, payload, iv.size, cipherBytes.size)
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    /**
     * Returns null instead of throwing when the stored ciphertext is corrupted or the Keystore
     * key was invalidated (OS update / lock screen change), allowing graceful UI recovery.
     * `KeyPermanentlyInvalidatedException` and `AEADBadTagException` are swallowed on purpose.
     */
    override fun decryptOrNull(encodedPayload: String): String? {
        return try {
            val payload = Base64.decode(encodedPayload, Base64.NO_WRAP)
            if (payload.size <= GCM_IV_LENGTH_BYTES) {
                null
            } else {
                val iv = payload.copyOfRange(0, GCM_IV_LENGTH_BYTES)
                val cipherBytes = payload.copyOfRange(GCM_IV_LENGTH_BYTES, payload.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    getOrCreateSecretKey(),
                    GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv),
                )
                String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
            }
        } catch (_: AEADBadTagException) {
            null
        } catch (_: KeyPermanentlyInvalidatedException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: java.security.GeneralSecurityException) {
            null
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    /** Deletes the Keystore entry; the next [encrypt] mints a fresh key. */
    override fun resetKey() {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(keyAlias)) {
            keyStore.deleteEntry(keyAlias)
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "audframe_master_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
    }
}
