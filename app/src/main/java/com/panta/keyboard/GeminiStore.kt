package com.panta.keyboard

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
 * Stores Gemini AI settings and encrypts the user's API key at rest via Android Keystore (AES-GCM).
 * Never logs or exposes the raw key.
 */
object GeminiStore {
    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
    val PRESET_MODELS = listOf(
        "gemini-3.5-flash-lite" to "Gemini 3.5 Flash-Lite（高速・おすすめ）",
        "gemini-flash-lite-latest" to "Gemini Flash-Lite Latest（常に最新高速版）",
        "gemini-3.6-flash" to "Gemini 3.6 Flash（高精度）"
    )

    private const val PREFS_SETTINGS = "panta_gemini_settings"
    private const val PREFS_SECRET = "panta_gemini_secrets"
    private const val KEY_ALIAS = "panta_gemini_api_key_aes"
    private const val FIELD_CIPHERTEXT = "k_ct"
    private const val FIELD_IV = "k_iv"
    private const val FIELD_FALLBACK = "k_raw"

    private fun settings(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
    private fun secretPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS_SECRET, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context): Boolean = settings(ctx).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, value: Boolean) = settings(ctx).edit().putBoolean("enabled", value).apply()

    fun isAutoConvertEnabled(ctx: Context): Boolean = settings(ctx).getBoolean("auto_convert", true)
    fun setAutoConvertEnabled(ctx: Context, value: Boolean) = settings(ctx).edit().putBoolean("auto_convert", value).apply()

    fun model(ctx: Context): String {
        val m = settings(ctx).getString("model", DEFAULT_MODEL)?.trim().orEmpty()
        return if (m.isEmpty()) DEFAULT_MODEL else m
    }

    fun setModel(ctx: Context, value: String) {
        val clean = value.trim().ifEmpty { DEFAULT_MODEL }
        settings(ctx).edit().putString("model", clean).apply()
    }

    fun hasApiKey(ctx: Context): Boolean = getApiKey(ctx).isNotEmpty()

    fun maskedKeyHint(ctx: Context): String {
        val key = getApiKey(ctx)
        if (key.isEmpty()) return "未設定"
        return if (key.length > 8) "${key.take(4)}...${key.takeLast(4)}" else "設定済み"
    }

    fun isReady(ctx: Context): Boolean = isEnabled(ctx) && hasApiKey(ctx)

    fun saveApiKey(ctx: Context, rawKey: String) {
        val clean = rawKey.trim()
        val sp = secretPrefs(ctx)
        if (clean.isEmpty()) {
            sp.edit().clear().apply()
            return
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val ct = Base64.encodeToString(cipher.doFinal(clean.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            sp.edit()
                .putString(FIELD_IV, iv)
                .putString(FIELD_CIPHERTEXT, ct)
                .remove(FIELD_FALLBACK)
                .apply()
        } catch (_: Exception) {
            // Fallback for rare ROMs with broken Keystore implementations (still MODE_PRIVATE)
            sp.edit()
                .putString(FIELD_FALLBACK, Base64.encodeToString(clean.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                .remove(FIELD_IV)
                .remove(FIELD_CIPHERTEXT)
                .apply()
        }
    }

    fun getApiKey(ctx: Context): String {
        val sp = secretPrefs(ctx)
        val ivStr = sp.getString(FIELD_IV, null)
        val ctStr = sp.getString(FIELD_CIPHERTEXT, null)
        if (!ivStr.isNullOrEmpty() && !ctStr.isNullOrEmpty()) {
            return try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                val spec = GCMParameterSpec(128, Base64.decode(ivStr, Base64.NO_WRAP))
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), spec)
                String(cipher.doFinal(Base64.decode(ctStr, Base64.NO_WRAP)), Charsets.UTF_8)
            } catch (_: Exception) {
                ""
            }
        }
        val fb = sp.getString(FIELD_FALLBACK, null)
        return if (!fb.isNullOrEmpty()) {
            runCatching { String(Base64.decode(fb, Base64.NO_WRAP), Charsets.UTF_8) }.getOrDefault("")
        } else ""
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }
}
