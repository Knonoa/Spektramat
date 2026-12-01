package com.spektra.latent.mcp

import com.spektra.latent.plugin.Caller
import com.spektra.latent.plugin.PluginInfo
import com.spektra.latent.plugin.PluginPrompt
import com.spektra.latent.plugin.PluginResource
import com.spektra.latent.plugin.PluginTool
import com.spektra.latent.plugin.ToolCall
import com.spektra.latent.plugin.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** A tool with the plugin it came from. */
class ServedTool(val plugin: PluginInfo, val tool: PluginTool) {
    val name: String get() = tool.wireName(plugin.id)
}

class ServedResource(val plugin: PluginInfo, val resource: PluginResource)

class ServedPrompt(val plugin: PluginInfo, val prompt: PluginPrompt) {
    val name: String get() = "${plugin.id}__${prompt.name}"
}

/** What the server serves. The plugin host is one; a test is another. */
interface McpSource {
    /** What a model should know about this app before it uses its tools. */
    val instructions: String

    /** Every tool of every plugin that is on, in an order that does not change by itself. */
    fun tools(): List<ServedTool>

    fun resources(): List<ServedResource>

    fun prompts(): List<ServedPrompt>

    /** Who is calling from that address, or null when nobody may. */
    fun callerFor(peer: String?): Caller? = Caller.OUTSIDE
}

/**
 * The say a person has in what an agent does. The server asks before every
 * call; what answers null lets the call through, and anything else is the
 * sentence the caller gets instead.
 */
fun interface CallGate {
    suspend fun admit(tool: ServedTool, call: ToolCall): String?
}

/** Lets everything through. For tests, and for a caller that was already asked. */
object OpenGate : CallGate {
    override suspend fun admit(tool: ServedTool, call: ToolCall): String? = null
}

/**
 * The server itself, apart from how it is reached: it answers the requests of
 * the protocol with what the plugins contribute. The agent in the app calls
 * [callTool] directly; an agent outside arrives through Streamable HTTP.
 */
class McpServer(
    val name: String,
    val version: String,
    private val source: McpSource,
    private val gate: CallGate,
    /** How long a tool may take when the caller waits over HTTP; clients give up soon after. */
    private val outsideTimeoutMs: Long = 50_000,
    /** How long a tool may take for the agent in the app, which waits on screen. */
    private val insideTimeoutMs: Long = 300_000,
) {
    /** The most text one result carries; what is beyond is cut, and the result says so. */
    var maxTextChars = 200_000

    fun serverInfo(): JSONObject = JSONObject().put("name", name).put("version", version)

    /** Who is calling from that address; null when nobody may. */
    fun callerFor(peer: String?): Caller? = source.callerFor(peer)

    fun capabilities(): JSONObject = JSONObject()
        .put("tools", JSONObject().put("listChanged", false))
        .put("resources", JSONObject())
        .put("prompts", JSONObject())

    // ------------------------------------------------------------------ for the agent in the app

    /** The tools this caller may use, in the order they are listed. */
    fun toolsFor(caller: Caller): List<ServedTool> = source.tools().filter { it.tool.external || caller == Caller.INSIDE }

    /** Calls a tool by the name it is served under. A tool that is not there is an error; what the tool reports is a result. */
    suspend fun callTool(toolName: String, arguments: JSONObject?, caller: Caller): ToolResult {
        val served = source.tools().firstOrNull { it.name == toolName }
            ?: throw RpcException(Mcp.INVALID_PARAMS, "Unknown tool: $toolName")
        return run(served, ToolCall(arguments ?: JSONObject(), caller, served.plugin.id))
    }

    private suspend fun run(served: ServedTool, call: ToolCall): ToolResult {
        if (!served.tool.external && call.caller == Caller.OUTSIDE) return ToolResult.error("这个工具只给应用里的助手用。")
        // a gate that cannot be asked is a refusal: nothing goes ahead without the person's say
        val refusal = try {
            gate.admit(served, call)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "没能问到你，所以没有执行：${e.message}"
        }
        if (refusal != null) return ToolResult.error(refusal)
        val timeout = if (call.caller == Caller.OUTSIDE) outsideTimeoutMs else insideTimeoutMs
        return try {
            withTimeout(timeout) { served.tool.handler(call) }
        } catch (e: TimeoutCancellationException) {
            ToolResult.error("工具执行超时（${timeout / 1000} 秒），没有完成。")
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            ToolResult.error(e.message ?: "参数不合法。")
        } catch (e: IllegalStateException) {
            ToolResult.error(e.message ?: "现在不能这样做。")
        }
    }

    // ------------------------------------------------------------------ the protocol

    /**
     * Answers one request. Returns the result; what cannot be answered is an
     * [RpcException]. [legacy] says the caller opened with `initialize` and
     * speaks [version], one of [Mcp.LEGACY]; otherwise it carries its version
     * on every request.
     */
    suspend fun dispatch(method: String, params: JSONObject?, caller: Caller, legacy: Boolean, version: String): JSONObject = when (method) {
        "server/discover" -> discover()

        "tools/list" -> JSONObject().put("tools", JSONArray(source.tools()
            .filter { it.tool.external || caller == Caller.INSIDE }
            .map { toolDefinition(it) }))

        "tools/call" -> {
            val toolName = params?.optString("name")?.takeIf { it.isNotEmpty() }
                ?: throw RpcException(Mcp.INVALID_PARAMS, "tools/call needs a name")
            val raw = params.opt("arguments")
            val arguments = when (raw) {
                null, JSONObject.NULL -> JSONObject()
                is JSONObject -> raw
                else -> throw RpcException(Mcp.INVALID_PARAMS, "tools/call arguments must be an object")
            }
            val served = source.tools().firstOrNull { it.name == toolName }
                ?: throw RpcException(Mcp.INVALID_PARAMS, "Unknown tool: $toolName")
            val required = served.tool.inputSchema.optJSONArray("required")
            if (required != null) for (i in 0 until required.length()) {
                val property = required.getString(i)
                if (arguments.isNull(property)) throw RpcException(Mcp.INVALID_PARAMS, "Missing tool argument: $property")
            }
            callResult(run(served, ToolCall(arguments, caller, served.plugin.id)))
        }

        "resources/list" -> JSONObject().put("resources", JSONArray(source.resources().map { resourceDefinition(it) }))

        "resources/templates/list" -> JSONObject().put("resourceTemplates", JSONArray())

        "resources/read" -> {
            val uri = params?.optString("uri")?.takeIf { it.isNotEmpty() }
                ?: throw RpcException(Mcp.INVALID_PARAMS, "resources/read needs a uri")
            val served = source.resources().firstOrNull { it.resource.uri == uri }
                ?: throw RpcException(if (legacy) Mcp.LEGACY_RESOURCE_NOT_FOUND else Mcp.INVALID_PARAMS, "Unknown resource: $uri")
            val contents = try {
                served.resource.read(caller)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                throw RpcException(Mcp.INVALID_PARAMS, e.message ?: "Cannot read $uri")
            }
            val item = JSONObject().put("uri", uri)
            when (contents) {
                is com.spektra.latent.plugin.ResourceContents.Text -> item.put("mimeType", contents.mimeType ?: "text/plain").put("text", contents.text)
                is com.spektra.latent.plugin.ResourceContents.Bytes -> item.put("mimeType", contents.mimeType).put("blob", Base64.getEncoder().encodeToString(contents.data))
            }
            JSONObject().put("contents", JSONArray().put(item))
        }

        "prompts/list" -> JSONObject().put("prompts", JSONArray(source.prompts().map { promptDefinition(it) }))

        "prompts/get" -> {
            val wanted = params?.optString("name")?.takeIf { it.isNotEmpty() }
                ?: throw RpcException(Mcp.INVALID_PARAMS, "prompts/get needs a name")
            val served = source.prompts().firstOrNull { it.name == wanted }
                ?: throw RpcException(Mcp.INVALID_PARAMS, "Unknown prompt: $wanted")
            val given = params.optJSONObject("arguments") ?: JSONObject()
            served.prompt.arguments.filter { it.required && given.isNull(it.name) }.forEach {
                throw RpcException(Mcp.INVALID_PARAMS, "prompt $wanted needs the argument ${it.name}")
            }
            val filled = HashMap<String, String>()
            served.prompt.arguments.forEach { filled[it.name] = if (given.isNull(it.name)) "" else given.optString(it.name) }
            val messages = JSONArray()
            try {
                served.prompt.render(filled).forEach {
                    messages.put(JSONObject().put("role", it.role.name.lowercase())
                        .put("content", JSONObject().put("type", "text").put("text", it.text)))
                }
            } catch (e: IllegalArgumentException) {
                throw RpcException(Mcp.INVALID_PARAMS, e.message ?: "prompt $wanted cannot be written with these arguments")
            }
            JSONObject().put("description", served.prompt.description).put("messages", messages)
        }

        "ping" -> JSONObject()

        "initialize" -> throw RpcException(Mcp.INVALID_REQUEST, "initialize selects an older revision; send the version in _meta instead")
        "notifications/initialized", "notifications/cancelled" -> JSONObject()
        "logging/setLevel" -> JSONObject()

        else -> throw RpcException(Mcp.METHOD_NOT_FOUND, "Method not found: $method")
    }

    /** What a client that carries its version on every request learns first. */
    fun discover(): JSONObject = JSONObject()
        .put("supportedVersions", JSONArray(listOf(Mcp.MODERN)))
        .put("capabilities", capabilities())
        .putIf("instructions", source.instructions.ifBlank { null })

    /** What a client that opened with `initialize` was told. */
    fun initialized(version: String): JSONObject = JSONObject()
        .put("protocolVersion", version)
        .put("capabilities", capabilities())
        .put("serverInfo", serverInfo())
        .putIf("instructions", source.instructions.ifBlank { null })

    // ------------------------------------------------------------------ shapes on the wire

    fun toolDefinition(served: ServedTool): JSONObject {
        val tool = served.tool
        val definition = JSONObject()
            .put("name", served.name)
            .putIf("title", tool.title.ifBlank { null })
            .putIf("description", tool.description.ifBlank { null })
            .put("inputSchema", tool.inputSchema)
        val annotations = JSONObject().put("readOnlyHint", tool.readOnly).put("destructiveHint", tool.destructive)
        if (tool.readOnly) annotations.put("idempotentHint", true)
        definition.put("annotations", annotations)
        return definition
    }

    private fun resourceDefinition(served: ServedResource): JSONObject = JSONObject()
        .put("uri", served.resource.uri)
        .put("name", served.resource.name)
        .putIf("description", served.resource.description.ifBlank { null })
        .putIf("mimeType", served.resource.mimeType)

    private fun promptDefinition(served: ServedPrompt): JSONObject = JSONObject()
        .put("name", served.name)
        .putIf("description", served.prompt.description.ifBlank { null })
        .putIf("arguments", served.prompt.arguments.takeIf { it.isNotEmpty() }?.let { args ->
            JSONArray(args.map { JSONObject().put("name", it.name).putIf("description", it.description.ifBlank { null }).put("required", it.required) })
        })

    /** A result as the protocol carries it: the content blocks, and the JSON a program can read when there is one. */
    fun callResult(result: ToolResult): JSONObject {
        val blocks = JSONArray()
        var budget = maxTextChars
        result.content.forEach { block ->
            when (block) {
                is com.spektra.latent.plugin.Content.Text -> {
                    val text = if (block.text.length > budget) block.text.take(budget.coerceAtLeast(0)) + "\n…（内容过长，已截断）" else block.text
                    budget -= text.length
                    blocks.put(JSONObject().put("type", "text").put("text", text))
                }
                is com.spektra.latent.plugin.Content.Image -> blocks.put(JSONObject().put("type", "image")
                    .put("data", Base64.getEncoder().encodeToString(block.data)).put("mimeType", block.mimeType))
                is com.spektra.latent.plugin.Content.Link -> blocks.put(JSONObject().put("type", "resource_link")
                    .put("uri", block.uri).put("name", block.name).putIf("mimeType", block.mimeType).putIf("description", block.description))
            }
        }
        if (blocks.length() == 0) blocks.put(JSONObject().put("type", "text").put("text", if (result.isError) "没有结果。" else "完成。"))
        // MCP structuredContent is an object. List tools still retain their plain JSON array in text.
        val structured = when (val value = result.structured) {
            null -> null
            is JSONObject -> value
            is JSONArray -> JSONObject().put("items", value)
            else -> JSONObject().put("value", value)
        }?.takeIf { it.toString().length <= maxTextChars }
        return JSONObject().put("content", blocks)
            .putIf("structuredContent", structured)
            .put("isError", result.isError)
    }
}
