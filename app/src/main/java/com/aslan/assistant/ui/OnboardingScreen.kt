package com.aslan.assistant.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.speech.OfflineLanguageChecker
import com.aslan.assistant.speech.OfflineSpeechCheckResult
import com.aslan.assistant.speech.SpeechController
import com.aslan.assistant.util.AccessibilityCheckUtil
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.launch

@Composable
fun OnboardingScreen(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableIntStateOf(0) }

    val serviceStatus by ServiceStateHolder.serviceStatus.collectAsStateWithLifecycle()
    var micGranted by remember { mutableStateOf(SpeechController.hasMicPermission(context)) }
    var notifGranted by remember { mutableStateOf(hasNotifPermission(context)) }
    var batteryExempt by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var speechCheck by remember { mutableStateOf<OfflineSpeechCheckResult?>(null) }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        if (!granted) {
            ErrorNotifier.reportError("Onboarding", "Mikrofon izni reddedildi. Sesli komutlar için mikrofon izni gerekir; yazılı komut her zaman kullanılabilir.")
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted
        if (!granted) {
            ErrorNotifier.reportError("Onboarding", "Bildirim izni verilmedi. Çalışırken durdurma bildirimi görünmeyebilir.")
        }
    }

    fun refreshAllChecks() {
        ServiceStateHolder.refreshServiceStatus(context)
        micGranted = SpeechController.hasMicPermission(context)
        notifGranted = hasNotifPermission(context)
        batteryExempt = isIgnoringBatteryOptimizations(context)
        scope.launch {
            speechCheck = OfflineLanguageChecker.checkOfflineLanguageSupport(
                context,
                SettingsStore.speechSettings.value.languageTag
            )
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refreshAllChecks()
    }

    LaunchedEffect(step) {
        if (step == 1) refreshAllChecks()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Aslan AI Asistan Kurulumu (${step + 1}/3)",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )

        when (step) {
            0 -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Gizlilik ve Açık Bilgilendirme",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            text = "• Aslan AI Asistan; telefon ekranınızı yönetebilir, uygulama açabilir, onayınızla kişi arayabilir, bildirim/mesaj okuyabilir, fener/ses/alarm kontrol edebilir ve kamerayla fatura veya belge okuyabilir.\n" +
                                "• Bu uygulama kendi sunucusuna sahip değildir; yapay zekâ işlemleri tamamen seçtiğiniz 3. taraf sağlayıcıya (OpenAI, Gemini, Anthropic, Groq, OpenRouter, xAI vb.) veya ücretsiz uç noktalara bağlıdır.\n" +
                                "• Ekran özeti yalnızca aktif komut sırasında gönderilir. Parola alanları ASLA okunmaz; kart no, IBAN, OTP ve telefon bilgileri otomatik maskelenir. Ekran görüntüsü gönderimi varsayılan KAPALIDIR.\n" +
                                "• Kritik işlemler (arama, ödeme, mesaj gönderme, silme, banka uygulamaları) her zaman sizin açık onayınızla yapılır.\n" +
                                "• Bulut ses modelleri API kotanızdan harcar; günlük sesli komutlarda ücretsiz cihaz içi çevrimdışı tanıma varsayılan olarak seçilidir.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                Button(
                    onClick = {
                        step = 1
                        AccessibilityCheckUtil.openAccessibilitySettings(context)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                ) {
                    Text("Kabul Ediyorum ve Erişilebilirlik Ayarlarını Aç")
                }

                OutlinedButton(
                    onClick = { step = 1 },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Kabul Ediyorum, Denetim Adımına Geç")
                }
            }

            1 -> {
                Text(
                    text = "Gerekli İzin ve Bileşen Denetimi",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )

                SetupCheckRow(
                    title = "1. Erişilebilirlik Servisi",
                    ok = serviceStatus.isConnected,
                    detail = serviceStatus.reason,
                    actionLabel = "Erişilebilirlik Ayarlarını Aç",
                    onAction = { AccessibilityCheckUtil.openAccessibilitySettings(context) }
                )

                SetupCheckRow(
                    title = "2. Mikrofon İzni",
                    ok = micGranted,
                    detail = if (micGranted) "Mikrofon izni verildi." else "Sesli komut vermek için mikrofon izni gerekir.",
                    actionLabel = "Mikrofon İzni Ver",
                    onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                )

                SetupCheckRow(
                    title = "3. Bildirim İzni",
                    ok = notifGranted,
                    detail = if (notifGranted) "Bildirim izni hazır." else "Çalışırken bildirimden Dinle/Durdur kontrolü için gereklidir.",
                    actionLabel = "Bildirim İzni Ver",
                    onAction = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                )

                val packOk = speechCheck?.requestedLanguageLikelyAvailable != false &&
                    (speechCheck?.onDeviceApiSupported == true || speechCheck?.recognitionServicePresent == true)
                SetupCheckRow(
                    title = "4. Çevrimdışı Türkçe Ses Paketi",
                    ok = packOk,
                    detail = speechCheck?.summary ?: "Kontrol ediliyor...",
                    actionLabel = "Dil Paketi Ayarını Aç",
                    onAction = { OfflineLanguageChecker.openOfflineSpeechPackSettings(context) }
                )

                SetupCheckRow(
                    title = "5. Pil Kısıtlaması Muafiyeti",
                    ok = batteryExempt,
                    detail = if (batteryExempt) "Arka planda kesintisiz çalışmaya izinli." else "Sistem erişilebilirlik servisini kapatmasın diye pil kısıtlamasını kapatmanız önerilir.",
                    actionLabel = "Pil Ayarlarını Aç",
                    onAction = { openBatterySettings(context) }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { refreshAllChecks() },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) { Text("Yeniden Denetle") }

                    Button(
                        onClick = { step = 2 },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) { Text("Devam Et") }
                }
            }

            else -> {
                val guideText = "Aslan AI Asistan'ı başlatmak için Ses Artır ve Ses Azalt tuşlarına aynı anda basın. " +
                    "Ayrıca Ayarlar'dan varsayılan dijital asistan seçerseniz güç tuşuna uzun basarak, Hızlı Ayarlar karosundan, bildirimden veya uygulama kısayolundan açabilirsiniz. " +
                    "Çalışırken durdurmak için Ses Azaltma tuşuna tek kez basın veya 'dur', 'durdur', 'iptal' deyin. " +
                    "Ses Artırma tuşu duraklatır ve devam ettirir. Sol alt köşedeki küçük yüzen düğmeye dokunmak duraklatır, uzun basmak tamamen durdurur."

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Nasıl Açılır ve Kapanır?",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(text = guideText, style = MaterialTheme.typography.bodyMedium)
                    }
                }

                OutlinedButton(
                    onClick = { ErrorNotifier.speakInfo(guideText) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Kullanım Rehberini Sesli Dinle")
                }

                Button(
                    onClick = {
                        SettingsStore.setOnboardingCompleted(true)
                        onFinished()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                ) {
                    Text("Kurulumu Tamamla ve Başla")
                }
            }
        }
    }
}

@Composable
private fun SetupCheckRow(
    title: String,
    ok: Boolean,
    detail: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (ok) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "$title — ${if (ok) "Hazır" else "İşlem Gerekli"}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(text = detail, style = MaterialTheme.typography.bodySmall)
            if (!ok) {
                OutlinedButton(
                    onClick = onAction,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

private fun hasNotifPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS
    ) == PackageManager.PERMISSION_GRANTED
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
}

private fun openBatterySettings(context: Context) {
    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        ErrorNotifier.reportError("Onboarding", "Pil optimizasyonu ayarları açılamadı.", it)
    }
}
