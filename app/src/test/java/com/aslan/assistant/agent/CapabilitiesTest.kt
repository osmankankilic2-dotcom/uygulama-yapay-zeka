package com.aslan.assistant.agent

import org.junit.Assert.*
import org.junit.Test

class CapabilitiesTest {
    @Test fun answersAboutCapabilitiesAreLocal() {
        for (input in listOf("Ne yapabilirsin?", "ASLAN, neler yapabiliyorsun?", "Sen benim için ne yapabilirsin", "Terminalde ne yapabilirsin?", "Yeteneklerin neler?")) {
            assertTrue(input,AslanCapabilities.matches(input))
            assertFalse(input,CommandIntent.isAction(input))
        }
        assertFalse(AslanCapabilities.matches("Bugün İstanbul’da ne yapabilirim?"))
        val response = AslanCapabilities.describe(AslanCapabilities.State("Ubuntu",true,"kurulu","kapalı","hazır","kapalı",false,true,true,"A","B",true))
        assertTrue(response.contains("hangi paketler"))
        assertTrue(response.contains("Ekran yönetimi kapalı"))
        assertTrue(response.contains("bildirim erişimi gerekiyor"))
    }

    @Test fun settingsHaveDistinctTargets() {
        assertEquals("page",AssistantPreferences.parse("OpenCode ayarlarını aç")?.key)
        assertEquals("1.3",AssistantPreferences.parse("konuşma hızını 1,3 yap")?.value)
        assertEquals("false",AssistantPreferences.parse("Başlangıç sesini kapat")?.value)
        assertNull(AssistantPreferences.parse("Güvenlik izinlerini aç"))
        assertNull(AssistantPreferences.parse("Koyu temaya geç?"))
    }
}
