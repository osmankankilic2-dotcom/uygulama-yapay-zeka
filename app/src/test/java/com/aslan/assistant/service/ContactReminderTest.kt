package com.aslan.assistant.service

import com.aslan.assistant.agent.FastCommandRouter
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ContactReminderTest {
    @Test fun previouslyScheduledDraftRemainsManual() {
        val previous = Json.decodeFromString<ContactReminder>(
            """{"phone":"5551234567","message":"Selam","sms":true}"""
        )
        assertFalse(previous.automatic)
        val automatic = previous.copy(automatic = true)
        assertEquals(automatic, Json.decodeFromString<ContactReminder>(Json.encodeToString(automatic)))
    }

    @Test fun preservesMessage() {
        val parsed = FastCommandRouter.parseNaturalTurkishSchedule("18:30 WhatsApp Ali’ye Eve geldim ve iyiyim yaz")!!
        assertEquals(18, parsed.hour)
        assertEquals(30, parsed.minute)
        assertEquals("Ali" to "Eve geldim ve iyiyim", ContactReminder.parse(parsed.remainingAction))
    }

    @Test fun callAndReminder() {
        assertEquals("Ayşe" to null, ContactReminder.parse("Ayşe’yi ara"))
        assertEquals("Can Demir" to "Merhaba", ContactReminder.parse("WhatsApp Can Demir: Merhaba gönder"))
        assertNull(ContactReminder.parse("WhatsApp mesajı"))
        assertNull(ContactReminder.parse("Sesi kapat"))
        assertEquals("Can" to "Selam", ContactReminder.parse("SMS Can: Selam gönder"))
    }
}
