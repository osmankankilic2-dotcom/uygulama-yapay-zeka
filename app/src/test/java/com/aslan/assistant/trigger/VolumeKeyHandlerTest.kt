package com.aslan.assistant.trigger

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeKeyHandlerTest {
    @Test
    fun idleSingleVolumePressPassesThroughUntouched() {
        var now = 1_000L
        val handler = VolumeKeyHandler(comboWindowMs = 300L, clockMs = { now })
        val settings = TriggerSettings()

        val down = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0, false, settings)
        assertFalse(down.consume)
        assertNull(down.action)

        now += 100L
        val up = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_UP, 0, false, settings)
        assertFalse(up.consume)
        assertNull(up.action)
    }

    @Test
    fun idleSimultaneousVolumeComboWithin300MsStartsAssistant() {
        var now = 2_000L
        val handler = VolumeKeyHandler(comboWindowMs = 300L, clockMs = { now })
        val settings = TriggerSettings()

        val first = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0, false, settings)
        assertFalse(first.consume)

        now += 180L
        val second = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, false, settings)
        assertTrue(second.consume)
        assertEquals(TriggerAction.START, second.action)
    }

    @Test
    fun activeVolumeDownStopsAndVolumeUpPauses() {
        val handler = VolumeKeyHandler(comboWindowMs = 300L, clockMs = { 5_000L })
        val settings = TriggerSettings()

        val stopDecision = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 0, true, settings)
        assertTrue(stopDecision.consume)
        assertEquals(TriggerAction.STOP, stopDecision.action)

        handler.reset()

        val pauseDecision = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0, true, settings)
        assertTrue(pauseDecision.consume)
        assertEquals(TriggerAction.PAUSE_RESUME, pauseDecision.action)
    }

    @Test
    fun voiceStopWordsDetectedAccurately() {
        assertTrue(TriggerStopWords.isStopCommand("Dur"))
        assertTrue(TriggerStopWords.isStopCommand("durdur!"))
        assertTrue(TriggerStopWords.isStopCommand("  iptal  "))
        assertFalse(TriggerStopWords.isStopCommand("WhatsApp'ı aç"))
    }

    @Test
    fun idleVolumeUpLongPressTriggersStart() {
        var now = 10_000L
        val handler = VolumeKeyHandler(comboWindowMs = 500L, longPressMs = 700L, clockMs = { now })
        val settings = TriggerSettings(volumeUpLongPressStartEnabled = true)

        val d0 = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0, false, settings)
        assertFalse(d0.consume)

        now += 750L
        val dLong = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 3, false, settings)
        assertTrue(dLong.consume)
        assertEquals(TriggerAction.START, dLong.action)
    }

    @Test
    fun idleVolumeUpDoublePressTriggersStart() {
        var now = 20_000L
        val handler = VolumeKeyHandler(comboWindowMs = 500L, longPressMs = 700L, doublePressWindowMs = 420L, clockMs = { now })
        val settings = TriggerSettings(volumeUpDoublePressStartEnabled = true)

        val tap1Down = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0, false, settings)
        assertFalse(tap1Down.consume)
        now += 80L
        handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_UP, 0, false, settings)

        now += 150L
        val tap2Down = handler.handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0, false, settings)
        assertTrue(tap2Down.consume)
        assertEquals(TriggerAction.START, tap2Down.action)
    }
}
