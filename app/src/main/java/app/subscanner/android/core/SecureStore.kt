package app.subscanner.android.core

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts sensitive SharedPreferences entries (pinned configs, private subscriptions, sources)
 * using an Android Keystore AES-256-GCM key, with automatic one-time migration from plaintext.
 * Never silently downgrades secrets to plaintext or wipes unreadable encrypted blobs on transient Keystore errors.
 */
object SecureStore {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "subscanner_storage_aes256"
    private const val ENC_PREFIX = "enc:v1:"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    sealed class ReadResult {
        data class Ok(val value: String) : ReadResult()
        data object Missing : ReadResult()
        data object KeystoreError : ReadResult()
    }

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
        }.getOrNull()
    }

    /**
     * Encrypts and stores [plainValue]. Returns false without writing plaintext if Android Keystore is unavailable.
     */
    fun putString(prefs: SharedPreferences, key: String, plainValue: String): Boolean {
        val secretKey = getOrCreateKey() ?: return false
        val encrypted = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ct = cipher.doFinal(plainValue.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ct, 0, combined, iv.size, ct.size)
            ENC_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrNull() ?: return false
        prefs.edit().putString(key, encrypted).apply()
        return true
    }

    /**
     * Reads a preference value with explicit Keystore error discrimination so callers never overwrite
     * intact encrypted data with empty defaults if Keystore temporarily fails.
     */
    fun readStringAndMigrate(prefs: SharedPreferences, key: String): ReadResult {
        val stored = prefs.getString(key, null) ?: return ReadResult.Missing
        if (!stored.startsWith(ENC_PREFIX)) {
            // One-time automatic migration from legacy plaintext -> Android Keystore AES-256-GCM
            putString(prefs, key, stored)
            return ReadResult.Ok(stored)
        }
        val secretKey = getOrCreateKey() ?: return ReadResult.KeystoreError
        val plain = runCatching {
            val raw = Base64.decode(stored.removePrefix(ENC_PREFIX), Base64.NO_WRAP)
            if (raw.size <= IV_BYTES) return ReadResult.KeystoreError
            val iv = raw.copyOfRange(0, IV_BYTES)
            val ct = raw.copyOfRange(IV_BYTES, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), StandardCharsets.UTF_8)
        }.getOrNull() ?: return ReadResult.KeystoreError
        return ReadResult.Ok(plain)
    }

    fun getStringAndMigrate(prefs: SharedPreferences, key: String, defaultValue: String = ""): String {
        return when (val r = readStringAndMigrate(prefs, key)) {
            is ReadResult.Ok -> r.value
            ReadResult.Missing, ReadResult.KeystoreError -> defaultValue
        }
    }
}