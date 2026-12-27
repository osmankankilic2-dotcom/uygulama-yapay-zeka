package com.aslan.assistant.data

enum class AssistantRunState(
    val displayLabel: String,
    val contentDescription: String
) {
    IDLE(
        displayLabel = "Hazır",
        contentDescription = "Aslan Asistan hazır, bekliyor"
    ),
    LISTENING(
        displayLabel = "Dinliyor",
        contentDescription = "Aslan Asistan komut dinliyor"
    ),
    RUNNING(
        displayLabel = "Çalışıyor",
        contentDescription = "Aslan Asistan komutu uyguluyor"
    ),
    PAUSED(
        displayLabel = "Duraklatıldı",
        contentDescription = "Aslan Asistan duraklatıldı"
    ),
    ERROR(
        displayLabel = "Hata",
        contentDescription = "Aslan Asistan hata durumunda"
    );

    val isActiveSession: Boolean
        get() = this == LISTENING || this == RUNNING || this == PAUSED
}

enum class FloatingVisibilityMode(val displayLabel: String) {
    HIDDEN("Görev düğmesini gizle"),
    WHEN_RUNNING("Sadece çalışırken göster"),
    ALWAYS("Her zaman göster")
}

enum class FloatingButtonSize(val sizeDp: Int, val displayLabel: String) {
    SMALL(40, "Küçük (40 dp)"),
    MEDIUM(52, "Orta (52 dp)")
}

data class OverlayPosition(
    val xPx: Int = 0,
    val yPx: Int = 0,
    val isCustom: Boolean = false
)

data class OverlaySettings(
    val visibilityMode: FloatingVisibilityMode = FloatingVisibilityMode.WHEN_RUNNING,
    val size: FloatingButtonSize = FloatingButtonSize.SMALL,
    val alpha: Float = 0.78f,
    val position: OverlayPosition = OverlayPosition()
)

data class ServiceStatus(
    val isConnected: Boolean = false,
    val isEnabledInSystem: Boolean = false,
    val reason: String = "Erişilebilirlik durumu denetleniyor.",
    val connectedAtMs: Long? = null,
    val activePackage: String? = null
)

data class VisibleError(
    val id: Long,
    val message: String,
    val timestampMs: Long
)
