package com.aslan.assistant.agent

import org.junit.Assert.*
import org.junit.Test

class ScreenHelpTest {
    @Test fun paycellLaunch() {
        assertEquals("paycell", FastCommandRouter.explicitLaunch("paycell uygulamasını bir aç"))
        assertEquals("paycell", FastCommandRouter.explicitLaunch("Paycell uygulamasını aç."))
        assertNull(FastCommandRouter.explicitLaunch("Paycell uygulamasını aç ve bakiyemi oku"))
    }
    @Test fun distinguishScreenHelp() {
        assertTrue(RiskGuard.isScreenHelp("Ekran güvenli pencere (FLAG_SECURE) nedeniyle okunamadı. Lütfen Paycell uygulamasını manuel olarak açın."))
        assertTrue(RiskGuard.isScreenHelp("Ekranı okuyamıyorum."))
        assertFalse(RiskGuard.isScreenHelp("Hangi uygulamayı açayım?"))
    }
}
