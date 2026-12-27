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
            init(
                KeyGenParameterSpec.Builder(
                    "nemetron_api_keys_v1",
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            generateKey()
        }
    }

    @Synchronized
    fun put(name: String, value: String) {
        require(name == "gemini" || name == "openrouter") { "Unsupported secret name" }
        require(value.isNotBlank()) { "API key is empty" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key())
        }
        val iv = cipher.iv
        val encrypted = cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        val packed = iv + encrypted
        check(prefs.edit().putString("secret_$name", Base64.encodeToString(packed, Base64.NO_WRAP)).commit()) {
            "Не удалось сохранить ключ"
        }
    }

    @Synchronized
    fun get(name: String): String? {
        require(name == "gemini" || name == "openrouter") { "Unsupported secret name" }
        val encoded = prefs.getString("secret_$name", null) ?: return null
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > 12) { "Повреждённое хранилище ключа" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed, 0, 12))
        return String(cipher.doFinal(packed, 12, packed.size - 12), Charsets.UTF_8)
    }

    fun has(name: String): Boolean = prefs.contains("secret_$name")

    fun putSetting(name: String, value: String) {
        require(name == "provider" || name == "model_gemini" || name == "model_openrouter")
        prefs.edit().putString("setting_$name", value).apply()
    }

    fun getSetting(name: String, fallback: String = ""): String {
        require(name == "provider" || name == "model_gemini" || name == "model_openrouter")
        return prefs.getString("setting_$name", fallback) ?: fallback
    }
}
