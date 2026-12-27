package com.aslan.assistant.agent

import com.aslan.assistant.service.ContactReminder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ContactDialogueTest {
    private fun resolve(text: String, vararg replies: String): String? = runBlocking {
        assertTrue(text, CommandIntent.isAction(text))
        val answers = replies.iterator()
        val result = ContactDialogue.complete(requireNotNull(ContactDialogue.parse(text))) { answers.next() }
        assertFalse(answers.hasNext())
        result
    }

    @Test fun missingPersonAskedOnce() {
        assertEquals("Ali ara",resolve("birini ara","Ali"))
        assertEquals("Ayşe ara",resolve("Ayşe’yi arar mısın?"))
        assertEquals("Annem ara",resolve("Annemi ara"))
        assertNull(resolve("birini ara","vazgeç"))
        assertNull(resolve("birini ara","birini"))
    }

    @Test fun fillOnlyMissingFields() {
        assertEquals("WhatsApp Ali: Nasılsın? gönder",resolve("birine mesaj at","Ali","WhatsApp","Nasılsın?"))
        assertEquals("SMS Ayşe: Oradayım gönder",resolve("Ayşe’ye SMS gönder","Oradayım"))
        assertEquals("WhatsApp Ali: Geliyorum gönder",resolve("WhatsApp Ali’ye mesaj at","Geliyorum"))
        assertEquals("SMS Ali: Merhaba gönder",resolve("Ali’ye mesaj at","SMS","Merhaba"))
        assertNull(resolve("Mesaj gönder","Ayşe","e-posta"))
        assertNull(resolve("birine mesaj at","iptal"))
    }

    @Test fun messageTimeIsNotASchedule() {
        val cmd = resolve("WhatsApp Ali’ye saat 18:30 oradayım yaz")!!
        assertEquals("Ali" to "saat 18:30 oradayım",FastCommandRouter.whatsappDraft(cmd))
        assertNull(FastCommandRouter.parseNaturalTurkishSchedule(cmd))
        assertEquals("Ayşe" to "saat 14:00 gel",ContactReminder.parse(resolve("SMS Ayşe: saat 14:00 gel gönder")!!))
        assertNull(ContactDialogue.parse("Saat 18:30 Ali’yi ara"))
    }

    @Test fun explicitApprovalOnly() {
        assertTrue(ContactDialogue.approval("Evet, gönder."))
        for (text in listOf("emin değilim","evet deme","evet mi","hayır","","onaylıyor musunuz?"))
            assertFalse(text,ContactDialogue.approval(text))
        assertNull(ContactDialogue.parse("YouTube’da kedi ara"))
        assertNull(ContactDialogue.parse("WhatsApp mesajı nasıl gönderilir?"))
    }
}
