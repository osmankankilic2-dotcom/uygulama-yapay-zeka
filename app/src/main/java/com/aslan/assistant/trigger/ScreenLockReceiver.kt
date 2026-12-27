package com.aslan.assistant.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.data.SettingsStore

class ScreenLockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        if (intent?.action == Intent.ACTION_SCREEN_OFF) {
            val stopEnabled = SettingsStore.triggerSettings.value.stopOnScreenLock
            if (stopEnabled && ServiceStateHolder.runState.value.isActiveSession) {
                AppLogger.info("ScreenLock", "Ekran kilitlendi; asistan otomatik olarak durduruluyor.")
                ServiceStateHolder.stopSession(ctx.applicationContext, announce = false)
            }
        }
    }
}
