package com.aslan.assistant.data

import android.content.Context
import android.content.SharedPreferences
import com.aslan.assistant.agent.SecuritySettings
import com.aslan.assistant.llm.EndpointRepository
import com.aslan.assistant.llm.LlmSettings
import com.aslan.assistant.llm.ModelInfo
import com.aslan.assistant.llm.ProviderType
import com.aslan.assistant.service.DeviceCapabilitySettings
import com.aslan.assistant.service.GoogleToolsSettings
import com.aslan.assistant.service.HotspotLimitSettings
import com.aslan.assistant.service.TerminalSettings
import com.aslan.assistant.speech.SpeechSettings
import com.aslan.assistant.speech.TtsManager
import com.aslan.assistant.trigger.TriggerSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class AppThemeMode(val displayLabel: String) {
    SYSTEM("Sistem"),
    LIGHT("Açık"),
    DARK("Koyu")
}

@Serializable
data class SettingsBackupPayload(
    val version: Int = 8,
    val overlayVisibility: String,
    val overlaySize: String,
    val overlayAlpha: Float,
    val allowScreenshot: Boolean,
    val themeMode: AppThemeMode,
    val triggerSettings: TriggerSettings,
    val llmSettings: LlmSettings,
    val securitySettings: SecuritySettings,
    val speechSettings: SpeechSettings,
    val capabilitySettings: DeviceCapabilitySettings = DeviceCapabilitySettings(),
    val googleToolsSettings: GoogleToolsSettings = GoogleToolsSettings(),
    val hotspotSettings: HotspotLimitSettings = HotspotLimitSettings(),
    val terminalSettings: TerminalSettings = TerminalSettings(),
    val endpointsJson: String
)

object SettingsStore {
    private const val PREFS_NAME = "aslan_settings"
    private const val KEY_OVERLAY_VISIBILITY = "overlay_visibility"
    private const val KEY_OVERLAY_SIZE = "overlay_size"
    private const val KEY_OVERLAY_ALPHA = "overlay_alpha"
    private const val KEY_OVERLAY_X = "overlay_x"
    private const val KEY_OVERLAY_Y = "overlay_y"
    private const val KEY_OVERLAY_CUSTOM_POS = "overlay_custom_pos"
    private const val KEY_ALLOW_SCREENSHOT = "allow_screenshot"
    private const val KEY_TRIGGER_SETTINGS = "trigger_settings_json"
    private const val KEY_LLM_SETTINGS = "llm_settings_json"
    private const val KEY_SECURITY_SETTINGS = "security_settings_json"
    private const val KEY_SPEECH_SETTINGS = "speech_settings_json"
    private const val KEY_CAPABILITY_SETTINGS = "capability_settings_json"
    private const val KEY_GOOGLE_TOOLS_SETTINGS = "google_tools_settings_json"
    private const val KEY_HOTSPOT_SETTINGS = "hotspot_settings_json"
    private const val KEY_TERMINAL_SETTINGS = "terminal_settings_json"
    private const val KEY_V6_SILENCE_MIGRATED = "v6_silence_migrated"
    private const val KEY_V8_FAST_VOICE_MIGRATED = "v8_fast_voice_migrated"
    private const val KEY_CACHED_MODELS = "cached_models_json"
    private const val KEY_ONBOARDING_DONE = "onboarding_completed"
    private const val KEY_THEME_MODE = "theme_mode"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private lateinit var prefs: SharedPreferences

    private val _overlaySettings = MutableStateFlow(OverlaySettings())
    val overlaySettings: StateFlow<OverlaySettings> = _overlaySettings.asStateFlow()

    private val _allowScreenshot = MutableStateFlow(false)
    val allowScreenshot: StateFlow<Boolean> = _allowScreenshot.asStateFlow()

    private val _triggerSettings = MutableStateFlow(TriggerSettings())
    val triggerSettings: StateFlow<TriggerSettings> = _triggerSettings.asStateFlow()

    private val _llmSettings = MutableStateFlow(LlmSettings())
    val llmSettings: StateFlow<LlmSettings> = _llmSettings.asStateFlow()

    private val _securitySettings = MutableStateFlow(SecuritySettings())
    val securitySettings: StateFlow<SecuritySettings> = _securitySettings.asStateFlow()

    private val _speechSettings = MutableStateFlow(SpeechSettings())
    val speechSettings: StateFlow<SpeechSettings> = _speechSettings.asStateFlow()

    private val _capabilitySettings = MutableStateFlow(DeviceCapabilitySettings())
    val capabilitySettings: StateFlow<DeviceCapabilitySettings> = _capabilitySettings.asStateFlow()

    private val _googleToolsSettings = MutableStateFlow(GoogleToolsSettings())
    val googleToolsSettings: StateFlow<GoogleToolsSettings> = _googleToolsSettings.asStateFlow()

    private val _hotspotSettings = MutableStateFlow(HotspotLimitSettings())
    val hotspotSettings: StateFlow<HotspotLimitSettings> = _hotspotSettings.asStateFlow()

    private val _terminalSettings = MutableStateFlow(TerminalSettings())
    val terminalSettings: StateFlow<TerminalSettings> = _terminalSettings.asStateFlow()

    private val _cachedModels = MutableStateFlow<Map<String, List<ModelInfo>>>(emptyMap())
    val cachedModels: StateFlow<Map<String, List<ModelInfo>>> = _cachedModels.asStateFlow()

    private val _onboardingCompleted = MutableStateFlow(false)
    val onboardingCompleted: StateFlow<Boolean> = _onboardingCompleted.asStateFlow()

    private val _themeMode = MutableStateFlow(AppThemeMode.DARK)
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        loadAllFromPrefs()
    }

    private fun loadAllFromPrefs() {
        _overlaySettings.value = readOverlaySettings()
        _allowScreenshot.value = prefs.getBoolean(KEY_ALLOW_SCREENSHOT, false)
        var loadedTrigger = decodeOrDefault(KEY_TRIGGER_SETTINGS) { TriggerSettings() }
        if (!prefs.getBoolean(KEY_V8_FAST_VOICE_MIGRATED, false)) {
            if (loadedTrigger.startupSpeakListening) {
                loadedTrigger = loadedTrigger.copy(startupSpeakListening = false)
                prefs.edit()
                    .putString(KEY_TRIGGER_SETTINGS, json.encodeToString(loadedTrigger))
                    .putBoolean(KEY_V8_FAST_VOICE_MIGRATED, true)
                    .apply()
            } else {
                prefs.edit().putBoolean(KEY_V8_FAST_VOICE_MIGRATED, true).apply()
            }
        }
        _triggerSettings.value = loadedTrigger
        _llmSettings.value = decodeOrDefault(KEY_LLM_SETTINGS) { LlmSettings() }
        _securitySettings.value = decodeOrDefault(KEY_SECURITY_SETTINGS) { SecuritySettings() }
        var loadedSpeech = decodeOrDefault(KEY_SPEECH_SETTINGS) { SpeechSettings() }
        if (!prefs.getBoolean(KEY_V6_SILENCE_MIGRATED, false)) {
            if (loadedSpeech.completeSilenceMs == 10_000L) {
                loadedSpeech = loadedSpeech.copy(completeSilenceMs = 6_000L)
                prefs.edit()
                    .putString(KEY_SPEECH_SETTINGS, json.encodeToString(loadedSpeech))
                    .putBoolean(KEY_V6_SILENCE_MIGRATED, true)
                    .apply()
            } else {
                prefs.edit().putBoolean(KEY_V6_SILENCE_MIGRATED, true).apply()
            }
        }
        _speechSettings.value = loadedSpeech
        _capabilitySettings.value = decodeOrDefault(KEY_CAPABILITY_SETTINGS) { DeviceCapabilitySettings() }
        _googleToolsSettings.value = decodeOrDefault(KEY_GOOGLE_TOOLS_SETTINGS) { GoogleToolsSettings() }
        _hotspotSettings.value = decodeOrDefault(KEY_HOTSPOT_SETTINGS) { HotspotLimitSettings() }
        _terminalSettings.value = decodeOrDefault(KEY_TERMINAL_SETTINGS) { TerminalSettings() }
        _cachedModels.value = decodeOrDefault<Map<String,List<ModelInfo>>>(KEY_CACHED_MODELS) { emptyMap() }
            .mapValues { (_, list) -> list.filterNot { it.isPreviewCatalog } }
        _onboardingCompleted.value = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        _themeMode.value = runCatching {
            AppThemeMode.valueOf(prefs.getString(KEY_THEME_MODE, AppThemeMode.DARK.name) ?: "")
        }.getOrDefault(AppThemeMode.DARK)
    }

    fun updateTerminalSettings(transform: (TerminalSettings) -> TerminalSettings) {
        val updated = transform(_terminalSettings.value)
        prefs.edit().putString(KEY_TERMINAL_SETTINGS, json.encodeToString(updated)).apply()
        _terminalSettings.value = updated
    }

    fun updateCapabilitySettings(transform: (DeviceCapabilitySettings) -> DeviceCapabilitySettings) {
        val updated = transform(_capabilitySettings.value)
        prefs.edit().putString(KEY_CAPABILITY_SETTINGS, json.encodeToString(updated)).apply()
        _capabilitySettings.value = updated
    }

    fun updateGoogleToolsSettings(transform: (GoogleToolsSettings) -> GoogleToolsSettings) {
        val updated = transform(_googleToolsSettings.value)
        prefs.edit().putString(KEY_GOOGLE_TOOLS_SETTINGS, json.encodeToString(updated)).apply()
        _googleToolsSettings.value = updated
    }

    fun updateHotspotSettings(transform: (HotspotLimitSettings) -> HotspotLimitSettings) {
        val updated = transform(_hotspotSettings.value)
        prefs.edit().putString(KEY_HOTSPOT_SETTINGS, json.encodeToString(updated)).apply()
        _hotspotSettings.value = updated
    }

    private inline fun <reified T> decodeOrDefault(key: String, defaultFactory: () -> T): T {
        val raw = prefs.getString(key, null) ?: return defaultFactory()
        return runCatching { json.decodeFromString<T>(raw) }.getOrElse { defaultFactory() }
    }

    fun setOnboardingCompleted(completed: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDING_DONE, completed).apply()
        _onboardingCompleted.value = completed
    }

    fun setThemeMode(mode: AppThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
        _themeMode.value = mode
    }

    fun setAllowScreenshot(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ALLOW_SCREENSHOT, enabled).apply()
        _allowScreenshot.value = enabled
        AppLogger.info("Settings", "Ekran görüntüsü gönderimi: ${if (enabled) "Açık" else "Kapalı"}")
    }

    fun updateTriggerSettings(transform: (TriggerSettings) -> TriggerSettings) {
        val updated = transform(_triggerSettings.value)
        prefs.edit().putString(KEY_TRIGGER_SETTINGS, json.encodeToString(updated)).apply()
        _triggerSettings.value = updated
    }

    fun updateLlmSettings(transform: (LlmSettings) -> LlmSettings) {
        val updated = transform(_llmSettings.value)
        prefs.edit().putString(KEY_LLM_SETTINGS, json.encodeToString(updated)).apply()
        _llmSettings.value = updated
    }

    fun updateSecuritySettings(transform: (SecuritySettings) -> SecuritySettings) {
        val updated = transform(_securitySettings.value)
        prefs.edit().putString(KEY_SECURITY_SETTINGS, json.encodeToString(updated)).apply()
        _securitySettings.value = updated
    }

    fun updateSpeechSettings(transform: (SpeechSettings) -> SpeechSettings) {
        val updated = transform(_speechSettings.value)
        prefs.edit().putString(KEY_SPEECH_SETTINGS, json.encodeToString(updated)).apply()
        _speechSettings.value = updated
        TtsManager.applySettings(updated)
    }

    private val compactJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        prettyPrint = false
    }

    @Synchronized
    fun cacheModelsForProvider(provider: ProviderType, models: List<ModelInfo>) {
        val deduped = models.distinctBy { it.id }
        if (_cachedModels.value[provider.name] == deduped) return
        val updated = _cachedModels.value.toMutableMap().apply {
            put(provider.name, deduped)
        }
        prefs.edit().putString(KEY_CACHED_MODELS, compactJson.encodeToString(updated)).apply()
        _cachedModels.value = updated
    }

    fun setOverlayVisibility(mode: FloatingVisibilityMode) {
        prefs.edit().putString(KEY_OVERLAY_VISIBILITY, mode.name).apply()
        _overlaySettings.value = _overlaySettings.value.copy(visibilityMode = mode)
    }

    fun setOverlaySize(size: FloatingButtonSize) {
        prefs.edit().putString(KEY_OVERLAY_SIZE, size.name).apply()
        _overlaySettings.value = _overlaySettings.value.copy(size = size)
    }

    fun setOverlayAlpha(alpha: Float) {
        val clamped = alpha.coerceIn(0.30f, 1.0f)
        prefs.edit().putFloat(KEY_OVERLAY_ALPHA, clamped).apply()
        _overlaySettings.value = _overlaySettings.value.copy(alpha = clamped)
    }

    fun saveOverlayPosition(xPx: Int, yPx: Int) {
        prefs.edit()
            .putInt(KEY_OVERLAY_X, xPx)
            .putInt(KEY_OVERLAY_Y, yPx)
            .putBoolean(KEY_OVERLAY_CUSTOM_POS, true)
            .apply()
        _overlaySettings.value = _overlaySettings.value.copy(
            position = OverlayPosition(xPx = xPx, yPx = yPx, isCustom = true)
        )
    }

    fun resetOverlayPosition() {
        prefs.edit()
            .remove(KEY_OVERLAY_X)
            .remove(KEY_OVERLAY_Y)
            .putBoolean(KEY_OVERLAY_CUSTOM_POS, false)
            .apply()
        _overlaySettings.value = _overlaySettings.value.copy(
            position = OverlayPosition(isCustom = false)
        )
    }

    /**
     * Exports all settings as JSON strictly EXCLUDING all API keys (stored separately in SecureKeyStore).
     */
    fun exportSettingsBackupExcludingKeys(): String {
        val overlay = _overlaySettings.value
        val payload = SettingsBackupPayload(
            overlayVisibility = overlay.visibilityMode.name,
            overlaySize = overlay.size.name,
            overlayAlpha = overlay.alpha,
            allowScreenshot = _allowScreenshot.value,
            themeMode = _themeMode.value,
            triggerSettings = _triggerSettings.value,
            llmSettings = _llmSettings.value,
            securitySettings = _securitySettings.value,
            speechSettings = _speechSettings.value,
            capabilitySettings = _capabilitySettings.value,
            googleToolsSettings = _googleToolsSettings.value,
            hotspotSettings = _hotspotSettings.value,
            terminalSettings = _terminalSettings.value,
            endpointsJson = EndpointRepository.exportEndpointsJson()
        )
        return json.encodeToString(payload)
    }

    fun importSettingsBackup(rawJson: String): Boolean {
        val payload = runCatching { json.decodeFromString<SettingsBackupPayload>(rawJson) }.getOrNull()
            ?: return false
        setOverlayVisibility(
            runCatching { FloatingVisibilityMode.valueOf(payload.overlayVisibility) }
                .getOrDefault(FloatingVisibilityMode.WHEN_RUNNING)
        )
        setOverlaySize(
            runCatching { FloatingButtonSize.valueOf(payload.overlaySize) }
                .getOrDefault(FloatingButtonSize.SMALL)
        )
        setOverlayAlpha(payload.overlayAlpha)
        setAllowScreenshot(payload.allowScreenshot)
        setThemeMode(payload.themeMode)
        updateTriggerSettings { payload.triggerSettings }
        updateLlmSettings { payload.llmSettings }
        updateSecuritySettings { payload.securitySettings }
        updateSpeechSettings { payload.speechSettings }
        updateCapabilitySettings { payload.capabilitySettings }
        updateGoogleToolsSettings { payload.googleToolsSettings }
        updateHotspotSettings { payload.hotspotSettings }
        updateTerminalSettings { payload.terminalSettings }
        EndpointRepository.importEndpointsJson(payload.endpointsJson)
        AppLogger.info("Settings", "Ayar yedeği başarıyla geri yüklendi (API anahtarları hariç).")
        return true
    }

    fun resetAllSettings(keepOnboarding: Boolean = true) {
        val onboard = if (keepOnboarding) _onboardingCompleted.value else false
        prefs.edit().clear().putBoolean(KEY_ONBOARDING_DONE, onboard).apply()
        EndpointRepository.resetToAssetDefaults()
        loadAllFromPrefs()
        TtsManager.applySettings(_speechSettings.value)
        AppLogger.info("Settings", "Tüm ayarlar varsayılanlara sıfırlandı.")
    }

    private fun readOverlaySettings(): OverlaySettings {
        val visibilityName = prefs.getString(KEY_OVERLAY_VISIBILITY, FloatingVisibilityMode.WHEN_RUNNING.name)
        val visibility = runCatching { FloatingVisibilityMode.valueOf(visibilityName ?: "") }
            .getOrDefault(FloatingVisibilityMode.WHEN_RUNNING)

        val sizeName = prefs.getString(KEY_OVERLAY_SIZE, FloatingButtonSize.SMALL.name)
        val size = runCatching { FloatingButtonSize.valueOf(sizeName ?: "") }
            .getOrDefault(FloatingButtonSize.SMALL)

        val alpha = prefs.getFloat(KEY_OVERLAY_ALPHA, 0.78f).coerceIn(0.30f, 1.0f)
        val isCustom = prefs.getBoolean(KEY_OVERLAY_CUSTOM_POS, false)
        val xPx = prefs.getInt(KEY_OVERLAY_X, 0)
        val yPx = prefs.getInt(KEY_OVERLAY_Y, 0)

        return OverlaySettings(
            visibilityMode = visibility,
            size = size,
            alpha = alpha,
            position = OverlayPosition(xPx = xPx, yPx = yPx, isCustom = isCustom)
        )
    }
}
