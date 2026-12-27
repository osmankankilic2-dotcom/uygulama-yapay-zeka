package com.aslan.assistant.llm

import com.aslan.assistant.ui.is35BModel
import org.junit.Assert.*
import org.junit.Test

class LocalModelsTest {
    @Test fun localOllamaIsIsolated() {
        val local = ProviderType.OLLAMA_LOCAL
        assertNull(local.keySlot)
        assertEquals("http://127.0.0.1:11434/v1", LlmSettings().baseUrlFor(local))
        assertEquals("huihui_ai/qwen3.5-abliterated:35b", LlmSettings().modelFor(local))
    }
    @Test fun sizeFilter() {
        assertTrue(is35BModel("qwen3.5-35b-a3b", ""))
        assertTrue(is35BModel("x", "Model 35 B"))
        assertFalse(is35BModel("qwen3-235b", ""))
        assertFalse(is35BModel("1.35b", ""))
    }

    @Test fun nestedModelIdsAndPricing() {
        val models = OpenCodeServerProvider.parseOpenCodeProvidersJson("""
            {"providers":[{"id":"openrouter","models":{
            "vendor/model-35b":{"cost":{"input":0,"output":1}},
            "other":{"cost":{"input":0,"output":0}}
            }}]}
        """).associateBy { it.id }
        assertFalse(models.getValue("openrouter/vendor/model-35b").isFreeTier)
        assertTrue(models.getValue("openrouter/other").isFreeTier)
    }
}
