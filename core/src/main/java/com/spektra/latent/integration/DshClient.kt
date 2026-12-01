package com.spektra.latent.integration

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.UUID

/** DSH owns prompt admission and session events. The Android client projects the active turn. */
internal class DshClient private constructor(private val port: Int, private val cookie: String) {
    suspend fun create(): String = rpc("session/create", request("cwd" to "/mnt/workspace", "agentPreset" to "filin"))
        .getString("sessionId").also { check(it.isNotBlank() && it.length <= 128) }

    suspend fun prepare(session: String, model: String, reasoningEffort: String? = null) {
        // Selecting a model resolves and resumes a cold session by ID. The
        // create API only reuses *blank* sessions and mints a different ID for
        // a conversation that has already run a turn.
        val selection = request("sessionId" to session, "provider" to "filin", "model" to model)
        reasoningEffort?.let { selection.getJSONObject("request").put("reasoningEffort", it) }
        rpc("session/selectModel", selection)
    }

    suspend fun cursor(session: String) = rpc("session/projections", request("sessionId" to session)).optLong("asOfSeq", -1)

    suspend fun prompt(session: String, workId: String, message: String) {
        rpc("session/prompt", request("requestId" to workId, "sessionId" to session, "mode" to "queue",
            "content" to JSONArray().put(JSONObject().put("type", "text").put("text", message))))
    }

    suspend fun cancel(session: String) { rpc("session/cancel", request("sessionId" to session)) }
    suspend fun snapshot(session: String, through: Long): JSONArray = rpc("session/page", request(
        "address" to JSONObject().put("kind", "session").put("sessionId", session),
        "throughSeq" to through, "maxMessages" to 100)).getJSONArray("records")

    /**
     * One request to the engine's own API. Every request here can be repeated without harm (a
     * question is known to the engine by its request id), so one that the engine drops on a busy
     * moment is asked again rather than ending the task it was part of.
     */
    private suspend fun rpc(method: String, args: JSONObject): JSONObject = runInterruptible(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val envelope = JSONObject().put("type", "client-request").put("rpcId", id).put("method", method)
            .put("payload", JSONObject().put("args", args)).toString().toByteArray()
        var asking = 0
        while (true) {
            asking++
            val connection = connection(port, "/api/$method")
            try {
                return@runInterruptible ask(connection, envelope, id, method)
            } catch (e: IOException) {
                if (asking >= ASKINGS) throw e
                android.util.Log.w("FilinUbuntu", "the engine dropped a request ($method, ${e.javaClass.simpleName}); asking again")
            } finally { connection.disconnect() }
            Thread.sleep(250L * asking)
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("unreachable")
    }

    private fun ask(connection: HttpURLConnection, envelope: ByteArray, id: String, method: String): JSONObject {
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Cookie", cookie)
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Accept", "application/json")
        connection.setFixedLengthStreamingMode(envelope.size)
        connection.outputStream.use { it.write(envelope) }
        check(connection.responseCode == 200) { "DSH 本机请求失败（HTTP ${connection.responseCode}）。" }
        val data = connection.inputStream.bufferedReader().use { input ->
            val buffer = CharArray(4096)
            buildString {
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(length + count <= 4 * 1024 * 1024) { "DSH 任务记录过大。" }
                    append(buffer, 0, count)
                }
            }
        }
        val body = JSONObject(data)
        check(body.optString("rpcId") == id)
        val result = body.getJSONObject("result")
        if (!result.optBoolean("ok")) {
            val code = result.optJSONObject("error")?.optString("code").orEmpty()
            throw IllegalStateException("DSH 拒绝请求：$method（${code.take(64)}）。")
        }
        return result.optJSONObject("value") ?: JSONObject()
    }

    companion object {
        /** The exchange is asked again while the engine finishes its start, so each asking is kept short. */
        private const val EXCHANGE_READ_MS = 10_000

        /** How many times a request the engine drops is sent again before it counts as a failure. */
        private const val ASKINGS = 6

        /** One asking of the address-key exchange: the engine's own session cookie, which it sets once for the key it printed. */
        fun open(port: Int, token: String): DshClient {
            val connection = connection(port, "/?token=$token", readTimeoutMs = EXCHANGE_READ_MS)
            try {
                check(connection.responseCode == 303 || connection.responseCode == 302) { "DSH 没有接受自己的地址密钥（HTTP ${connection.responseCode}）。" }
                val cookie = connection.headerFields.entries.asSequence().filter { it.key.equals("Set-Cookie", true) }
                    .flatMap { it.value.asSequence() }.map { it.substringBefore(';') }
                    .firstOrNull { it.matches(Regex("dsh-auth-[A-Za-z0-9_-]+=[A-Za-z0-9_.-]+")) }
                return DshClient(port, checkNotNull(cookie) { "DSH 没有给出会话凭据。" })
            } finally { connection.disconnect() }
        }

        private fun connection(port: Int, path: String, readTimeoutMs: Int = 20_000): HttpURLConnection {
            require(port in 1..65535)
            return (URL("http://127.0.0.1:$port$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
                instanceFollowRedirects = false
                // both ends are on this device; a device that is busy answers late, not never
                connectTimeout = 5_000
                readTimeout = readTimeoutMs
                useCaches = false
            }
        }
        private fun request(vararg fields: Pair<String, Any>) = JSONObject().put("request", JSONObject(fields.toMap()))
    }
}

/** How a turn ended: its kind, the reply, and for one that did not finish, the engine's code and what it said. */
internal data class DshTurnResult(val kind: String, val text: String, val code: String? = null, val error: String? = null)

/** Ignores events from any earlier turn, even if a reconnect replays the entire page. */
internal fun dshTurn(events: JSONArray, requestId: String): DshTurnResult? {
    var ours = false
    var text = ""
    for (i in 0 until events.length()) {
        val event = events.optJSONObject(i)?.optJSONObject("event") ?: continue
        val data = event.optJSONObject("data") ?: continue
        when (event.optString("type")) {
            "user/message" -> if (data.optJSONObject("source")?.optString("kind") == "user") {
                ours = data.optJSONObject("source")?.optString("rpcId") == requestId
                text = ""
            }
            "assistant/message" -> if (ours) {
                val content = data.optJSONObject("message")?.optJSONArray("content") ?: continue
                val reply = buildString {
                    for (part in 0 until content.length()) content.optJSONObject(part)
                        ?.takeIf { it.optString("type") == "text" }?.let { append(it.optString("text")) }
                }
                if (reply.isNotBlank()) text = reply
            }
            "turn/end" -> if (ours) {
                val reason = data.optJSONObject("reason") ?: return null
                val failure = reason.optJSONObject("error")
                val code = failure?.optString("code")?.takeIf { it.matches(Regex("[A-Za-z0-9_/-]{1,64}")) }
                // what the engine said is kept as it was put, in case it names the cause; it is shown only once trimmed
                return DshTurnResult(reason.optString("kind"), text, code, failure?.optString("message")?.let(::oneLine))
            }
        }
    }
    return null
}

/** A message on one line, without control characters, and with a bound on how much of it is carried. */
internal fun oneLine(message: String): String = message.replace(Regex("[\\p{Cc}\\u2028\\u2029]"), " ").trim().take(600)
