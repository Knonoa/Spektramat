package com.spektra.latent.integration

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import com.spektra.latent.agent.Api
import com.spektra.latent.agent.Provider
import com.spektra.latent.agent.ProviderConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.UUID

/** How much of a list is read: a provider's list is a few kilobytes. */
private const val LIST_LIMIT = 2 * 1024 * 1024

/** What a provider's answer means when it will not list its models for a key. */
internal fun refusal(status: Int): String = when (status) {
    401, 403 -> "服务商拒绝授权（HTTP $status），请检查密钥和模型权限。"
    404 -> "服务商在这个地址没有模型列表（HTTP 404），请手动填写模型 ID。"
    429 -> "服务商暂时限流（HTTP 429），请稍后重试。"
    else -> "服务商请求失败（HTTP $status），请检查协议和地址。"
}

/**
 * The ids in a model list, as all three protocols shape it: {"data": [{"id": ...}]}.
 * A list that says which of its entries speak (type "chat") has the others left out:
 * OpenCode Go mixes in models that only embed or decide. Anthropic's entries are of type "model".
 */
internal fun parseModels(body: String): List<String> {
    val items = JSONObject(body).optJSONArray("data") ?: JSONArray()
    return (0 until items.length()).mapNotNull(items::optJSONObject)
        .filter { it.optString("type").let { kind -> kind.isEmpty() || kind == "chat" || kind == "model" } }
        .map { it.optString("id").trim() }.filter { it.isNotEmpty() }.distinct()
}

/** Where a provider lists the models a key may use: each of the three protocols keeps one beside its own endpoint. */
internal fun ProviderConfig.modelsEndpoint(): String =
    endpoint().toASCIIString().removeSuffix(api.route).let { if (it.endsWith('/')) it else "$it/" } + "models"

/**
 * Asks the provider which models the key may use. Asked for from the provider panel, and only
 * then: what comes back is what the key is allowed, which is not what the vendor has — one
 * OpenCode Go account names models another has had disabled.
 */
internal suspend fun listModels(config: ProviderConfig): List<String> = runInterruptible(Dispatchers.IO) {
    val connection = URL(config.modelsEndpoint()).openConnection(Proxy.NO_PROXY) as HttpURLConnection
    try {
        connection.requestMethod = "GET"
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        // a list is asked for at the address given, and the key is not sent on to another
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "Spektramat-Agent/1")
        if (config.api == Api.Messages) {
            connection.setRequestProperty(if (config.provider == Provider.Go) "Authorization" else "x-api-key",
                if (config.provider == Provider.Go) "Bearer ${config.key}" else config.key)
            connection.setRequestProperty("anthropic-version", "2023-06-01")
        } else connection.setRequestProperty("Authorization", "Bearer ${config.key}")
        if (config.provider == Provider.Go) connection.setRequestProperty("x-opencode-session", UUID.randomUUID().toString())
        val status = connection.responseCode
        check(status in 200..299) { refusal(status) }
        val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
            val buffer = CharArray(4096)
            buildString {
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(length + n <= LIST_LIMIT) { "服务商返回的模型列表过大。" }
                    append(buffer, 0, n)
                }
            }
        }
        parseModels(text)
    } finally { connection.disconnect() }
}
