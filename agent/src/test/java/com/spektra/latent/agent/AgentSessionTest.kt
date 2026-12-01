package com.spektra.latent.agent

import com.spektra.latent.mcp.*
import com.spektra.latent.plugin.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentSessionTest {
    private fun a(vararg items: Any) = JSONArray(items.toList())
    private fun o(vararg values: Pair<String, Any?>) = JSONObject().apply { values.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }
    private val tool = ServedTool(PluginInfo("print", "Prints", "1"), PluginTool("order", "Queue a test print", Schema.obj("id" to Schema.integer()), title = "Print") { call ->
        assertEquals(Caller.INSIDE, call.caller); assertEquals(53L, call.long("id")); ToolResult.text("queued")
    })
    private fun server(gate: CallGate) = McpServer("test", "1", object : McpSource {
        override val instructions = "test"
        override fun tools() = listOf(tool)
        override fun resources() = emptyList<ServedResource>()
        override fun prompts() = emptyList<ServedPrompt>()
    }, gate)

    @Test fun threeProtocolsDeliverCallToTheSameDispatcher() = runBlocking {
        for (api in Api.entries) {
            var steps = 0
            var gateCalls = 0
            var sid: String? = null
            val names = mutableListOf<String>()
            val config = ProviderConfig(Provider.Custom, api, "https://example.test/v1", "test", "key")
            val session = AgentSession(config, server(CallGate { _, _ -> gateCalls++; null }), Transport { _, sessionId, body ->
                if (sid == null) sid = sessionId else assertEquals(sid, sessionId)
                if (steps++ == 0) {
                    val definition = body.getJSONArray("tools").getJSONObject(0)
                    val declared = if (api == Api.Chat) definition.getJSONObject("function") else definition
                    assertEquals(tool.name, declared.getString("name"))
                    response(api, first = true)
                } else {
                    val items = body.getJSONArray(if (api == Api.Responses) "input" else "messages")
                    val last = items.getJSONObject(items.length() - 1)
                    when (api) {
                        Api.Chat -> { assertEquals("tool", last.getString("role")); assertEquals("call_1", last.getString("tool_call_id")); assertEquals("queued", last.getString("content")) }
                        Api.Responses -> { assertEquals("function_call_output", last.getString("type")); assertEquals("call_1", last.getString("call_id")); assertEquals("queued", last.getString("output")); assertFalse(body.getBoolean("store")) }
                        Api.Messages -> { val r = last.getJSONArray("content").getJSONObject(0); assertEquals("call_1", r.getString("tool_use_id")); assertEquals("queued", r.getString("content")) }
                    }
                    response(api, first = false)
                }
            })
            assertEquals("Done", session.send("Print the photo", names::add))
            assertEquals(listOf("Print"), names)
            assertEquals(1, gateCalls)
            assertEquals(2, steps)
        }
    }

    @Test fun deniedCallsReportFailureWithoutRepeatingTheAction() = runBlocking {
        var n = 0
        val session = AgentSession(ProviderConfig(Provider.Claude, Api.Messages, "https://example.test/v1", "test", "key"),
            server(CallGate { _, _ -> "denied" }), Transport { _, _, body ->
                if (n++ == 0) response(Api.Messages, first = true) else {
                    val r = body.getJSONArray("messages").getJSONObject(2).getJSONArray("content").getJSONObject(0)
                    assertTrue(r.getBoolean("is_error")); assertEquals("denied", r.getString("content"))
                    response(Api.Messages, first = false)
                }
            })
        assertEquals("Done", session.send("Print"))
        assertEquals(2, n)
    }

    @Test fun correctOpenCodePathsAndRejectUrlCredentials() {
        // which models a Go account may use is the account's to say: none is named for it, the list is pulled
        assertEquals("", Provider.Go.defaultModel)
        for (api in Api.entries) {
            val dialect = if (api == Api.Messages) "anthropic" else "openai"
            assertEquals("https://opencode.ai/inference/go/$dialect/v1/${api.route}",
                ProviderConfig(Provider.Go, api, Provider.Go.base, "model", "key").endpoint().toString())
        }
        // Anthropic's clients add /v1/messages to the address they are given, so one that stops
        // before the version is still asked at the right path
        for (base in listOf("https://api.anthropic.com", "https://api.anthropic.com/")) {
            assertEquals("https://api.anthropic.com/v1/messages",
                ProviderConfig(Provider.Custom, Api.Messages, base, "model", "key").endpoint().toString())
        }
        for (bad in listOf("http://example.test", "http://10.0.2.2:8080/v1", "https://name:secret@example.test", "https://example.test/v1?token=foo")) {
            assertThrows(IllegalArgumentException::class.java) { ProviderConfig(Provider.Custom, Api.Chat, bad, "model", "key").endpoint() }
        }
    }

    @Test fun plainHTTPIsForAServerOnThisDeviceAlone() {
        // a model service running on the phone itself is reached in clear; nothing leaves the device
        for (base in listOf("http://127.0.0.1:11434/v1", "http://localhost:1234/v1", "http://[::1]:8080/v1")) {
            assertEquals("$base/responses", ProviderConfig(Provider.Custom, Api.Responses, base, "local", "key").endpoint().toString())
        }
        // and the presets keep their own addresses, whichever scheme is asked for
        assertThrows(IllegalArgumentException::class.java) {
            ProviderConfig(Provider.Bailian, Api.Chat, "http://127.0.0.1:11434/v1", "local", "key").endpoint()
        }
    }

    @Test fun bailianUsesNonThinkingChatAndKeepsToolResultsInTheNextRequest() = runBlocking {
        val provider = Provider.Bailian
        val config = ProviderConfig(provider, provider.defaultApi, provider.base, provider.defaultModel, "test-key")
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions", config.endpoint().toString())
        assertThrows(IllegalArgumentException::class.java) { config.copy(base = "https://example.test/v1").endpoint() }
        var requests = 0
        val session = AgentSession(config, server(CallGate { _, _ -> null }), Transport { _, _, body ->
            assertEquals("qwen-plus", body.getString("model"))
            assertFalse(body.getBoolean("enable_thinking"))
            val first = requests++ == 0
            if (!first) {
                val messages = body.getJSONArray("messages")
                val result = messages.getJSONObject(messages.length() - 1)
                assertEquals("call_1", result.getString("tool_call_id"))
                assertEquals("queued", result.getString("content"))
            }
            response(Api.Chat, first)
        })
        assertEquals("Done", session.send("Queue a test print"))
        assertEquals(2, requests)
    }

    @Test fun zhipuAndArkPresetsSpeakChatCompletionsAtTheirOwnAddressAndAskForLightThinking() = runBlocking {
        assertEquals(listOf("OpenAI", "Claude", "OpenCode Go", "阿里云百炼", "智谱", "火山引擎", "自定义"), Provider.entries.map { it.title })
        assertEquals(Api.Chat, Provider.Custom.defaultApi)
        for (p in listOf(Provider.Zhipu, Provider.Ark)) {
            val config = ProviderConfig(p, p.defaultApi, p.base, p.defaultModel, "test-key")
            assertEquals("${p.base}/chat/completions", config.endpoint().toString())
            assertThrows(IllegalArgumentException::class.java) { config.copy(base = "https://example.test/v1").endpoint() }
            assertThrows(IllegalArgumentException::class.java) { config.copy(api = Api.Messages).endpoint() }
            var requests = 0
            val session = AgentSession(config, server(CallGate { _, _ -> null }), Transport { _, _, body ->
                assertEquals(p.defaultModel, body.getString("model"))
                if (p == Provider.Zhipu) assertEquals("enabled", body.getJSONObject("thinking").getString("type"))
                assertEquals("low", body.getString("reasoning_effort"))
                response(Api.Chat, requests++ == 0)
            })
            assertEquals("Done", session.send("Queue a test print"))
            assertEquals(2, requests)
        }
    }

    @Test fun safeCheckpointRestoresEachProtocolWithoutExecutingTheToolTwice() = runBlocking {
        for (api in Api.entries) {
            val config = ProviderConfig(Provider.Custom, api, "https://example.test/v1", "test", "key")
            var calls = 0
            val dispatcher = server(CallGate { _, _ -> calls++; null })
            val original = AgentSession(config, dispatcher, Transport { _, _, _ -> response(api, first = true) })
            var latest: AgentCheckpoint? = null
            try {
                original.run("Print", original.begin("Print", "[]"), saveBoundary = {
                    latest = it
                    throw kotlinx.coroutines.CancellationException("simulated process loss")
                })
                fail("Expected the first run to be interrupted")
            } catch (_: kotlinx.coroutines.CancellationException) { }
            val checkpoint = checkNotNull(latest)
            assertEquals(1, checkpoint.rounds)
            assertEquals(1, checkpoint.toolCalls)
            assertEquals(1, calls)
            val restored = AgentSession(config, dispatcher, Transport { _, id, body ->
                assertEquals(original.sessionId, id)
                assertTrue(body.toString().contains("queued"))
                response(api, first = false)
            }, sessionId = original.sessionId)
            assertEquals("Done", restored.run("Print", checkpoint).text)
            assertEquals(1, calls)
        }
    }

    private fun response(api: Api, first: Boolean): JSONObject {
        val toolFields = arrayOf("name" to tool.name, "arguments" to "{\"id\":53}")
        return when (api) {
            Api.Chat -> o("choices" to a(o("message" to if (first) o("role" to "assistant", "content" to null,
                "tool_calls" to a(o("id" to "call_1", "type" to "function", "function" to o(*toolFields)))) else o("role" to "assistant", "content" to "Done"))))
            Api.Responses -> o("output" to a(if (first) o("type" to "function_call", "call_id" to "call_1", *toolFields)
                else o("type" to "message", "role" to "assistant", "content" to a(o("type" to "output_text", "text" to "Done")))))
            Api.Messages -> o("content" to a(if (first) o("type" to "tool_use", "id" to "call_1", "name" to tool.name, "input" to o("id" to 53))
                else o("type" to "text", "text" to "Done")))
        }
    }
}
