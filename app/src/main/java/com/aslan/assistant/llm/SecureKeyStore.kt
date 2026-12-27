package com.aslan.assistant.llm

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.aslan.assistant.data.AppLogger
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware/AndroidKeyStore-backed AES-256-GCM encrypted key storage.
 * Keys are never written in plaintext, never backed up, and never logged.
 */
object SecureKeyStore {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "aslan_ai_master_aes_key"
    private const val PREFS_NAME = "aslan_secure_keys"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_LENGTH_BYTES = 12

    const val SLOT_OPENAI = "api_key_provider_openai"
    const val SLOT_ANTHROPIC = "api_key_provider_anthropic"
    const val SLOT_GEMINI = "api_key_provider_gemini"
    const val SLOT_GROQ = "api_key_provider_groq"

    fun slotFor(provider: ProviderType): String? = provider.keySlot

    fun endpointKeySlot(endpointId: String): String = "api_key_endpoint_$endpointId"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun saveKey(slot: String, rawSecret: String): Boolean {
        val trimmed = rawSecret.trim()
        if (trimmed.isEmpty()) {
            deleteKey(slot)
            return true
        }
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            val encoded = Base64.encodeToString(combined, Base64.NO_WRAP)
            prefs.edit().putString(slot, encoded).apply()
            AppLogger.info("SecureKeyStore", "API anahtarı şifrelenerek kaydedildi (yuva: $slot).")
            true
        }.getOrElse { err ->
            AppLogger.error("SecureKeyStore", "API anahtarı şifrelenemedi (yuva: $slot)", err)
            false
        }
    }

    fun getKey(slot: String): String? {
        if (!::prefs.isInitialized) return null
        val encoded = prefs.getString(slot, null) ?: return null
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= IV_LENGTH_BYTES) return null
            val iv = combined.copyOfRange(0, IV_LENGTH_BYTES)
            val ciphertext = combined.copyOfRange(IV_LENGTH_BYTES, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrElse { err ->
            AppLogger.error("SecureKeyStore", "Şifreli anahtar çözülemedi (yuva: $slot)", err)
            null
        }
    }

    fun hasKey(slot: String): Boolean {
        if (!::prefs.isInitialized) return false
        return !prefs.getString(slot, null).isNullOrBlank()
    }

    fun deleteKey(slot: String) {
        if (!::prefs.isInitialized) return
        prefs.edit().remove(slot).apply()
        AppLogger.info("SecureKeyStore", "API anahtarı silindi (yuva: $slot).")
    }

    fun maskedPreview(slot: String): String {
        val value = getKey(slot) ?: return "Kayıtlı değil"
        return if (value.length <= 8) "••••••••" else "${value.take(4)}••••${value.takeLast(4)}"
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
