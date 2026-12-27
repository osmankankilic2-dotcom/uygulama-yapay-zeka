package com.aslan.assistant.trigger

import android.view.KeyEvent

/**
 * Hardware volume key filter:
 * - Idle state: passes normal single volume clicks through untouched so media/ring volume works normally.
 * - Simultaneous combo: if Volume Up + Volume Down are both held down within [comboWindowMs] (500 ms),
 *   consumes and triggers [TriggerSettings.volumeComboAction] (default START).
 * - OEM fallback: if Volume Up is held down continuously for >= [longPressMs] (700 ms) while idle and
 *   [TriggerSettings.volumeUpLongPressStartEnabled] is true, triggers START (useful on phones where
 *   the OS intercepts VolUp+VolDown for TalkBack/screenshot).
 * - Active session: Volume Down single press -> STOP, Volume Up single press -> PAUSE_RESUME.
 */
class VolumeKeyHandler(
    private val comboWindowMs: Long = 500L,
    private val longPressMs: Long = 700L,
    private val doublePressWindowMs: Long = 420L,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var volumeUpDownAt: Long? = null
    private var volumeDownDownAt: Long? = null
    private var taps = 0
    private var lastVolumeUpTapAt: Long? = null
    private var comboTriggeredThisPress: Boolean = false
    private var longPressTriggeredThisPress: Boolean = false
    private var doublePressTriggeredThisPress: Boolean = false

    data class KeyDecision(
        val consume: Boolean,
        val action: TriggerAction? = null,
        val reason: String? = null
    )

    fun handleKeyEvent(
        keyCode: Int,
        keyAction: Int,
        repeatCount: Int,
        isSessionActive: Boolean,
        settings: TriggerSettings
    ): KeyDecision {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return KeyDecision(consume = false)
        }

        val now = clockMs()

        when (keyAction) {
            KeyEvent.ACTION_DOWN -> {
                // Record first press timestamps
                if (repeatCount == 0) {
                    if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                        val prevTap = lastVolumeUpTapAt
                        volumeUpDownAt = now
                        longPressTriggeredThisPress = false
                        doublePressTriggeredThisPress = false

                        taps = if (prevTap != null && now - prevTap in 40L..doublePressWindowMs) taps + 1 else 1
                        if (isSessionActive || !settings.volumeUpDoublePressStartEnabled) taps = 0
                        if (!isSessionActive &&
                            settings.volumeUpDoublePressStartEnabled &&
                            volumeDownDownAt == null &&
                            taps >= settings.volumeTapCount.coerceIn(2, 5)
                        ) {
                            lastVolumeUpTapAt = null
                            doublePressTriggeredThisPress = true
                            return KeyDecision(
                                consume = true,
                                action = TriggerAction.START,
                                reason = "Ses Artırma tuşuna ${settings.volumeTapCount} kez hızlı basma"
                            )
                        }
                        lastVolumeUpTapAt = now
                    } else {
                        volumeDownDownAt = now
                        lastVolumeUpTapAt = null
                    }
                }

                // 1. Check simultaneous Volume Up + Volume Down combo (even if one key is repeating)
                val upAt = volumeUpDownAt
                val downAt = volumeDownDownAt
                if (settings.volumeComboStartEnabled &&
                    settings.volumeComboAction != TriggerAction.NONE &&
                    upAt != null &&
                    downAt != null &&
                    kotlin.math.abs(upAt - downAt) <= comboWindowMs
                ) {
                    if (!comboTriggeredThisPress) {
                        comboTriggeredThisPress = true
                        lastVolumeUpTapAt = null
                        return KeyDecision(
                            consume = true,
                            action = settings.volumeComboAction,
                            reason = "Ses Artır + Ses Azalt kombinasyonu"
                        )
                    }
                    return KeyDecision(consume = true)
                }

                // 2. Idle fallback: long-press Volume Up (>= 700 ms hold) triggers START
                if (!isSessionActive &&
                    keyCode == KeyEvent.KEYCODE_VOLUME_UP &&
                    settings.volumeUpLongPressStartEnabled &&
                    repeatCount > 0 &&
                    upAt != null &&
                    downAt == null &&
                    !longPressTriggeredThisPress &&
                    !doublePressTriggeredThisPress &&
                    (now - upAt) >= longPressMs
                ) {
                    longPressTriggeredThisPress = true
                    lastVolumeUpTapAt = null
                    return KeyDecision(
                        consume = true,
                        action = TriggerAction.START,
                        reason = "Ses Artırma tuşuna uzun basma"
                    )
                }

                if (repeatCount > 0) {
                    return KeyDecision(consume = comboTriggeredThisPress || longPressTriggeredThisPress || doublePressTriggeredThisPress || isSessionActive)
                }

                // 3. Active session single-key controls
                if (isSessionActive) {
                    if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
                        settings.volumeDownStopEnabled &&
                        settings.volumeDownActiveAction != TriggerAction.NONE
                    ) {
                        return KeyDecision(
                            consume = true,
                            action = settings.volumeDownActiveAction,
                            reason = "Ses Azaltma tuşu"
                        )
                    }
                    if (keyCode == KeyEvent.KEYCODE_VOLUME_UP &&
                        settings.volumeUpPauseEnabled &&
                        settings.volumeUpActiveAction != TriggerAction.NONE
                    ) {
                        return KeyDecision(
                            consume = true,
                            action = settings.volumeUpActiveAction,
                            reason = "Ses Artırma tuşu"
                        )
                    }
                }

                // Idle single press: pass straight through to Android volume control
                return KeyDecision(consume = false)
            }

            KeyEvent.ACTION_UP -> {
                val wasSpecial = comboTriggeredThisPress || longPressTriggeredThisPress || doublePressTriggeredThisPress
                if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                    volumeUpDownAt = null
                    longPressTriggeredThisPress = false
                    doublePressTriggeredThisPress = false
                } else {
                    volumeDownDownAt = null
                }
                if (volumeUpDownAt == null && volumeDownDownAt == null) {
                    comboTriggeredThisPress = false
                }
                if (wasSpecial) {
                    return KeyDecision(consume = true)
                }
                if (isSessionActive) {
                    val activeConsume = (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
                        settings.volumeDownStopEnabled &&
                        settings.volumeDownActiveAction != TriggerAction.NONE) ||
                        (keyCode == KeyEvent.KEYCODE_VOLUME_UP &&
                            settings.volumeUpPauseEnabled &&
                            settings.volumeUpActiveAction != TriggerAction.NONE)
                    return KeyDecision(consume = activeConsume)
                }
                return KeyDecision(consume = false)
            }

            else -> return KeyDecision(consume = false)
        }
    }

    fun reset() {
        volumeUpDownAt = null
        volumeDownDownAt = null
        lastVolumeUpTapAt = null
        comboTriggeredThisPress = false
        longPressTriggeredThisPress = false
        doublePressTriggeredThisPress = false
    }
}
