package com.aslan.assistant.trigger

import kotlinx.serialization.Serializable

@Serializable
enum class TriggerAction(val displayLabel: String) {
    START("Başlat / Dinle"),
    PAUSE_RESUME("Duraklat / Devam"),
    STOP("Durdur"),
    NONE("Hiçbir şey")
}

@Serializable
data class EventVoice(val engine: String = "", val voice: String = "")

@Serializable
data class ChargeClip(val file: String = "", val label: String = "")

@Serializable
data class BatteryAlert(
    val percent: Int, val phrase: String, val enabled: Boolean = false,
    val voice: EventVoice = EventVoice(), val clip: ChargeClip = ChargeClip()
)

@Serializable
data class TriggerSettings(
    val lowAlert: BatteryAlert = BatteryAlert(20, "Pil {pil}. Şarja takabilirsin."),
    val highAlert: BatteryAlert = BatteryAlert(80, "Pil {pil}. Şarjdan çıkarabilirsin."),
    val plugClip: ChargeClip = ChargeClip(),
    val unplugClip: ChargeClip = ChargeClip(),
    val chargeVoice: EventVoice = EventVoice(),
    val notificationVoice: EventVoice = EventVoice(),
    val callVoice: EventVoice = EventVoice(),
    val announceCalls: Boolean = false,
    val callPhrase: String = "Gelen arama var.",
    val chargeSpeech: Boolean = false,
    val plugPhrase: String = "Şarj başladı. Pil {pil}.",
    val unplugPhrase: String = "Şarj bağlantısı kesildi. Pil {pil}.",
    val volumeTapCount: Int = 2,
    val volumeComboStartEnabled: Boolean = true,
    val volumeUpDoublePressStartEnabled: Boolean = true,
    val volumeUpLongPressStartEnabled: Boolean = true,
    val volumeDownStopEnabled: Boolean = true,
    val volumeUpPauseEnabled: Boolean = true,
    val floatingButtonStartEnabled: Boolean = true,
    val quickTileEnabled: Boolean = true,
    val notificationListenEnabled: Boolean = true,
    val appShortcutEnabled: Boolean = true,
    val voiceStopEnabled: Boolean = true,
    val stopOnScreenLock: Boolean = true,
    val startupSoundEnabled: Boolean = true,
    val startupVibrationEnabled: Boolean = true,
    val startupSpeakListening: Boolean = false,
    val volumeComboAction: TriggerAction = TriggerAction.START,
    val volumeDownActiveAction: TriggerAction = TriggerAction.STOP,
    val volumeUpActiveAction: TriggerAction = TriggerAction.PAUSE_RESUME,
    val floatingTapAction: TriggerAction = TriggerAction.STOP,
    val floatingLongPressAction: TriggerAction = TriggerAction.PAUSE_RESUME
)

object TriggerStopWords {
    private val stopKeywords = setOf(
        "dur",
        "durdur",
        "iptal",
        "iptal et",
        "kapat",
        "stop",
        "cancel"
    )

    fun isStopCommand(rawText: String?): Boolean {
        if (rawText.isNullOrBlank()) return false
        val normalized = rawText.trim().lowercase().replace(Regex("[.,!?]+$"), "").trim()
        return normalized in stopKeywords
    }
}
