package com.aslan.assistant.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.TrafficStats
import android.provider.Settings
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.speech.TtsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
data class HotspotLimitSettings(
    val limitMb: Int = 500,
    val autoTurnOffViaAccessibility: Boolean = true,
    val warnAt80Percent: Boolean = true
)

data class HotspotUsageSnapshot(
    val isMonitoring: Boolean = false,
    val usedMb: Double = 0.0,
    val limitMb: Int = 500,
    val percentUsed: Int = 0,
    val warned80: Boolean = false,
    val limitReached: Boolean = false,
    val autoDisabledHotspot: Boolean = false,
    val statusNote: String = "İzleme kapalı."
)

enum class DataLimitEval {
    OK,
    WARN_80,
    LIMIT_REACHED
}

/**
 * Real Android TrafficStats-based mobile data / hotspot sharing MB limit watcher.
 * Note on Android OS restrictions: non-root apps cannot block individual hotspot clients by MAC address
 * (TETHER_PRIVILEGED / NETWORK_SETTINGS are system-only), so this provides:
 * 1) Live MB usage & limit tracking with 80% + 100% loud alerts
 * 2) Optional automatic Hotspot-OFF toggle via Aslan's Accessibility Service when limit is reached
 * 3) One-tap launcher straight to Android Hotspot & Tethering Settings
 */
object HotspotAndDataLimitMonitor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var monitorJob: Job? = null

    private val _snapshot = MutableStateFlow(HotspotUsageSnapshot())
    val snapshot: StateFlow<HotspotUsageSnapshot> = _snapshot.asStateFlow()

    fun computeDeltaMb(currentBytes: Long, baselineBytes: Long): Double {
        if (currentBytes < 0L || baselineBytes < 0L) return 0.0
        val diff = (currentBytes - baselineBytes).coerceAtLeast(0L)
        return diff / (1024.0 * 1024.0)
    }

    fun evaluateLimit(
        usedMb: Double,
        limitMb: Int,
        warnAt80Percent: Boolean,
        alreadyWarned80: Boolean,
        alreadyLimitReached: Boolean
    ): DataLimitEval {
        val safeLimit = limitMb.coerceAtLeast(10)
        if (!alreadyLimitReached && usedMb >= safeLimit.toDouble()) {
            return DataLimitEval.LIMIT_REACHED
        }
        if (warnAt80Percent && !alreadyWarned80 && !alreadyLimitReached && usedMb >= safeLimit * 0.80) {
            return DataLimitEval.WARN_80
        }
        return DataLimitEval.OK
    }

    private fun readNetworkBytes(): Long {
        val mobTx = TrafficStats.getMobileTxBytes()
        val mobRx = TrafficStats.getMobileRxBytes()
        if (mobTx != TrafficStats.UNSUPPORTED.toLong() && mobRx != TrafficStats.UNSUPPORTED.toLong() && (mobTx + mobRx) > 0L) {
            return mobTx + mobRx
        }
        val totTx = TrafficStats.getTotalTxBytes()
        val totRx = TrafficStats.getTotalRxBytes()
        if (totTx != TrafficStats.UNSUPPORTED.toLong() && totRx != TrafficStats.UNSUPPORTED.toLong()) {
            return totTx + totRx
        }
        return -1L
    }

    fun startMonitoring(context: Context, customLimitMb: Int? = null): Pair<Boolean, String> {
        val appCtx = context.applicationContext
        if (customLimitMb != null && customLimitMb >= 10) {
            SettingsStore.updateHotspotSettings { it.copy(limitMb = customLimitMb.coerceIn(10, 50_000)) }
        }
        val cfg = SettingsStore.hotspotSettings.value
        val baseline = readNetworkBytes()
        if (baseline < 0L) {
            return false to "Bu cihazda TrafficStats ağ sayacı okunamadı."
        }

        monitorJob?.cancel()
        _snapshot.value = HotspotUsageSnapshot(
            isMonitoring = true,
            usedMb = 0.0,
            limitMb = cfg.limitMb,
            percentUsed = 0,
            warned80 = false,
            limitReached = false,
            autoDisabledHotspot = false,
            statusNote = "İzleniyor: 0.0 / ${cfg.limitMb} MB"
        )

        monitorJob = scope.launch {
            var warned80 = false
            var limitReached = false
            var autoOffDone = false
            while (isActive) {
                delay(5_000L)
                val liveCfg = SettingsStore.hotspotSettings.value
                val current = readNetworkBytes()
                val usedMb = computeDeltaMb(current, baseline)
                val pct = ((usedMb / liveCfg.limitMb.coerceAtLeast(10)) * 100.0).toInt().coerceIn(0, 999)

                when (evaluateLimit(usedMb, liveCfg.limitMb, liveCfg.warnAt80Percent, warned80, limitReached)) {
                    DataLimitEval.WARN_80 -> {
                        warned80 = true
                        val warnText = "Dikkat: Veri paylaşım sınırının yüzde 80'ine ulaştınız (%.1f / %d MB).".format(usedMb, liveCfg.limitMb)
                        AppLogger.warn("HotspotLimit", warnText)
                        AssistantForegroundService.postResultFeedback(appCtx, "Aslan Veri Paylaşım Uyarısı", warnText)
                        TtsManager.speak(warnText, flush = true)
                    }
                    DataLimitEval.LIMIT_REACHED -> {
                        limitReached = true
                        val limitText = "Veri paylaşım sınırı doldu! %.1f MB kullanıldı (sınır %d MB).".format(usedMb, liveCfg.limitMb)
                        AppLogger.warn("HotspotLimit", limitText)
                        AssistantForegroundService.postResultFeedback(appCtx, "Aslan: Veri Sınırı Doldu!", limitText)
                        TtsManager.speak(limitText, flush = true)

                        if (liveCfg.autoTurnOffViaAccessibility) {
                            autoOffDone = tryAutoDisableHotspotViaAccessibility(appCtx)
                        }
                    }
                    DataLimitEval.OK -> Unit
                }

                _snapshot.value = HotspotUsageSnapshot(
                    isMonitoring = true,
                    usedMb = usedMb,
                    limitMb = liveCfg.limitMb,
                    percentUsed = pct,
                    warned80 = warned80,
                    limitReached = limitReached,
                    autoDisabledHotspot = autoOffDone,
                    statusNote = when {
                        autoOffDone -> "Sınır doldu (%.1f MB) — Hotspot otomatik kapatıldı.".format(usedMb)
                        limitReached -> "SINIR DOLDU: %.1f / %d MB".format(usedMb, liveCfg.limitMb)
                        else -> "İzleniyor: %.1f / %d MB (%%%d)".format(usedMb, liveCfg.limitMb, pct.coerceAtMost(100))
                    }
                )
            }
        }

        val msg = "Veri paylaşım sınırı izleyicisi başlatıldı: ${cfg.limitMb} MB dolunca sizi uyaracağım" +
            if (cfg.autoTurnOffViaAccessibility) " ve hotspot'u kapatmaya çalışacağım." else "."
        AppLogger.info("HotspotLimit", msg)
        return true to msg
    }

    fun stopMonitoring(): String {
        monitorJob?.cancel()
        monitorJob = null
        val cur = _snapshot.value
        _snapshot.value = cur.copy(isMonitoring = false, statusNote = "İzleme durduruldu.")
        AppLogger.info("HotspotLimit", "Veri paylaşım izleyicisi durduruldu.")
        return "Veri paylaşım sınırı izleyicisi durduruldu."
    }

    fun openHotspotSettings(context: Context): Pair<Boolean, String> {
        val candidates = listOf(
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.TetherSettings")),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) {
                AppLogger.info("Hotspot", "Hotspot / internet paylaşımı ayarları açıldı.")
                return true to "İnternet paylaşımı (Hotspot) ayarları açıldı."
            }
        }
        return false to "Hotspot ayarları açılamadı."
    }

    private suspend fun tryAutoDisableHotspotViaAccessibility(context: Context): Boolean {
        val service = AslanAccessibilityService.getInstance() ?: return false
        openHotspotSettings(context)
        delay(900L)
        val snap = service.captureScreen(includeSelfApp = false)
        // Find an active checked Switch/Toggle for Hotspot / Erişim Noktası
        val toggleNode = snap.nodes.firstOrNull { n ->
            val cls = n.className.lowercase()
            val label = listOfNotNull(n.text, n.contentDescription).joinToString(" ").lowercase()
            val isToggle = cls.contains("switch") || cls.contains("checkbox") || cls.contains("toggle")
            val mentionsHotspot = label.contains("hotspot") || label.contains("erişim noktası") ||
                label.contains("erisim noktasi") || label.contains("ortak erişim") ||
                label.contains("internet paylaşım") || label.contains("kişisel")
            (isToggle && n.isChecked) || (mentionsHotspot && n.isClickable)
        }
        if (toggleNode != null) {
            val res = service.performAction(AccessibilityAction.Click(toggleNode.id), postActionDelayMs = 300L)
            if (res.success) {
                TtsManager.speak("Veri sınırı dolduğu için internet paylaşımı kapatıldı.", flush = true)
                AppLogger.info("HotspotLimit", "Hotspot erişilebilirlik üzerinden kapatıldı (node=${toggleNode.id}).")
                return true
            }
        }
        return false
    }
}
