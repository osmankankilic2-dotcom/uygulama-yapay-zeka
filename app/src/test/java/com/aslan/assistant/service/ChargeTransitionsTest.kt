package com.aslan.assistant.service

import org.junit.Assert.*
import org.junit.Test

class ChargeTransitionsTest {
    @Test fun stickyStateAndDuplicateBroadcastsAreSilent() {
        val state = ChargeTransitions(null)
        assertNull(state.changed(false))
        assertEquals(true, state.changed(true))
        assertNull(state.changed(true))
        assertEquals(false, state.changed(false))
        assertNull(state.changed(false))
    }

    @Test fun startupWhilePluggedInDoesNotRepeatTheAnnouncement() {
        val state = ChargeTransitions(true)
        assertNull(state.changed(true))
        assertEquals(false, state.changed(false))
    }
}
