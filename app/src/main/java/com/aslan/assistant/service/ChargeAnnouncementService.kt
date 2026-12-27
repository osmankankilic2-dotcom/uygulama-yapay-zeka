package com.aslan.assistant.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.speech.EventSpeaker
import com.aslan.assistant.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class ChargeTransitions(initial: Boolean?) {
    private var previous = initial

    fun changed(now: Boolean): Boolean? {
        val before = previous
        previous = now
        return now.takeIf { before != null && before != now }
    }
}

class ChargeAnnouncementService : Service() {
    private var registered = false
    private var lastPercent: Int? = null
    private lateinit var transitions: ChargeTransitions
    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> transitions.changed(true)?.let(::announce)
                Intent.ACTION_POWER_DISCONNECTED -> transitions.changed(false)?.let(::announce)
                Intent.ACTION_BATTERY_CHANGED -> {
                    plugged(intent)?.let(transitions::changed)?.let(::announce)
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL,-1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE,-1)
                    if (scale <= 0 || level !in 0..scale) return
                    val now = (100L*level/scale).toInt()
                    val before = lastPercent
                    lastPercent = now
                    val cfg = SettingsStore.triggerSettings.value
                    if (BatteryAlerts.crossed(before,now,cfg.lowAlert,true)) speakLevel(context,cfg.lowAlert,now)
                    if (BatteryAlerts.crossed(before,now,cfg.highAlert,false)) speakLevel(context,cfg.highAlert,now)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!SettingsStore.triggerSettings.value.watchPower) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Şarj duyuruları", NotificationManager.IMPORTANCE_LOW)
            )
            val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle("Şarj duyuruları açık")
                .setContentText("Seçilen pil seviyeleri ve şarj bağlantısı izleniyor.")
                .setContentIntent(open)
                .setOngoing(true)
                .build()
            ServiceCompat.startForeground(this, 22017, notification,
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
            if (!registered) {
                val snapshot = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                transitions = ChargeTransitions(snapshot?.let(::plugged))
                ContextCompat.registerReceiver(this, power, IntentFilter().apply {
                    addAction(Intent.ACTION_POWER_CONNECTED)
                    addAction(Intent.ACTION_POWER_DISCONNECTED)
                    addAction(Intent.ACTION_BATTERY_CHANGED)
                }, ContextCompat.RECEIVER_EXPORTED)
                registered = true
            }
            _running.value = true
        } catch (error: RuntimeException) {
            AppLogger.warn("ChargeSpeech", "Şarj izleme başlatılamadı (${error.javaClass.simpleName}).")
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun announce(connected: Boolean) {
        if (!SettingsStore.triggerSettings.value.chargeSpeech) return
        preview(this, connected)
    }

    override fun onDestroy() {
        if (registered) unregisterReceiver(power)
        _running.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "charge_announcements"
        private val _running = MutableStateFlow(false)
        val running = _running.asStateFlow()

        private fun plugged(intent: Intent): Boolean? =
            intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1).takeIf { it >= 0 }?.let { it != 0 }

        fun update(context: Context) {
            val intent = Intent(context, ChargeAnnouncementService::class.java)
            if (SettingsStore.triggerSettings.value.watchPower) {
                if (!_running.value) runCatching { ContextCompat.startForegroundService(context, intent) }
                    .onFailure { AppLogger.warn("ChargeSpeech", "Şarj izleme başlatma izni verilmedi.") }
            } else { ChargeAudio.stop(); context.stopService(intent) }
        }

        fun speakLevel(context: Context, rule: com.aslan.assistant.trigger.BatteryAlert, percent: Int = rule.percent) {
            ChargeAudio.play(context,rule.clip) {
                EventSpeaker.say(context,rule.voice,rule.phrase.replace("{pil}", "yüzde $percent", ignoreCase=true))
            }
        }

        fun preview(context: Context, connected: Boolean) {
            val settings = SettingsStore.triggerSettings.value
            val phrase = if (connected) settings.plugPhrase else settings.unplugPhrase
            val percent = context.getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val battery = if (percent != null && percent in 0..100) "yüzde $percent" else "bilinmiyor"
            ChargeAudio.play(context, if (connected) settings.plugClip else settings.unplugClip) {
                EventSpeaker.say(context, settings.chargeVoice, phrase.replace("{pil}", battery, ignoreCase = true))
            }
        }
    }
}
