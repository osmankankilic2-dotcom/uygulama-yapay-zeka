package com.aslan.assistant.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.agent.ConfirmationStrictness
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.AppThemeMode
import com.aslan.assistant.data.FloatingButtonSize
import com.aslan.assistant.data.FloatingVisibilityMode
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.service.AslanNotificationListenerService
import com.aslan.assistant.service.PhoneAndContactsManager
import com.aslan.assistant.service.SmsReader
import com.aslan.assistant.speech.OfflineLanguageChecker
import com.aslan.assistant.speech.StepNarrationMode
import com.aslan.assistant.speech.SttEngineMode
import com.aslan.assistant.speech.TtsManager
import com.aslan.assistant.trigger.DefaultAssistantHelper
import com.aslan.assistant.trigger.TriggerAction
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class SettingsCategory(val label: String) {
    GENERAL("Genel"),
    PHONE("Arama ve SMS"),
    AUTOMATION("Rutinler ve Şarj"),
    SPEECH("Ses"),
    TRIGGER("Başlatma Tuşları"),
    SECURITY("Yetki ve Güvenlik"),
    AI("Sağlayıcılar ve API"),
    JOBS("Modeller ve Yedekler"),
    TERMINAL("Terminal ve OpenCode"),
    GOOGLE("Gmail ve YouTube")
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    initialCategory: SettingsCategory = SettingsCategory.GENERAL,
    onOpenTerminal: () -> Unit = {},
    onReopenOnboarding: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeCategory by rememberSaveable(initialCategory) { mutableStateOf(initialCategory) }
    var feedbackBanner by remember { mutableStateOf<String?>(null) }
    var showManualTest by rememberSaveable { mutableStateOf(false) }
    var showFullAuthorityRiskDialog by remember { mutableStateOf(false) }
    var showTerminalFullRiskDialog by remember { mutableStateOf(false) }
    var showAdvancedAudioModels by rememberSaveable { mutableStateOf(false) }

    val triggers by SettingsStore.triggerSettings.collectAsStateWithLifecycle()
    val overlay by SettingsStore.overlaySettings.collectAsStateWithLifecycle()
    val speech by SettingsStore.speechSettings.collectAsStateWithLifecycle()
    val security by SettingsStore.securitySettings.collectAsStateWithLifecycle()
    val capabilities by SettingsStore.capabilitySettings.collectAsStateWithLifecycle()
    val terminalSettings by SettingsStore.terminalSettings.collectAsStateWithLifecycle()
    val terminalEnv by com.aslan.assistant.service.AslanTerminalEngine.envStatus.collectAsStateWithLifecycle()
    val learnedSkills by com.aslan.assistant.agent.SkillMemoryEngine.skills.collectAsStateWithLifecycle()
    val themeMode by SettingsStore.themeMode.collectAsStateWithLifecycle()

    var permRefreshTick by remember { mutableStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { permRefreshTick++ }
    val multiPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permRefreshTick++
        val grantedNames = results.filterValues { it }.keys
        val deniedNames = results.filterValues { !it }.keys
        if (grantedNames.isNotEmpty()) {
            feedbackBanner = "İzinler onaylandı (${grantedNames.size})."
        }
        if (deniedNames.isNotEmpty()) {
            ErrorNotifier.reportError("Permissions", "Bazı izinler verilmedi. İstediğiniz zaman cihaz Ayarlarından açabilirsiniz.")
        }
    }

    if (showFullAuthorityRiskDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showFullAuthorityRiskDialog = false },
            title = { Text("Yüksek Risk Uyarısı: Ekran Tam Yetkili Mod") },
            text = {
                Text(
                    "Ekran kontrolünde Tam Yetkili (Otonom) Mod açıldığında Aslan AI Asistan; mesaj gönderme, arama yapma, uygulama ayarlarını değiştirme ve ekran işlemlerinde onay sormadan işlem yapar.\n\n" +
                        "• Otomatik arama ve SMS için Android izinlerini verin. Bu mod açıkken oluşturduğunuz arama ve SMS görevleri zamanı geldiğinde onay beklemez.\n\n" +
                        "• Yapay zekâ hata yapabilir; alıcıyı ve mesajı açıkça belirtin. Sorumluluk kullanıcıya aittir.\n" +
                        "• Parola alanları her durumda asla okunmaz ve doldurulmaz.\n\n" +
                        "Bu riskleri bilerek Ekran Tam Yetkili Modu açmak istiyor musunuz?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        SettingsStore.updateSecuritySettings {
                            it.copy(
                                fullAuthorityAutonomousMode = true,
                                screenControlPermissionLevel = com.aslan.assistant.agent.ControlPermissionLevel.FULL_AUTONOMOUS
                            )
                        }
                        showFullAuthorityRiskDialog = false
                        feedbackBanner = "Ekran Kontrolü Tam Yetkili (Otonom) moda alındı."
                        AppLogger.warn("Security", "Kullanıcı Ekran Tam Yetkili Modu onayladı.")
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Riski Biliyorum, Aç") }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showFullAuthorityRiskDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Vazgeç") }
            }
        )
    }

    if (showTerminalFullRiskDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showTerminalFullRiskDialog = false },
            title = { Text("Yüksek Risk Uyarısı: Terminal Tam Yetkili Mod") },
            text = {
                Text(
                    "Terminal için Tam Yetkili Mod açıldığında Aslan AI; paket kurulumu, dosya silme/yazma ve betik çalıştırma komutlarını onay sormadan yürütür.\n\n" +
                        "• Yıkıcı sistem koruma engelleri (rm -rf / vb.) her zaman aktif kalır.\n" +
                        "• İstediğiniz an Orta Yetki veya Her Adımda Sor seçeneğine dönebilirsiniz.\n\n" +
                        "Terminal Tam Yetkili Modunu açmak istiyor musunuz?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        SettingsStore.updateSecuritySettings {
                            it.copy(terminalPermissionLevel = com.aslan.assistant.agent.ControlPermissionLevel.FULL_AUTONOMOUS)
                        }
                        showTerminalFullRiskDialog = false
                        feedbackBanner = "Terminal Tam Yetkili (Otonom) moda alındı."
                        AppLogger.warn("Security", "Kullanıcı Terminal Tam Yetkili Modunu onayladı.")
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Riski Biliyorum, Aç") }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showTerminalFullRiskDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Vazgeç") }
            }
        )
    }

    if (showManualTest) {
        BackHandler(enabled = true) {
            showManualTest = false
        }
        Column(modifier = modifier.fillMaxSize()) {
            OutlinedButton(
                onClick = { showManualTest = false },
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .defaultMinSize(minHeight = 48.dp)
            ) { Text("← Ayarlara Dön") }
            ManualTestScreen(modifier = Modifier.weight(1f))
        }
        return
    }

    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 12.dp)
    ) {
        SecondaryScrollableTabRow(selectedTabIndex = activeCategory.ordinal, edgePadding = 0.dp) {
            SettingsCategory.entries.forEach { category ->
                Tab(
                    selected = activeCategory == category,
                    onClick = { activeCategory = category },
                    text = { Text(category.label) }
                )
            }
        }

        val sectionScroll = rememberScrollState()
        androidx.compose.runtime.LaunchedEffect(activeCategory) {
            sectionScroll.scrollTo(0)
            feedbackBanner = null
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(sectionScroll).padding(vertical=12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(when(activeCategory) {
            SettingsCategory.TERMINAL -> "Komut ortamını seç veya OpenCode’u kur."
            SettingsCategory.JOBS -> "Sohbet, telefon ajanı ve görseller için ayrı modeller seç."
            SettingsCategory.AI -> "Sağlayıcını bağla ve modellerini yenile."
            SettingsCategory.AUTOMATION -> "Pil uyarıları, ses kayıtları ve zamanlanmış işler."
            SettingsCategory.SECURITY -> "Telefon ve terminal onaylarını ayrı yönet."
            SettingsCategory.PHONE -> "Arama, SMS ve bildirim izinleri."
            SettingsCategory.SPEECH -> "Dinleme, konuşma hızı ve ses seçenekleri."
            SettingsCategory.TRIGGER -> "Tuşlara ve kısayollara işlem ata."
            SettingsCategory.GOOGLE -> "Google hesabını bağla."
            SettingsCategory.GENERAL -> "Görünüm, hafıza ve yedekleme."
        },style = MaterialTheme.typography.bodyMedium)
        feedbackBanner?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                Text(msg, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
            }
        }

        when (activeCategory) {
            SettingsCategory.JOBS -> TaskModelSettings()
            SettingsCategory.GOOGLE -> GoogleConnection()
            SettingsCategory.AI -> {
                ModelEndpointsSettingsSection()
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = { showAdvancedAudioModels = !showAdvancedAudioModels },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        ) {
                            Text(
                                if (showAdvancedAudioModels) "Bulut Ses Modellerini Gizle ▲"
                                else "Gelişmiş: Bulut Ses Modelleri (Gemini / Whisper) ▼"
                            )
                        }
                        if (showAdvancedAudioModels) {
                            AudioModelsSettingsSection()
                        }
                    }
                }
            }

            SettingsCategory.TERMINAL -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Android terminali, OpenCode ve Ollama",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            terminalEnv.lastProbeNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onOpenTerminal,
                            enabled = terminalSettings.terminalEnabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) { Text("Yerleşik Android terminalini aç") }

                        SettingSwitchRow(
                            label = "Yerleşik terminal ve Termux komutlarını etkinleştir",
                            checked = terminalSettings.terminalEnabled,
                            onCheckedChange = { enabled ->
                                SettingsStore.updateTerminalSettings { it.copy(terminalEnabled = enabled) }
                                if (!enabled) com.aslan.assistant.llm.UbuntuCore.release()
                            }
                        )
                        SettingSwitchRow(
                            label = "OpenCode / OpenClaw yerel ajan köprüsü (istenildiğinde kapatılabilir)",
                            checked = terminalSettings.openCodeAgentEnabled,
                            onCheckedChange = { v ->
                                SettingsStore.updateTerminalSettings { it.copy(openCodeAgentEnabled = v) }
                                if (!v) com.aslan.assistant.llm.UbuntuCore.release()
                                feedbackBanner = if (v) "OpenCode/OpenClaw köprüsü açıldı." else "OpenCode/OpenClaw köprüsü kapatıldı."
                            }
                        )
                        SettingSwitchRow(
                            label = "Modelin terminal komutu çalıştırmasına izin ver (run_terminal)",
                            checked = terminalSettings.allowAgentTerminalExecution,
                            onCheckedChange = { v ->
                                SettingsStore.updateTerminalSettings { it.copy(allowAgentTerminalExecution = v) }
                                feedbackBanner = if (v) "Modelin terminal kullanımı açıldı." else "Modelin terminal kullanımı kapatıldı."
                            }
                        )
                        SettingSwitchRow(
                            label = "Termux kurulu ve izinliyse komutları Termux'ta çalıştır",
                            checked = terminalSettings.preferTermuxWhenAvailable,
                            onCheckedChange = { v -> SettingsStore.updateTerminalSettings { it.copy(preferTermuxWhenAvailable = v) } }
                        )
                        SettingSwitchRow(
                            label = "Termux içinde Ubuntu (proot-distro) ortamını kullan",
                            checked = terminalSettings.preferUbuntuProotInTermux,
                            onCheckedChange = { v -> SettingsStore.updateTerminalSettings { it.copy(preferUbuntuProotInTermux = v) } }
                        )

                        OpenCodeOptions()
                        Text("Terminal yetkisi", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text("Her adımda her komut sorulur. Orta yetkide kurulum, silme ve benzeri kritik komutlar sorulur. Tam yetkide uygulama onayı çıkmaz.")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            com.aslan.assistant.agent.ControlPermissionLevel.entries.forEach { lvl ->
                                FilterChip(
                                    selected = security.terminalPermissionLevel == lvl,
                                    onClick = {
                                        if (lvl == com.aslan.assistant.agent.ControlPermissionLevel.FULL_AUTONOMOUS) {
                                            showTerminalFullRiskDialog = true
                                        } else {
                                            SettingsStore.updateSecuritySettings { it.copy(terminalPermissionLevel = lvl) }
                                            feedbackBanner = "Terminal yetkisi: ${lvl.displayLabel}"
                                        }
                                    },
                                    label = { Text(lvl.shortLabel) },
                                    modifier = Modifier.defaultMinSize(minHeight = 46.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = terminalSettings.openCodeServerUrl,
                            onValueChange = { v -> SettingsStore.updateTerminalSettings { it.copy(openCodeServerUrl = v) } },
                            label = { Text("OpenCode Sunucu Adresi (varsayılan http://127.0.0.1:4096)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = terminalSettings.openClawGatewayUrl,
                            onValueChange = { v -> SettingsStore.updateTerminalSettings { it.copy(openClawGatewayUrl = v) } },
                            label = { Text("OpenClaw Geçit Adresi (varsayılan http://127.0.0.1:18789)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val st = com.aslan.assistant.service.AslanTerminalEngine.probeLocalAgents(
                                        context,
                                        terminalSettings.openCodeServerUrl,
                                        terminalSettings.openClawGatewayUrl
                                    )
                                    feedbackBanner = st.lastProbeNote
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 46.dp)
                        ) { Text("Yerel OpenCode / OpenClaw Bağlantısını Tara") }
                    }
                }
            }

            SettingsCategory.AUTOMATION -> {
                BatteryAndRoutinesSection()
            }

            SettingsCategory.SPEECH -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Konuşma Tanıma Motoru (STT)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SttEngineMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = speech.sttEngineMode == mode,
                                    onClick = {
                                        val google = mode == SttEngineMode.GOOGLE_SPEECH &&
                                            TtsManager.listAvailableEngines().any { it.packageName == "com.google.android.tts" }
                                        SettingsStore.updateSpeechSettings {
                                            if (google) it.copy(sttEngineMode = mode, ttsEnginePackage = "com.google.android.tts", ttsVoiceName = "")
                                            else it.copy(sttEngineMode = mode)
                                        }
                                        if (google) feedbackBanner = "Google ses tanıma ve sesli okuma seçildi."
                                        if (mode.isCloudQuota) {
                                            feedbackBanner = "Bilgi: ${mode.displayLabel} seçildi (API kotasından harcar). Modeli 'Ses Modelleri' sekmesinden seçebilirsiniz."
                                        }
                                    },
                                    label = { Text(mode.displayLabel) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = speech.languageTag,
                            onValueChange = { tag -> SettingsStore.updateSpeechSettings { it.copy(languageTag = tag) } },
                            label = { Text("Konuşma Dili (varsayılan tr-TR)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        SettingSwitchRow(
                            label = "Sürekli Uzun Dinleme (siz 'Hemen Gönder' diyene kadar dinlemeye devam et)",
                            checked = speech.continuousLongListening,
                            onCheckedChange = { v ->
                                SettingsStore.updateSpeechSettings { it.copy(continuousLongListening = v) }
                            }
                        )

                        Text(
                            "Sessizlik Bekleme Süresi: ${speech.completeSilenceMs / 1000} sn (bu süre ses gelmezse durur/gönderir)",
                            style = MaterialTheme.typography.labelLarge
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(4_000L to "4 sn", 6_000L to "6 sn (Önerilen)", 8_000L to "8 sn", 10_000L to "10 sn").forEach { (ms, label) ->
                                FilterChip(
                                    selected = speech.completeSilenceMs == ms,
                                    onClick = { SettingsStore.updateSpeechSettings { it.copy(completeSilenceMs = ms) } },
                                    label = { Text(label) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                )
                            }
                        }

                        SettingSwitchRow(
                            label = "Çevrimdışı dil paketi yoksa sistemin çevrimiçi tanıyıcısına izin ver (varsayılan KAPALI)",
                            checked = speech.allowOnlineRecognizerFallback,
                            onCheckedChange = { v ->
                                SettingsStore.updateSpeechSettings { it.copy(allowOnlineRecognizerFallback = v) }
                            }
                        )

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        val res = OfflineLanguageChecker.checkOfflineLanguageSupport(context, speech.languageTag)
                                        feedbackBanner = res.summary
                                        ErrorNotifier.speakInfo(res.summary)
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Çevrimdışı Paketi Denetle") }

                            Button(
                                onClick = { OfflineLanguageChecker.openOfflineSpeechPackSettings(context) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Dil Paketi İndir") }
                        }
                    }
                }

                // TTS Output Settings
                val engines = remember { TtsManager.listAvailableEngines() }
                val voices = remember(speech.languageTag, speech.ttsEnginePackage) { TtsManager.listAvailableVoices(speech.languageTag) }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Konuşma Çıktısı (TTS) ve Adım Anlatımı",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StepNarrationMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = speech.stepNarrationMode == mode,
                                    onClick = { SettingsStore.updateSpeechSettings { it.copy(stepNarrationMode = mode) } },
                                    label = { Text(mode.displayLabel) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                )
                            }
                        }
                        Text(
                            "Hız: ${"%.1f".format(speech.ttsSpeechRate)}x • Ton: ${"%.1f".format(speech.ttsPitch)}",
                            style = MaterialTheme.typography.labelLarge
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { SettingsStore.updateSpeechSettings { it.copy(ttsSpeechRate = (it.ttsSpeechRate - 0.15f).coerceAtLeast(0.5f)) } },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Hız -") }
                            OutlinedButton(
                                onClick = { SettingsStore.updateSpeechSettings { it.copy(ttsSpeechRate = (it.ttsSpeechRate + 0.15f).coerceAtMost(2.0f)) } },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Hız +") }
                            OutlinedButton(
                                onClick = { SettingsStore.updateSpeechSettings { it.copy(ttsPitch = (it.ttsPitch - 0.15f).coerceAtLeast(0.5f)) } },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Ton -") }
                            OutlinedButton(
                                onClick = { SettingsStore.updateSpeechSettings { it.copy(ttsPitch = (it.ttsPitch + 0.15f).coerceAtMost(1.8f)) } },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Ton +") }
                            Button(
                                onClick = { TtsManager.speak("Merhaba, Aslan AI Asistan ses çıkışı hazır.") },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Test Et") }
                        }
                        if (engines.isNotEmpty()) {
                            Text("TTS Motoru", style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = speech.ttsEnginePackage.isBlank(),
                                    onClick = { SettingsStore.updateSpeechSettings { it.copy(ttsEnginePackage = "") } },
                                    label = { Text("Sistem Varsayılanı") },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                )
                                engines.forEach { eng ->
                                    FilterChip(
                                        selected = speech.ttsEnginePackage == eng.packageName,
                                        onClick = { SettingsStore.updateSpeechSettings { it.copy(ttsEnginePackage = eng.packageName) } },
                                        label = { Text(eng.label) },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    )
                                }
                            }
                        }
                        if (voices.isNotEmpty()) {
                            Text("TTS Sesi (${speech.languageTag})", style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                voices.take(12).forEach { v ->
                                    FilterChip(
                                        selected = speech.ttsVoiceName == v.name,
                                        onClick = { SettingsStore.updateSpeechSettings { it.copy(ttsVoiceName = v.name) } },
                                        label = { Text(v.name.takeLast(24)) },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            SettingsCategory.PHONE -> {
                val contactsOk = remember(permRefreshTick) { PhoneAndContactsManager.hasContactsPermission(context) }
                val callOk = remember(permRefreshTick) { PhoneAndContactsManager.hasCallPermission(context) }
                val smsOk = remember(permRefreshTick) { SmsReader.hasSmsPermission(context) }
                val cameraOk = remember(permRefreshTick) {
                    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                }
                val notifListenerOk = remember(permRefreshTick, activeCategory) {
                    AslanNotificationListenerService.isPermissionGranted(context)
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Tam Yetkili Yap (Tek Dokunuşla İzinler)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            "Android güvenlik kuralları gereği uygulama izinlerini tek seferde isteyip, ardından özel sistem izinlerini (Erişilebilirlik, Varsayılan Asistan, Bildirim, Pil) aşağıdan açabilirsiniz.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(
                            onClick = {
                                val perms = buildList {
                                    add(Manifest.permission.RECORD_AUDIO)
                                    add(Manifest.permission.READ_CONTACTS)
                                    add(Manifest.permission.CALL_PHONE)
                                    add(Manifest.permission.READ_SMS)
                                    add(Manifest.permission.SEND_SMS)
                                    add(Manifest.permission.CAMERA)
                                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }.toTypedArray()
                                multiPermLauncher.launch(perms)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
                        ) { Text("Tüm Uygulama İzinlerini Tek Seferde İste") }

                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (security.effectiveScreenFullAutonomous) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.surface
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                SettingSwitchRow(
                                    label = "Tam Yetkili (Otonom) Mod — Onay Sormadan Çalış [RİSKLİ]",
                                    checked = security.effectiveScreenFullAutonomous,
                                    onCheckedChange = { enable ->
                                        if (enable) {
                                            showFullAuthorityRiskDialog = true
                                        } else {
                                            SettingsStore.updateSecuritySettings {
                                                it.copy(
                                                    fullAuthorityAutonomousMode = false,
                                                    screenControlPermissionLevel = com.aslan.assistant.agent.ControlPermissionLevel.CRITICAL_ONLY,
                                                    confirmationStrictness = ConfirmationStrictness.MEDIUM
                                                )
                                            }
                                            feedbackBanner = "Tam Yetkili Mod kapatıldı; riskli işlemlerde tekrar onay sorulacak."
                                        }
                                    }
                                )
                                Text(
                                    "Dikkat: Açıkken asistan kritik adımlarda onay beklemeden işlem yapar. Parola alanları her zaman korumalı kalır.",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }

                        val smsSendAllowed = remember(permRefreshTick) {
                            com.aslan.assistant.service.ContactReminder.hasSmsSendPermission(context)
                        }
                        Text("Zamanlanmış aramalar ve SMS için Tam Yetki ile ilgili Android izni gerekir. WhatsApp zamanlaması bildirime taslak açar.")
                        OutlinedButton(
                            onClick = { multiPermLauncher.launch(arrayOf(Manifest.permission.SEND_SMS)) },
                            enabled = !smsSendAllowed
                        ) { Text(if (smsSendAllowed) "SMS gönderme izni açık" else "SMS gönderme izni ver") }
                        OutlinedButton(
                            onClick = { multiPermLauncher.launch(arrayOf(Manifest.permission.CALL_PHONE)) },
                            enabled = !callOk
                        ) { Text(if (callOk) "Arama izni açık" else "Arama izni ver") }
                        if (android.os.Build.VERSION.SDK_INT >= 31) {
                            OutlinedButton(onClick = {
                                val intent = Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    android.net.Uri.fromParts("package", context.packageName, null))
                                runCatching { context.startActivity(intent) }
                                    .onFailure { feedbackBanner = "Kesin alarm ayarını Android uygulama izinlerinden açabilirsiniz." }
                            }) { Text("Zamanında çalıştırma izni") }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = { com.aslan.assistant.util.AccessibilityCheckUtil.openAccessibilitySettings(context) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("1. Erişilebilirlik") }
                            OutlinedButton(
                                onClick = { DefaultAssistantHelper.openDefaultAssistantSettings(context) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("2. Varsayılan Asistan (Ana Ekran/Güç)") }
                            OutlinedButton(
                                onClick = { AslanNotificationListenerService.openNotificationListenerSettings(context) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("3. Bildirim Erişimi") }
                            OutlinedButton(
                                onClick = {
                                    val i = Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    runCatching { context.startActivity(i) }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("4. Pil Muafiyeti") }
                            OutlinedButton(
                                onClick = {
                                    val i = Intent(
                                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        android.net.Uri.fromParts("package", context.packageName, null)
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    runCatching { context.startActivity(i) }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("5. Uygulama İzinleri") }
                        }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Gelen Bildirim ve Mesaj Okuyucu",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            text = if (notifListenerOk) "Bildirim erişimi: Açık ✓" else "Bildirim erişimi: Kapalı (mesaj/bildirim okumak için açın)",
                            style = MaterialTheme.typography.bodySmall
                        )
                        SettingSwitchRow(
                            label = "Gelen bildirimleri / mesajları otomatik sesli oku",
                            checked = capabilities.autoReadIncomingNotifications,
                            onCheckedChange = { v -> SettingsStore.updateCapabilitySettings { it.copy(autoReadIncomingNotifications = v) } }
                        )
                        SettingSwitchRow(
                            label = "Otomatik okumada yalnızca mesaj uygulamalarını oku (WhatsApp, SMS, Telegram vb.)",
                            checked = capabilities.autoReadMessagingOnly,
                            onCheckedChange = { v -> SettingsStore.updateCapabilitySettings { it.copy(autoReadMessagingOnly = v) } }
                        )
                        VoiceChoice("Bildirim sesi", triggers.notificationVoice, "Yeni bir mesajınız var.") { voice ->
                            SettingsStore.updateTriggerSettings { it.copy(notificationVoice = voice) }
                        }
                        if (notifListenerOk && !AslanNotificationListenerService.isConnected) {
                            OutlinedButton(onClick = {
                                AslanNotificationListenerService.reconnect(context)
                                feedbackBanner = "Bildirim okuyucu için bağlantı istendi."
                            }) { Text("Okuyucuyu yeniden bağla") }
                        }
                        SettingSwitchRow("Gelen telefon aramasını sesli duyur", triggers.announceCalls) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(announceCalls = v) }
                        }
                        if (triggers.announceCalls) {
                            val granted = remember(permRefreshTick) {
                                context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == android.content.pm.PackageManager.PERMISSION_GRANTED
                            }
                            if (!granted) {
                                Text("Telefon durumu izni yok. İzin verene kadar gelen aramalar duyurulmaz.")
                                Button(onClick = { multiPermLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE)) }) {
                                    Text("Telefon durumu izni ver")
                                }
                            }
                            androidx.compose.material3.OutlinedTextField(triggers.callPhrase, { v ->
                                SettingsStore.updateTriggerSettings { it.copy(callPhrase = v.take(90)) }
                            }, label = { Text("Telefon çaldığında okunacak cümle") })
                            VoiceChoice("Arama sesi", triggers.callVoice, triggers.callPhrase) { voice ->
                                SettingsStore.updateTriggerSettings { it.copy(callVoice = voice) }
                            }
                        }
                        Button(
                            onClick = { AslanNotificationListenerService.openNotificationListenerSettings(context) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Bildirim Erişimi Ayarını Aç") }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Kişiler, Arama, SMS, Kamera ve Donanım İzinleri",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            "Bu izinler yalnızca siz onaylarsanız kullanılır. Kişi aramadan önce her zaman sesli ve yazılı onay istenir.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        SettingSwitchRow(
                            label = "Kişi bulma ve telefon araması ('Ahmet'i ara')",
                            checked = capabilities.allowContactsAndCalls,
                            onCheckedChange = { v -> SettingsStore.updateCapabilitySettings { it.copy(allowContactsAndCalls = v) } }
                        )
                        SettingSwitchRow(
                            label = "Gelen SMS mesajlarını okuma ('Son mesajları oku')",
                            checked = capabilities.allowSmsReading,
                            onCheckedChange = { v -> SettingsStore.updateCapabilitySettings { it.copy(allowSmsReading = v) } }
                        )
                        SettingSwitchRow(
                            label = "Kamera ile Fatura, Belge ve Sahne Okuma",
                            checked = capabilities.allowCameraVision,
                            onCheckedChange = { v -> SettingsStore.updateCapabilitySettings { it.copy(allowCameraVision = v) } }
                        )
                        SettingSwitchRow(
                            label = "Donanım kontrolleri (El feneri, ses seviyesi, alarm, pil)",
                            checked = capabilities.allowHardwareControls,
                            onCheckedChange = { v -> SettingsStore.updateCapabilitySettings { it.copy(allowHardwareControls = v) } }
                        )

                        Text(
                            "İzin Durumu: Kişiler=${if (contactsOk) "✓" else "Eksik"} • Arama=${if (callOk) "✓" else "Eksik"} • SMS=${if (smsOk) "✓" else "Eksik"} • Kamera=${if (cameraOk) "✓" else "Eksik"}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            SettingsCategory.TRIGGER -> {
                val assistantStatus = remember(activeCategory) { DefaultAssistantHelper.checkStatus(context) }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Ana Ekran / Güç Tuşuna Uzun Basınca Aç (Varsayılan Dijital Asistan)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(assistantStatus.description, style = MaterialTheme.typography.bodySmall)
                        Button(
                            onClick = { DefaultAssistantHelper.openDefaultAssistantSettings(context) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Varsayılan Dijital Asistan Ayarını Aç") }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "Başlatma, Durdurma ve Geri Bildirim",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        SettingSwitchRow("Ses artırma tuşuna hızlı basarak başlat", triggers.volumeUpDoublePressStartEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(volumeUpDoublePressStartEnabled = v) }
                        }
                        if (triggers.volumeUpDoublePressStartEnabled) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                (2..5).forEach { count ->
                                    FilterChip(selected = triggers.volumeTapCount == count, onClick = {
                                        SettingsStore.updateTriggerSettings { it.copy(volumeTapCount = count) }
                                    }, label = { Text("$count basış") })
                                }
                            }
                        }
                        SettingSwitchRow("Ses Artır + Ses Azalt (500 ms) ile başlat", triggers.volumeComboStartEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(volumeComboStartEnabled = v) }
                        }
                        SettingSwitchRow("Ses Artırma tuşuna uzun basma (700 ms) ile başlat (OEM yedeği)", triggers.volumeUpLongPressStartEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(volumeUpLongPressStartEnabled = v) }
                        }
                        SettingSwitchRow("Yüzen düğmeyle başlat", triggers.floatingButtonStartEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(floatingButtonStartEnabled = v) }
                        }
                        SettingSwitchRow("Hızlı Ayarlar karosu", triggers.quickTileEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(quickTileEnabled = v) }
                        }
                        SettingSwitchRow("Bildirimdeki 'Dinle' eylemi", triggers.notificationListenEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(notificationListenEnabled = v) }
                        }
                        SettingSwitchRow("Uygulama kısayolu", triggers.appShortcutEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(appShortcutEnabled = v) }
                        }
                        SettingSwitchRow("Çalışırken Ses Kısma ile durdur", triggers.volumeDownStopEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(volumeDownStopEnabled = v) }
                        }
                        SettingSwitchRow("Çalışırken Ses Artırma ile duraklat/devam", triggers.volumeUpPauseEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(volumeUpPauseEnabled = v) }
                        }
                        SettingSwitchRow("Sesli 'dur / durdur / iptal' komutu", triggers.voiceStopEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(voiceStopEnabled = v) }
                        }
                        SettingSwitchRow("Ekran kilitlenince otomatik durdur", triggers.stopOnScreenLock) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(stopOnScreenLock = v) }
                        }
                        SettingSwitchRow("Açılış sesi (kısa bip)", triggers.startupSoundEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(startupSoundEnabled = v) }
                        }
                        SettingSwitchRow("Açılış titreşimi", triggers.startupVibrationEnabled) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(startupVibrationEnabled = v) }
                        }
                        SettingSwitchRow("Başlarken 'Dinliyorum' de", triggers.startupSpeakListening) { v ->
                            SettingsStore.updateTriggerSettings { it.copy(startupSpeakListening = v) }
                        }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Yüzen Düğme (Sol Alt Varsayılan)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FloatingVisibilityMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = overlay.visibilityMode == mode,
                                    onClick = { SettingsStore.setOverlayVisibility(mode) },
                                    label = { Text(mode.displayLabel) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FloatingButtonSize.entries.forEach { sz ->
                                FilterChip(
                                    selected = overlay.size == sz,
                                    onClick = { SettingsStore.setOverlaySize(sz) },
                                    label = { Text(sz.displayLabel) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                )
                            }
                        }
                        val pct = (overlay.alpha * 100f).roundToInt()
                        Text("Saydamlık: %$pct", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { SettingsStore.setOverlayAlpha(overlay.alpha - 0.1f) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("-10%") }
                            OutlinedButton(
                                onClick = { SettingsStore.setOverlayAlpha(overlay.alpha + 0.1f) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("+10%") }
                            OutlinedButton(
                                onClick = { SettingsStore.resetOverlayPosition() },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Sol Alt Köşeye Sıfırla") }
                        }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Tuş / Hareket → Eylem Eşleme",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        ActionMappingPicker("Ses Artır + Azalt Kombinasyonu", triggers.volumeComboAction) { act ->
                            SettingsStore.updateTriggerSettings { it.copy(volumeComboAction = act) }
                        }
                        ActionMappingPicker("Ses Kısma (Çalışırken)", triggers.volumeDownActiveAction) { act ->
                            SettingsStore.updateTriggerSettings { it.copy(volumeDownActiveAction = act) }
                        }
                        ActionMappingPicker("Ses Artırma (Çalışırken)", triggers.volumeUpActiveAction) { act ->
                            SettingsStore.updateTriggerSettings { it.copy(volumeUpActiveAction = act) }
                        }
                        ActionMappingPicker("Yüzen Düğme Dokunma", triggers.floatingTapAction) { act ->
                            SettingsStore.updateTriggerSettings { it.copy(floatingTapAction = act) }
                        }
                        ActionMappingPicker("Yüzen Düğme Uzun Basma", triggers.floatingLongPressAction) { act ->
                            SettingsStore.updateTriggerSettings { it.copy(floatingLongPressAction = act) }
                        }
                    }
                }
            }

            SettingsCategory.SECURITY -> {
                var sensitiveAppsText by remember(security.sensitiveAppKeywords) {
                    mutableStateOf(security.sensitiveAppKeywords.joinToString(", "))
                }
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Şeffaflık Bildirimi: Ekran kontrolü ve Terminal yetkileri birbirinden bağımsızdır. İsterseniz ekran dokunmayı tamamen kapatıp sadece sohbet/terminal kullanabilir, isterseniz her biri için ayrı ayrı 'Her Adımda Sor', 'Orta Yetki (Kritik)' veya 'Tam Yetkili' seçebilirsiniz. Parola alanları her zaman korumalıdır.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(14.dp)
                    )
                }

                // 1. Independent Phone / Screen UI Control Permissions
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "1. Telefon & Ekran Kontrolü Yetkileri",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        SettingSwitchRow(
                            label = "Modelin ekrana dokunma / yazma kontrolü (kapatırsanız telefona hiç dokunmaz)",
                            checked = security.allowScreenUiControl,
                            onCheckedChange = { v ->
                                SettingsStore.updateSecuritySettings { it.copy(allowScreenUiControl = v) }
                                feedbackBanner = if (v) "Ekran dokunma kontrolü açıldı." else "Ekran dokunma kontrolü tamamen kapatıldı."
                            }
                        )
                        if (security.allowScreenUiControl) {
                            Text("Ekran denetimi yavaş çalışabilir ve izlediğiniz uygulamayı kesintiye uğratabilir. Arka planda yalnızca desteklenen servis işlemleri yapılabilir.")
                            Text("Telefon yönetimi yetkisi", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            Text("Tam yetki işlem onayı istemez. Orta yetki gönderme, arama, ödeme ve silme gibi kritik adımları sorar. Her adımda modunda her işlem sorulur.")
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                com.aslan.assistant.agent.ControlPermissionLevel.entries.forEach { lvl ->
                                    val selected = (lvl == com.aslan.assistant.agent.ControlPermissionLevel.FULL_AUTONOMOUS && security.effectiveScreenFullAutonomous) ||
                                        (!security.effectiveScreenFullAutonomous && security.screenControlPermissionLevel == lvl)
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            if (lvl == com.aslan.assistant.agent.ControlPermissionLevel.FULL_AUTONOMOUS) {
                                                showFullAuthorityRiskDialog = true
                                            } else {
                                                SettingsStore.updateSecuritySettings {
                                                    it.copy(
                                                        fullAuthorityAutonomousMode = false,
                                                        screenControlPermissionLevel = lvl,
                                                        confirmationStrictness = if (lvl == com.aslan.assistant.agent.ControlPermissionLevel.ASK_EVERY_STEP) {
                                                            ConfirmationStrictness.HIGH
                                                        } else {
                                                            ConfirmationStrictness.MEDIUM
                                                        }
                                                    )
                                                }
                                                feedbackBanner = "Ekran yetkisi: ${lvl.displayLabel}"
                                            }
                                        },
                                        label = { Text(lvl.shortLabel) },
                                        modifier = Modifier.defaultMinSize(minHeight = 46.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Independent Terminal Control Permissions
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "2. Terminal & Ajan Komut Yetkileri",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        SettingSwitchRow(
                            label = "Modelin terminal kullanmasına izin ver",
                            checked = terminalSettings.allowAgentTerminalExecution,
                            onCheckedChange = { v ->
                                SettingsStore.updateTerminalSettings { it.copy(allowAgentTerminalExecution = v) }
                                feedbackBanner = if (v) "Modelin terminal kullanımı açıldı." else "Modelin terminal kullanımı kapatıldı."
                            }
                        )
                        if (terminalSettings.allowAgentTerminalExecution) {
                            Text("Terminal Yetki Seviyesi", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                com.aslan.assistant.agent.ControlPermissionLevel.entries.forEach { lvl ->
                                    FilterChip(
                                        selected = security.terminalPermissionLevel == lvl,
                                        onClick = {
                                            if (lvl == com.aslan.assistant.agent.ControlPermissionLevel.FULL_AUTONOMOUS) {
                                                showTerminalFullRiskDialog = true
                                            } else {
                                                SettingsStore.updateSecuritySettings { it.copy(terminalPermissionLevel = lvl) }
                                                feedbackBanner = "Terminal yetkisi: ${lvl.displayLabel}"
                                            }
                                        },
                                        label = { Text(lvl.shortLabel) },
                                        modifier = Modifier.defaultMinSize(minHeight = 46.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Privacy, Masking & Sensitive Apps
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "3. Hassas Veri Maskeleme ve Banka Koruması",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        SettingSwitchRow(
                            label = "Hassas veri maskeleme (kart no, IBAN, OTP, telefon, e-posta)",
                            checked = security.maskSensitiveData,
                            onCheckedChange = { v -> SettingsStore.updateSecuritySettings { it.copy(maskSensitiveData = v) } }
                        )
                        SettingSwitchRow(
                            label = "Banka / parola uygulamalarında otomatik dur ve uyar",
                            checked = security.sensitiveAppsGuardEnabled,
                            onCheckedChange = { v -> SettingsStore.updateSecuritySettings { it.copy(sensitiveAppsGuardEnabled = v) } }
                        )
                        OutlinedTextField(
                            value = sensitiveAppsText,
                            onValueChange = { sensitiveAppsText = it },
                            label = { Text("Hassas uygulama anahtar kelimeleri") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                val parsed = sensitiveAppsText.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                                SettingsStore.updateSecuritySettings { it.copy(sensitiveAppKeywords = parsed) }
                                feedbackBanner = "Hassas uygulama listesi kaydedildi (${parsed.size} kural)."
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Hassas Listeyi Kaydet") }

                        if (security.alwaysAllowedRules.isNotEmpty()) {
                            Text(
                                "Her Zaman İzin Verilen Kurallar: ${security.alwaysAllowedRules.size}",
                                style = MaterialTheme.typography.labelLarge
                            )
                            OutlinedButton(
                                onClick = {
                                    SettingsStore.updateSecuritySettings { it.copy(alwaysAllowedRules = emptyList()) }
                                    feedbackBanner = "Her zaman izin verilen kurallar temizlendi."
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Her Zaman İzin Kurallarını Temizle") }
                        }
                    }
                }
            }

            SettingsCategory.GENERAL -> {
                var restoreJsonInput by rememberSaveable { mutableStateOf("") }
                val llmCfg by SettingsStore.llmSettings.collectAsStateWithLifecycle()

                // Learned Skill Memory Card (Auto-learning accelerator!)
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Öğrenilen Hızlı Beceriler (${learnedSkills.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            "Aslan başarıyla tamamladığı ekran adımlarını otomatik öğrenir ve sonraki seferlerde yapay zekâyı beklemeden saniyeler içinde uygular.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val userLearned = learnedSkills.filterNot { it.isBuiltIn }
                        if (userLearned.isEmpty()) {
                            Text(
                                "Henüz sizin kullanımınızdan öğrenilmiş özel beceri yok (${learnedSkills.size} yerleşik hızlı şablon aktif). Yeni görevler yaptıkça otomatik eklenir.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        } else {
                            userLearned.take(10).forEach { sk ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(sk.sampleGoal, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "${sk.steps.size} adım • ${sk.successCount} kez başarıyla çalıştı",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TextButton(onClick = {
                                        com.aslan.assistant.agent.SkillMemoryEngine.deleteSkill(sk.id)
                                        feedbackBanner = "Beceri silindi: ${sk.sampleGoal}"
                                    }) { Text("Sil") }
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    com.aslan.assistant.agent.SkillMemoryEngine.clearUserLearnedMemory()
                                    feedbackBanner = "Öğrenilen beceri hafızası sıfırlandı."
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            ) { Text("Öğrenilen Hafızayı Temizle") }
                        }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Profil, Tema ve Hızlı Araçlar",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        OutlinedTextField(
                            value = llmCfg.userDisplayName,
                            onValueChange = { v -> SettingsStore.updateLlmSettings { it.copy(userDisplayName = v) } },
                            label = { Text("Adınız (isteğe bağlı — karşılama için)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppThemeMode.entries.forEach { m ->
                                FilterChip(
                                    selected = themeMode == m,
                                    onClick = { SettingsStore.setThemeMode(m) },
                                    label = { Text(m.displayLabel) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { showManualTest = true },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Elle Ekran & Eylem Test Aracı") }

                            OutlinedButton(
                                onClick = {
                                    val backupJson = SettingsStore.exportSettingsBackupExcludingKeys()
                                    sharePlainText(context, "Aslan AI Ayar Yedeği (Anahtarlar Hariç)", backupJson)
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Ayarları Yedekle (Anahtarsız)") }

                            OutlinedButton(
                                onClick = { sharePlainText(context, "Aslan AI Günlük", AppLogger.exportPlainText()) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Günlüğü Dışa Aktar") }

                            OutlinedButton(
                                onClick = onReopenOnboarding,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("İlk Kurulum Rehberi") }

                            OutlinedButton(
                                onClick = {
                                    SettingsStore.resetAllSettings(keepOnboarding = true)
                                    feedbackBanner = "Tüm ayarlar sıfırlandı."
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Ayarları Sıfırla") }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedTextField(
                            value = restoreJsonInput,
                            onValueChange = { restoreJsonInput = it },
                            label = { Text("Yedek JSON metni (geri yüklemek için)") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                if (SettingsStore.importSettingsBackup(restoreJsonInput)) {
                                    restoreJsonInput = ""
                                    feedbackBanner = "Ayarlar yedekten geri yüklendi."
                                } else {
                                    ErrorNotifier.reportError("Backup", "Yedek JSON geçersiz veya bozuk.")
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Yedekten Geri Yükle") }
                    }
                }
            }
        }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionMappingPicker(
    title: String,
    selected: TriggerAction,
    onSelect: (TriggerAction) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TriggerAction.entries.forEach { act ->
                FilterChip(
                    selected = selected == act,
                    onClick = { onSelect(act) },
                    label = { Text(act.displayLabel) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }
    }
}

private fun sharePlainText(context: android.content.Context, subject: String, content: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, content)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, subject))
    }.onFailure { err ->
        ErrorNotifier.reportError("Share", "Paylaşım ekranı açılamadı.", err)
    }
}
