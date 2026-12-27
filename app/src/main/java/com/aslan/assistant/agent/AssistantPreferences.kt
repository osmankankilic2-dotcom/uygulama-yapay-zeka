package com.aslan.assistant.agent

import android.content.Context
import com.aslan.assistant.data.AppThemeMode
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.service.AppMatchEngine
import com.aslan.assistant.service.ChargeAnnouncementService
import com.aslan.assistant.ui.SettingsCategory
import kotlinx.coroutines.flow.MutableStateFlow

internal object AssistantPreferences {
    data class Change(val key: String, val value: String)
    val requestedPage = MutableStateFlow<SettingsCategory?>(null)
    private val pages = mapOf(
        "genel" to SettingsCategory.GENERAL, "aslan" to SettingsCategory.GENERAL,
        "ses" to SettingsCategory.SPEECH, "arama" to SettingsCategory.PHONE,
        "arama ve sms" to SettingsCategory.PHONE, "bildirim" to SettingsCategory.PHONE,
        "baslatma tuslari" to SettingsCategory.TRIGGER, "tus" to SettingsCategory.TRIGGER,
        "sarj" to SettingsCategory.AUTOMATION, "rutin" to SettingsCategory.AUTOMATION,
        "yetki" to SettingsCategory.SECURITY, "guvenlik" to SettingsCategory.SECURITY,
        "saglayici" to SettingsCategory.AI, "api" to SettingsCategory.AI,
        "model" to SettingsCategory.JOBS, "modeller" to SettingsCategory.JOBS,
        "terminal" to SettingsCategory.TERMINAL, "opencode" to SettingsCategory.TERMINAL,
        "open code" to SettingsCategory.TERMINAL, "ubuntu" to SettingsCategory.TERMINAL,
        "gmail" to SettingsCategory.GOOGLE, "youtube" to SettingsCategory.GOOGLE,
        "google" to SettingsCategory.GOOGLE
    )
    private val toggles = mapOf(
        "sarj duyurusunu" to "charge", "sarj sesini" to "charge",
        "arama duyurusunu" to "announce_calls", "gelen arama duyurusunu" to "announce_calls",
        "bildirim okumayi" to "auto_read_notifications", "otomatik bildirim okumayi" to "auto_read_notifications",
        "otomatik web arastirmasini" to "auto_web_research", "hizli komutlari" to "fast_path",
        "baslangic sesini" to "startup_sound", "baslangic titresimini" to "startup_vibration",
        "onceki uygulamaya donmeyi" to "return_to_previous_app"
    )
    fun parse(text: String): Change? {
        if (text.length > 120 || text.trimEnd().endsWith("?")) return null
        val n = AppMatchEngine.normalize(text).trimEnd('.').removePrefix("aslan ").removePrefix("lutfen ")
        val page = n.removeSuffix(" ayarlarini ac")
        if (page != n && page in pages) return Change("page",page)
        if (n == "asistan ayarlarini ac" || n == "kendi ayarlarini ac") return Change("page","genel")
        when (n) {
            "koyu temayi ac", "koyu temaya gec", "karanlik moda gec" -> return Change("theme","DARK")
            "acik temayi ac", "acik temaya gec", "aydinlik moda gec" -> return Change("theme","LIGHT")
            "sistem temasini kullan" -> return Change("theme","SYSTEM")
        }
        Regex("""^(?:konusma|okuma) hizini (\d(?:[.,]\d{1,2})?) (?:yap|ayarla)$""").matchEntire(
            AppMatchEngine.normalize(text.replace(',','.')).removePrefix("aslan ").trimEnd('.')
        )?.let { return Change("speed",it.groupValues[1]) }
        Regex("""^sessizlik suresini (\d{1,2}) saniye (?:yap|ayarla)$""").matchEntire(n)?.let {
            return Change("silence_sec",it.groupValues[1])
        }
        val target = toggles[n.substringBeforeLast(' ')] ?: return null
        return when(n.substringAfterLast(' ')) {
            "ac" -> Change(target,"true")
            "kapat" -> Change(target,"false")
            else -> null
        }
    }

    fun applyChange(context: Context, change: Change): String {
        val (key, value) = change
        val enabled = value == "true"
        val name = when (key) {
            "page" -> {
                val page = pages.getValue(value)
                requestedPage.value = page
                return "Aslan’ı öne getirdiğinde ${page.label} ayarlarını görebilirsin."
            }
            "theme" -> {
                val theme = AppThemeMode.valueOf(value)
                SettingsStore.setThemeMode(theme)
                return "Tema seçimi • ${theme.displayLabel}"
            }
            "speed" -> {
                val speed = value.toFloatOrNull()?.takeIf { it in 0.5f..2f } ?: return "0,5 ile 2 arasında hız seçin."
                SettingsStore.updateSpeechSettings { it.copy(ttsSpeechRate = speed) }
                return "Konuşma hızı $speed olarak ayarlandı."
            }
            "silence_sec" -> {
                val sec = value.toIntOrNull()?.takeIf { it in 3..15 } ?: return "3 ile 15 saniye arasında süre seçin."
                SettingsStore.updateSpeechSettings { it.copy(completeSilenceMs = sec * 1000L) }
                return "Sessizlik süresi $sec saniye olarak ayarlandı."
            }
            "charge" -> {
                SettingsStore.updateTriggerSettings { it.copy(chargeSpeech = enabled) }
                ChargeAnnouncementService.update(context)
                "Şarj duyurusu"
            }
            "auto_web_research" -> {
                SettingsStore.updateLlmSettings { it.copy(autoWebResearchEnabled = enabled) }
                "Otomatik web araştırması"
            }
            "auto_read_notifications" -> {
                SettingsStore.updateCapabilitySettings { it.copy(autoReadIncomingNotifications = enabled) }
                if (enabled && !com.aslan.assistant.service.AslanNotificationListenerService.isConnected)
                    return "Tercih kaydedildi. Okuma için Android bildirim erişimini açın."
                "Otomatik bildirim okuma"
            }
            "announce_calls" -> {
                SettingsStore.updateTriggerSettings { it.copy(announceCalls = enabled) }
                if (enabled && context.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    return "Tercih kaydedildi. Arama duyurusu için telefon durumu izni gerekiyor."
                "Arama duyurusu"
            }
            "fast_path" -> {
                SettingsStore.updateLlmSettings { it.copy(fastLocalPathEnabled = enabled) }
                "Hızlı komutlar"
            }
            "return_to_previous_app" -> {
                SettingsStore.updateLlmSettings { it.copy(returnToPreviousAppAfterTask = enabled) }
                "Önceki uygulamaya dönme"
            }
            "startup_sound" -> {
                SettingsStore.updateTriggerSettings { it.copy(startupSoundEnabled = enabled) }
                "Başlangıç sesi"
            }
            "startup_vibration" -> {
                SettingsStore.updateTriggerSettings { it.copy(startupVibrationEnabled = enabled) }
                "Başlangıç titreşimi"
            }
            else -> return "Bu seçenek elle ayarlanır."
        }
        return name + if (enabled) " açıldı." else " kapatıldı."
    }
}
