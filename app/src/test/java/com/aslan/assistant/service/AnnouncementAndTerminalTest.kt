package com.aslan.assistant.service

import org.junit.Assert.*
import org.junit.Test
import com.aslan.assistant.trigger.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

class AnnouncementAndTerminalTest {
    @Test fun ringAnnouncesOncePerCall() {
        val state = RingTransitions()
        assertFalse(state.shouldSpeak(false))
        assertTrue(state.shouldSpeak(true))
        assertFalse(state.shouldSpeak(true))
        assertFalse(state.shouldSpeak(false))
        assertTrue(state.shouldSpeak(true))
    }

    @Test fun settingsUpgradePreservesExistingPhrase() {
        val old = Json.decodeFromString<TriggerSettings>("""{"chargeSpeech":true,"plugPhrase":"Merhaba"}""")
        assertEquals("Merhaba", old.plugPhrase)
        assertEquals("", old.plugClip.file)
        assertFalse(old.announceCalls)
        val new = old.copy(plugClip = ChargeClip("audio123.clip", "Merhaba.wav"), callVoice = EventVoice("engine", "voice"))
        assertEquals(new, Json.decodeFromString<TriggerSettings>(Json.encodeToString(new)))
        assertTrue(new.notificationVoice.engine.isBlank())
        assertTrue(new.unplugClip.file.isBlank())
    }

    @Test fun bridgeReportsActualExitAndErrors() {
        assertEquals(0 to "ok", termuxOutput(0, null, null, "ok", ""))
        assertEquals(0 to "ok", termuxOutput(0, -1, null, "ok", ""))
        assertNotEquals(0, termuxOutput(0, 0, "cancelled", "", "").first)
        assertEquals(2 to "error", termuxOutput(2, -1, null, null, "error"))
        assertEquals(9 to "failed", termuxOutput(0, 9, "failed", "", ""))
        assertEquals(-1, termuxOutput(null, null, null, null, null).first)
    }

    @Test fun reportsEnvironmentCommandExitAndOutput() {
        val report = TerminalRunResult(false, 7, "hata", TerminalExecutionTarget.TERMUX, 23).report("pwd")
        listOf("Termux", "pwd", "7", "hata").forEach { assertTrue(report.contains(it)) }
    }
}
