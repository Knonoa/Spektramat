package com.spektra.latent.integration

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.spektra.latent.agent.Api
import com.spektra.latent.agent.Provider
import com.spektra.latent.agent.ProviderConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal class ProviderStore(context: Context) {
    private val prefs = context.getSharedPreferences("agent-provider-v1", Context.MODE_PRIVATE)
    fun load(): ProviderConfig {
        val provider = prefs.getString("provider", "OpenAI")?.let { runCatching { Provider.valueOf(it) }.getOrNull() } ?: Provider.OpenAI
        val api = prefs.getString("api", null)?.let { runCatching { Api.valueOf(it) }.getOrNull() } ?: provider.defaultApi
        val base = prefs.getString("base", provider.base).orEmpty()
        val model = prefs.getString("model", provider.defaultModel).orEmpty()
        val encrypted = runCatching {
            val iv = Base64.getDecoder().decode(prefs.getString("iv", null) ?: return@runCatching "")
            val ciphertext = Base64.getDecoder().decode(prefs.getString("secret", null) ?: return@runCatching "")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            cipher.updateAAD(base.toByteArray(Charsets.UTF_8))
            cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
        }.getOrDefault("")
        return ProviderConfig(provider, api, base, model, encrypted, prefs.getString("reasoning", "auto") ?: "auto",
            prefs.getBoolean("imageInput", true))
    }

    fun save(value: ProviderConfig) {
        value.endpoint()
        val previous = profilesJson().toMutableList()
        // Preserve the configured provider when migrating the previous single-provider store.
        if (prefs.contains("secret") && previous.none { it.optString("provider") == prefs.getString("provider", "") && it.optString("base") == prefs.getString("base", "") }) {
            previous += JSONObject().apply { listOf("provider", "api", "base", "model", "iv", "secret", "reasoning").forEach {
                put(it, prefs.getString(it, if (it == "reasoning") "auto" else ""))
            }; put("imageInput", prefs.getBoolean("imageInput", true)) }
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key()); cipher.updateAAD(value.base.toByteArray(Charsets.UTF_8))
        val bytes = cipher.doFinal(value.key.toByteArray(Charsets.UTF_8))
        val b64 = Base64.getEncoder()
        val entries = previous.filterNot { it.optString("provider") == value.provider.name && it.optString("base") == value.base }
        val entry = JSONObject().put("provider", value.provider.name).put("api", value.api.name).put("base", value.base)
            .put("model", value.model).put("reasoning", value.reasoning).put("imageInput", value.imageInput).put("iv", b64.encodeToString(cipher.iv))
            .put("secret", b64.encodeToString(bytes))
        prefs.edit().putString("provider", value.provider.name).putString("api", value.api.name)
            .putString("base", value.base).putString("model", value.model).putString("iv", b64.encodeToString(cipher.iv))
            .putString("secret", b64.encodeToString(bytes)).putString("reasoning", value.reasoning)
            .putBoolean("imageInput", value.imageInput)
            .putString("profiles", JSONArray(entries + entry).toString()).apply()
    }

    private fun profilesJson(): List<JSONObject> = runCatching {
        val entries = JSONArray(prefs.getString("profiles", "[]"))
        List(entries.length()) { entries.getJSONObject(it) }
    }.getOrDefault(emptyList())

    fun profiles(): List<ProviderConfig> {
        val saved = profilesJson().mapNotNull { entry -> runCatching {
            val base = entry.getString("base")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.getDecoder().decode(entry.getString("iv"))))
            cipher.updateAAD(base.toByteArray(Charsets.UTF_8))
            ProviderConfig(Provider.valueOf(entry.getString("provider")), Api.valueOf(entry.getString("api")), base,
                entry.getString("model"), cipher.doFinal(Base64.getDecoder().decode(entry.getString("secret"))).toString(Charsets.UTF_8),
                entry.optString("reasoning", "auto"), entry.optBoolean("imageInput", true))
        }.getOrNull() }
        val current = load()
        return (saved + listOfNotNull(current.takeIf { it.key.isNotBlank() })).distinctBy { it.provider to it.base }
    }
    private fun modelKey(provider: Provider, base: String) = "models:${provider.name}:${base.trim().trimEnd('/')}"
    fun models(config: ProviderConfig): List<String> = prefs.getStringSet(modelKey(config.provider, config.base), emptySet()).orEmpty().sorted()
    fun models(provider: Provider, base: String, names: List<String>) { prefs.edit().putStringSet(modelKey(provider, base), names.toSet()).apply() }
    fun clear() { prefs.edit().clear().apply() }

    private fun key(): SecretKey {
        val alias = "spektramat-agent-provider"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }
}
