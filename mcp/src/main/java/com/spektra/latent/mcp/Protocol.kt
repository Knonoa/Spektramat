package com.spektra.latent.mcp

import org.json.JSONArray
import org.json.JSONObject

/** The names and numbers of the protocol, in one place. */
object Mcp {
    /** The revision this server speaks when the request carries its own version. */
    const val MODERN = "2026-07-28"

    /** The revisions that open with an `initialize` request, newest first. */
    val LEGACY = listOf("2025-11-25", "2025-06-18", "2025-03-26")

    /** Every revision this server can serve. */
    val SUPPORTED = listOf(MODERN) + LEGACY

    const val JSONRPC = "2.0"

    // ---- JSON-RPC error codes
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603

    // ---- the codes the protocol reserves for itself
    /** A mirrored header is missing or does not say what the body says. */
    const val HEADER_MISMATCH = -32020
    /** The request names a protocol revision this server does not serve. */
    const val UNSUPPORTED_VERSION = -32022

    /** A resource that is not there, as servers of the older revisions reported it. */
    const val LEGACY_RESOURCE_NOT_FOUND = -32002

    // ---- request metadata
    const val META_VERSION = "io.modelcontextprotocol/protocolVersion"
    const val META_CLIENT_INFO = "io.modelcontextprotocol/clientInfo"
    const val META_CLIENT_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities"
    const val META_SERVER_INFO = "io.modelcontextprotocol/serverInfo"

    // ---- the headers Streamable HTTP mirrors out of the body
    const val HEADER_VERSION = "mcp-protocol-version"
    const val HEADER_METHOD = "mcp-method"
    const val HEADER_NAME = "mcp-name"
    const val HEADER_SESSION = "mcp-session-id"

    val METHODS_NAMED = setOf("tools/call", "resources/read", "prompts/get")

    fun resultType(result: JSONObject): String = result.optString("resultType", "complete")
}

/** A JSON-RPC error before there is a response to put it in. */
class RpcException(val code: Int, message: String, val data: JSONObject? = null) : Exception(message)

/** A request as the HTTP layer parsed it. Header names are lower case. */
class HttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: ByteArray,
    /** The address of who connected: for the log and the policy on who may. */
    val peer: String?,
    /** Tells two connections from the same address apart: the port the other side speaks from. */
    val connection: Int = 0,
)

/** A response as the HTTP layer writes it. */
class HttpResponse(
    val status: Int,
    val body: ByteArray = ByteArray(0),
    val contentType: String? = null,
    val headers: Map<String, String> = emptyMap(),
) {
    companion object {
        fun json(status: Int, text: String) = HttpResponse(status, text.toByteArray(Charsets.UTF_8), "application/json")

        fun json(status: Int, json: JSONObject): HttpResponse = json(status, json.toString())

        fun empty(status: Int, vararg headers: Pair<String, String>) = HttpResponse(status, contentType = null, headers = headers.toMap())
    }
}

/** A JSON-RPC request that carries an error response for a request that could not be read. */
class HttpError(val status: Int, val code: Int, message: String, val id: Any? = null, val data: JSONObject? = null) : Exception(message) {
    fun body(): JSONObject = JSONObject().put("jsonrpc", Mcp.JSONRPC).put("id", id ?: JSONObject.NULL)
        .put("error", JSONObject().put("code", code).put("message", message ?: "").let { if (data != null) it.put("data", data) else it })
}

// ------------------------------------------------------------------ small JSON helpers

internal fun JSONObject.optObject(key: String): JSONObject? = optJSONObject(key)

/** Puts the pair when the value is not null, and leaves the key out otherwise. */
internal fun JSONObject.putIf(key: String, value: Any?): JSONObject = apply { if (value != null) put(key, value) }

/** A JSON array of the items, transformed. */
internal fun <T> jsonArray(items: Collection<T>, block: (T) -> JSONObject): JSONArray =
    JSONArray().also { array -> items.forEach { array.put(block(it)) } }
