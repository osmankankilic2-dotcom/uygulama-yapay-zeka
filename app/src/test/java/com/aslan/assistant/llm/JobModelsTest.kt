package com.aslan.assistant.llm

import org.junit.Assert.*
import org.junit.Test

class JobModelsTest {
    @Test fun independentSelection() {
        val s = LlmSettings()
        assertEquals(ProviderType.APISFREE, s.forJob(ModelJob.CHAT).activeProvider)
        assertEquals("free-ai", s.choice(ModelJob.CHAT).model)
        assertEquals("kilo-auto/free", s.choice(ModelJob.AGENT).model)
        assertEquals(ProviderType.OVH, s.forJob(ModelJob.VISION).activeProvider)
        val custom = s.copy(jobModels = mapOf("AGENT" to JobModel(ProviderType.OVH, "second")))
        assertEquals("second", custom.forJob(ModelJob.AGENT).modelFor(ProviderType.OVH))
        assertEquals("Qwen3.5-9B", custom.forJob(ModelJob.VISION).modelFor(ProviderType.OVH))
    }

    @Test fun preservesExplicitProviderAndKeyPolicy() {
        for (s in listOf(LlmSettings(activeProvider=ProviderType.GEMINI),
            LlmSettings(useJobModels=false), LlmSettings(onlyUseOwnApiKey=true))) {
            for (job in ModelJob.entries) assertSame(s, s.forJob(job))
        }
    }

    @Test fun separateSpeechAndImageModels() {
        assertFalse(isOvhChat("whisper-large-v3"))
        assertFalse(isOvhChat("bge-m3"))
        assertTrue(isOvhChat("qwen3-vl-30b-a3b"))
        val p = ProviderType.OVH
        val model = OpenAiCompatibleProvider("OVH",p.defaultBaseUrl,p.defaultModel,{null})
            .parseModelsJson("""{"data":[{"id":"Qwen3.5-9B"}]}""").single()
        assertTrue(model.supportsVision)
    }

    @Test fun llm7SkipsPro() {
        val p = ProviderType.LLM7
        val entries = OpenAiCompatibleProvider("LLM7",p.defaultBaseUrl,p.defaultModel,{null})
            .parseModelsJson("""{"data":[{"id":"first","tier":"pro"},{"id":"second","tier":"turbo"}]}""")
        assertEquals("second",entries.single().id)
    }
}
