package com.aslan.assistant.service

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.PowerManager
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import com.aslan.assistant.agent.ChatSessionController
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.speech.TtsManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Calendar
import java.util.concurrent.atomic.AtomicInteger

@Serializable
enum class RoutineActionType(val displayLabel: String, val worksWhileLocked: Boolean) {
    SILENT_MODE("Telefonu Sessize Al (Kilitli Ekran)", true),
    VIBRATE_MODE("Titreşime Al (Kilitli Ekran)", true),
    NORMAL_RING_MODE("Sesi Normale Al (Kilitli Ekran)", true),
    MUTE_MEDIA("Medya Sesini Kapat (Kilitli Ekran)", true),
    NOTIFY_AND_SPEAK("Bildirim + Sesli Oku", true),
    RUN_ASLAN_TASK("Aslan Görevi Çalıştır", false)
}

@Serializable
data class ScheduledRoutine(
    val id: Int,
    val title: String,
    val hour: Int,
    val minute: Int,
    val actionType: RoutineActionType = RoutineActionType.NOTIFY_AND_SPEAK,
    val payload: String,
    val repeatDaily: Boolean = false,
    val contact: ContactReminder? = null,
    val enabled: Boolean = true
)

/**
 * Shared lock-screen-capable device audio, DND, ringer, and background media controller.
 * Executes natively in milliseconds even while the screen is off or locked, or while another app is open.
 */
object DeviceRingerController {

    fun hasDndPolicyAccess(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        return nm?.isNotificationPolicyAccessGranted == true
    }

    fun openDndPolicySettings(context: Context): Pair<Boolean, String> {
        return runCatching {
            val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true to "Rahatsız Etme (Sessiz Mod) erişim ayarları açıldı."
        }.getOrElse { err ->
            false to "Rahatsız Etme ayarları açılamadı: ${err.message}"
        }
    }

    fun setSilentMode(context: Context): Pair<Boolean, String> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false to "Ses servisi bulunamadı."
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        return runCatching {
            if (nm != null && nm.isNotificationPolicyAccessGranted) {
                am.ringerMode = AudioManager.RINGER_MODE_SILENT
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
                AppLogger.info("Ringer", "Telefon tam sessiz (Rahatsız Etme: sadece alarmlar) moduna alındı.")
                true to "Telefon sessize alındı."
            } else {
                // Graceful fallback when DND permission has not been granted yet
                am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
                AppLogger.warn("Ringer", "Rahatsız Etme izni yok; titreşim moduna geçildi.")
                true to "Telefon titreşime ve sessize alındı. Tam sessiz mod için Otomasyon & Araçlar bölümünden Rahatsız Etme erişimini açın."
            }
        }.getOrElse { err ->
            AppLogger.error("Ringer", "Sessize alma hatası", err)
            false to "Telefon sessize alınamadı: ${err.message}"
        }
    }

    fun setVibrateMode(context: Context): Pair<Boolean, String> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false to "Ses servisi bulunamadı."
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        return runCatching {
            if (nm != null && nm.isNotificationPolicyAccessGranted &&
                nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
            ) {
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            }
            am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
            AppLogger.info("Ringer", "Telefon titreşim moduna alındı.")
            true to "Telefon titreşim moduna alındı."
        }.getOrElse { err ->
            false to "Titreşim moduna alınamadı: ${err.message}"
        }
    }

    fun setNormalMode(context: Context): Pair<Boolean, String> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false to "Ses servisi bulunamadı."
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        return runCatching {
            if (nm != null && nm.isNotificationPolicyAccessGranted) {
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            }
            am.ringerMode = AudioManager.RINGER_MODE_NORMAL
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            AppLogger.info("Ringer", "Telefon normal ses moduna alındı.")
            true to "Telefon normal ses moduna alındı."
        }.getOrElse { err ->
            false to "Normal ses moduna alınamadı: ${err.message}"
        }
    }

    fun muteMedia(context: Context): Pair<Boolean, String> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false to "Ses servisi bulunamadı."
        return runCatching {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
            true to "Medya sesi tamamen kapatıldı."
        }.getOrElse { err ->
            false to "Medya sesi kapatılamadı: ${err.message}"
        }
    }

    /**
     * Controls background media playback (Spotify, YouTube Music, podcasts, etc.) without leaving the current app!
     */
    fun dispatchBackgroundMediaKey(context: Context, keyCode: Int, spokenResult: String): Pair<Boolean, String> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false to "Ses servisi bulunamadı."
        return runCatching {
            val now = android.os.SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            AppLogger.info("MediaControl", "Arka plan medya tuşu gönderildi: $spokenResult")
            true to spokenResult
        }.getOrElse { err ->
            false to "Medya kontrolü gönderilemedi: ${err.message}"
        }
    }

    @SuppressLint("WakelockTimeout")
    fun executeRuleAction(
        context: Context,
        actionType: RoutineActionType,
        title: String,
        payload: String,
        announceAloud: Boolean = true
    ): String {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AslanAI:RuleExecution")?.apply {
                acquire(10_000L)
            }
        }.getOrNull()

        return try {
            val resultMessage = when (actionType) {
                RoutineActionType.SILENT_MODE -> {
                    val (_, msg) = setSilentMode(context)
                    AssistantForegroundService.postResultFeedback(
                        context = context,
                        title = "Aslan Otomasyon: $title",
                        message = msg
                    )
                    msg
                }
                RoutineActionType.VIBRATE_MODE -> {
                    val (_, msg) = setVibrateMode(context)
                    AssistantForegroundService.postResultFeedback(
                        context = context,
                        title = "Aslan Otomasyon: $title",
                        message = msg
                    )
                    msg
                }
                RoutineActionType.NORMAL_RING_MODE -> {
                    val (_, msg) = setNormalMode(context)
                    AssistantForegroundService.postResultFeedback(
                        context = context,
                        title = "Aslan Otomasyon: $title",
                        message = msg
                    )
                    if (announceAloud) TtsManager.speak(msg, flush = true)
                    msg
                }
                RoutineActionType.MUTE_MEDIA -> {
                    val (_, msg) = muteMedia(context)
                    AssistantForegroundService.postResultFeedback(
                        context = context,
                        title = "Aslan Otomasyon: $title",
                        message = msg
                    )
                    msg
                }
                RoutineActionType.NOTIFY_AND_SPEAK -> {
                    val text = payload.ifBlank { title }
                    AssistantForegroundService.postResultFeedback(
                        context = context,
                        title = "Aslan Hatırlatma: $title",
                        message = text
                    )
                    if (announceAloud) TtsManager.speak(text, flush = true)
                    text
                }
                RoutineActionType.RUN_ASLAN_TASK -> {
                    val cmd = payload.ifBlank { title }
                    AssistantForegroundService.postResultFeedback(
                        context = context,
                        title = "Aslan Otomatik Görev",
                        message = "Başlatılıyor: $cmd"
                    )
                    ChatSessionController.runTaskFromChat(context.applicationContext, cmd)
                    "Görev başlatıldı: $cmd"
                }
            }
            AppLogger.info("Automation", "Kural uygulandı ($title / ${actionType.name}): $resultMessage")
            resultMessage
        } finally {
            runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
        }
    }
}

/**
 * Zero-battery-drain scheduled task & lock-screen rule manager backed by Android AlarmManager.
 */
object AutomationRoutineManager {
    private const val PREFS_NAME = "aslan_routines"
    private const val KEY_LIST = "routines_json"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val nextId = AtomicInteger(100)

    private lateinit var prefs: SharedPreferences
    private lateinit var appContext: Context

    private val _routines = MutableStateFlow<List<ScheduledRoutine>>(emptyList())
    val routines: StateFlow<List<ScheduledRoutine>> = _routines.asStateFlow()

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LIST, null)
        val loaded = if (raw.isNullOrBlank()) emptyList()
        else runCatching { json.decodeFromString<List<ScheduledRoutine>>(raw) }.getOrDefault(emptyList())
        _routines.value = loaded
        val maxId = loaded.maxOfOrNull { it.id } ?: 100
        nextId.set(maxId + 1)
        rearmAll(appContext)
    }

    fun rearmAll(context: Context) {
        _routines.value.filter { it.enabled }.forEach { scheduleAlarm(context.applicationContext, it) }
    }

    fun addRoutine(
        context: Context,
        title: String,
        hour: Int,
        minute: Int,
        actionType: RoutineActionType,
        payload: String,
        repeatDaily: Boolean = false,
        contact: ContactReminder? = null
    ): ScheduledRoutine {
        val routine = ScheduledRoutine(
            id = nextId.getAndIncrement(),
            title = title.ifBlank { payload.ifBlank { actionType.displayLabel }.take(36) },
            hour = hour.coerceIn(0, 23),
            minute = minute.coerceIn(0, 59),
            actionType = actionType,
            payload = payload.trim(),
            repeatDaily = repeatDaily,
            contact = contact,
            enabled = true
        )
        val updated = _routines.value + routine
        save(updated)
        scheduleAlarm(context.applicationContext, routine)
        AppLogger.info("Routines", "Zamanlanmış görev eklendi: %02d:%02d — ${routine.title}".format(routine.hour, routine.minute))
        return routine
    }

    fun toggleRoutine(context: Context, id: Int, enabled: Boolean) {
        val updated = _routines.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        save(updated)
        val target = updated.firstOrNull { it.id == id } ?: return
        if (enabled) scheduleAlarm(context.applicationContext, target)
        else cancelAlarm(context.applicationContext, id)
    }

    fun deleteRoutine(context: Context, id: Int) {
        cancelAlarm(context.applicationContext, id)
        context.getSystemService(NotificationManager::class.java).cancel("contact_reminders", id)
        save(_routines.value.filterNot { it.id == id })
    }

    internal fun handleFiredRoutine(context: Context, routineId: Int) {
        if (!::prefs.isInitialized) init(context)
        val routine = _routines.value.firstOrNull { it.id == routineId } ?: return
        if (!routine.enabled) return
        AppLogger.info("Routines", "Zamanlanmış görev tetiklendi: ${routine.title}")

        // Record the next state before contacting an external party.
        if (routine.repeatDaily) {
            scheduleAlarm(context.applicationContext, routine, forceTomorrow = true)
        } else {
            toggleRoutine(context, routine.id, enabled = false)
        }

        if (routine.contact != null) {
            runCatching { routine.contact.dispatch(context, routine.id) }.onFailure {
                AppLogger.warn("Routines", "Arama veya mesaj görevi tamamlanamadı.")
            }
        } else DeviceRingerController.executeRuleAction(
            context = context.applicationContext,
            actionType = routine.actionType,
            title = routine.title,
            payload = routine.payload
        )
    }

    private fun save(list: List<ScheduledRoutine>) {
        if (::prefs.isInitialized) {
            prefs.edit().putString(KEY_LIST, json.encodeToString(list)).apply()
        }
        _routines.value = list
    }

    private fun scheduleAlarm(context: Context, routine: ScheduledRoutine, forceTomorrow: Boolean = false) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, routine.hour)
            set(Calendar.MINUTE, routine.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (forceTomorrow || timeInMillis <= System.currentTimeMillis()) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        val pi = buildPendingIntent(context, routine.id)
        runCatching {
            if (routine.contact != null && (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
                    return
                } catch (_: SecurityException) {
                    // The exact-alarm permission can be revoked while a routine is being saved.
                }
            }
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
        }.onFailure { err ->
            AppLogger.warn("Routines", "Alarm kurulamadı: ${err.message}")
        }
    }

    private fun cancelAlarm(context: Context, routineId: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(buildPendingIntent(context, routineId))
    }

    private fun buildPendingIntent(context: Context, routineId: Int): PendingIntent {
        val intent = Intent(context, RoutineAlarmReceiver::class.java).apply {
            action = ACTION_FIRE_ROUTINE
            putExtra(EXTRA_ROUTINE_ID, routineId)
        }
        return PendingIntent.getBroadcast(
            context,
            routineId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    const val ACTION_FIRE_ROUTINE = "com.aslan.assistant.action.FIRE_ROUTINE"
    const val EXTRA_ROUTINE_ID = "extra_routine_id"
}

class RoutineAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent?.action != AutomationRoutineManager.ACTION_FIRE_ROUTINE) return
        val id = intent.getIntExtra(AutomationRoutineManager.EXTRA_ROUTINE_ID, -1)
        if (id >= 0) {
            AutomationRoutineManager.handleFiredRoutine(context.applicationContext, id)
        }
    }
}
