package com.aslan.assistant.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.BuildConfig
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.service.VisionMode
import kotlinx.coroutines.launch

/**
 * Clean 4-point star emblem drawn with Compose Canvas (zero image/icon dependency bloat).
 */
@Composable
fun AslanSparkEmblem(
    size: Dp = 44.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f
        val path = Path().apply {
            moveTo(cx, 0f)
            quadraticTo(cx, cy, w, cy)
            quadraticTo(cx, cy, cx, h)
            quadraticTo(cx, cy, 0f, cy)
            quadraticTo(cx, cy, cx, 0f)
            close()
        }
        drawPath(
            path = path,
            brush = Brush.linearGradient(
                colors = listOf(
                    Color(0xFF4285F4),
                    Color(0xFF8AB4F8),
                    Color(0xFF34A853),
                    Color(0xFFFBBC05),
                    Color(0xFFEA4335)
                ),
                start = Offset(0f, 0f),
                end = Offset(w, h)
            )
        )
    }
}

@Composable
fun MicrophoneVectorIcon(
    tint: Color,
    size: Dp = 22.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = w * 0.10f
        // Capsule body
        val capW = w * 0.34f
        val capH = h * 0.46f
        drawRoundRect(
            color = tint,
            topLeft = Offset((w - capW) / 2f, h * 0.10f),
            size = Size(capW, capH),
            cornerRadius = CornerRadius(capW / 2f, capW / 2f),
            style = Stroke(width = stroke)
        )
        // U-arc cradle
        val arcLeft = w * 0.22f
        val arcRight = w * 0.78f
        val arcPath = Path().apply {
            moveTo(arcLeft, h * 0.46f)
            cubicTo(arcLeft, h * 0.76f, arcRight, h * 0.76f, arcRight, h * 0.46f)
        }
        drawPath(arcPath, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round))
        // Stand
        drawLine(
            color = tint,
            start = Offset(w / 2f, h * 0.70f),
            end = Offset(w / 2f, h * 0.88f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.34f, h * 0.88f),
            end = Offset(w * 0.66f, h * 0.88f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
fun LiveWaveVectorIcon(
    tint: Color,
    size: Dp = 22.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = w * 0.11f
        val bars = listOf(
            Triple(0.20f, 0.34f, 0.66f),
            Triple(0.40f, 0.18f, 0.82f),
            Triple(0.60f, 0.28f, 0.72f),
            Triple(0.80f, 0.38f, 0.62f)
        )
        bars.forEach { (xFrac, topFrac, botFrac) ->
            drawLine(
                color = tint,
                start = Offset(w * xFrac, h * topFrac),
                end = Offset(w * xFrac, h * botFrac),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun QuickModelPickerSheet(
    onDismiss: () -> Unit,
    onOpenFullAiSettings: () -> Unit
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val llm by SettingsStore.llmSettings.collectAsStateWithLifecycle()
    val cachedModels by SettingsStore.cachedModels.collectAsStateWithLifecycle()
    val activeProvider = llm.activeProvider
    val activeModel = llm.modelFor(activeProvider)

    var searchQuery by androidx.compose.runtime.remember(activeProvider) { androidx.compose.runtime.mutableStateOf("") }
    var onlyFree by androidx.compose.runtime.remember(activeProvider) { androidx.compose.runtime.mutableStateOf(false) }
    var sortAlpha by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var fetching by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var fetchInfo by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var activeJob by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun refreshLiveModels(provider: com.aslan.assistant.llm.ProviderType = activeProvider) {
        activeJob?.cancel()
        activeJob = scope.launch {
            fetching = true
            fetchInfo = "${provider.shortLabel} canlı modelleri çekiliyor..."
            try {
                val list = com.aslan.assistant.llm.LlmProviderFactory.createForType(provider).fetchModels()
                SettingsStore.cacheModelsForProvider(provider, list)
                val previewTag = if (list.firstOrNull()?.isPreviewCatalog == true) " (canlı önizleme — kendi anahtarınızı girince hesabınızdakiler çekilir)" else ""
                fetchInfo = "${list.size} canlı model güncellendi (${list.count { it.isFreeTier }} ücretsiz)$previewTag."
            } catch (_: kotlinx.coroutines.CancellationException) {
            } catch (err: Throwable) {
                fetchInfo = "Canlı liste alınamadı: ${err.message}"
            } finally {
                fetching = false
            }
        }
    }

    // Auto-fetch live models for the active provider when opened or switched
    androidx.compose.runtime.LaunchedEffect(activeProvider) {
        refreshLiveModels(activeProvider)
    }

    val quickProviders = androidx.compose.runtime.remember(activeProvider) {
        val withKey = com.aslan.assistant.llm.ProviderType.entries.filter { p ->
            p.keySlot?.let { com.aslan.assistant.llm.SecureKeyStore.hasKey(it) } == true
        }
        (listOf(activeProvider) + withKey + listOf(
            com.aslan.assistant.llm.ProviderType.GEMINI,
            com.aslan.assistant.llm.ProviderType.OPENROUTER,
            com.aslan.assistant.llm.ProviderType.OPENAI,
            com.aslan.assistant.llm.ProviderType.ANTHROPIC,
            com.aslan.assistant.llm.ProviderType.GROQ,
            com.aslan.assistant.llm.ProviderType.DEFAULT_ENDPOINTS
        )).distinct()
    }

    val providerModels = androidx.compose.runtime.remember(cachedModels, activeProvider, sortAlpha) {
        val raw = cachedModels[activeProvider.name].orEmpty()
        if (sortAlpha) raw.sortedBy { it.id.lowercase() }
        else com.aslan.assistant.llm.ModelCatalogSorter.sortNewestFirst(raw)
    }
    val freeCount = androidx.compose.runtime.remember(providerModels) { providerModels.count { it.isFreeTier } }
    val filtered = androidx.compose.runtime.remember(providerModels, searchQuery, onlyFree) {
        providerModels.filter { m ->
            val okFree = !onlyFree || m.isFreeTier
            val okSearch = searchQuery.isBlank() ||
                m.id.contains(searchQuery, ignoreCase = true) ||
                m.displayName.contains(searchQuery, ignoreCase = true)
            okFree && okSearch
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${activeProvider.shortLabel} Canlı Modelleri",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        "Seçili: $activeModel",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                TextButton(
                    onClick = {
                        onDismiss()
                        onOpenFullAiSettings()
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Anahtar / Ayarlar") }
            }

            // Quick provider switch bar right inside picker
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                quickProviders.forEach { p ->
                    val hasKey = p.keySlot?.let { com.aslan.assistant.llm.SecureKeyStore.hasKey(it) } == true
                    FilterChip(
                        selected = activeProvider == p,
                        onClick = { SettingsStore.updateLlmSettings { it.copy(activeProvider = p) } },
                        label = { Text(if (hasKey) "${p.shortLabel} ✓" else p.shortLabel) },
                        modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    enabled = !fetching,
                    onClick = { refreshLiveModels(activeProvider) },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                ) { Text(if (fetching) "Çekiliyor..." else "Canlı Yenile") }

                FilterChip(
                    selected = onlyFree,
                    onClick = { onlyFree = !onlyFree },
                    label = { Text("Ücretsiz ($freeCount)") },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                )

                FilterChip(
                    selected = !sortAlpha,
                    onClick = { sortAlpha = !sortAlpha },
                    label = { Text(if (sortAlpha) "Sıra: A→Z" else "Sıra: En Yeni") },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                )
            }

            if (fetching) {
                androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            fetchInfo?.let { info ->
                Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (providerModels.isNotEmpty()) {
                androidx.compose.material3.OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("Model ara (${filtered.size}/${providerModels.size})") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 340.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filtered.size, key = { idx -> filtered[idx].id }) { idx ->
                        val m = filtered[idx]
                        val isSelected = activeModel == m.id
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    SettingsStore.updateLlmSettings { s ->
                                        s.copy(selectedModels = s.selectedModels + (activeProvider.name to m.id))
                                    }
                                    onDismiss()
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(m.id, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    val meta = buildString {
                                        if (m.isFreeTier) append("Ücretsiz")
                                        if (m.supportsVision) {
                                            if (isNotEmpty()) append(" • ")
                                            append("Görsel")
                                        }
                                        if (m.supportsAudioInput) {
                                            if (isNotEmpty()) append(" • ")
                                            append("Ses")
                                        }
                                        if (m.isPreviewCatalog) {
                                            if (isNotEmpty()) append(" • ")
                                            append("Önizleme")
                                        }
                                    }
                                    if (meta.isNotBlank()) {
                                        Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                if (isSelected) {
                                    Icon(Icons.Default.Check, contentDescription = "Seçili", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            } else if (!fetching) {
                Text(
                    "${activeProvider.shortLabel} için canlı model çekilemedi. İnternet bağlantınızı veya API anahtarınızı kontrol edin.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlusToolsSheet(
    torchOn: Boolean,
    onDismiss: () -> Unit,
    onOpenTerminal: () -> Unit,
    onCameraMode: (VisionMode) -> Unit,
    onGalleryInvoice: () -> Unit,
    onPickFileToRead: () -> Unit,
    onPickFileToShare: () -> Unit,
    onComposeEmail: () -> Unit,
    onDeepResearchPrompt: () -> Unit,
    onClearNotifications: () -> Unit,
    onReadNotifications: () -> Unit,
    onReadScreen: () -> Unit,
    onToggleFlashlight: () -> Unit,
    onReadBatteryHealth: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "Aslan Araçları",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                "Kamera ve dosya okumaları yalnızca RAM'de işlenir, depolamaya kaydedilmez.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            ToolSheetRow("Ubuntu / Linux Terminali Aç", "Komut çalıştır, dosya indir, Termux/OpenCode/OpenClaw yönet") {
                onDismiss()
                onOpenTerminal()
            }
            ToolSheetRow("Kamerayla Gör / Sahneyi Anlat", "Önünüzdeki nesneleri ve yazıları sesli anlatır") {
                onDismiss()
                onCameraMode(VisionMode.DESCRIBE_SCENE)
            }
            ToolSheetRow("Fatura / Fiş Oku (Kamera)", "Tutar, kurum ve son ödeme tarihini çıkarır") {
                onDismiss()
                onCameraMode(VisionMode.INVOICE_RECEIPT)
            }
            ToolSheetRow("Belge / Yazı Oku (Kamera)", "Kağıt veya ekrandaki yazıları eksiksiz okur") {
                onDismiss()
                onCameraMode(VisionMode.READ_TEXT)
            }
            ToolSheetRow("Galeriden Fotoğraf / Belge Oku", "Kayıtlı bir fotoğrafı analiz eder") {
                onDismiss()
                onGalleryInvoice()
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            ToolSheetRow("Dosya Oku ve Özetle (Metin / Belge)", "Cihazdan dosya seçip içeriğini sesli özetler") {
                onDismiss()
                onPickFileToRead()
            }
            ToolSheetRow("Dosya Paylaş", "Cihazdan herhangi bir dosyayı WhatsApp/Mail/Drive'a gönderir") {
                onDismiss()
                onPickFileToShare()
            }
            ToolSheetRow("E-posta Yaz / Gönder", "E-posta uygulamasında hazır taslak açar") {
                onDismiss()
                onComposeEmail()
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            ToolSheetRow("Derin Web Araştırması", "Birden fazla web kaynağını tarayıp kapsamlı özet çıkarır") {
                onDismiss()
                onDeepResearchPrompt()
            }
            ToolSheetRow("Pil Sağlığı ve Şarj Raporu", "Sıcaklık, voltaj, akım ve tahmini pil sağlığı yüzdesi") {
                onDismiss()
                onReadBatteryHealth()
            }
            ToolSheetRow("Tüm Bildirimleri Anında Temizle", "Kaydırmadan tek hamlede tüm bildirimleri siler") {
                onDismiss()
                onClearNotifications()
            }
            ToolSheetRow("Bildirimleri Sesli Oku", "Son gelen mesaj ve bildirimleri özetler") {
                onDismiss()
                onReadNotifications()
            }
            ToolSheetRow("Ekranı Oku", "Açık uygulamadaki yazıları özetler") {
                onDismiss()
                onReadScreen()
            }
            ToolSheetRow(
                if (torchOn) "El Fenerini Kapat" else "El Fenerini Aç",
                "Donanım flaşını anında kontrol eder"
            ) {
                onDismiss()
                onToggleFlashlight()
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ToolSheetRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 54.dp)
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Clean end-user Control Center sheet (no API/model jargon on main UI).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileControlSheet(
    onDismiss: () -> Unit,
    onOpenSettingsCategory: (SettingsCategory) -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenLogs: () -> Unit,
    onReopenOnboarding: () -> Unit,
    onStartLive: () -> Unit
) {
    val serviceStatus by ServiceStateHolder.serviceStatus.collectAsStateWithLifecycle()
    val llm by SettingsStore.llmSettings.collectAsStateWithLifecycle()
    val security by SettingsStore.securitySettings.collectAsStateWithLifecycle()
    val skills by com.aslan.assistant.agent.SkillMemoryEngine.skills.collectAsStateWithLifecycle()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Aslan Kontrol Merkezi",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Kapat")
                }
            }

            // Top Account / Status Card
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer)
                    ) {
                        AslanSparkEmblem(size = 28.dp)
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = llm.userDisplayName.ifBlank { "Aslan AI Asistan" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Öğrenilen Hızlı Hafıza: ${skills.size} beceri",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        val badgeText = when {
                            !security.allowScreenUiControl -> "Ekran Dokunma Kapalı • v${BuildConfig.VERSION_NAME}"
                            security.effectiveScreenFullAutonomous -> "Tam Yetkili Mod Açık • v${BuildConfig.VERSION_NAME}"
                            serviceStatus.isConnected -> "Hazır ve Bağlı • v${BuildConfig.VERSION_NAME}"
                            else -> "Erişilebilirlik Kapalı • v${BuildConfig.VERSION_NAME}"
                        }
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (security.effectiveScreenFullAutonomous) MaterialTheme.colorScheme.error
                            else if (serviceStatus.isConnected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            Button(
                onClick = {
                    onDismiss()
                    onStartLive()
                },
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
            ) {
                LiveWaveVectorIcon(tint = MaterialTheme.colorScheme.onPrimary, size = 20.dp)
                Spacer(modifier = Modifier.width(10.dp))
                Text("Aslan Canlı'yı Başlat (Kesintisiz Sesli Mod)")
            }

            // Grouped Settings Card (Consumer-first order!)
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    ProfileMenuItem(
                        icon = { AslanSparkEmblem(size = 22.dp) },
                        title = "Ubuntu / Linux Terminal & Ajan",
                        subtitle = "Yerleşik kabuk, Termux/Ubuntu, OpenCode & OpenClaw"
                    ) {
                        onDismiss()
                        onOpenTerminal()
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    ProfileMenuItem(
                        icon = { Icon(Icons.Default.Lock, contentDescription = null) },
                        title = "Güvenlik ve Yetkiler",
                        subtitle = "Ekran (${security.screenControlPermissionLevel.shortLabel}) • Terminal (${security.terminalPermissionLevel.shortLabel})"
                    ) {
                        onDismiss()
                        onOpenSettingsCategory(SettingsCategory.SECURITY)
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    ProfileMenuItem(
                        icon = { Icon(Icons.Default.Warning, contentDescription = null) },
                        title = "Telefon İzinleri ve Bildirimler",
                        subtitle = "Erişilebilirlik, Bildirimler, Kişiler, SMS, Kamera"
                    ) {
                        onDismiss()
                        onOpenSettingsCategory(SettingsCategory.PHONE)
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    ProfileMenuItem(
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        title = "Genel Ayarlar ve Öğrenilen Hafıza",
                        subtitle = "Tema, hızlı beceriler, ses, otomasyon ve konum"
                    ) {
                        onDismiss()
                        onOpenSettingsCategory(SettingsCategory.GENERAL)
                    }
                }
            }

            // Secondary group: Logs, Onboarding & Advanced API at the very bottom
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    ProfileMenuItem(
                        icon = { Icon(Icons.Default.Info, contentDescription = null) },
                        title = "Uygulama Günlükleri",
                        subtitle = "Tüm hata ve adım kayıtlarını inceleyin"
                    ) {
                        onDismiss()
                        onOpenLogs()
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    ProfileMenuItem(
                        icon = { Icon(Icons.Default.Info, contentDescription = null) },
                        title = "İlk Kurulum ve Kullanım Rehberi",
                        subtitle = "İzinleri adım adım yeniden kontrol edin"
                    ) {
                        onDismiss()
                        onReopenOnboarding()
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    ProfileMenuItem(
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        title = "Gelişmiş: Yapay Zekâ & API Ayarları",
                        subtitle = "İsteğe bağlı kendi API anahtarınız, OpenCode Zen, DeepSeek"
                    ) {
                        onDismiss()
                        onOpenSettingsCategory(SettingsCategory.AI)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ProfileMenuItem(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 58.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon()
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
