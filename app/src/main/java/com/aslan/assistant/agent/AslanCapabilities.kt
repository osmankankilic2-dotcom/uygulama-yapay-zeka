package com.aslan.assistant.agent

import android.content.Context
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.ModelJob
import com.aslan.assistant.llm.forJob
import com.aslan.assistant.service.*

/** Only local state, no network calls, screen capture or contacts queries. */
internal object AslanCapabilities {
    private val question = Regex("""^(?:(?:sen|aslan|aslan ai|bana|benim icin|bu telefonda|telefonumda|bu uygulamada|peki|su anda|simdi|terminalde|senin) )*(?:ne(?:ler)? yapabili(?:rsin|yorsun|r)|ne is yaparsin|neler yaparsin|ne ise yariyorsun|yeteneklerin(?: neler| nelerdir| ne)?|ozelliklerin(?: neler| nelerdir| ne)?|hangi (?:isleri|gorevleri|islemleri) yapabilirsin|yeteneklerini (?:anlat|say|listele)|yardim)(?: bana| anlat| acaba| soyle)?$""")
    fun matches(text: String) = question.matches(AppMatchEngine.normalize(text).trimEnd('.'))

    data class State(
        val target: String, val terminal: Boolean, val ubuntu: String, val screen: String,
        val calls: String, val sms: String, val notifications: Boolean, val camera: Boolean,
        val hardware: Boolean, val chat: String, val agent: String, val navigation: Boolean
    )

    fun describe(state: State): String = with(state) {
        buildList {
            add("Soru yanıtlayabilir, metin yazabilir, web’de araştırma yapabilir ve saatli görev kurabilirim.")
            if (hardware) add("“Feneri aç”, “Pil kaç?” veya “Şarja takınca hoş geldin söyle” diyebilirsin.")
            if (camera) add("Görsel destekli bir modelle fotoğraf ve belge inceleyebilirim.")
            add(if (terminal) "$target ortamında komut çalıştırabilirim. “Terminalde hangi paketler yüklü?” diye sor." else "Terminal ajanı kapalı. Terminal ve OpenCode ayarlarından açabilirsin.")
            add("Ubuntu ve OpenCode $ubuntu.")
            add("Telefon araması $calls. SMS $sms. “Birini ara” veya “Birine mesaj at” dersen eksik bilgileri sorarım.")
            add(if (notifications) "Bildirimleri okuyabilirim." else "Bildirimleri okumak için bildirim erişimi gerekiyor.")
            add("Ekran yönetimi $screen." + if (navigation) " İzinlerle uygulama açabilir, WhatsApp mesajı hazırlayabilirim." else " Uygulamalar arası geçiş kapalı.")
            add("Sohbet modelin $chat. Görev modelin $agent.")
        }.joinToString("\n")
    }

    fun current(context: Context): String {
        val cfg = SettingsStore.terminalSettings.value
        val llm = SettingsStore.llmSettings.value
        val caps = SettingsStore.capabilitySettings.value
        fun job(j: ModelJob): String {
            val settings = llm.forJob(j)
            return settings.activeProvider.shortLabel + " / " + settings.modelFor(settings.activeProvider)
        }
        val permission = when {
            !caps.allowContactsAndCalls -> "ayarlardan kapalı"
            !PhoneAndContactsManager.hasCallPermission(context) -> "için telefon izni gerekiyor"
            !PhoneAndContactsManager.hasContactsPermission(context) -> "numara ile hazır, rehber için kişiler izni gerekiyor"
            else -> "hazır"
        }
        return describe(State(cfg.selectedTarget.displayLabel, cfg.terminalEnabled && cfg.allowAgentTerminalExecution,
            when {
                !UbuntuTerminal.supported(context) -> "bu cihazla uyumlu değil"
                !UbuntuTerminal.installed(context) -> "pakette var, Terminal ve OpenCode bölümünden kurulabilir"
                !cfg.openCodeAgentEnabled || !cfg.terminalEnabled -> "kurulu, asistan bağlantısı kapalı"
                else -> "kurulu, Termux gerekmiyor"
            }, when {
                !SettingsStore.securitySettings.value.allowScreenUiControl -> "kapalı"
                AslanAccessibilityService.getInstance() == null -> "için erişilebilirlik izni gerekiyor"
                else -> "açık"
            }, permission, when {
                !caps.allowContactsAndCalls -> "kapalı"
                !ContactReminder.hasSmsSendPermission(context) -> "için gönderme izni gerekiyor"
                else -> "gönderebilirim"
            }, AslanNotificationListenerService.isConnected, caps.allowCameraVision, caps.allowHardwareControls,
            job(ModelJob.CHAT), job(ModelJob.AGENT), llm.allowCrossAppNavigation))
    }
}
