package com.aslan.assistant.agent

import com.aslan.assistant.service.TerminalExecutionTarget
import org.junit.Assert.*
import org.junit.Test

class CommandIntentTest {
    @Test fun questionsRemainConversation() {
        listOf("Merhaba", "Bana bir şiir yaz", "Telefon nasıl açılır?", "Arama nasıl yapılır",
            "Termux nedir", "Terminalde ls ne işe yarar?", "Bir kabuk komutu örneği yaz",
            "WhatsApp mesajı nasıl gönderilir", "Ali’yi ara mı dedin?").forEach {
            assertFalse(it, CommandIntent.isAction(it))
        }
    }

    @Test fun explicitRequestsUseTools() {
        listOf("Gmail’i aç", "Şarja takınca hazır söyle", "Bildirimleri oku", "Ali'yi ara",
            "WhatsApp Ayşe’ye geliyorum yaz", "SMS Ali: Yoldayım gönder", "Feneri aç",
            "Ekranda ne var?", "Ubuntu’da dosyaları listele", "Her gün saat 09:00 terminalde pwd çalıştır",
            "Termux'ta uname -a çalıştır", "Terminalde ls").forEach {
            assertTrue(it, CommandIntent.isAction(it))
        }
    }

    @Test fun preserveCommandAndTarget() {
        assertEquals("echo 'Ali ve Ayşe'", CommandIntent.literalCommand("Termux’ta echo 'Ali ve Ayşe' çalıştır"))
        assertEquals(TerminalExecutionTarget.TERMUX, CommandIntent.terminalTarget("Termux’ta ls"))
        assertEquals(TerminalExecutionTarget.UBUNTU, CommandIntent.terminalTarget("Ubuntu'da ls"))
        assertNull(CommandIntent.literalCommand("Ubuntu’da dosyaları listele"))
        assertNull(CommandIntent.literalCommand("Termux nasıl kurulur"))
    }

    @Test fun dailyCommandIsNotAnImmediateInvocation() {
        val input = "Her gün saat 09:30 terminalde pwd çalıştır"
        assertNull(CommandIntent.terminalTarget(input))
        val result = FastCommandRouter.parseNaturalTurkishSchedule(input)!!
        assertTrue(result.repeatDaily)
        assertEquals(9, result.hour)
        assertEquals(30, result.minute)
        assertEquals("pwd", CommandIntent.literalCommand(result.remainingAction))
    }

    @Test fun whatsappKeepsRecipientAndBodySeparate() {
        assertEquals("Ayşe" to "Selam ve sevgiler", FastCommandRouter.whatsappDraft("WhatsApp’tan Ayşe’ye Selam ve sevgiler gönder"))
        assertEquals("Ali Can" to "Yoldayım", FastCommandRouter.whatsappDraft("WhatsApp Ali Can: Yoldayım yaz"))
        assertNull(FastCommandRouter.whatsappDraft("WhatsApp mesaj gönder"))
        assertNull(FastCommandRouter.whatsappDraft("WhatsApp Ali’ye gönder"))
    }

    @Test fun distinguishSearchFromPhoneCall() {
        assertTrue(CommandIntent.isPhoneCall("Ali’yi ara"))
        assertTrue(CommandIntent.isPhoneCall("+90 555 123 45 67 ara"))
        assertFalse(CommandIntent.isPhoneCall("Instagram'da Aslan ara"))
        assertFalse(CommandIntent.isPhoneCall("YouTube üzerinde kedi ara"))
        assertFalse(CommandIntent.isPhoneCall("Google’da Aslan ara"))
    }

    @Test fun lowPermissionAlwaysAsksEvenWithSavedRule() {
        val settings = SecuritySettings(terminalPermissionLevel = ControlPermissionLevel.ASK_EVERY_STEP, alwaysAllowedRules = listOf("term:ls"))
        assertNotNull(RiskGuard.checkTerminalConfirmationNeeded("ls", settings))
    }
}
