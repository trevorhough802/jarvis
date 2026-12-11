package app.jarvis.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Settings storage. Secrets (API keys, update key) are encrypted with a key held in the Android Keystore. */
object Prefs {
    private const val FILE = "jarvis"
    private const val KEY_ALIAS = "jarvis_secrets"

    // Providers Jarvis can use for its AI brain.
    val PROVIDERS = listOf("gemini", "anthropic", "openai", "groq")
    val PROVIDER_LABELS = mapOf(
        "gemini" to "Google Gemini",
        "groq" to "Groq Llama (free)",
        "anthropic" to "Claude (paid)",
        "openai" to "OpenAI GPT (paid)",
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getString(ctx: Context, key: String, def: String = ""): String = prefs(ctx).getString(key, def) ?: def
    fun putString(ctx: Context, key: String, value: String) = prefs(ctx).edit().putString(key, value).apply()
    fun getBool(ctx: Context, key: String, def: Boolean = false) = prefs(ctx).getBoolean(key, def)
    fun putBool(ctx: Context, key: String, value: Boolean) = prefs(ctx).edit().putBoolean(key, value).apply()
    fun getFloat(ctx: Context, key: String, def: Float) = prefs(ctx).getFloat(key, def)
    fun putFloat(ctx: Context, key: String, value: Float) = prefs(ctx).edit().putFloat(key, value).apply()

    fun selectedProvider(ctx: Context) = getString(ctx, "provider", "gemini")
    fun setSelectedProvider(ctx: Context, p: String) = putString(ctx, "provider", p)

    fun apiKey(ctx: Context, provider: String) = getSecret(ctx, "key_$provider")
    fun setApiKey(ctx: Context, provider: String, value: String) = setSecret(ctx, "key_$provider", value)

    /**
     * Fix keys saved under the wrong AI (e.g. a Claude key pasted while Gemini was selected):
     * move each key to the service it belongs to, and select that service if the selected one has no key.
     */
    fun fixMisplacedKeys(ctx: Context) {
        // OpenRouter was removed: drop its key and stop selecting it.
        prefs(ctx).edit().remove("key_openrouter").remove("openrouter_choice").apply()
        if (selectedProvider(ctx) !in PROVIDERS) setSelectedProvider(ctx, "gemini")
        for (p in PROVIDERS) {
            val key = apiKey(ctx, p)
            val real = app.jarvis.assistant.ai.KeyKind.detect(key) ?: continue
            if (real != p) {
                if (apiKey(ctx, real).isBlank()) setApiKey(ctx, real, key)
                setApiKey(ctx, p, "")
                if (selectedProvider(ctx) == p) setSelectedProvider(ctx, real)
            }
        }
        if (apiKey(ctx, selectedProvider(ctx)).isBlank()) {
            PROVIDERS.firstOrNull { apiKey(ctx, it).isNotBlank() }?.let { setSelectedProvider(ctx, it) }
        }
    }

    fun updateToken(ctx: Context) = getSecret(ctx, "update_token")
    fun setUpdateToken(ctx: Context, value: String) = setSecret(ctx, "update_token", value)

    /** Wake sensitivity 0..1; higher = wakes more easily. Detection threshold = 1 - sensitivity. */
    fun sensitivity(ctx: Context) = getFloat(ctx, "sensitivity", 0.6f)

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun setSecret(ctx: Context, name: String, value: String) {
        if (value.isBlank()) {
            prefs(ctx).edit().remove(name).apply(); return
        }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secretKey())
        val enc = c.doFinal(value.trim().toByteArray())
        val packed = Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
        prefs(ctx).edit().putString(name, packed).apply()
    }

    private fun getSecret(ctx: Context, name: String): String {
        val packed = prefs(ctx).getString(name, null) ?: return ""
        return try {
            val (iv, data) = packed.split(":")
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(c.doFinal(Base64.decode(data, Base64.NO_WRAP)))
        } catch (e: Exception) {
            ""
        }
    }
}
