package com.aslan.assistant.agent
import org.junit.Assert.*
import org.junit.Test

class ActionEvidenceTest {
    @Test fun TurkishSpeechRouting() {
        assertTrue(CommandIntent.screenQuery("Şu an ekranda ne görüyorsun?"))
        assertTrue(CommandIntent.isAction("Ekranımda ne yazıyor?"))
        assertTrue(CommandIntent.isAction("Buradan çık"))
        assertTrue(CommandIntent.isAction("Bu alana merhaba yaz"))
        assertFalse(CommandIntent.isAction("Ekrana nasıl yazı yazılır?"))
    }
    @Test fun failedWriteOverridesEarlierLaunch() {
        val evidence = ActionEvidence()
        assertNull(evidence.last)
        evidence.screen("open_app", true, true, "Paycell ön planda.")
        evidence.screen("type", false, true, "Metin doğrulanamadı.")
        assertEquals("Metin doğrulanamadı.", evidence.last)
        assertFalse(evidence.canLearn)
    }
    @Test fun acceptedClickIsNotDelivery() {
        for (changed in listOf(true,false)) {
            val evidence = ActionEvidence()
            evidence.screen("click", true, changed, "Gönderildi")
            assertNotEquals("Gönderildi", evidence.last)
            assertFalse(evidence.canLearn)
        }
    }
}
