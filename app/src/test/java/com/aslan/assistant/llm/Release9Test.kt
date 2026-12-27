package com.aslan.assistant.llm

import com.aslan.assistant.agent.JsonActionParser
import com.aslan.assistant.agent.ActionParseResult
import com.aslan.assistant.agent.TerminalAgent
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class Release9Test {
    @Test fun v2ModelsAreProviderScoped() {
        val data = Json.parseToJsonElement("""{"data":[
            {"id":"one","providerID":"opencode","type":"chat","enabled":true,"cost":[{"input":0,"output":0}],"capabilities":{"input":["text","image"]}},
            {"id":"hidden","providerID":"opencode","enabled":false},
            {"id":"speech","providerID":"opencode","type":"speech"},
            {"id":"two","providerID":"abc","cost":[{"input":0,"output":1}]}
        ]}""").jsonObject
        val models = OpenCodeV2.parseModels(data)
        assertEquals(listOf("opencode/one","abc/two"),models.map { it.id })
        assertTrue(models.first().isFreeTier && models.first().supportsVision)
        assertFalse(models.last().isFreeTier)
        assertTrue(OpenCodeV2.parseModels(Json.parseToJsonElement("""{"data":[]}""").jsonObject).isEmpty())
    }

    @Test fun v2OnlyTakesFinishedText() {
        fun read(raw:String) = OpenCodeV2.completedText(Json.parseToJsonElement(raw).jsonArray)
        assertNull(read("""[{"type":"user"}]"""))
        assertEquals("Merhaba",read("""[{"type":"idle","outcome":"succeeded"},{"type":"assistant","content":[{"type":"reasoning","text":"internal"},{"type":"text","text":"Merhaba"}]}]"""))
        val failure = runCatching { read("""[{"type":"idle","error":{"type":"provider.free-limit","status":429}}]""") }.exceptionOrNull()
        assertEquals(429,(failure as LlmHttpException).statusCode)
    }

    @Test fun changingAgentPreservesOtherModels() {
        val initial = LlmSettings(activeProvider=ProviderType.GEMINI, selectedModels=mapOf("GEMINI" to "user-choice"))
        val pick = JobModel(ProviderType.OPENCODE_UBUNTU,"opencode/model")
        val next = initial.assignOpenCode(pick,setOf(ModelJob.AGENT))
        assertEquals(pick.provider,next.forJob(ModelJob.AGENT).activeProvider)
        assertEquals("user-choice",next.choice(ModelJob.CHAT).model)
        assertEquals("user-choice",next.choice(ModelJob.VISION).model)
    }

    @Test fun reasoningNeverTurnsIntoShellInput() {
        val provider = OpenAiCompatibleProvider("test","https://example.org/v1","one",{null})
        assertNull(provider.extractOpenAiMessageText(Json.parseToJsonElement("""{"reasoning_content":"pwd"}""").jsonObject))
        assertNull(GeminiProvider.extractGeminiAnswerText("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"ls"}]}}]}"""))
        assertEquals("Tamam",visibleReply("<think>plan</think>Tamam"))
        assertEquals("",visibleReply("<analysis>pwd"))
        assertFalse(TerminalAgent.validModelCommand("ls\\nşimdi".replace("\\n","\n")))
        assertFalse(TerminalAgent.validModelCommand("<think>pwd</think>"))
        assertTrue(JsonActionParser.parse("""<think>{"action":"run_terminal","text":"pwd"}</think>""") is ActionParseResult.Failure)
        assertTrue(JsonActionParser.parse("""{"action":"set_battery_alert","x":80,"direction":"high","text":"Hazır"}""") is ActionParseResult.Success)
    }

    @Test fun customEndpointsAndKeyFormats() {
        assertEquals("demo",cleanProviderKey("x-api-key: demo"))
        assertEquals("https://example.org/v1",validatedEndpoint("https://example.org/v1/chat/completions/"))
        assertEquals("https://example.org/v1/models",catalogAddress("https://example.org/v1/models",null))
        assertNull(validatedEndpoint("https://example.org/v1?key=demo"))
        assertNull(validatedEndpoint("http://example.org/v1"))
        assertEquals("http://127.0.0.1:8181/v1",validatedEndpoint("http://127.0.0.1:8181/v1"))
        val provider = OpenAiCompatibleProvider("test","https://example.org/v1","one",{null})
        val models = provider.parseModelsJson("""{"data":[{"type":"llm","id":"available"},{"id":"off","active":false}]}""")
        assertEquals("available",models.single().id)
    }
}
