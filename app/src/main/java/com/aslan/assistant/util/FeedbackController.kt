package com.aslan.assistant.util

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.aslan.assistant.data.SettingsStore

object FeedbackController {
    fun playStartFeedback(context: Context) {
        playStartFeedbackAndThen(context, onReadyForMic = null)
    }

    fun playStartFeedbackAndThen(context: Context, onReadyForMic: (() -> Unit)?) {
        val triggers = SettingsStore.triggerSettings.value
        if (triggers.startupSoundEnabled) {
            playBeep()
        }
        if (triggers.startupVibrationEnabled) {
            vibrate(context, 55L)
        }
        if (triggers.startupSpeakListening) {
            com.aslan.assistant.speech.TtsManager.speakWithCallback("Dinliyorum.", flush = true) {
                onReadyForMic?.invoke()
            }
        } else {
            onReadyForMic?.invoke()
        }
    }

    fun vibrate(context: Context, durationMs: Long = 40L) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                manager.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Throwable) {
            // Vibrator may be unavailable on some devices
        }
    }

    private fun playBeep() {
        try {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 130)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                { try { tone.release() } catch (_: Throwable) {} },
                250L
            )
        } catch (_: Throwable) {
            // Audio output may be unavailable in headless environments
        }
    }
}
