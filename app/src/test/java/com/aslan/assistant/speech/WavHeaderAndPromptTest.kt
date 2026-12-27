package com.aslan.assistant.speech

import com.aslan.assistant.llm.DefaultSystemPrompt
import com.aslan.assistant.llm.FakeLocalTestProvider
import com.aslan.assistant.llm.LlmMessage
import com.aslan.assistant.llm.LlmRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WavHeaderAndPromptTest {
    @Test
    fun wavHeaderMatches16KhzMonoPcmSpec() {
        val pcm = ByteArray(3200)
        val wav = GeminiAudioRecorder.wrapPcmAsWav(pcm, sampleRate = 16_000, channels = 1, bitsPerSample = 16)
        assertEquals(44 + 3200, wav.size)
        assertEquals("RIFF", String(wav.copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("WAVE", String(wav.copyOfRange(8, 12), Charsets.US_ASCII))
        assertEquals("data", String(wav.copyOfRange(36, 40), Charsets.US_ASCII))
    }

    @Test
    fun verbatimPromptAndFakeProviderEndToEndStepWork() = runBlocking {
        assertTrue(DefaultSystemPrompt.VERBATIM_PROMPT.startsWith("You are Aslan, an agent"))
        assertTrue(DefaultSystemPrompt.VERBATIM_PROMPT.contains("""{"thought":"Goal reached","action":"finish","message":"Wi-Fi açıldı."}"""))

        val fake = FakeLocalTestProvider()
        val r1 = fake.complete(
            LlmRequest(
                systemPrompt = DefaultSystemPrompt.VERBATIM_PROMPT,
                messages = listOf(LlmMessage("user", "USER_GOAL: Ayarları aç\nAPP: com.launcher\nSCREEN:\n1 | View\nRECENT_STEPS:\n(none)"))
            )
        )
        assertTrue(r1.content.contains("open_app"))

        val r2 = fake.complete(
            LlmRequest(
                systemPrompt = DefaultSystemPrompt.VERBATIM_PROMPT,
                messages = listOf(LlmMessage("user", "USER_GOAL: Ayarları aç\nAPP: com.android.settings\nSCREEN:\n1 | View\nRECENT_STEPS:\n#1 open_app"))
            )
        )
        assertTrue(r2.content.contains("finish"))
    }
}
