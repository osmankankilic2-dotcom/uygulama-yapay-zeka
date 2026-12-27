package com.aslan.assistant.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderCatalogTest {
    @Test
    fun allExpectedProvidersHaveDistinctKeySlotsAndDefaults() {
        val types = ProviderType.entries
        assertTrue(types.size >= 14)

        val slots = types.mapNotNull { it.keySlot }
        assertEquals(slots.size, slots.distinct().size)

        assertNull(ProviderType.DEFAULT_ENDPOINTS.keySlot)
        assertNull(ProviderType.FAKE_LOCAL_TEST.keySlot)
        assertNotNull(ProviderType.GEMINI.keySlot)
        assertNotNull(ProviderType.OPENAI.keySlot)
        assertNotNull(ProviderType.ANTHROPIC.keySlot)
        assertNotNull(ProviderType.GROQ.keySlot)
        assertNotNull(ProviderType.OPENROUTER.keySlot)
        assertNotNull(ProviderType.XAI.keySlot)
        assertNotNull(ProviderType.MISTRAL.keySlot)
        assertNotNull(ProviderType.DEEPSEEK.keySlot)
        assertNotNull(ProviderType.CUSTOM_ENDPOINT.keySlot)
    }

    @Test
    fun perProviderSelectedModelOverridesDefault() {
        val settings = LlmSettings(
            selectedModels = mapOf(ProviderType.GROQ.name to "llama-3.1-8b-instant")
        )
        assertEquals("llama-3.1-8b-instant", settings.modelFor(ProviderType.GROQ))
        assertEquals(ProviderType.GEMINI.defaultModel, settings.modelFor(ProviderType.GEMINI))
    }

    @Test
    fun openAiModelParserHandlesNullFieldsFreeModelsAudioAndBareArrays() {
        val provider = OpenAiCompatibleProvider(
            providerName = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            model = "test",
            apiKeyProvider = { null }
        )
        val openRouterJson = """
            {
              "data": [
                {"id": "z-ai/model-pro", "name": "Z Pro", "pricing": null, "input_modalities": null, "architecture": {"input_modalities": ["text", "image"]}},
                {"id": "groq/whisper-large-v3", "name": "Whisper v3", "pricing": {"prompt": "0"}, "architecture": {"input_modalities": ["audio"]}},
                {"id": "meta-llama/llama-3.3-70b:free", "name": "Llama Free", "pricing": {"prompt": "0.0"}}
              ]
            }
        """.trimIndent()
        val parsed = provider.parseModelsJson(openRouterJson)
        assertEquals(3, parsed.size)
        // Newest-first generation ranking (v3.3 > v3 > unversioned)
        assertEquals("meta-llama/llama-3.3-70b:free", parsed[0].id)
        assertTrue(parsed[0].isFreeTier)
        assertEquals("groq/whisper-large-v3", parsed[1].id)
        assertTrue(parsed[1].supportsAudioInput)
        assertTrue(parsed[1].isFreeTier)
        assertEquals("z-ai/model-pro", parsed[2].id)
        assertTrue(parsed[2].supportsVision)

        val pollinationsArray = """
            [
              {"name": "openai-fast", "tier": "anonymous", "aliases": ["openai", "gpt-oss"], "input_modalities": ["text", "image"]},
              {"name": "openai-audio", "tier": "anonymous", "input_modalities": ["text", "audio"]}
            ]
        """.trimIndent()
        val pollParsed = provider.parseModelsJson(pollinationsArray)
        assertEquals(4, pollParsed.size)
        assertTrue(pollParsed.any { it.id == "openai-fast" && it.isFreeTier })
        assertTrue(pollParsed.any { it.id == "openai" && it.isFreeTier })
        assertTrue(pollParsed.any { it.id == "gpt-oss" && it.isFreeTier })
        assertTrue(pollParsed.any { it.id == "openai-audio" && it.supportsAudioInput })
    }

    @Test
    fun geminiParserSkipsThoughtPartsAndParsesAudioModels() {
        val thinkingResponse = """
            {
              "candidates": [{
                "content": {
                  "parts": [
                    {"thought": true, "text": "Hmm let me analyze the screen carefully..."},
                    {"text": "{\"thought\":\"Ayarları aç\",\"action\":\"open_app\",\"app\":\"Ayarlar\"}"}
                  ]
                }
              }]
            }
        """.trimIndent()
        val extracted = GeminiProvider.extractGeminiAnswerText(thinkingResponse)
        assertEquals("""{"thought":"Ayarları aç","action":"open_app","app":"Ayarlar"}""", extracted)

        val modelsJson = """
            {
              "models": [
                {"name": "models/text-embedding-004", "displayName": "Embed", "supportedGenerationMethods": ["embedContent"]},
                {"name": "models/gemini-2.5-flash", "displayName": "Gemini 2.5 Flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.0-flash", "displayName": "Gemini 2.0 Flash", "supportedGenerationMethods": null}
              ]
            }
        """.trimIndent()
        val geminiModels = GeminiProvider.parseGeminiModelsJson(modelsJson)
        assertEquals(2, geminiModels.size)
        // Newest-first: 2.5 Flash comes BEFORE 2.0 Flash!
        assertEquals("gemini-2.5-flash", geminiModels[0].id)
        assertEquals("gemini-2.0-flash", geminiModels[1].id)
        assertTrue(geminiModels[0].supportsAudioInput)
        assertTrue(geminiModels[0].isFreeTier)
    }
}

