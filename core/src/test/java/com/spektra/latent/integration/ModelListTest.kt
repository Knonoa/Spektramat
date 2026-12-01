package com.spektra.latent.integration

import com.spektra.latent.agent.Api
import com.spektra.latent.agent.Provider
import com.spektra.latent.agent.ProviderConfig
import org.junit.Assert.*
import org.junit.Test

class ModelListTest {
    @Test fun aListIsReadAsTheThreeProtocolsWriteIt() {
        // OpenAI's shape, which the others follow; the entries that only embed or decide are left out
        val go = """{"object":"list","data":[
            {"id":"deepseek-v4.1-flash","object":"model","type":"chat"},
            {"id":"jev-1.14","type":"decision"},
            {"id":"hy4-flash-free","type":"chat","name":"Hy4 flash Free"},
            {"id":"text-embedding-3-small","type":"embedding"},
            {"id":" hy4-flash-free "},
            {"id":""},
            "not an object"]}"""
        assertEquals(listOf("deepseek-v4.1-flash", "hy4-flash-free"), parseModels(go))
        // a list that says nothing of types, as Anthropic's and most gateways': every entry is taken
        assertEquals(listOf("claude-sonnet-4-5", "claude-haiku-4-5"),
            parseModels("""{"data":[{"id":"claude-sonnet-4-5","display_name":"Claude Sonnet 4.5"},{"type":"model","id":"claude-haiku-4-5"}],"has_more":false}"""))
        assertTrue(parseModels("""{"object":"list","data":[]}""").isEmpty())
        assertTrue(parseModels("""{"error":{"message":"nothing here"}}""").isEmpty())
    }

    @Test fun theListIsAskedForBesideTheModelsOwnEndpoint() {
        fun at(p: Provider, api: Api, base: String = p.base.ifBlank { "https://gateway.example.test/v1" }) =
            ProviderConfig(p, api, base, "m", "key").modelsEndpoint()
        assertEquals("https://api.openai.com/v1/models", at(Provider.OpenAI, Api.Responses))
        assertEquals("https://api.openai.com/v1/models", at(Provider.OpenAI, Api.Chat))
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1/models", at(Provider.Bailian, Api.Chat))
        assertEquals("https://open.bigmodel.cn/api/paas/v4/models", at(Provider.Zhipu, Api.Chat))
        assertEquals("https://ark.cn-beijing.volces.com/api/v3/models", at(Provider.Ark, Api.Chat))
        assertEquals("https://api.anthropic.com/v1/models", at(Provider.Claude, Api.Messages))
        assertEquals("https://gateway.example.test/v1/models", at(Provider.Custom, Api.Messages))
        assertEquals("https://gateway.example.test/anthropic/v1/models", at(Provider.Custom, Api.Messages, "https://gateway.example.test/anthropic"))
        assertEquals("https://opencode.ai/inference/go/openai/v1/models", at(Provider.Go, Api.Chat))
        assertEquals("https://opencode.ai/inference/go/anthropic/v1/models", at(Provider.Go, Api.Messages))
    }

    @Test fun aRefusalSaysWhatToDo() {
        assertTrue(refusal(401).contains("密钥"))
        assertTrue(refusal(404).contains("手动填写"))
        assertTrue(refusal(500).contains("500"))
    }
}
