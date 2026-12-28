package app.subscanner.android.core

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts sensitive SharedPreferences entries (pinned configs, private subscriptions, sources)
 * using an Android Keystore AES-256-GCM key, with automatic one-time migration from plaintext.
 *
 * Fail-closed rules (1.3.0 audit):
 *  - If encryption is unavailable/fails, the value is NOT written at all.
 *    There is no silent plaintext fallback; any previous value stays intact.
 *  - If a stored ciphertext cannot be decrypted, that is distinguished from
 *    "absent": the failure is logged, the key is remembered in
 *    [undecryptableKeys], and the ciphertext is left untouched. A later save
 *    of an empty value (the shape callers produce after a failed load) is
 *    refused so it cannot wipe the preserved ciphertext; a deliberate
 *    non-empty save still goes through and clears the mark.
 */
object SecureStore {

    private const val TAG = "SecureStore"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "subscanner_storage_aes256"
    private const val ENC_PREFIX = "enc:v1:"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    /** Keys whose stored ciphertext failed to decrypt in this process. */
    private val undecryptableKeys: MutableSet<String> =
        java.util.Collections.synchronizedSet(HashSet())

    sealed class ReadResult {
        data class Ok(val value: String) : ReadResult()
        data object Missing : ReadResult()
        data object KeystoreError : ReadResult()
    }

    /** True if [key] currently holds ciphertext we failed to decrypt. */
    fun hasDecryptFailure(key: String): Boolean = key in undecryptableKeys

    private fun getOrCreateKey(): SecretKey? {
        return runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
                kg.init(spec)
                kg.generateKey()
            }
        }.onFailure {
            Log.e(TAG, "Android Keystore key unavailable: ${it.javaClass.simpleName}")
        }.getOrNull()
    }

    /**
     * Encrypts and stores [plainValue]. Returns true on success.
     * On any encryption failure nothing is written (no plaintext fallback)
     * and false is returned so callers can surface the problem.
     */
    fun putString(prefs: SharedPreferences, key: String, plainValue: String): Boolean {
        if (key in undecryptableKeys && isEmptyValue(plainValue)) {
            Log.e(
                TAG,
                "Refusing to overwrite undecryptable value for '$key' with an empty value; " +
                    "preserving the original ciphertext",
            )
            return false
        }
        val secretKey = getOrCreateKey()
        if (secretKey == null) {
            Log.e(TAG, "Refusing plaintext fallback for '$key': Keystore key unavailable, value not saved")
            return false
        }
        val encrypted = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ct = cipher.doFinal(plainValue.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ct, 0, combined, iv.size, ct.size)
            ENC_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        }.onFailure {
            Log.e(TAG, "Encryption failed for '$key' (${it.javaClass.simpleName}); value not saved")
        }.getOrNull() ?: return false
        prefs.edit().putString(key, encrypted).apply()
        // A deliberate non-empty write replaces the preserved ciphertext.
        undecryptableKeys.remove(key)
        return true
    }

    /** Shapes callers save after a failed/empty load: "", "[]", "{}". */
    private fun isEmptyValue(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.isEmpty() || trimmed == "[]" || trimmed == "{}"
    }

    /**
     * Reads a preference value; if it is stored in legacy plaintext, automatically migrates it
     * to Android Keystore AES-256-GCM encryption on the first read.
     *
     * Absent key -> [defaultValue]. Present but undecryptable -> [defaultValue]
     * too (callers keep working), but the failure is logged, [hasDecryptFailure]
     * reports it, and the stored ciphertext is preserved untouched.
     */
    /** Like [getStringAndMigrate] but distinguishes absent from undecryptable. */
    fun readStringAndMigrate(prefs: SharedPreferences, key: String): ReadResult {
        if (!prefs.contains(key)) return ReadResult.Missing
        val value = getStringAndMigrate(prefs, key)
        return if (hasDecryptFailure(key)) ReadResult.KeystoreError else ReadResult.Ok(value)
    }

    fun getStringAndMigrate(prefs: SharedPreferences, key: String, defaultValue: String = ""): String {
        val stored = prefs.getString(key, null) ?: return defaultValue
        if (!stored.startsWith(ENC_PREFIX)) {
            // One-time automatic migration from legacy plaintext -> Android Keystore AES-256-GCM.
            // If encryption fails, putString writes nothing and the legacy
            // plaintext remains as-is (not a new plaintext fallback).
            putString(prefs, key, stored)
            return stored
        }
        val secretKey = getOrCreateKey()
        if (secretKey == null) {
            Log.e(TAG, "Cannot decrypt '$key': Keystore key unavailable; ciphertext preserved")
            undecryptableKeys.add(key)
            return defaultValue
        }
        return runCatching {
            val raw = Base64.decode(stored.removePrefix(ENC_PREFIX), Base64.NO_WRAP)
            require(raw.size > IV_BYTES) { "ciphertext too short" }
            val iv = raw.copyOfRange(0, IV_BYTES)
            val ct = raw.copyOfRange(IV_BYTES, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), StandardCharsets.UTF_8)
        }.onSuccess {
            undecryptableKeys.remove(key)
        }.onFailure {
            Log.e(
                TAG,
                "Decrypt failed for '$key' (${it.javaClass.simpleName}); " +
                    "returning default and preserving the original ciphertext",
            )
            undecryptableKeys.add(key)
        }.getOrDefault(defaultValue)
    }
}
