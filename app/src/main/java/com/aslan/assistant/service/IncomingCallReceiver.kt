package com.aslan.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.speech.EventSpeaker

internal class RingTransitions {
    private var ringing = false
    fun shouldSpeak(now: Boolean): Boolean {
        val start = now && !ringing
        ringing = now
        return start
    }
}

class IncomingCallReceiver : BroadcastReceiver() {
    companion object { private val calls = RingTransitions() }
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        if (!calls.shouldSpeak(state == TelephonyManager.EXTRA_STATE_RINGING)) return
        val settings = SettingsStore.triggerSettings.value
        if (!settings.announceCalls) return
        val pending = goAsync()
        var finished = false
        fun finishOnce() {
            if (!finished) { finished = true; pending.finish() }
        }
        Handler(Looper.getMainLooper()).postDelayed({ finishOnce() }, 8000L)
        EventSpeaker.say(context, settings.callVoice, settings.callPhrase, urgent = true) { finishOnce() }
    }
}
