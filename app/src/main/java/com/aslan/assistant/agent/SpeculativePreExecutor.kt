package com.aslan.assistant.agent

import android.content.Context
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.ProviderType
import com.aslan.assistant.llm.SharedHttpClient
import com.aslan.assistant.service.AppLauncher
import com.aslan.assistant.service.AppMatchEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Speculative Background Pre-Executor:
 * While the user is STILL speaking their command, safely prepares reversible, non-destructive
 * actions (pre-warming the active LLM's TLS connection and pre-opening the mentioned target app)
 * so by the time the user finishes speaking, the target app is ALREADY open on screen!
 */
object SpeculativePreExecutor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var launchedThisUtterance: String? = null

    @Volatile
    private var launchedAtMs: Long = 0L

    private val _livePrepNotice = MutableStateFlow<String?>(null)
    val livePrepNotice: StateFlow<String?> = _livePrepNotice.asStateFlow()

    @Volatile private var verifiedPackage: String? = null
    fun resetForNewUtterance() {
        verifiedPackage = null
        launchedThisUtterance = null
        launchedAtMs = 0L
        _livePrepNotice.value = null
    }

    fun wasRecentlyPreOpened(appCanonical: String, withinMs: Long = 12_000L): Boolean {
        val last = launchedThisUtterance ?: return false
        val pkg = verifiedPackage ?: return false
        return last.equals(appCanonical, ignoreCase = true) && AppLauncher.foreground() == pkg &&
            (System.currentTimeMillis() - launchedAtMs) <= withinMs
    }

    fun prewarmActiveLlm() {
        val llm = SettingsStore.llmSettings.value
        val url = when (llm.activeProvider) {
            ProviderType.DEFAULT_ENDPOINTS -> return
            ProviderType.GEMINI -> "https://generativelanguage.googleapis.com"
            ProviderType.OPENCODE_ZEN -> "https://opencode.ai/zen/v1/models"
            ProviderType.OPENCODE_LOCAL, ProviderType.OPENCLAW_LOCAL, ProviderType.FAKE_LOCAL_TEST -> return
            else -> llm.baseUrlFor(llm.activeProvider)
        }
        if (url.startsWith("https://")) {
            scope.launch { SharedHttpClient.prewarmUrl(url) }
        }
    }

    /**
     * Pure, unit-tested detector for safe reversible app pre-launches from live partial speech.
     * Triggers ONLY when the user clearly names an app + an action/locative cue (e.g. "WhatsApp'ta...",
     * "WhatsApp'ı aç...", "YouTube'da...", "Instagram'ı aç...", "Gmail'i aç...", "Drive'ı aç..."),
     * NEVER triggering on irreversible actions (send/delete/call/pay).
     */
    internal fun detectSafeAppPreLaunch(partialSpeech: String): String? {
        val norm = AppMatchEngine.normalize(partialSpeech)
        if (norm.length < 7) return null

        // Do not pre-open an app if the user is setting a scheduled/location rule for later!
        if (norm.contains("saat ") || norm.contains("geldigimde") || norm.contains("ciktigimda") ||
            norm.contains("her gun") || norm.contains("yarin") || norm.contains("sinir") || norm.contains("limit")
        ) {
            return null
        }

        for ((cueList, appName) in APP_PRELAUNCH_CUES) {
            if (cueList.any { norm.contains(it) }) {
                return appName
            }
        }
        return null
    }

    fun onLivePartialSpeech(context: Context, partialSpeech: String) {
        if (context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == true) return
        if (!SettingsStore.llmSettings.value.fastLocalPathEnabled) return
        if (!SettingsStore.llmSettings.value.allowCrossAppNavigation) return
        if (!SettingsStore.securitySettings.value.allowScreenUiControl) return
        if (launchedThisUtterance != null) return

        val appToOpen = detectSafeAppPreLaunch(partialSpeech) ?: return
        verifiedPackage = null
        launchedThisUtterance = appToOpen
        launchedAtMs = System.currentTimeMillis()

        val appCtx = context.applicationContext
        scope.launch {
            val res = AppLauncher.launchByNameOrPackage(appCtx, appToOpen)
            if (launchedThisUtterance != appToOpen) return@launch
            verifiedPackage = res.launchedPackage.takeIf { res.success }
            if (res.success) {
                _livePrepNotice.value = "Arka planda hazırlandı: $appToOpen açıldı"
                AppLogger.info("Speculative", "Kullanıcı konuşurken arka planda ön-açılış yapıldı: $appToOpen")
            } else {
                launchedThisUtterance = null
            }
        }
    }

    private val APP_PRELAUNCH_CUES: List<Pair<List<String>, String>> = listOf(
        listOf("whatsappi ac", "whatsapp ac", "whatsappta", "whatsapptan", "whatsapp tan", "whatsapp ta") to "WhatsApp",
        listOf("youtubei ac", "youtube ac", "youtubeda", "youtube da", "youtube u ac") to "YouTube",
        listOf("instagrami ac", "instagram ac", "instagramda", "instagram da") to "Instagram",
        listOf("telegrami ac", "telegram ac", "telegramda", "telegram da") to "Telegram",
        listOf("gmaili ac", "gmail ac", "gmailde", "gmail de") to "Gmail",
        listOf("google drivei ac", "drivei ac", "google drive ac", "driveda") to "Google Drive",
        listOf("fotograflari ac", "google fotograflar") to "Google Fotoğraflar",
        listOf("ayarlari ac", "ayarlara gir") to "Ayarlar",
        listOf("spotifyi ac", "spotify ac", "spotifyda") to "Spotify",
        listOf("chromeu ac", "chrome ac", "chromeda") to "Chrome",
        listOf("haritalari ac", "google haritalar", "haritalarda") to "Haritalar"
    )
}
