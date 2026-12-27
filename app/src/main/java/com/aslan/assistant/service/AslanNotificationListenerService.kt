package com.aslan.assistant.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.aslan.assistant.agent.SensitiveDataMasker
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.speech.EventSpeaker
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CapturedNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postedAtMs: Long,
    val isMessagingApp: Boolean
)

class AslanNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        currentInstance = this
        isConnected = true
        AppLogger.info("NotificationListener", "Bildirim ve mesaj okuyucu servisi bağlandı.")
        refreshActiveList()
    }

    override fun onListenerDisconnected() {
        if (currentInstance === this) currentInstance = null
        isConnected = false
        AppLogger.warn("NotificationListener", "Bildirim okuyucu servisi bağlantısı kesildi.")
        super.onListenerDisconnected()
        if (isPermissionGranted(this)) reconnect(this)
    }

    override fun onDestroy() {
        if (currentInstance === this) currentInstance = null
        isConnected = false
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == applicationContext.packageName) return
        if (sbn.isOngoing) return

        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 ||
            sbn.notification.visibility == Notification.VISIBILITY_SECRET) return
        val item = extractNotification(sbn) ?: return
        val previous = _recentNotifications.value.firstOrNull { it.key == item.key }
        addOrUpdate(item)
        if (previous?.title == item.title && previous.text == item.text) return

        val capSettings = SettingsStore.capabilitySettings.value
        if (!capSettings.autoReadIncomingNotifications) return
        if (capSettings.autoReadMessagingOnly && !item.isMessagingApp) return

        val maskOn = SettingsStore.securitySettings.value.maskSensitiveData
        val safeTitle = SensitiveDataMasker.mask(item.title, maskOn)
        val safeText = SensitiveDataMasker.mask(item.text, maskOn)
        val spoken = "${item.appLabel} uygulamasından ${safeTitle}: ${safeText.take(180)}"
        AppLogger.info("NotificationReader", "Gelen bildirim ses sırasına eklendi (${item.appLabel}).")
        EventSpeaker.say(this, SettingsStore.triggerSettings.value.notificationVoice, spoken)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val key = sbn.key
        _recentNotifications.value = _recentNotifications.value.filterNot { it.key == key }
    }

    private fun refreshActiveList() {
        val items = runCatching {
            activeNotifications.orEmpty()
                .filter { !it.isOngoing && it.packageName != applicationContext.packageName &&
                    it.notification.visibility != Notification.VISIBILITY_SECRET &&
                    it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
                .mapNotNull { extractNotification(it) }
                .sortedByDescending { it.postedAtMs }
                .take(MAX_STORED)
        }.getOrDefault(emptyList())
        _recentNotifications.value = items
    }

    private fun extractNotification(sbn: StatusBarNotification): CapturedNotification? {
        val extras = sbn.notification?.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val text = bigText.ifBlank {
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        }
        if (title.isBlank() && text.isBlank()) return null

        val pkg = sbn.packageName
        val appLabel = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))

        val isMsg = pkg in MESSAGING_PACKAGES ||
            sbn.notification.category == Notification.CATEGORY_MESSAGE ||
            sbn.notification.category == Notification.CATEGORY_EMAIL

        return CapturedNotification(
            key = sbn.key,
            packageName = pkg,
            appLabel = appLabel,
            title = title.ifBlank { appLabel },
            text = text,
            postedAtMs = sbn.postTime,
            isMessagingApp = isMsg
        )
    }

    companion object {
        private const val MAX_STORED = 25
        private val MESSAGING_PACKAGES = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.android.mms",
            "com.instagram.android",
            "com.facebook.orca",
            "org.thoughtcrime.securesms",
            "com.google.android.gm",
            "com.microsoft.office.outlook",
            "com.turkcell.bip"
        )

        @Volatile
        private var currentInstance: AslanNotificationListenerService? = null

        @Volatile
        var isConnected: Boolean = false
            private set

        private val _recentNotifications = MutableStateFlow<List<CapturedNotification>>(emptyList())
        val recentNotifications: StateFlow<List<CapturedNotification>> = _recentNotifications.asStateFlow()

        private fun addOrUpdate(item: CapturedNotification) {
            val filtered = _recentNotifications.value.filterNot { it.key == item.key }
            _recentNotifications.value = (listOf(item) + filtered).take(MAX_STORED)
        }

        fun clearAllNotifications(): Pair<Boolean, String> {
            val svc = currentInstance
                ?: return false to "Bildirim erişimi bağlı değil."
            return runCatching {
                val count = svc.activeNotifications?.count { it.isClearable && !it.isOngoing } ?: 0
                svc.cancelAllNotifications()
                _recentNotifications.value = emptyList()
                val msg = if (count > 0) {
                    "$count bildirim anında temizlendi."
                } else {
                    "Tüm temizlenebilir bildirimler kapatıldı."
                }
                AppLogger.info("NotificationListener", msg)
                true to msg
            }.getOrElse { err ->
                AppLogger.error("NotificationListener", "Bildirimler temizlenemedi", err)
                false to "Bildirimler temizlenemedi: ${err.message}"
            }
        }

        fun clearNotificationsForApp(appQuery: String): Pair<Boolean, String> {
            val svc = currentInstance ?: return false to "Bildirim erişimi bağlı değil."
            val norm = AppMatchEngine.normalize(appQuery)
            return runCatching {
                val matches = _recentNotifications.value.filter {
                    AppMatchEngine.normalize(it.appLabel).contains(norm) ||
                        it.packageName.lowercase().contains(norm)
                }
                matches.forEach { svc.cancelNotification(it.key) }
                if (matches.isNotEmpty()) {
                    val keys = matches.map { it.key }.toSet()
                    _recentNotifications.value = _recentNotifications.value.filterNot { it.key in keys }
                    true to "${matches.size} '$appQuery' bildirimi temizlendi."
                } else {
                    false to "'$appQuery' için aktif bildirim bulunamadı."
                }
            }.getOrElse { err ->
                false to "Bildirim temizlenemedi: ${err.message}"
            }
        }

        fun reconnect(context: Context) {
            runCatching { NotificationListenerService.requestRebind(ComponentName(context, AslanNotificationListenerService::class.java)) }
        }

        fun isPermissionGranted(context: Context): Boolean =
            androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

        fun openNotificationListenerSettings(context: Context) {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }.onFailure { err ->
                ErrorNotifier.reportError("NotificationListener", "Bildirim erişimi ayarları açılamadı.", err)
            }
        }

        fun summarizeRecentForSpeech(maxItems: Int = 5): String {
            val items = _recentNotifications.value.take(maxItems)
            if (items.isEmpty()) return "Okunacak aktif bildirim bulunmuyor."
            val maskOn = SettingsStore.securitySettings.value.maskSensitiveData
            return items.joinToString(". ") { n ->
                val t = SensitiveDataMasker.mask(n.title, maskOn)
                val body = SensitiveDataMasker.mask(n.text, maskOn).take(100)
                "${n.appLabel}, $t: $body"
            }
        }
    }
}
