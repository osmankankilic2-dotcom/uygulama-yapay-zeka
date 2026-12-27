package com.aslan.assistant.agent

import com.aslan.assistant.llm.*
import com.aslan.assistant.service.TerminalExecutionTarget
import com.aslan.assistant.service.TerminalRunResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TerminalAgentTest {
    private val local = TerminalExecutionTarget.EMBEDDED_SHELL
    private val ubuntu = TerminalExecutionTarget.UBUNTU

    private class Script(vararg replies: String) : LlmProvider {
        override val providerName = "Fake"
        private val responses = replies.iterator()
        val requests = mutableListOf<LlmRequest>()
        override suspend fun complete(request: LlmRequest): LlmResponse {
            requests.add(request)
            return LlmResponse(responses.next(), providerName, "test", 0)
        }
        override suspend fun fetchModels() = emptyList<ModelInfo>()
        override suspend fun testConnection(): EndpointTestResult = error("No network")
    }

    @Test fun packagesUseSelectedEnvironment() {
        for (text in listOf("Senin terminalde hangi paketler yüklü?", "Terminalinde kurulu paketleri listele", "Terminalde hangi paketler var")) {
            assertTrue(text, CommandIntent.isAction(text))
            val body = CommandIntent.terminalBody(text)
            assertEquals("packages", TerminalAgent.inspection(body, local))
            assertEquals(ubuntu, CommandIntent.selectedTarget(text, ubuntu))
            assertTrue(TerminalAgent.inspection(body, ubuntu)!!.startsWith("dpkg-query -W"))
        }
        assertEquals(TerminalExecutionTarget.TERMUX, CommandIntent.selectedTarget("Termux’ta pwd", ubuntu))
        assertEquals("pwd", TerminalAgent.inspection("hangi dizindeyim?", local))
        assertEquals("ls -la", TerminalAgent.inspection("dosyaları listele", local))
    }

    @Test fun shellOutputComesFromProcessWithoutModel() = runBlocking {
        val answer = TerminalAgent.run("test", local, "printf 'gerçek çıktı'", { error("No model") }, 20, { null }) {
            val proc = ProcessBuilder("/bin/sh", "-c", it).start()
            val output = proc.inputStream.bufferedReader().readText()
            val code = proc.waitFor()
            TerminalRunResult(code == 0, code, output, local, 1)
        }
        assertTrue(answer.endsWith("gerçek çıktı"))
        assertTrue(answer.contains("çıkış 0"))
    }

    @Test fun repairOnceThenNeverRepeatTool() = runBlocking {
        val cmd = """{"action":"run_terminal","text":"pwd","more":true}"""
        val model = Script("Merhaba ben Aslan",cmd,cmd)
        val executed = mutableListOf<String>()
        val answer = TerminalAgent.run("dizin", ubuntu, null, { model }, 20, { null }) {
            executed += it
            TerminalRunResult(true, 0, "/home/aslan", ubuntu, 1)
        }
        assertEquals(listOf("pwd"),executed)
        assertTrue(answer.contains("/home/aslan"))
        assertTrue(answer.contains("yeniden çalıştırılmadı"))
        assertTrue(model.requests.first().systemPrompt.contains("run_terminal"))
        assertTrue(model.requests.last().messages.last().content.contains("/home/aslan"))
    }

    @Test fun proseAndEmptyFinishAreNotSuccess() = runBlocking {
        val model = Script("İşlemi yaptım", """{"action":"finish"}""")
        val answer = TerminalAgent.run("bir şey yap", local, null, { model }, 20, { null }) { error("No command") }
        assertTrue(answer.contains("Hiçbir komut çalıştırılmadı"))
        assertEquals(2,model.requests.size)
    }

    @Test fun failureAndDenialStopChain() = runBlocking {
        val model = Script("""{"action":"run_terminal","text":"xyz","more":true}""")
        val answer = TerminalAgent.run("test", ubuntu, null,{ model },20,{ null }) {
            TerminalRunResult(false,127,"bulunamadı",ubuntu,1)
        }
        assertTrue(answer.contains("çıkış 127"))
        assertEquals(1,model.requests.size)
        val denied = TerminalAgent.run("test", local,"pwd",{ model },20,{ null }) { null }
        assertTrue(denied.contains("iptal"))
    }
}
