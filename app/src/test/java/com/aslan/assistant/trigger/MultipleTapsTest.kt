package com.aslan.assistant.trigger

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class MultipleTapsTest {
    @Test fun adjustableTapCountAndTimeout() {
        for (count in 2..5) {
            var now = 10L
            val handler = VolumeKeyHandler(clockMs = { now })
            fun tap(): TriggerAction? {
                val config = TriggerSettings(volumeTapCount = count)
                val decision = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0, false, config)
                handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_UP, 0, false, config)
                now += 120
                return decision.action
            }
            assertNull(tap())
            now += 600
            repeat(count - 1) { assertNull(tap()) }
            assertEquals(TriggerAction.START, tap())
        }
    }
}
