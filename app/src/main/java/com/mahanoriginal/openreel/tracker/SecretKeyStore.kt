package com.mahanoriginal.openreel.tracker

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecretKeyStore(context: Context) {

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "openreel_gemini_key"
        private const val PREFS_NAME = "openreel_secrets"
        private const val PREF_KEY_BLOB = "gemini_api_key_enc"
        private const val PREF_KEY_LAST4 = "gemini_api_key_last4"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    fun hasKey(): Boolean = synchronized(lock) {
        !prefs.getString(PREF_KEY_BLOB, null).isNullOrBlank()
    }

    fun getKeyLast4(): String = synchronized(lock) {
        if (!hasKey()) "" else prefs.getString(PREF_KEY_LAST4, "").orEmpty()
    }

    fun saveKey(rawKey: String): Boolean = synchronized(lock) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) return false
        return try {
            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
            val blob = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(ciphertext, Base64.NO_WRAP)
            val last4 = if (trimmed.length >= 4) trimmed.takeLast(4) else trimmed
            prefs.edit()
                .putString(PREF_KEY_BLOB, blob)
                .putString(PREF_KEY_LAST4, last4)
                .apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun readKey(): String? = synchronized(lock) {
        val blob = prefs.getString(PREF_KEY_BLOB, null) ?: return null
        val sep = blob.indexOf(':')
        if (sep <= 0 || sep >= blob.length - 1) {
            clearKey()
            return null
        }
        return try {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val secretKey = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (secretKey == null) {
                clearKey()
                return null
            }
            val iv = Base64.decode(blob.substring(0, sep), Base64.NO_WRAP)
            val ciphertext = Base64.decode(blob.substring(sep + 1), Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            val plainBytes = cipher.doFinal(ciphertext)
            String(plainBytes, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            // Keystore alias missing or invalidated (e.g. restored on another device)
            clearKey()
            null
        }
    }

    fun clearKey() = synchronized(lock) {
        prefs.edit().remove(PREF_KEY_BLOB).remove(PREF_KEY_LAST4).apply()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}
