package com.spektra.latent.mcp

import com.spektra.latent.plugin.Caller
import com.spektra.latent.plugin.PluginInfo
import com.spektra.latent.plugin.PluginPrompt
import com.spektra.latent.plugin.PluginResource
import com.spektra.latent.plugin.PluginTool
import com.spektra.latent.plugin.PromptArgument
import com.spektra.latent.plugin.PromptMessage
import com.spektra.latent.plugin.PromptRole
import com.spektra.latent.plugin.ResourceContents
import com.spektra.latent.plugin.Schema
import com.spektra.latent.plugin.ToolCall
import com.spektra.latent.plugin.ToolResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** One plugin with a few tools, as a host would serve it. */
private class Fixture(val asked: MutableList<String> = ArrayList()) : McpSource {
    val info = PluginInfo("demo", "Demo", "1.0.0")
    var admit: suspend (ServedTool, ToolCall) -> String? = { _, _ -> null }

    override val instructions = "A demo."

    override fun tools(): List<ServedTool> = listOf(
        ServedTool(info, PluginTool("echo", "Gives the text back.", Schema.obj("text" to Schema.string("what to repeat"), required = listOf("text"))) { call ->
            asked += "echo"
            ToolResult.json(JSONObject().put("echo", call.require("text")))
        }),
        ServedTool(info, PluginTool("erase", "Erases something of the person's.", Schema.obj("id" to Schema.integer(), required = listOf("id")), destructive = true, readOnly = false) {
            asked += "erase"
            ToolResult.text("erased")
        }),
        ServedTool(info, PluginTool("peek", "For the agent in the app only.", Schema.obj(), external = false, readOnly = true) { ToolResult.text("inside") }),
        ServedTool(info, PluginTool("broken", "Fails while it runs.", Schema.obj()) { throw IllegalStateException("no such thing") }),
        ServedTool(info, PluginTool("bugs", "Throws what it should not.", Schema.obj()) { throw UnsupportedOperationException("boom") }),
    )

    override fun resources(): List<ServedResource> = listOf(
        ServedResource(info, PluginResource("spektra://demo/note", "A note", mimeType = "text/plain") { ResourceContents.Text("hello", "text/plain") }),
        ServedResource(info, PluginResource("spektra://demo/dot", "A dot", mimeType = "image/png") { ResourceContents.Bytes(byteArrayOf(1, 2, 3), "image/png") }),
    )

    override fun prompts(): List<ServedPrompt> = listOf(
        ServedPrompt(info, PluginPrompt("start", "Starts something.", arguments = listOf(PromptArgument("who", required = true))) {
            listOf(PromptMessage(PromptRole.USER, "Hello ${it["who"]}"))
        }),
    )

    override fun callerFor(peer: String?): Caller = Caller.OUTSIDE
}

class McpOverHttpTest {
    private val fixture = Fixture()
    private val server = McpServer("Spektramat", "0.1.0-test", fixture, CallGate { tool, _ -> fixture.admit(tool, ToolCall(JSONObject(), Caller.OUTSIDE, "demo")) })
    private val http = McpOverHttp(server, token = "s3cret", allowedHosts = { it.startsWith("127.0.0.1") })

    private fun post(body: String, vararg headers: Pair<String, String>) = HttpRequest(
        "POST", "/mcp", mapOf("host" to "127.0.0.1:8765", *headers), body.toByteArray(Charsets.UTF_8), "127.0.0.1",
    )

    /** A request of the current revision: the version and the capabilities travel in `_meta`, and again in headers. */
    private fun modern(id: Int = 1, method: String, params: JSONObject = JSONObject(), version: String = Mcp.MODERN, headerVersion: String? = version, methodHeader: String? = method, nameHeader: String? = null): HttpRequest {
        val full = JSONObject(params.toString())
        full.put("_meta", JSONObject()
            .put(Mcp.META_VERSION, version)
            .put(Mcp.META_CLIENT_INFO, JSONObject().put("name", "test").put("version", "1"))
            .put(Mcp.META_CLIENT_CAPABILITIES, JSONObject()))
        val headers = ArrayList<Pair<String, String>>()
        headerVersion?.let { headers += Mcp.HEADER_VERSION to it }
        methodHeader?.let { headers += Mcp.HEADER_METHOD to it }
        nameHeader?.let { headers += Mcp.HEADER_NAME to it }
        return post(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", full).toString(), *headers.toTypedArray())
    }

    /** A request of the older revisions: nothing in `_meta`, no mirrored headers before 2025-06-18. */
    private fun legacy(method: String, params: JSONObject? = null, id: Any? = 1, version: String? = null): HttpRequest {
        val message = JSONObject().put("jsonrpc", "2.0")
        if (id != null) message.put("id", id)
        message.put("method", method)
        if (params != null) message.put("params", params)
        return post(message.toString(), *(listOfNotNull(version?.let { Mcp.HEADER_VERSION to it })).toTypedArray())
    }

    private suspend fun HttpResponse.json(): JSONObject = JSONObject(String(body, Charsets.UTF_8))

    // ------------------------------------------------------------------ who may reach it at all

    @Test fun aRequestWithoutTheTokenIsRefused() = runBlocking {
        val bare = http.handle(modern(method = "tools/list"))
        assertEquals(401, bare.status)
        val wrong = http.handle(post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}", "authorization" to "Bearer nope", "mcp-protocol-version" to Mcp.MODERN))
        assertEquals(401, wrong.status)
        val good = http.handle(modern(method = "tools/list", nameHeader = null).let { r ->
            HttpRequest(r.method, r.path, r.headers + ("authorization" to "Bearer s3cret"), r.body, r.peer)
        })
        assertEquals(200, good.status)
    }

    @Test fun aBrowserAndAnotherHostAreRefused() = runBlocking {
        val authorized = { r: HttpRequest -> HttpRequest(r.method, r.path, r.headers + ("authorization" to "Bearer s3cret"), r.body, r.peer) }
        assertEquals(403, http.handle(authorized(post("{}", "origin" to "https://evil.example"))).status)
        assertEquals(403, http.handle(authorized(HttpRequest("POST", "/mcp", mapOf("host" to "evil.example:8765"), "{}".toByteArray(), "10.0.0.9"))).status)
        assertEquals(404, http.handle(authorized(HttpRequest("POST", "/other", mapOf("host" to "127.0.0.1:8765"), "{}".toByteArray(), null))).status)
        assertEquals(405, http.handle(authorized(HttpRequest("GET", "/mcp", mapOf("host" to "127.0.0.1:8765"), ByteArray(0), null))).status)
        assertEquals(405, http.handle(authorized(HttpRequest("DELETE", "/mcp", mapOf("host" to "127.0.0.1:8765"), ByteArray(0), null))).status)
    }

    // ------------------------------------------------------------------ the current revision

    @Test fun discoverNamesTheRevisionTheCapabilitiesAndTheServer() = runBlocking {
        val response = http.handle(modern(method = "server/discover").authorized())
        assertEquals(200, response.status)
        val result = response.json().getJSONObject("result")
        assertEquals("complete", result.getString("resultType"))
        assertEquals(listOf(Mcp.MODERN), result.getJSONArray("supportedVersions").let { a -> (0 until a.length()).map(a::getString) })
        assertTrue(result.getJSONObject("capabilities").has("tools"))
        assertEquals("A demo.", result.getString("instructions"))
        assertEquals("Spektramat", result.getJSONObject("_meta").getJSONObject(Mcp.META_SERVER_INFO).getString("name"))
        assertEquals(0, result.getInt("ttlMs"))
        assertEquals("private", result.getString("cacheScope"))
    }

    @Test fun toolsAreListedUnderTheirPluginWithTheirAnnotations() = runBlocking {
        val result = http.handle(modern(method = "tools/list").authorized()).json().getJSONObject("result")
        val tools = result.getJSONArray("tools")
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        // the one that is not for callers from outside is not listed to them
        assertEquals(listOf("demo__echo", "demo__erase", "demo__broken", "demo__bugs"), names)
        val erase = tools.getJSONObject(1)
        assertEquals("Erases something of the person's.", erase.getString("description"))
        assertTrue(erase.getJSONObject("annotations").getBoolean("destructiveHint"))
        assertTrue(erase.getJSONObject("inputSchema").getJSONObject("properties").has("id"))
        assertEquals(listOf("id"), erase.getJSONObject("inputSchema").getJSONArray("required").let { a -> (0 until a.length()).map(a::getString) })
        assertEquals("complete", result.getString("resultType"))
    }

    @Test fun aToolIsCalledAndItsFindingComesBackInBothShapes() = runBlocking {
        val call = JSONObject().put("name", "demo__echo").put("arguments", JSONObject().put("text", "hi"))
        val result = http.handle(modern(method = "tools/call", params = call, nameHeader = "demo__echo").authorized()).json().getJSONObject("result")
        assertEquals("hi", result.getJSONObject("structuredContent").getString("echo"))
        assertEquals("{\"echo\":\"hi\"}", result.getJSONArray("content").getJSONObject(0).getString("text"))
        assertFalse(result.getBoolean("isError"))
    }

    @Test fun theHeadersMustSayWhatTheBodySays() = runBlocking {
        val call = JSONObject().put("name", "demo__echo").put("arguments", JSONObject().put("text", "hi"))
        val noName = http.handle(modern(method = "tools/call", params = call).authorized())
        assertEquals(400, noName.status)
        assertEquals(Mcp.HEADER_MISMATCH, noName.json().getJSONObject("error").getInt("code"))
        assertEquals(1, noName.json().getLong("id"))

        val otherName = http.handle(modern(method = "tools/call", params = call, nameHeader = "demo__other").authorized())
        assertEquals(Mcp.HEADER_MISMATCH, otherName.json().getJSONObject("error").getInt("code"))

        val otherMethod = http.handle(modern(method = "tools/list", methodHeader = "ping").authorized())
        assertEquals(Mcp.HEADER_MISMATCH, otherMethod.json().getJSONObject("error").getInt("code"))

        val noMethod = http.handle(modern(method = "tools/list", methodHeader = null).authorized())
        assertEquals(Mcp.HEADER_MISMATCH, noMethod.json().getJSONObject("error").getInt("code"))

        val otherVersion = http.handle(modern(method = "tools/list", headerVersion = "2025-11-25").authorized())
        assertEquals(Mcp.HEADER_MISMATCH, otherVersion.json().getJSONObject("error").getInt("code"))
        assertEquals(0, fixture.asked.size)
    }

    @Test fun aNameThatIsNotPlainAsciiTravelsEncoded() = runBlocking {
        val name = "demo__echo"
        val encoded = "=?base64?" + Base64.getEncoder().encodeToString(name.toByteArray()) + "?="
        val call = JSONObject().put("name", name).put("arguments", JSONObject().put("text", "x"))
        assertEquals(200, http.handle(modern(method = "tools/call", params = call, nameHeader = encoded).authorized()).status)
    }

    @Test fun aRequestWithoutItsMetadataIsRejectedBeforeAnythingRuns() = runBlocking {
        val bare = post(JSONObject().put("jsonrpc", "2.0").put("id", 7).put("method", "tools/list").toString(), Mcp.HEADER_VERSION to Mcp.MODERN).authorized()
        val response = http.handle(bare)
        assertEquals(400, response.status)
        val error = response.json().getJSONObject("error")
        assertEquals(Mcp.INVALID_PARAMS, error.getInt("code"))
        assertTrue(error.getString("message").contains("protocolVersion"))
        assertEquals(0, fixture.asked.size)
    }

    @Test fun aRevisionThisServerDoesNotSpeakIsNamedWithTheOnesItDoes() = runBlocking {
        val response = http.handle(modern(method = "tools/list", version = "2099-01-01").authorized())
        assertEquals(400, response.status)
        val error = response.json().getJSONObject("error")
        assertEquals(Mcp.UNSUPPORTED_VERSION, error.getInt("code"))
        assertEquals(Mcp.SUPPORTED, error.getJSONObject("data").getJSONArray("supported").let { a -> (0 until a.length()).map(a::getString) })
        assertEquals("2099-01-01", error.getJSONObject("data").getString("requested"))
    }

    @Test fun anUnknownMethodIsANotFoundWithTheCodeInside() = runBlocking {
        val response = http.handle(modern(method = "tasks/get").authorized())
        assertEquals(404, response.status)
        assertEquals(Mcp.METHOD_NOT_FOUND, response.json().getJSONObject("error").getInt("code"))
    }

    @Test fun whatFailsInsideAToolIsAResultTheModelCanActOnButABugIsAnError() = runBlocking {
        fun call(name: String) = JSONObject().put("name", name).put("arguments", JSONObject())
        val missing = http.handle(modern(method = "tools/call", params = call("demo__echo"), nameHeader = "demo__echo").authorized()).json()
        assertEquals(Mcp.INVALID_PARAMS, missing.getJSONObject("error").getInt("code"))
        assertTrue(missing.getJSONObject("error").getString("message").contains("text"))

        val failed = http.handle(modern(method = "tools/call", params = call("demo__broken"), nameHeader = "demo__broken").authorized()).json().getJSONObject("result")
        assertTrue(failed.getBoolean("isError"))
        assertEquals("no such thing", failed.getJSONArray("content").getJSONObject(0).getString("text"))

        val bug = http.handle(modern(method = "tools/call", params = call("demo__bugs"), nameHeader = "demo__bugs").authorized()).json()
        assertEquals(Mcp.INTERNAL_ERROR, bug.getJSONObject("error").getInt("code"))
        assertFalse(bug.getJSONObject("error").getString("message").contains("boom"))

        val unknown = http.handle(modern(method = "tools/call", params = call("demo__nope"), nameHeader = "demo__nope").authorized()).json()
        assertEquals(Mcp.INVALID_PARAMS, unknown.getJSONObject("error").getInt("code"))
    }

    @Test fun theGateStopsADestructiveToolBeforeItRuns() = runBlocking {
        fixture.admit = { tool, _ -> if (tool.tool.destructive) "你拒绝了这次操作。" else null }
        val call = JSONObject().put("name", "demo__erase").put("arguments", JSONObject().put("id", 3))
        val result = http.handle(modern(method = "tools/call", params = call, nameHeader = "demo__erase").authorized()).json().getJSONObject("result")
        assertTrue(result.getBoolean("isError"))
        assertEquals("你拒绝了这次操作。", result.getJSONArray("content").getJSONObject(0).getString("text"))
        assertTrue(fixture.asked.isEmpty())
    }

    @Test fun aToolThatIsNotForCallersFromOutsideIsNotCalledByThem() = runBlocking {
        val call = JSONObject().put("name", "demo__peek").put("arguments", JSONObject())
        val result = http.handle(modern(method = "tools/call", params = call, nameHeader = "demo__peek").authorized()).json().getJSONObject("result")
        assertTrue(result.getBoolean("isError"))
        assertEquals("这个工具只给应用里的助手用。", result.getJSONArray("content").getJSONObject(0).getString("text"))
        // while the agent in the app has it
        assertEquals("inside", runBlocking { server.callTool("demo__peek", JSONObject(), Caller.INSIDE) }.content[0].let { (it as com.spektra.latent.plugin.Content.Text).text })
    }

    @Test fun resourcesAndPromptsAreServed() = runBlocking {
        val list = http.handle(modern(method = "resources/list").authorized()).json().getJSONObject("result")
        assertEquals("spektra://demo/note", list.getJSONArray("resources").getJSONObject(0).getString("uri"))

        val note = http.handle(modern(method = "resources/read", params = JSONObject().put("uri", "spektra://demo/note"), nameHeader = "spektra://demo/note").authorized())
        assertEquals(200, note.status)
        val text = note.json().getJSONObject("result").getJSONArray("contents").getJSONObject(0)
        assertEquals("hello", text.getString("text"))
        assertEquals("text/plain", text.getString("mimeType"))

        val dot = http.handle(modern(method = "resources/read", params = JSONObject().put("uri", "spektra://demo/dot"), nameHeader = "spektra://demo/dot").authorized())
        assertEquals("AQID", dot.json().getJSONObject("result").getJSONArray("contents").getJSONObject(0).getString("blob"))

        val gone = http.handle(modern(method = "resources/read", params = JSONObject().put("uri", "spektra://demo/gone"), nameHeader = "spektra://demo/gone").authorized()).json()
        assertEquals(Mcp.INVALID_PARAMS, gone.getJSONObject("error").getInt("code"))

        val prompts = http.handle(modern(method = "prompts/list").authorized()).json().getJSONObject("result")
        assertEquals("demo__start", prompts.getJSONArray("prompts").getJSONObject(0).getString("name"))

        val needs = http.handle(modern(method = "prompts/get", params = JSONObject().put("name", "demo__start"), nameHeader = "demo__start").authorized()).json()
        assertEquals(Mcp.INVALID_PARAMS, needs.getJSONObject("error").getInt("code"))

        val written = http.handle(modern(method = "prompts/get", params = JSONObject().put("name", "demo__start").put("arguments", JSONObject().put("who", "Pat")), nameHeader = "demo__start").authorized())
            .json().getJSONObject("result").getJSONArray("messages").getJSONObject(0)
        assertEquals("user", written.getString("role"))
        assertEquals("Hello Pat", written.getJSONObject("content").getString("text"))
    }

    // ------------------------------------------------------------------ the revisions before, which open with `initialize`

    @Test fun aClientThatOpensWithInitializeGetsTheRevisionItAskedFor() = runBlocking {
        val open = http.handle(legacy("initialize", JSONObject().put("protocolVersion", "2025-06-18")
            .put("capabilities", JSONObject()).put("clientInfo", JSONObject().put("name", "old").put("version", "1"))).authorized())
        assertEquals(200, open.status)
        val result = open.json().getJSONObject("result")
        assertEquals("2025-06-18", result.getString("protocolVersion"))
        assertEquals("Spektramat", result.getJSONObject("serverInfo").getString("name"))
        assertTrue(result.getJSONObject("capabilities").has("tools"))
        // nothing of the current revision is in it
        assertFalse(result.has("resultType"))
        assertEquals(1L, open.json().getLong("id"))

        val older = http.handle(legacy("initialize", JSONObject().put("protocolVersion", "2024-11-05")).authorized()).json().getJSONObject("result")
        assertEquals("2025-11-25", older.getString("protocolVersion"))
    }

    @Test fun afterOpeningTheOlderRequestsAreAnsweredInTheOlderShape() = runBlocking {
        http.handle(legacy("notifications/initialized", id = null).authorized()).let { assertEquals(202, it.status) }
        http.handle(legacy("ping", version = "2025-06-18").authorized()).let {
            assertEquals(200, it.status)
            assertEquals(JSONObject().toString(), it.json().getJSONObject("result").toString())
        }
        val list = http.handle(legacy("tools/list", version = "2025-06-18").authorized()).json().getJSONObject("result")
        assertFalse(list.has("resultType"))
        assertFalse(list.has("ttlMs"))
        assertEquals(4, list.getJSONArray("tools").length())
        // a session id the client may have been given elsewhere is of no consequence
        val withSession = HttpRequest("POST", "/mcp", mapOf("host" to "127.0.0.1:8765", "authorization" to "Bearer s3cret", Mcp.HEADER_SESSION to "abc"), "{\"jsonrpc\":\"2.0\",\"id\":\"s1\",\"method\":\"ping\"}".toByteArray(), null)
        assertEquals("s1", http.handle(withSession).json().getString("id"))
    }

    @Test fun aBatchIsAnsweredWithABatchAndNotificationsOnTheirOwnAreAccepted() = runBlocking {
        val batch = JSONArray()
            .put(JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "ping"))
            .put(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"))
            .put(JSONObject().put("jsonrpc", "2.0").put("id", 2).put("method", "nope"))
        val response = http.handle(post(batch.toString()).authorized())
        assertEquals(200, response.status)
        val answers = JSONArray(String(response.body, Charsets.UTF_8))
        assertEquals(2, answers.length())
        assertEquals(2, answers.getJSONObject(1).getInt("id"))
        assertEquals(Mcp.METHOD_NOT_FOUND, answers.getJSONObject(1).getJSONObject("error").getInt("code"))

        val onlyNotices = http.handle(post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").authorized())
        assertEquals(202, onlyNotices.status)
        assertEquals(0, onlyNotices.body.size)
    }

    @Test fun whatIsNotAMessageIsSaysSo() = runBlocking {
        val broken = http.handle(post("{\"jsonrpc\":").authorized())
        assertEquals(400, broken.status)
        assertEquals(Mcp.PARSE_ERROR, broken.json().getJSONObject("error").getInt("code"))
        assertTrue(broken.json().isNull("id"))

        assertEquals(Mcp.INVALID_REQUEST, http.handle(post("[1,2]").authorized()).json().getJSONObject("error").getInt("code"))
        assertEquals(Mcp.INVALID_REQUEST, http.handle(post("{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"ping\"}").authorized()).json().getJSONObject("error").getInt("code"))
        // a client does not send responses
        assertEquals(Mcp.INVALID_REQUEST, http.handle(post("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}").authorized()).json().getJSONObject("error").getInt("code"))
        assertEquals(Mcp.INVALID_REQUEST, http.handle(post("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}").authorized()).json().getJSONObject("error").getInt("code"))
        assertEquals(Mcp.INVALID_REQUEST, http.handle(post("{\"jsonrpc\":\"2.0\",\"id\":1.5,\"method\":\"ping\"}").authorized()).json().getJSONObject("error").getInt("code"))
        assertEquals(Mcp.INVALID_PARAMS, http.handle(post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"params\":[]}").authorized()).json().getJSONObject("error").getInt("code"))
        assertEquals(Mcp.INVALID_REQUEST, http.handle(post("").authorized()).json().getJSONObject("error").getInt("code"))
    }

    // ------------------------------------------------------------------ for the agent in the app, which does not go through HTTP

    @Test fun theAgentInTheAppCallsToolsDirectlyAndOnlySeesWhatItMay() = runBlocking {
        val names = server.toolsFor(Caller.INSIDE).map { it.name }
        assertTrue(names.contains("demo__peek"))
        assertEquals(5, names.size)
        assertFalse(server.toolsFor(Caller.OUTSIDE).any { it.name == "demo__peek" })
        assertNull(fixture.admit(ServedTool(fixture.info, fixture.tools().first().tool), ToolCall(JSONObject(), Caller.INSIDE, "demo")))
    }

    private fun HttpRequest.authorized() = HttpRequest(method, path, headers + ("authorization" to "Bearer s3cret"), body, peer)
}
