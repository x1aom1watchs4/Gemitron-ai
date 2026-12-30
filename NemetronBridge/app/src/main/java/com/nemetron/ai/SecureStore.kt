package com.nemetron.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("nemetron_secure_store", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("nemetron_api_keys_v1", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(
                "nemetron_api_keys_v1",
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }

    @Synchronized
    fun putGeminiKey(value: String) {
        require(value.isNotBlank()) { "API key is empty" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val packed = cipher.iv + cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString("secret_gemini", Base64.encodeToString(packed, Base64.NO_WRAP)).commit()) {
            "Не удалось сохранить Gemini ключ"
        }
    }

    @Synchronized
    fun putGroqKey(value: String) {
        require(value.isNotBlank()) { "Groq API key is empty" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val packed = cipher.iv + cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString("secret_groq", Base64.encodeToString(packed, Base64.NO_WRAP)).commit()) { "Не удалось сохранить Groq ключ" }
    }

    @Synchronized
    fun getGroqKey(): String? {
        val encoded = prefs.getString("secret_groq", null) ?: return null
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > 12) { "Повреждённое хранилище Groq ключа" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed, 0, 12))
        return String(cipher.doFinal(packed, 12, packed.size - 12), Charsets.UTF_8)
    }

    fun hasGroqKey(): Boolean = prefs.contains("secret_groq")

    @Synchronized
    fun putDeepSeekKey(value: String) {
        require(value.isNotBlank()) { "DeepSeek API key is empty" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val packed = cipher.iv + cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString("secret_deepseek", Base64.encodeToString(packed, Base64.NO_WRAP)).commit()) { "Не удалось сохранить DeepSeek ключ" }
    }

    @Synchronized
    fun getDeepSeekKey(): String? {
        val encoded = prefs.getString("secret_deepseek", null) ?: return null
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > 12) { "Повреждённое хранилище DeepSeek ключа" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed, 0, 12))
        return String(cipher.doFinal(packed, 12, packed.size - 12), Charsets.UTF_8)
    }

    fun hasDeepSeekKey(): Boolean = prefs.contains("secret_deepseek")

    @Synchronized
    fun getGeminiKey(): String? {
        val encoded = prefs.getString("secret_gemini", null) ?: return null
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > 12) { "Повреждённое хранилище ключа" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed, 0, 12))
        return String(cipher.doFinal(packed, 12, packed.size - 12), Charsets.UTF_8)
    }

    fun hasGeminiKey(): Boolean = prefs.contains("secret_gemini")
}
