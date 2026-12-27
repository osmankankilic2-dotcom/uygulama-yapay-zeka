package com.aslan.assistant.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantStateTest {
    @Test
    fun activeSessionStatesAreAccurate() {
        assertFalse(AssistantRunState.IDLE.isActiveSession)
        assertTrue(AssistantRunState.LISTENING.isActiveSession)
        assertTrue(AssistantRunState.RUNNING.isActiveSession)
        assertTrue(AssistantRunState.PAUSED.isActiveSession)
        assertFalse(AssistantRunState.ERROR.isActiveSession)
    }

    @Test
    fun overlayDefaultsMatchSpec() {
        val defaults = OverlaySettings()
        assertEquals(FloatingVisibilityMode.WHEN_RUNNING, defaults.visibilityMode)
        assertEquals(FloatingButtonSize.SMALL, defaults.size)
        assertEquals(40, defaults.size.sizeDp)
        assertFalse(defaults.position.isCustom)
    }
}
