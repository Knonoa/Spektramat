package com.spektra.latent.plugin

import org.json.JSONArray
import org.json.JSONObject

/**
 * Who is asking for a tool. The person's own agent at the screen is trusted
 * with more than a program that reached the app from outside.
 */
enum class Caller {
    /** The agent in the app, working for the person who is looking at it. */
    INSIDE,

    /** An agent that connected over MCP. */
    OUTSIDE,
}

/** One call of a tool: what was asked, with what, and by whom. */
class ToolCall(
    val arguments: JSONObject,
    val caller: Caller,
    /** The plugin whose tool it is. */
    val pluginId: String,
) {
    /** The argument, or null when it was left out. */
    fun string(name: String): String? = if (arguments.isNull(name)) null else arguments.optString(name)

    /** The argument as a long, or null when it was left out or is not a number. */
    fun long(name: String): Long? = if (arguments.isNull(name)) null else arguments.optLong(name)

    /** The argument as a double, or null when it was left out or is not a number. */
    fun double(name: String): Double? = if (arguments.isNull(name)) null else arguments.optDouble(name)

    /** The argument as a boolean, or null when it was left out. */
    fun bool(name: String): Boolean? = if (arguments.isNull(name)) null else arguments.optBoolean(name)

    /** A list argument, or an empty list when it was left out. */
    fun array(name: String): JSONArray = arguments.optJSONArray(name) ?: JSONArray()

    /** An object argument, or an empty object when it was left out. */
    fun object_(name: String): JSONObject = arguments.optJSONObject(name) ?: JSONObject()

    /** The argument that must be there: a text saying so when it is not. */
    fun require(name: String): String = string(name)?.takeIf { it.isNotBlank() } ?: error("缺少参数 $name")

    fun requireLong(name: String): Long = long(name) ?: error("缺少参数 $name")
}

/** A piece of what a tool gives back. */
sealed class Content {
    class Text(val text: String) : Content()

    /** Image bytes: a JPEG or a PNG, small enough to send. */
    class Image(val data: ByteArray, val mimeType: String) : Content()

    /** A link to something the caller can read as a resource. */
    class Link(val uri: String, val name: String, val mimeType: String?, val description: String?) : Content()
}

/** What a tool gives back. A failure the caller can act on is [isError] with a text that says what to do; an exception is a bug. */
class ToolResult(val content: List<Content>, val isError: Boolean = false, val structured: Any? = null) {
    companion object {
        fun text(value: String) = ToolResult(listOf(Content.Text(value)))

        /** A finding in two shapes: the JSON itself for a program, its text for a model. */
        fun json(value: Any?): ToolResult {
            val text = value?.toString() ?: "null"
            return ToolResult(listOf(Content.Text(text)), structured = value)
        }

        fun image(data: ByteArray, mimeType: String = "image/jpeg", note: String? = null): ToolResult {
            val parts = ArrayList<Content>()
            if (note != null) parts += Content.Text(note)
            parts += Content.Image(data, mimeType)
            return ToolResult(parts)
        }

        /** Something went wrong that the caller can fix: a missing photograph, a name not known, a state not allowed. */
        fun error(message: String) = ToolResult(listOf(Content.Text(message)), isError = true)
    }
}

/**
 * Something an agent can ask a plugin to do. It is served over MCP under
 * `<plugin id>__<name>`, to the agent in the app and to any agent that
 * connects, unless [external] says otherwise.
 */
class PluginTool(
    /** Unique in its plugin: letters, digits, `_` and `-`, at most 36 characters. */
    val name: String,
    /** What it does and when to use it, for a model that has never seen the app. */
    val description: String,
    /** JSON Schema of the arguments: an object. */
    val inputSchema: JSONObject,
    val title: String = name,
    /** Changes nothing: reading it can go ahead without asking. */
    val readOnly: Boolean = false,
    /** Removes or replaces something of the person's. The person is asked first. */
    val destructive: Boolean = false,
    /** Whether an agent from outside may call it. */
    val external: Boolean = true,
    val handler: suspend (ToolCall) -> ToolResult,
) {
    init {
        require(NAME.matches(name)) { "tool name must be letters, digits, '_' or '-', at most 36 characters: $name" }
        require(inputSchema.optString("type") == "object") { "the input schema of $name must be an object" }
    }

    /** What it is called over MCP. */
    fun wireName(pluginId: String) = "${pluginId}__${name}"

    companion object {
        val NAME = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,35}")
    }
}

/** Small builders for the argument schemas, so that a tool reads in one screen. */
object Schema {
    fun obj(vararg properties: Pair<String, JSONObject>, required: List<String> = emptyList()): JSONObject {
        val schema = JSONObject().put("type", "object")
        val props = JSONObject()
        properties.forEach { (key, value) -> props.put(key, value) }
        schema.put("properties", props)
        if (required.isNotEmpty()) schema.put("required", JSONArray(required))
        return schema
    }

    fun string(description: String = "", enum: List<String>? = null): JSONObject {
        val schema = JSONObject().put("type", "string")
        if (description.isNotEmpty()) schema.put("description", description)
        if (enum != null) schema.put("enum", JSONArray(enum))
        return schema
    }

    fun integer(description: String = "", minimum: Long? = null, maximum: Long? = null): JSONObject {
        val schema = JSONObject().put("type", "integer")
        if (description.isNotEmpty()) schema.put("description", description)
        if (minimum != null) schema.put("minimum", minimum)
        if (maximum != null) schema.put("maximum", maximum)
        return schema
    }

    fun number(description: String = "", minimum: Double? = null, maximum: Double? = null): JSONObject {
        val schema = JSONObject().put("type", "number")
        if (description.isNotEmpty()) schema.put("description", description)
        if (minimum != null) schema.put("minimum", minimum)
        if (maximum != null) schema.put("maximum", maximum)
        return schema
    }

    fun bool(description: String = ""): JSONObject {
        val schema = JSONObject().put("type", "boolean")
        if (description.isNotEmpty()) schema.put("description", description)
        return schema
    }

    fun array(items: JSONObject, description: String = ""): JSONObject {
        val schema = JSONObject().put("type", "array").put("items", items)
        if (description.isNotEmpty()) schema.put("description", description)
        return schema
    }

    fun ids(description: String = "照片的编号") = array(integer(), description)
}
