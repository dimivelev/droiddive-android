package dev.droiddive.android.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Small Android Keystore wrapper used to encrypt the Gemini and worker API keys at rest.
 *
 * - Key: AES-256 in `AndroidKeyStore`, alias [ALIAS], purposes encrypt/decrypt, GCM, no padding,
 *   randomized encryption required (so every call gets a fresh 12-byte IV from Keystore).
 * - Payload format: `v1:<base64(iv)>:<base64(ciphertext+tag)>` (no wrapping newlines).
 * - [decrypt] never throws: malformed, tampered, wrong-version or un-decryptable payloads return
 *   `null` so callers can ask the user to re-enter the key (e.g. after a lock-screen change
 *   invalidates the Keystore key).
 * - Plaintext keys are never logged.
 *
 * Requires API 26+ (minSdk is 26). Real Keystore behavior is verified on-device; JVM tests cover
 * only [SettingsValidation] / [AppSettings].
 */
object KeystoreCipher {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val PAYLOAD_VERSION = "v1"
    private const val SEPARATOR = ":"

    /** Keystore alias for the API key wrapping key. */
    const val ALIAS: String = "droiddive_api_key_v1"

    /**
     * Encrypts [plaintext] under the Keystore key, creating the key on first use.
     *
     * @return versioned payload `v1:<iv>:<ciphertext>` or `null` if Keystore is unavailable or
     *   encryption fails. Never includes plaintext in error paths or logs.
     */
    @Synchronized
    fun encrypt(plaintext: String): String? {
        return try {
            encryptOnce(plaintext.toByteArray(Charsets.UTF_8), getOrCreateKey())
        } catch (e: KeyPermanentlyInvalidatedException) {
            // A lock-screen credential change can permanently invalidate the old key. Since we
            // are writing a new ciphertext, replace the unusable key and retry once.
            try {
                deleteKey()
                encryptOnce(plaintext.toByteArray(Charsets.UTF_8), getOrCreateKey())
            } catch (_: Throwable) {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Decrypts a payload previously produced by [encrypt]. Any error (bad format, tampered
     * ciphertext, missing/invalidated key, Keystore failure) returns `null`; this function never
     * throws.
     */
    @Synchronized
    fun decrypt(payload: String): String? {
        return try {
            val parts = payload.split(SEPARATOR)
            if (parts.size != 3 || parts[0] != PAYLOAD_VERSION) return null
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[2], Base64.NO_WRAP)
            if (iv.isEmpty() || ciphertext.isEmpty()) return null
            val key = loadExistingKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    /** Removes the Keystore key, if present. Best-effort: never throws. */
    @Synchronized
    fun deleteKey() {
        try {
            val keyStore = openKeyStore()
            if (keyStore.containsAlias(ALIAS)) {
                keyStore.deleteEntry(ALIAS)
            }
        } catch (_: Throwable) {
            // Best-effort cleanup only.
        }
    }

    private fun encryptOnce(plaintext: ByteArray, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        val encodedIv = Base64.encodeToString(iv, Base64.NO_WRAP)
        val encodedCiphertext = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "$PAYLOAD_VERSION$SEPARATOR$encodedIv$SEPARATOR$encodedCiphertext"
    }

    private fun openKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun loadExistingKey(): SecretKey? {
        val keyStore = openKeyStore()
        if (!keyStore.containsAlias(ALIAS)) return null
        return keyStore.getKey(ALIAS, null) as? SecretKey
    }

    private fun getOrCreateKey(): SecretKey {
        try {
            loadExistingKey()?.let { return it }
        } catch (_: UnrecoverableKeyException) {
            // Existing entry is unusable; replace it.
            deleteKey()
        }
        return generateKey()
    }

    private fun generateKey(): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec =
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}
