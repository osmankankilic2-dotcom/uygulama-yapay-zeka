package com.aslan.assistant.llm

import org.junit.Assert.*
import org.junit.Test
import com.aslan.assistant.agent.WebResearchEngine

class CredentialFlowTest {
    @Test fun providerHeadersAreDistinctAndKeysStayOutOfUrls() {
        fun request(type: ProviderType) = okhttp3.Request.Builder()
            .url(type.defaultBaseUrl + "/models")
            .withModelKey(type, "Bearer example-token")
            .build()
        val gemini = request(ProviderType.GEMINI)
        val router = request(ProviderType.OPENROUTER)
        assertEquals("example-token", gemini.header("x-goog-api-key"))
        assertNull(gemini.header("Authorization"))
        assertNull(router.header("x-goog-api-key"))
        assertEquals("Bearer example-token", router.header("Authorization"))
        assertFalse(listOf(gemini, router).any { it.url.toString().contains("example-token") })
    }

    @Test fun chatCatalogOmitsStreamingOnlyModels() {
        val data = """{"models":[{"name":"models/live","supportedGenerationMethods":["bidiGenerateContent"]},
            {"name":"models/text","supportedGenerationMethods":["generateContent"]}]}"""
        assertEquals(2, GeminiProvider.parseGeminiModelsJson(data).size)
        assertEquals("text", GeminiProvider.parseGeminiModelsJson(data, requireGenerateContent=true).single().id)
    }
    @Test fun handlesCopiedHeader() {
        assertEquals("example", cleanProviderKey("Authorization: Bearer example"))
        assertEquals("example", cleanProviderKey("x-goog-api-key: example"))
        assertEquals("example", cleanProviderKey("  'example'  "))
        assertNull(cleanProviderKey("foo\nbar"))
    }

    @Test fun routerAccountIsSeparateFromPublicCatalog() {
        val base = ProviderType.OPENROUTER.defaultBaseUrl
        assertEquals("$base/models/user", catalogAddress(base, "example"))
        assertEquals("$base/models", catalogAddress(base, null))
        assertEquals("https://example.org/v1/models", catalogAddress("https://example.org/v1/chat/completions", "example"))
    }

    @Test fun simpleQuestionsAvoidWeb() {
        assertFalse(WebResearchEngine.looksLikeResearchQuery("Elektrik nedir?"))
        assertTrue(WebResearchEngine.looksLikeResearchQuery("Bugün hava durumu"))
    }
}
