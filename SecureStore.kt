package com.metaai.localchat

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts sensitive session tokens/cookies using Android Keystore (AES-256-GCM)
 * and persists ciphertext in private SharedPreferences.
 */
class SecureStore(context: Context) {

    private val plainPrefs = context.getSharedPreferences("metaai_app_prefs", Context.MODE_PRIVATE)
    private val secretPrefs = context.getSharedPreferences("metaai_secret_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_ALIAS = "metaai_localchat_aes_key_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) {
            return existing.secretKey
        }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    fun putSecret(key: String, value: String) {
        if (value.isEmpty()) {
            secretPrefs.edit().remove(key).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ct = Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        secretPrefs.edit().putString(key, "$iv:$ct").apply()
    }

    fun getSecret(key: String): String {
        val stored = secretPrefs.getString(key, null) ?: return ""
        val parts = stored.split(":", limit = 2)
        if (parts.size != 2) return ""
        return try {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    fun removeSecret(key: String) {
        secretPrefs.edit().remove(key).apply()
    }

    fun putPlain(key: String, value: String) {
        plainPrefs.edit().putString(key, value).apply()
    }

    fun getPlain(key: String, default: String = ""): String {
        return plainPrefs.getString(key, default) ?: default
    }

    fun putBoolean(key: String, value: Boolean) {
        plainPrefs.edit().putBoolean(key, value).apply()
    }

    fun getBoolean(key: String, default: Boolean): Boolean {
        return plainPrefs.getBoolean(key, default)
    }
}
