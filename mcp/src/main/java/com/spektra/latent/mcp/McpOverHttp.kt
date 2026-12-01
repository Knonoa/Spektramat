package com.spektra.latent.mcp

import com.spektra.latent.plugin.Caller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Streamable HTTP around the server: one endpoint that takes a POST for every
 * message, and answers with one JSON object.
 *
 * Two kinds of client arrive. One carries its protocol revision on every
 * request; it is served as it asks, and the headers it mirrors out of the body
 * are checked against it. The other still opens with `initialize`; it is
 * served the revision it asked for. A client that can do both tries the first
 * kind and, on a `400` that is not one of the protocol's own errors, falls
 * back to the second.
 *
 * @param token the bearer token every request must carry; null lets anyone in, which is only right behind another fence
 * @param allowedHosts the `Host` values that may reach the server. A page on another site, rebinding a name to this
 * address, sends another one; it is refused.
 */
class McpOverHttp(
    private val server: McpServer,
    private val path: String = "/mcp",
    private val token: String? = null,
    private val allowedHosts: (String) -> Boolean,
    private val callerOverride: Caller? = null,
    private val log: (String) -> Unit = {},
) {
    private val inflight = ConcurrentHashMap<String, Job>()
    private val windowStart = AtomicLong(0)
    private val windowCount = AtomicInteger(0)

    /** The handler an [HttpServer] is given. */
    suspend fun handle(request: HttpRequest): HttpResponse {
        val wanted = path.trimEnd('/')
        if (request.path.substringBefore('?').trimEnd('/') != wanted) {
            return HttpResponse.json(404, HttpError(404, Mcp.METHOD_NOT_FOUND, "There is no MCP endpoint at ${request.path}").body())
        }
        // a browser is not an MCP client: a request with an Origin is a page on some site
        if (request.headers["origin"] != null) return refused(403, "A browser may not reach this server")
        val host = request.headers["host"] ?: return refused(400, "The request has no Host")
        if (!allowedHosts(host)) return refused(403, "This address does not serve that host")
        if (token != null && !authorized(request)) {
            return HttpResponse(401, "{\"error\":\"unauthorized\"}".toByteArray(), "application/json",
                mapOf("WWW-Authenticate" to "Bearer realm=\"spektramat\""))
        }
        val peerCaller = server.callerFor(request.peer) ?: return refused(403, "Nobody may call from there")
        val caller = callerOverride ?: peerCaller
        return when (request.method) {
            "OPTIONS" -> HttpResponse.empty(204, "Allow" to "POST")
            "POST" -> if (overLimit()) HttpResponse.json(429, HttpError(429, Mcp.INTERNAL_ERROR, "Too many requests").body()) else post(request, caller)
            else -> HttpResponse.empty(405, "Allow" to "POST")
        }
    }

    private fun authorized(request: HttpRequest): Boolean {
        val value = request.headers["authorization"]?.trim() ?: return false
        if (!value.startsWith("Bearer ", ignoreCase = true)) return false
        val given = value.substring(7).trim()
        return MessageDigestEqual.equal(given, token!!)
    }

    private fun refused(status: Int, message: String): HttpResponse =
        HttpResponse.json(status, HttpError(status, Mcp.INVALID_REQUEST, message).body())

    private fun overLimit(): Boolean {
        val now = System.currentTimeMillis()
        val start = windowStart.get()
        if (now - start > WINDOW_MS && windowStart.compareAndSet(start, now)) windowCount.set(0)
        return windowCount.incrementAndGet() > WINDOW_LIMIT
    }

    private suspend fun post(request: HttpRequest, caller: Caller): HttpResponse {
        if (request.body.isEmpty()) return HttpResponse.json(400, HttpError(400, Mcp.INVALID_REQUEST, "The request has no body").body())
        val root = try {
            JSONTokener(request.body.toString(Charsets.UTF_8)).let { parser ->
                val value = parser.nextValue()
                if (parser.nextClean() != '\u0000') throw JSONException("Unexpected trailing data")
                value
            }
        } catch (e: JSONException) {
            return HttpResponse.json(400, HttpError(400, Mcp.PARSE_ERROR, "Parse error: ${e.message}").body())
        }
        return when (root) {
            is JSONObject -> single(root, request, caller)
            // a batch is a thing of the older revisions; a client that sends one is served as one of them
            is JSONArray -> batch(root, request, caller)
            else -> HttpResponse.json(400, HttpError(400, Mcp.INVALID_REQUEST, "A message must be a JSON object").body())
        }
    }

    private suspend fun batch(messages: JSONArray, request: HttpRequest, caller: Caller): HttpResponse {
        if (messages.length() == 0 || request.headers[Mcp.HEADER_VERSION] == Mcp.MODERN) {
            return HttpResponse.json(400, HttpError(400, Mcp.INVALID_REQUEST, "This request cannot use a batch").body())
        }
        val answers = JSONArray()
        for (i in 0 until messages.length()) {
            val message = messages.optJSONObject(i)
                ?: return HttpResponse.json(400, HttpError(400, Mcp.INVALID_REQUEST, "A batch holds messages").body())
            try {
                answers.put(answer(message, request, caller) ?: continue)
            } catch (e: HttpError) {
                answers.put(e.body())
            }
        }
        return if (answers.length() == 0) HttpResponse.empty(202) else HttpResponse.json(200, answers.toString())
    }

    private suspend fun single(message: JSONObject, request: HttpRequest, caller: Caller): HttpResponse {
        val answer = try {
            answer(message, request, caller)
        } catch (e: HttpError) {
            return HttpResponse.json(e.status, e.body())
        }
        return if (answer == null) HttpResponse.empty(202) else HttpResponse.json(200, answer.toString())
    }

    /** Answers one message: the response object for a request, null for a notification. */
    private suspend fun answer(message: JSONObject, request: HttpRequest, caller: Caller): JSONObject? {
        val kind = classify(message)
        val method = kind.method
        val params = kind.params
        val headerVersion = request.headers[Mcp.HEADER_VERSION]?.trim()?.takeIf { it.isNotEmpty() }
        val bodyVersion = params?.optJSONObject("_meta")?.optString(Mcp.META_VERSION)?.takeIf { it.isNotEmpty() }
        val version = headerVersion ?: bodyVersion
        if (version != null && version !in Mcp.SUPPORTED) {
            throw HttpError(400, Mcp.UNSUPPORTED_VERSION, "Unsupported protocol version",
                data = JSONObject().put("supported", JSONArray(Mcp.SUPPORTED)).put("requested", version))
        }
        if (headerVersion != null && bodyVersion != null && headerVersion != bodyVersion) {
            throw HttpError(400, Mcp.HEADER_MISMATCH, "The MCP-Protocol-Version header does not match the version in the request")
        }
        // a client that opens with `initialize` is served the revision it asked for; anything else that does not
        // carry the current one is a request of those revisions too
        val legacy = method == "initialize" || (headerVersion != Mcp.MODERN && bodyVersion != Mcp.MODERN)
        if (kind !is Request) {
            if (legacy && method == "notifications/cancelled") takeBack(request, params)
            return null
        }
        if (!legacy) try {
            checkHeaders(request, method, params, bodyVersion)
        } catch (e: HttpError) {
            throw HttpError(e.status, e.code, e.message.orEmpty(), kind.id, e.data)
        }
        val legacyVersion = when {
            method == "initialize" -> params?.optString("protocolVersion")?.takeIf { it in Mcp.LEGACY } ?: Mcp.LEGACY.first()
            else -> headerVersion?.takeIf { it in Mcp.LEGACY } ?: Mcp.LEGACY.first()
        }
        return registered(request, kind.id) {
            val result = try {
                if (method == "initialize") server.initialized(legacyVersion)
                else server.dispatch(method, params, caller, legacy, if (legacy) legacyVersion else Mcp.MODERN)
            } catch (e: RpcException) {
                // a method this server does not have is a 404 for a client of the current revision: that is how it
                // tells this server from one of the older transport
                throw HttpError(if (!legacy && e.code == Mcp.METHOD_NOT_FOUND) 404 else 200, e.code, e.message ?: "", kind.id, e.data)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw HttpError(200, Mcp.INTERNAL_ERROR, "The server could not run this operation.", kind.id)
            }
            ok(kind.id, decorate(result, method, !legacy))
        }
    }

    private fun checkHeaders(request: HttpRequest, method: String, params: JSONObject?, bodyVersion: String?) {
        val meta = params?.optJSONObject("_meta")
        if (bodyVersion == null) throw HttpError(400, Mcp.INVALID_PARAMS, "The request must carry io.modelcontextprotocol/protocolVersion in _meta")
        val capabilities = meta?.opt(Mcp.META_CLIENT_CAPABILITIES)
        if (capabilities !is JSONObject) {
            throw HttpError(400, Mcp.INVALID_PARAMS, "The request must carry io.modelcontextprotocol/clientCapabilities in _meta")
        }
        val mirrored = request.headers[Mcp.HEADER_METHOD]
        if (mirrored == null) throw HttpError(400, Mcp.HEADER_MISMATCH, "The Mcp-Method header is missing")
        if (mirrored.trim() != method) throw HttpError(400, Mcp.HEADER_MISMATCH, "The Mcp-Method header does not match the request")
        if (method in Mcp.METHODS_NAMED) {
            val name = request.headers[Mcp.HEADER_NAME] ?: throw HttpError(400, Mcp.HEADER_MISMATCH, "The Mcp-Name header is missing")
            val inBody = params?.optString(if (method == "resources/read") "uri" else "name") ?: ""
            if (decodeHeader(name) != inBody) throw HttpError(400, Mcp.HEADER_MISMATCH, "The Mcp-Name header does not match the request")
        }
    }

    /** A notification that takes a request back: the work on it is stopped, if it is still going on. */
    private fun takeBack(request: HttpRequest, params: JSONObject?) {
        val id = params?.opt("requestId") ?: return
        val key = requestKey(request, id)
        inflight[key]?.cancel(CancellationException("taken back by the caller"))
    }

    private fun requestKey(request: HttpRequest, id: Any) =
        "${request.peer}:${request.connection}|${if (id is Number) "n:${id.toLong()}" else "s:$id"}"

    /** Registers the work on a request while it goes on, so that a cancellation can find it. */
    private suspend fun <T> registered(request: HttpRequest, id: Any, block: suspend () -> T): T {
        val key = requestKey(request, id)
        val job = currentCoroutineContext()[Job]
        if (job != null) inflight[key] = job
        try {
            return block()
        } finally {
            inflight.remove(key)
        }
    }

    private fun decorate(result: JSONObject, method: String, modern: Boolean): JSONObject {
        if (!modern) return result
        result.put("resultType", "complete")
        result.put("_meta", JSONObject().put(Mcp.META_SERVER_INFO, server.serverInfo()))
        if (method in CACHEABLE) result.put("ttlMs", 0).put("cacheScope", "private")
        return result
    }

    private fun ok(id: Any, result: JSONObject): JSONObject = JSONObject().put("jsonrpc", Mcp.JSONRPC).put("id", id).put("result", result)

    private fun failure(id: Any, code: Int, message: String, data: JSONObject?): JSONObject =
        JSONObject().put("jsonrpc", Mcp.JSONRPC).put("id", id)
            .put("error", JSONObject().put("code", code).put("message", message).putIf("data", data))

    private abstract class Message(val method: String, val params: JSONObject?)
    private class Request(val id: Any, method: String, params: JSONObject?) : Message(method, params)
    private class Notice(method: String, params: JSONObject?) : Message(method, params)

    /** Reads one message, or says why it cannot be one. */
    private fun classify(message: JSONObject): Message {
        if (message.optString("jsonrpc") != Mcp.JSONRPC) throw HttpError(400, Mcp.INVALID_REQUEST, "jsonrpc must be \"2.0\"")
        val method = message.optString("method").takeIf { it.isNotEmpty() }
            ?: throw HttpError(400, Mcp.INVALID_REQUEST, "The message has no method: a client does not send responses")
        val params = if (message.isNull("params")) null else message.optJSONObject("params")
            ?: throw HttpError(400, Mcp.INVALID_PARAMS, "params must be an object")
        if (!message.has("id")) return Notice(method, params)
        val raw = message.get("id")
        val notAnId = HttpError(400, Mcp.INVALID_REQUEST, "id must be a string or an integer")
        val id: Any = when (raw) {
            is String -> raw
            is Int -> raw.toLong()
            is Long -> raw
            is Double -> if (raw % 1.0 == 0.0) raw.toLong() else throw notAnId
            else -> throw notAnId
        }
        return Request(id, method, params)
    }

    companion object {
        private const val WINDOW_MS = 10_000L
        private const val WINDOW_LIMIT = 300
        private val CACHEABLE = setOf("server/discover", "tools/list", "resources/list", "resources/read", "resources/templates/list", "prompts/list")

        /** A header value as a client sent it: itself, or the text it encoded because it was not plain ASCII. */
        fun decodeHeader(value: String): String {
            val text = value.trim()
            if (text.startsWith("=?base64?") && text.endsWith("?=") && text.length > 11) {
                runCatching { return String(Base64.getDecoder().decode(text.substring(9, text.length - 2)), Charsets.UTF_8) }
            }
            return text
        }
    }
}

/** A comparison that takes the same time whatever matches, so that a token cannot be found by timing it. */
private object MessageDigestEqual {
    fun equal(a: String, b: String): Boolean {
        val x = a.toByteArray(Charsets.UTF_8)
        val y = b.toByteArray(Charsets.UTF_8)
        if (x.size != y.size) return false
        var difference = 0
        for (i in x.indices) difference = difference or (x[i].toInt() xor y[i].toInt())
        return difference == 0
    }
}
