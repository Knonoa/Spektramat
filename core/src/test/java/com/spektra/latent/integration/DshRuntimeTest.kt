package com.spektra.latent.integration

import com.spektra.latent.agent.Api
import com.spektra.latent.agent.Provider
import com.spektra.latent.agent.ProviderConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class DshRuntimeTest {
    @Test fun imageModalityIsDeclaredForEveryProviderAndCanBeDisabled() {
        for (p in Provider.entries) {
            val config = ProviderConfig(p, p.defaultApi, p.base.ifBlank { "https://example.test/v1" },
                p.defaultModel.ifBlank { "vision-model" }, "not-a-real-key")
            fun input(c: ProviderConfig): List<String> {
                val rows = JSONArray(engineConfig(c, 8765).replace(Regex("!!js '[^']*'"), "\"expression\""))
                val route = (0 until rows.length()).map(rows::getJSONObject).single { it.optString("id") == "llm-pi-ai" }
                    .getJSONObject("config").getJSONObject("providers").getJSONObject("filin")
                val list = route.getJSONArray("models").getJSONObject(0).getJSONArray("input")
                return List(list.length()) { list.getString(it) }
            }
            assertEquals(p.name, listOf("text", "image"), input(config))
            assertEquals(p.name, listOf("text"), input(config.copy(imageInput = false)))
        }
    }

    @Test fun previewIdentityChangesWithExposureBordersAndDate() {
        val look = com.spektra.latent.model.Look()
        assertEquals(visualLookToken(look), visualLookToken(look.copy()))
        assertNotEquals(visualLookToken(look), visualLookToken(look.copy(exposure = 1f)))
        assertNotEquals(visualLookToken(look), visualLookToken(look.copy(edge = look.edge.copy(on = true))))
        assertNotEquals(visualLookToken(look), visualLookToken(look.copy(date = look.date.copy(on = true))))
        assertEquals(64, visualLookToken(look).length)
    }

    @Test fun chosenReasoningIsIncludedInTheDshRoute() {
        val config = ProviderConfig(Provider.Custom, Api.Chat, "https://example.test/v1", "model", "key", "medium")
        val rows = JSONArray(engineConfig(config, 8765).replace(Regex("!!js '[^']*'"), "\"expression\""))
        val route = (0 until rows.length()).map { rows.getJSONObject(it) }.first { it.optString("id") == "llm-pi-ai" }
            .getJSONObject("config").getJSONObject("providers").getJSONObject("filin")
        assertEquals("medium", route.getString("reasoning"))
        assertEquals("medium", route.getJSONArray("models").getJSONObject(0).getJSONObject("reasoningEfforts").getString("medium"))
    }
    @Test fun rootfsPathsCannotEscapeViaASymlink() {
        assertTrue(safeArchivePath("usr/lib/node"))
        assertFalse(safeArchivePath("usr/../outside"))
        assertFalse(safeArchivePath("/etc/passwd"))
        assertTrue(safeSymlink("usr/local/bin/node", "../../../opt/node/bin/node"))
        assertFalse(safeSymlink("usr/lib/node", "../../../etc/passwd"))
        assertFalse(safeSymlink("bin/node", "/system/bin/sh"))
    }

    @Test fun providerAndMcpConfigurationDoesNotPersistSecrets() {
        val p = Provider.Bailian
        val config = engineConfig(ProviderConfig(p, p.defaultApi, p.base, p.defaultModel, "not-a-real-key"), 32145)
        assertTrue(config.contains("openai-completions"))
        assertTrue(config.contains(p.base))
        assertTrue(config.contains("127.0.0.1:32145"))
        assertFalse(config.contains("not-a-real-key"))
    }

    /** The route the engine is given for one provider; the YAML expressions are put back into JSON for reading. */
    private fun route(p: Provider, api: Api = p.defaultApi, model: String = p.defaultModel.ifBlank { "test-model" },
        base: String = p.base.ifBlank { "https://gateway.example.test/v1" }): Pair<String, JSONObject> {
        val config = engineConfig(ProviderConfig(p, api, base, model, "not-a-real-key"), 32145)
        val rows = JSONArray(config.replace(Regex("!!js '[^']*'"), "\"expression\""))
        val row = (0 until rows.length()).map(rows::getJSONObject).single { it.optString("id") == "llm-pi-ai" }
        return config to row.getJSONObject("config").getJSONObject("providers").getJSONObject("filin")
    }

    @Test fun everyPresetIsWrittenAsARouteTheEngineCanStart() {
        val apis = mapOf(Api.Chat to "openai-completions", Api.Responses to "openai-responses", Api.Messages to "anthropic-messages")
        for (p in Provider.entries) {
            val base = p.base.ifBlank { "https://gateway.example.test/v1" }
            val (config, route) = route(p)
            val endpoint = ProviderConfig(p, p.defaultApi, base, "test-model", "not-a-real-key").endpoint().toString()
            assertEquals(p.name, apis.getValue(p.defaultApi), route.getString("api"))
            assertEquals(p.name, addressForTheEngine(endpoint, p.defaultApi), route.getString("baseURL"))
            assertEquals("FILIN_MODEL_KEY", route.getString("apiKeyEnv"))
            val model = route.getJSONArray("models").getJSONObject(0)
            assertEquals(p.defaultModel.ifBlank { "test-model" }, model.getString("id"))
            assertFalse("$p wrote the key into the engine's configuration", config.contains("not-a-real-key"))
        }
        // the presets that are not a vendor's own address say nothing about how to think: the client's own defaults apply
        for (p in listOf(Provider.OpenAI, Provider.Claude, Provider.Go)) {
            val (_, route) = route(p)
            assertFalse(route.has("reasoning"))
            assertFalse(route.getJSONArray("models").getJSONObject(0).has("reasoningEfforts"))
        }
    }

    /** The address the engine's client is given for one that ends in the API's own path. */
    private fun addressForTheEngine(endpoint: String, api: Api): String = endpoint.removeSuffix("/${api.route}")
        .let { if (api == Api.Messages) it.removeSuffix("/v1") else it }

    @Test fun anthropicDoorsAreGivenTheAddressWithoutItsVersion() {
        // Anthropic's client adds /v1/messages itself, to whatever address it is given
        assertEquals("https://api.anthropic.com", route(Provider.Claude).second.getString("baseURL"))
        val claude = ProviderConfig(Provider.Claude, Api.Messages, Provider.Claude.base, "claude-sonnet-4-5", "key")
        assertEquals("https://api.anthropic.com/v1/messages", claude.endpoint().toString())
        // an address that does not end in the version is given one by the request, and not two by the client
        for (base in listOf("https://gateway.example.test/anthropic", "https://gateway.example.test/anthropic/", "https://gateway.example.test/anthropic/v1")) {
            val endpoint = ProviderConfig(Provider.Custom, Api.Messages, base, "any-model", "key").endpoint().toString()
            assertEquals(base, "https://gateway.example.test/anthropic/v1/messages", endpoint)
            assertEquals(base, "https://gateway.example.test/anthropic", addressForTheEngine(endpoint, Api.Messages))
        }
        // and one in the standard OpenAI format keeps the version it was given
        assertEquals("https://gateway.example.test/v1/responses",
            ProviderConfig(Provider.Custom, Api.Responses, "https://gateway.example.test/v1", "any-model", "key").endpoint().toString())
    }

    @Test fun modelsChosenByThePersonCarryLimitsEveryModelOfTheVendorAccepts() {
        // Told nothing, the engine's client asks for 128,000 output tokens: more than Claude 4.5,
        // GPT-4o or the smaller Go models take. These are the least among each vendor's models of
        // today, as the engine's own catalog lists them.
        fun limits(p: Provider, api: Api = p.defaultApi): JSONObject = route(p, api).second.getJSONArray("models").getJSONObject(0)
        assertEquals(16384, limits(Provider.OpenAI).getInt("maxTokens"))
        assertEquals(64000, limits(Provider.Claude).getInt("maxTokens"))
        assertEquals(64000, limits(Provider.Go).getInt("maxTokens"))
        assertEquals(8192, limits(Provider.Custom).getInt("maxTokens"))
        assertEquals(128000, limits(Provider.OpenAI).getInt("contextWindow"))
        assertEquals(200000, limits(Provider.Claude).getInt("contextWindow"))
        assertEquals(256000, limits(Provider.Go).getInt("contextWindow"))
        assertEquals(128000, limits(Provider.Custom).getInt("contextWindow"))

        // Go is told as the engine's own Go models are: the older name of the limit, no store, a plain system role
        val go = route(Provider.Go).second
        assertEquals("https://opencode.ai/inference/go/openai/v1", go.getString("baseURL"))
        assertEquals(JSONObject().put("supportsStore", false).put("supportsDeveloperRole", false).put("maxTokensField", "max_tokens").toString(),
            limits(Provider.Go).getJSONObject("compat").toString())
        // and every request names the conversation, which Go asks for to keep it on one route
        val headers = go.getJSONObject("headers")
        UUID.fromString(headers.getString("x-opencode-session"))
        assertEquals(listOf("x-opencode-session"), headers.keys().asSequence().toList())

        // the same through Go's Anthropic door, with the key as a bearer rather than in Anthropic's own header
        val (config, goMessages) = route(Provider.Go, Api.Messages)
        assertEquals("https://opencode.ai/inference/go/anthropic", goMessages.getString("baseURL"))
        assertEquals("anthropic-messages", goMessages.getString("api"))
        val door = goMessages.getJSONObject("headers")
        UUID.fromString(door.getString("x-opencode-session"))
        assertEquals(setOf("x-opencode-session", "Authorization"), door.keys().asSequence().toSet())
        assertTrue(config.contains("process.env.FILIN_MODEL_KEY"))

        // the standard OpenAI format names the limit as every such service knows it, and sends no store
        assertEquals(JSONObject().put("supportsStore", false).put("supportsDeveloperRole", false).put("maxTokensField", "max_tokens").toString(),
            limits(Provider.Custom).getJSONObject("compat").toString())
        // Responses has no such switch, and refuses one that belongs to another protocol: there the limit is left to the service
        assertEquals(JSONObject().put("supportsMaxOutputTokens", false).toString(), limits(Provider.Custom, Api.Responses).getJSONObject("compat").toString())
        assertFalse(limits(Provider.Custom, Api.Messages).has("compat"))
    }

    @Test fun chineseVendorsAreToldHowToThinkAndHowToAddressThem() {
        val (_, bailian) = route(Provider.Bailian)
        assertEquals("off", bailian.getString("reasoning"))
        val qwen = bailian.getJSONArray("models").getJSONObject(0)
        assertEquals(4096, qwen.getInt("maxTokens"))
        // "off" is left open, as the engine requires, and one level beyond it is named
        assertTrue(qwen.getJSONObject("reasoningEfforts").isNull("off"))
        assertEquals("high", qwen.getJSONObject("reasoningEfforts").getString("high"))
        assertEquals("qwen", qwen.getJSONObject("compat").getString("thinkingFormat"))
        assertEquals("max_tokens", qwen.getJSONObject("compat").getString("maxTokensField"))

        val (_, zhipu) = route(Provider.Zhipu)
        assertEquals("low", zhipu.getString("reasoning"))
        val glm = zhipu.getJSONArray("models").getJSONObject(0)
        assertEquals(Provider.Zhipu.defaultModel, glm.getString("id"))
        assertEquals(JSONObject().put("off", JSONObject.NULL).put("low", "low").put("high", "high").put("max", "max").toString(),
            glm.getJSONObject("reasoningEfforts").toString())
        assertEquals("zai", glm.getJSONObject("compat").getString("thinkingFormat"))
        assertTrue(glm.getJSONObject("compat").getBoolean("supportsReasoningEffort"))
        assertFalse(glm.getJSONObject("compat").getBoolean("supportsStore"))

        val (_, ark) = route(Provider.Ark)
        assertEquals("low", ark.getString("reasoning"))
        val doubao = ark.getJSONArray("models").getJSONObject(0)
        assertEquals(Provider.Ark.defaultModel, doubao.getString("id"))
        assertEquals(glm.getJSONObject("reasoningEfforts").toString(), doubao.getJSONObject("reasoningEfforts").toString())
        assertTrue(doubao.getJSONObject("compat").getBoolean("supportsReasoningEffort"))
        assertFalse(doubao.getJSONObject("compat").getBoolean("supportsStore"))
        assertFalse(doubao.getJSONObject("compat").getBoolean("supportsDeveloperRole"))
    }

    @Test fun fixedPresetsRefuseAnotherAddressOrProtocol() {
        for (p in listOf(Provider.Bailian, Provider.Zhipu, Provider.Ark)) {
            val own = ProviderConfig(p, Api.Chat, p.base, p.defaultModel, "key")
            assertEquals("${p.base}/chat/completions", own.endpoint().toString())
            assertThrows(IllegalArgumentException::class.java) { own.copy(base = "https://example.test/v1").endpoint() }
            assertThrows(IllegalArgumentException::class.java) { own.copy(base = "${p.base}/").copy(api = Api.Responses).endpoint() }
        }
        // the standard format takes any address, so a vendor's other region is still one field away
        assertEquals("https://gateway.example.test/v1/chat/completions",
            ProviderConfig(Provider.Custom, Api.Chat, "https://gateway.example.test/v1", "any-model", "key").endpoint().toString())
        assertEquals("https://gateway.example.test/v1/responses",
            ProviderConfig(Provider.Custom, Api.Responses, "https://gateway.example.test/v1", "any-model", "key").endpoint().toString())
    }

    @Test fun everyRouteIsLaidDownForGivingItToTheEngineByHand() {
        // The patches as DshRuntime.spawn writes them, for starting the engine from a shell with
        // `dsh web --patch <file>` to see which providers it takes; build/ is Gradle's own place.
        val dir = File(System.getProperty("filin.routes") ?: "build/filin-routes").apply { mkdirs() }
        dir.listFiles()?.filter { it.extension == "yml" }?.forEach { it.delete() }
        for (p in Provider.entries) {
            val config = engineConfig(ProviderConfig(p, p.defaultApi, p.base.ifBlank { "https://gateway.example.test/v1" },
                p.defaultModel.ifBlank { "test-model" }, "not-a-real-key"), 8765)
            // the keys stay out of what is written; the engine reads them from its environment
            assertFalse(config.contains("not-a-real-key"))
            assertTrue(config.contains("!!js"))
            dir.resolve("${p.name.lowercase()}.yml").writeText(config)
        }
        // and the other doors a person may choose for Go, the standard format and OpenAI
        val others = listOf(Provider.Go to Api.Messages, Provider.Custom to Api.Responses, Provider.Custom to Api.Messages, Provider.OpenAI to Api.Chat)
        for ((p, api) in others) {
            val config = engineConfig(ProviderConfig(p, api, p.base.ifBlank { "https://gateway.example.test/v1" },
                p.defaultModel.ifBlank { "test-model" }, "not-a-real-key"), 8765)
            assertFalse(config.contains("not-a-real-key"))
            dir.resolve("${p.name.lowercase()}-${api.name.lowercase()}.yml").writeText(config)
        }
        assertEquals(Provider.entries.size + others.size, dir.listFiles()!!.count { it.extension == "yml" })
    }

    @Test fun theTracersWorkingTimeIsReadFromTheProcessRecord() {
        // a stat line: pid (name) state ppid pgrp session tty tpgid flags minflt cminflt majflt cmajflt utime stime ...
        assertEquals(448L + 323L, tracerTicks("1234 (libproot.so) S 1 1234 1234 0 -1 4194560 510 0 0 0 448 323 0 0 20 0 1 0 9012 0"))
        // the name may hold spaces and brackets of its own
        assertEquals(0L, tracerTicks("7 (a name (with) brackets) R 0 0 0 0 0 0 0 0 0 0 0 0 0 0"))
        // a line that is not one is an error, which the caller reads as "cannot be seen"
        assertThrows(IndexOutOfBoundsException::class.java) { tracerTicks("") }
    }

    @Test fun neverMistakesAnotherTurnForOurCompletion() {
        val events = JSONArray("""[
          {"event":{"type":"user/message","data":{"source":{"kind":"user","rpcId":"old"}}}},
          {"event":{"type":"turn/end","data":{"reason":{"kind":"completed"}}}},
          {"event":{"type":"user/message","data":{"source":{"kind":"user","rpcId":"ours"}}}},
          {"event":{"type":"assistant/message","data":{"message":{"content":[{"type":"text","text":"已列出项目"}]}}}},
          {"event":{"type":"turn/end","data":{"reason":{"kind":"completed"}}}}
        ]""")
        assertNull(dshTurn(events, "absent"))
        assertEquals(DshTurnResult("completed", "已列出项目"), dshTurn(events, "ours"))
    }

    @Test fun aRefusalIsShownAsTheServiceWordedItWithoutTheKey() {
        val events = JSONArray("""[
          {"event":{"type":"user/message","data":{"source":{"kind":"user","rpcId":"ours"}}}},
          {"event":{"type":"turn/end","data":{"reason":{"kind":"error","error":{"message":"401 Incorrect API key provided: sk-live-123.\n{\"error\":{\"type\":\"invalid_request_error\"}}", "code": "TRANSPORT"}}}}}
        ]""")
        val reply = dshTurn(events, "ours")!!
        assertEquals("TRANSPORT", reply.code)
        assertEquals("401 Incorrect API key provided: sk-live-123. {\"error\":{\"type\":\"invalid_request_error\"}}", reply.error)
        // the code is what there was to go by before; the service's own words now follow it, with the key left out
        assertEquals("DSH 任务未完成（TRANSPORT）。401 Incorrect API key provided: …. {\"error\":{\"type\":\"invalid_request_error\"}}",
            failureDetail(reply, "sk-live-123"))
        // a long answer is cut, so that it does not fill the card
        assertEquals("DSH 任务未完成（TRANSPORT）。" + "x".repeat(240), failureDetail(reply.copy(error = "x".repeat(600)), "k"))
        // and nothing is claimed that the engine did not say
        assertEquals("DSH 任务未完成（error）。", failureDetail(reply.copy(code = null, error = null), "k"))
        // a message comes on one line, and no further than it is needed
        assertEquals("a b  c", oneLine("a\nb\t c"))
        assertEquals(600, oneLine("x".repeat(1000)).length)
    }
}
