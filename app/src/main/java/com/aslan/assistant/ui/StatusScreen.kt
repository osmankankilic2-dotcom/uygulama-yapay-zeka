package com.aslan.assistant.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.agent.AgentLoopController
import com.aslan.assistant.agent.AslanLiveController
import com.aslan.assistant.agent.ChatEntry
import com.aslan.assistant.agent.ChatSessionController
import com.aslan.assistant.agent.InteractionMode
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.AssistantRunState
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.service.DeviceHardwareController
import com.aslan.assistant.service.VisionAnalyzer
import com.aslan.assistant.service.VisionMode
import com.aslan.assistant.speech.OfflineLanguageChecker
import com.aslan.assistant.speech.SpeechController
import com.aslan.assistant.util.AccessibilityCheckUtil
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatusScreen(
    showToolsTrigger: Int = 0,
    onOpenTerminal: () -> Unit = {},
    onOpenAiSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val serviceStatus by ServiceStateHolder.serviceStatus.collectAsStateWithLifecycle()
    val runState by ServiceStateHolder.runState.collectAsStateWithLifecycle()
    val statusDetail by ServiceStateHolder.statusDetail.collectAsStateWithLifecycle()
    val lastError by ServiceStateHolder.lastError.collectAsStateWithLifecycle()
    val llmSettings by SettingsStore.llmSettings.collectAsStateWithLifecycle()
    val securitySettings by SettingsStore.securitySettings.collectAsStateWithLifecycle()

    val pendingPrompt by AgentLoopController.pendingPrompt.collectAsStateWithLifecycle()
    val recentSteps by AgentLoopController.recentSteps.collectAsStateWithLifecycle()
    val chatEntries by ChatSessionController.entries.collectAsStateWithLifecycle()
    val chatBusy by ChatSessionController.isBusy.collectAsStateWithLifecycle()
    val chatBusyLabel by ChatSessionController.busyLabel.collectAsStateWithLifecycle()
    val liveState by AslanLiveController.state.collectAsStateWithLifecycle()

    val isDictating by SpeechController.isDictating.collectAsStateWithLifecycle()
    val needsOfflinePack by SpeechController.needsOfflinePackDownload.collectAsStateWithLifecycle()

    var commandText by rememberSaveable { mutableStateOf("") }
    var promptReplyText by rememberSaveable { mutableStateOf("") }
    var forceDeepResearchNext by rememberSaveable { mutableStateOf(false) }
    var showPlusTools by remember { mutableStateOf(false) }
    var torchOn by remember { mutableStateOf(DeviceHardwareController.isTorchOn()) }

    var pendingVisionMode by remember { mutableStateOf(VisionMode.DESCRIBE_SCENE) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var visionBusy by remember { mutableStateOf(false) }

    var hasMicPermission by remember { mutableStateOf(SpeechController.hasMicPermission(context)) }
    var hasCameraPermission by remember { mutableStateOf(checkCameraPermission(context)) }
    var pendingMicAction by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(showToolsTrigger) {
        if (showToolsTrigger > 0) showPlusTools = true
    }

    LaunchedEffect(chatEntries.size, recentSteps.size, chatBusy, visionBusy) {
        val total = chatEntries.size
        if (total > 0) {
            runCatching { listState.animateScrollToItem(total - 1) }
        }
    }

    fun analyzeUri(uri: Uri, mode: VisionMode) {
        scope.launch {
            visionBusy = true
            ChatSessionController.appendEntry(
                isUser = true,
                text = mode.title,
                mode = InteractionMode.CHAT,
                subtitle = "Kamera / Belge (yalnızca RAM)"
            )
            ErrorNotifier.speakInfo("Fotoğraf analiz ediliyor, lütfen bekleyin.")
            val (ok, text) = VisionAnalyzer.analyzePhotoUri(context, uri, mode)
            visionBusy = false
            ChatSessionController.appendEntry(
                isUser = false,
                text = text,
                mode = InteractionMode.CHAT,
                subtitle = if (ok) "${mode.title} • Görsel RAM'den silindi" else "Analiz Hatası"
            )
            if (ok) {
                ErrorNotifier.speakInfo(text)
            } else {
                ErrorNotifier.reportError("Vision", text)
            }
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { saved ->
        val uri = pendingCameraUri
        if (saved && uri != null) {
            analyzeUri(uri, pendingVisionMode)
        } else {
            VisionAnalyzer.cleanupTempCameraCache(context)
        }
    }

    val pickGalleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            analyzeUri(uri, pendingVisionMode)
        }
    }

    val pickFileToReadLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val (ok, text) = com.aslan.assistant.service.ProductivityTools.readTextFileFromUri(context, uri)
                if (ok) {
                    ChatSessionController.sendChatMessage(
                        context = context,
                        userText = "Bu dosyanın içeriğini Türkçe, net ve kısa şekilde özetle:\n\n${text.take(6000)}",
                        forceDeepResearch = false,
                        speakReply = true
                    )
                } else {
                    ErrorNotifier.reportError("FileRead", text)
                }
            }
        }
    }

    val pickFileToShareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val (_, msg) = com.aslan.assistant.service.ProductivityTools.shareFileUri(context, uri)
            ChatSessionController.appendEntry(false, msg, InteractionMode.TASK, "Dosya Paylaşımı")
        }
    }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            val uri = VisionAnalyzer.createTempCameraUri(context)
            pendingCameraUri = uri
            takePictureLauncher.launch(uri)
        } else {
            ErrorNotifier.reportError("Camera", "Kamera izni verilmedi. '+' menüsünden Galeriden Oku seçeneğini kullanabilirsiniz.")
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        val next = pendingMicAction
        pendingMicAction = null
        if (!granted) {
            ErrorNotifier.reportError("Permission", "Mikrofon izni reddedildi. Yazılı komut kutusunu kullanabilirsiniz.")
        } else {
            AppLogger.info("Permission", "Mikrofon izni verildi.")
            if (next == "DICTATE") {
                SpeechController.startDictation(context, existingText = commandText) { updated ->
                    commandText = updated
                }
            } else if (next == "LIVE") {
                AslanLiveController.startLive(context, startExpanded = true)
            }
        }
    }

    fun launchCamera(mode: VisionMode) {
        pendingVisionMode = mode
        if (!hasCameraPermission) {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        } else {
            val uri = VisionAnalyzer.createTempCameraUri(context)
            pendingCameraUri = uri
            takePictureLauncher.launch(uri)
        }
    }

    fun submitCurrentCommand() {
        val text = commandText.trim()
        if (isDictating) {
            SpeechController.stopListening()
        }
        if (text.isBlank()) return
        commandText = ""
        val deepNow = forceDeepResearchNext
        forceDeepResearchNext = false

        if (!com.aslan.assistant.agent.CommandIntent.isAction(text)) {
            ChatSessionController.sendChatMessage(
                context = context,
                userText = text,
                forceDeepResearch = deepNow,
                speakReply = true
            )
        } else {
            ChatSessionController.runTaskFromChat(context, text)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ServiceStateHolder.refreshServiceStatus(context)
        hasMicPermission = SpeechController.hasMicPermission(context)
        hasCameraPermission = checkCameraPermission(context)
    }

    if (showPlusTools) {
        PlusToolsSheet(
            torchOn = torchOn,
            onDismiss = { showPlusTools = false },
            onOpenTerminal = onOpenTerminal,
            onCameraMode = { mode -> launchCamera(mode) },
            onGalleryInvoice = {
                pendingVisionMode = VisionMode.INVOICE_RECEIPT
                pickGalleryLauncher.launch("image/*")
            },
            onPickFileToRead = { pickFileToReadLauncher.launch(arrayOf("text/*", "application/json", "*/*")) },
            onPickFileToShare = { pickFileToShareLauncher.launch(arrayOf("*/*")) },
            onComposeEmail = {
                val (_, msg) = com.aslan.assistant.service.ProductivityTools.openEmailComposer(context)
                ChatSessionController.appendEntry(false, msg, InteractionMode.TASK, "E-posta / Gmail")
                ErrorNotifier.speakInfo(msg)
            },
            onDeepResearchPrompt = {
                forceDeepResearchNext = true
            },
            onClearNotifications = {
                ChatSessionController.runTaskFromChat(context, "Bildirimleri temizle")
            },
            onReadNotifications = {
                ChatSessionController.runTaskFromChat(context, "Bildirimleri oku")
            },
            onReadScreen = {
                ChatSessionController.runTaskFromChat(context, "Ekranı oku")
            },
            onToggleFlashlight = {
                val (ok, msg) = DeviceHardwareController.setFlashlight(context, !torchOn)
                if (ok) torchOn = !torchOn
                ChatSessionController.appendEntry(false, msg, InteractionMode.TASK, "Donanım")
                ErrorNotifier.speakInfo(msg)
            },
            onReadBatteryHealth = {
                val msg = com.aslan.assistant.service.BatteryHealthAnalyzer.inspect(context).toSpokenReport()
                ChatSessionController.appendEntry(false, msg, InteractionMode.TASK, "Pil Sağlığı")
                ErrorNotifier.speakInfo(msg)
            }
        )
    }

    val isDarkBg = MaterialTheme.colorScheme.background == Color(0xFF000000)
    val bgBrush = if (isDarkBg) {
        Brush.verticalGradient(
            colors = listOf(
                Color(0xFF000000),
                Color(0xFF000000),
                Color(0xFF03091B),
                Color(0xFF0A1A47)
            )
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(
                MaterialTheme.colorScheme.background,
                MaterialTheme.colorScheme.background
            )
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(bgBrush)
            .imePadding()
    ) {
        // Slim contextual banners (ONLY when actionable — keeps screen clean like Gemini!)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!serviceStatus.isConnected && securitySettings.allowScreenUiControl && commandText.length < 160 && com.aslan.assistant.agent.CommandIntent.terminalTarget(commandText) == null && com.aslan.assistant.agent.CommandIntent.isAction(commandText)) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Erişilebilirlik Servisi Kapalı",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                "Ekrana dokunma ve kaydırma için erişilebilirliği açın.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        TextButton(
                            onClick = { AccessibilityCheckUtil.openAccessibilitySettings(context) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Aç", fontWeight = FontWeight.Bold) }
                    }
                }
            }

            if (securitySettings.effectiveScreenFullAutonomous) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Tam Yetkili (Otonom) Ekran Modu Açık — Onay sormadan işlem yapılır",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                SettingsStore.updateSecuritySettings {
                                    it.copy(
                                        fullAuthorityAutonomousMode = false,
                                        screenControlPermissionLevel = com.aslan.assistant.agent.ControlPermissionLevel.CRITICAL_ONLY
                                    )
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        ) { Text("Kapat") }
                    }
                }
            }

            if (liveState.active) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF152957),
                    border = BorderStroke(1.dp, Color(0xFF4B8BFF)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "✦ Aslan Canlı • ${liveState.phase.label}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFDCE8FF)
                            )
                            Text(
                                "Siz kapatmadan kapanmaz",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF93C5FD)
                            )
                        }
                        Text(
                            liveState.statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { AslanLiveController.toggleMute(context) },
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            ) { Text(if (liveState.muted) "Sesi Aç" else "Sessize Al") }
                            OutlinedButton(
                                onClick = { AslanLiveController.toggleExpanded() },
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            ) { Text(if (liveState.expanded) "Köşede Küçült" else "Köşede Büyüt") }
                            Button(
                                onClick = { AslanLiveController.stopLive(context, announce = true) },
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            ) { Text("Canlıyı Kapat") }
                        }
                    }
                }
            }

            // Pending approval / question card
            pendingPrompt?.let { prompt ->
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (prompt.isConfirmation) "Onayınız Gerekiyor" else "Aslan Soru Soruyor",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(prompt.message, style = MaterialTheme.typography.bodyMedium)
                        if (prompt.isConfirmation) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Button(
                                    onClick = { AgentLoopController.submitUserConfirmation(true) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) { Text("İzin Ver") }
                                if (prompt.ruleKey != null) {
                                    OutlinedButton(
                                        onClick = { AgentLoopController.submitUserAlwaysAllow() },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) { Text("Her Zaman İzin Ver") }
                                }
                                OutlinedButton(
                                    onClick = { AgentLoopController.submitUserConfirmation(false) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) { Text("Reddet") }
                            }
                        } else {
                            OutlinedTextField(
                                value = promptReplyText,
                                onValueChange = { promptReplyText = it },
                                label = { Text("Yanıtınız") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        AgentLoopController.submitUserReply(promptReplyText.ifBlank { "Devam et" })
                                        promptReplyText = ""
                                    },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) { Text("Gönder") }
                                OutlinedButton(
                                    onClick = { AgentLoopController.submitUserConfirmation(false) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) { Text("İptal") }
                            }
                        }
                    }
                }
            }

            lastError?.let { err ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            err.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { ErrorNotifier.speakInfo(err.message) },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        ) { Text("Oku") }
                        IconButton(onClick = { ServiceStateHolder.clearError() }) {
                            Icon(Icons.Default.Close, contentDescription = "Hatayı kapat")
                        }
                    }
                }
            }

            if (needsOfflinePack) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Çevrimdışı Türkçe ses paketi eksik.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { OfflineLanguageChecker.openOfflineSpeechPackSettings(context) },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        ) { Text("İndir") }
                    }
                }
            }
        }

        // CENTER CANVAS: Serene Gemini-style greeting OR clean conversation/task stream
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (chatEntries.isEmpty() && !runState.isActiveSession && !chatBusy && !visionBusy) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 28.dp)
                ) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(com.aslan.assistant.R.drawable.aslan_wordmark),
                        contentDescription = "Aslan AI",
                        modifier = Modifier.widthIn(max = 300.dp).fillMaxWidth().aspectRatio(10f / 3f)
                            .clip(RoundedCornerShape(16.dp))
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    val greeting = if (llmSettings.userDisplayName.isNotBlank()) {
                        "Ne sormak istersin,\n${llmSettings.userDisplayName}?"
                    } else {
                        "Ne sormak veya\nyaptırmak istersin?"
                    }
                    Text(
                        text = greeting,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.semantics { heading() }
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(chatEntries, key = { it.id }) { entry ->
                        ChatBubbleItem(entry = entry)
                    }

                    if (runState.isActiveSession || chatBusy || visionBusy) {
                        item(key = "active_progress") {
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = when {
                                            visionBusy -> "Fotoğraf analiz ediliyor (RAM)..."
                                            chatBusy -> chatBusyLabel ?: "Yanıt hazırlanıyor..."
                                            else -> statusDetail
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    recentSteps.takeLast(3).forEach { st ->
                                        Text(
                                            "#${st.stepNumber} ${st.thought.ifBlank { st.actionSummary }} → ${st.resultSummary}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (runState.isActiveSession) {
                                            OutlinedButton(
                                                onClick = { ServiceStateHolder.togglePauseResume(context) },
                                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                            ) { Text(if (runState == AssistantRunState.PAUSED) "Devam Et" else "Duraklat") }
                                            OutlinedButton(
                                                onClick = { AgentLoopController.stop(context) },
                                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                            ) { Text("Durdur") }
                                        } else if (chatBusy) {
                                            OutlinedButton(
                                                onClick = { ChatSessionController.cancelChat() },
                                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                            ) { Text("İptal") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // BOTTOM DOCKED AREA (Exact Gemini Screenshot 1 ergonomics)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            // Active dictation or deep-research status chip right above input pill
            if (isDictating) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xFF451A03),
                    border = BorderStroke(1.dp, Color(0xFFF59E0B)),
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            "Dinliyor...",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFFFEF3C7)
                        )
                        if (commandText.isNotBlank()) {
                            Text(
                                "Gönder",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF93C5FD),
                                modifier = Modifier.clickable { submitCurrentCommand() }
                            )
                        }
                        Text(
                            "Durdur",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFFBBF24),
                            modifier = Modifier.clickable { SpeechController.stopListening() }
                        )
                    }
                }
            } else if (forceDeepResearchNext) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.padding(bottom = 8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clickable { forceDeepResearchNext = false }
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(
                            "Derin Web Araştırması Seçili • Kapat ✕",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            // Rounded Dark Pill Input Bar (Screenshot 1)
            Surface(
                shape = RoundedCornerShape(30.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp)
                ) {
                    // '+' Camera & Tools button
                    IconButton(
                        onClick = { showPlusTools = true },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Kamera ve hızlı araçları aç",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Multi-line clean text box (also receives continuous dictation!)
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp, vertical = 6.dp)
                    ) {
                        if (commandText.isEmpty()) {
                            Text(
                                text = "Bir şey sor veya komut ver…",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        BasicTextField(
                            value = commandText,
                            onValueChange = { commandText = it },
                            textStyle = TextStyle(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 16.sp,
                                lineHeight = 22.sp
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            maxLines = 4,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics {
                                    contentDescription = "Soru veya komut"
                                }
                        )
                    }

                    // Continuous Dictation Microphone Button (talk as long as needed -> tap Send!)
                    IconButton(
                        onClick = {
                            if (isDictating) {
                                SpeechController.stopListening()
                            } else if (!hasMicPermission) {
                                pendingMicAction = "DICTATE"
                                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                SpeechController.startDictation(context, existingText = commandText) { updated ->
                                    commandText = updated
                                }
                            }
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(if (isDictating) Color(0xFFB91C1C) else Color.Transparent)
                            .semantics {
                                contentDescription = if (isDictating) {
                                    "Dikte mikrofonu açık, duraklatmak için dokunun"
                                } else {
                                    "Mikrofonla dikte başlat, konuşmayı bitirince Gönder'e basın"
                                }
                            }
                    ) {
                        MicrophoneVectorIcon(
                            tint = if (isDictating) Color.White else MaterialTheme.colorScheme.onSurface,
                            size = 22.dp
                        )
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    // Far-right circular button: Send when text exists, Aslan Canlı Live button when empty!
                    if (commandText.isNotBlank()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF2563EB))
                                .clickable { submitCurrentCommand() }
                                .semantics { contentDescription = "Komutu gönder" }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    } else {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(if (liveState.active) Color(0xFFDC2626) else Color(0xFF1E3A8A))
                                .clickable {
                                    if (liveState.active) {
                                        AslanLiveController.toggleExpanded()
                                    } else if (!hasMicPermission) {
                                        pendingMicAction = "LIVE"
                                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    } else {
                                        AslanLiveController.startLive(context, startExpanded = true)
                                    }
                                }
                                .semantics {
                                    contentDescription = if (liveState.active) {
                                        "Aslan Canlı açık, köşe penceresini büyüt veya küçült"
                                    } else {
                                        "Aslan Canlı sürekli sesli modu başlat"
                                    }
                                }
                        ) {
                            LiveWaveVectorIcon(tint = Color.White, size = 22.dp)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatBubbleItem(entry: ChatEntry) {
    val context = LocalContext.current
    var actionFeedback by remember(entry.id) { mutableStateOf<String?>(null) }
    val deliverables = remember(entry.id, entry.text) {
        if (!entry.isUser) com.aslan.assistant.service.ChatAttachmentExporter.extractCodeDeliverables(entry.text)
        else emptyList()
    }

    if (entry.isUser) {
        Row(
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.fillMaxWidth()
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth(0.84f)
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(
                        text = entry.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    TextButton(onClick = {
                        actionFeedback = com.aslan.assistant.service.ChatAttachmentExporter.copyText(context, "Mesajım", entry.text).second
                    }) { Text("Kopyala") }
                    actionFeedback?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                    entry.subtitle?.let { sub ->
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                        )
                    }
                }
            }
        }
    } else {
        Surface(
            shape = RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        AslanSparkEmblem(size = 18.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = entry.subtitle ?: "Aslan",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                val (_, msg) = com.aslan.assistant.service.ChatAttachmentExporter.copyText(context, "Aslan Yanıtı", entry.text)
                                actionFeedback = msg
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                        ) { Text("Kopyala") }
                        TextButton(
                            onClick = { ErrorNotifier.speakInfo(entry.text) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                        ) { Text("Sesli Oku") }
                    }
                }
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(entry.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                }

                // Rich Deliverable Cards for any code/HTML/JSON/Markdown/Script blocks!
                if (deliverables.isNotEmpty()) {
                    deliverables.forEach { fileBlock ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "📄 ${fileBlock.suggestedFileName} (${fileBlock.language.uppercase()})",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = fileBlock.content.lines().take(4).joinToString("\n"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 4
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            actionFeedback = com.aslan.assistant.service.ChatAttachmentExporter
                                                .copyText(context, fileBlock.suggestedFileName, fileBlock.content).second
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 38.dp)
                                    ) { Text("Kopyala") }
                                    OutlinedButton(
                                        onClick = {
                                            val f = com.aslan.assistant.service.ChatAttachmentExporter
                                                .writeExportFile(context, fileBlock.suggestedFileName, fileBlock.content)
                                            actionFeedback = com.aslan.assistant.service.ChatAttachmentExporter
                                                .openFile(context, f, fileBlock.mimeType).second
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 38.dp)
                                    ) { Text("Aç") }
                                    OutlinedButton(
                                        onClick = {
                                            actionFeedback = com.aslan.assistant.service.ChatAttachmentExporter
                                                .saveToDownloads(context, fileBlock.suggestedFileName, fileBlock.content, fileBlock.mimeType).second
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 38.dp)
                                    ) { Text("İndir") }
                                    OutlinedButton(
                                        onClick = {
                                            val f = com.aslan.assistant.service.ChatAttachmentExporter
                                                .writeExportFile(context, fileBlock.suggestedFileName, fileBlock.content)
                                            actionFeedback = com.aslan.assistant.service.ChatAttachmentExporter
                                                .shareFile(context, f, fileBlock.mimeType).second
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 38.dp)
                                    ) { Text("Paylaş") }
                                }
                            }
                        }
                    }
                } else if (entry.text.length >= 160) {
                    // Quick Save / Share row for long plain-text replies (documents, notes, research reports)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = {
                                val name = "aslan_not_${entry.id}.txt"
                                actionFeedback = com.aslan.assistant.service.ChatAttachmentExporter
                                    .saveToDownloads(context, name, entry.text, "text/plain").second
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                        ) { Text("Dosya İndir") }
                        TextButton(
                            onClick = {
                                val f = com.aslan.assistant.service.ChatAttachmentExporter
                                    .writeExportFile(context, "aslan_not_${entry.id}.txt", entry.text)
                                actionFeedback = com.aslan.assistant.service.ChatAttachmentExporter
                                    .shareFile(context, f, "text/plain").second
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                        ) { Text("Paylaş") }
                    }
                }

                actionFeedback?.let { fb ->
                    Text(
                        text = fb,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

private fun checkCameraPermission(context: android.content.Context): Boolean {
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED
}
