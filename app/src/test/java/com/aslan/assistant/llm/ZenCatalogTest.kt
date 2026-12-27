package com.aslan.assistant.llm

import org.junit.Assert.*
import org.junit.Test

class ZenCatalogTest {
    private val provider = OpenAiCompatibleProvider(
        "OpenCode", ProviderType.OPENCODE_ZEN.defaultBaseUrl, "test", { null }
    )

    @Test fun checksBothPricesAndCompatibleApi() {
        val models = provider.parseModelsJson("""
            {"data":[
                {"id":"new","cost":{"text":{"input":{"price":0},"output":{"price":0}}}},
                {"id":"paid-free","cost":{"text":{"input":{"price":0},"output":{"price":1}}}},
                {"id":"other","recommended_api":"responses"},
                {"id":"dual","recommended_api":"responses","api":{"chat-completions":{}}}
            ]}
        """).associateBy { it.id }
        assertTrue(models.getValue("new").isFreeTier)
        assertFalse(models.getValue("paid-free").isFreeTier)
        assertFalse("other" in models)
        assertTrue("dual" in models)
    }

    @Test fun explicitInputTypesOverrideNameGuesses() {
        val result = provider.parseModelsJson("""
            [{"id":"vision-test","modalities":{"input":["text"]}},
             {"id":"new","modalities":{"input":["text","image"]}}]
        """).associateBy { it.id }
        assertFalse(result.getValue("vision-test").supportsVision)
        assertTrue(result.getValue("new").supportsVision)
    }
}
