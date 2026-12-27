package com.aslan.assistant.ui

import androidx.compose.foundation.layout.heightIn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.verticalScroll
import com.aslan.assistant.agent.AgentLoopController
import com.aslan.assistant.agent.RiskGuard
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.ProviderType
import com.aslan.assistant.service.commandPurpose
import com.aslan.assistant.service.AslanTerminalEngine
import com.aslan.assistant.service.TerminalExecutionTarget
import kotlinx.coroutines.launch

/**
 * Interactive Built-in Linux Terminal + Termux/Ubuntu PRoot + OpenCode/OpenClaw Agent Console.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TerminalScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val entries by AslanTerminalEngine.entries.collectAsStateWithLifecycle()
    val envStatus by AslanTerminalEngine.envStatus.collectAsStateWithLifecycle()
    val currentPath by AslanTerminalEngine.currentPath.collectAsStateWithLifecycle()
    val terminalSettings by SettingsStore.terminalSettings.collectAsStateWithLifecycle()

    var selectedTarget by rememberSaveable { mutableStateOf(terminalSettings.selectedTarget) }
    var autonomousMode by rememberSaveable { mutableStateOf(false) }
    var showWorkspaceFiles by rememberSaveable { mutableStateOf(false) }
    var commandInput by rememberSaveable { mutableStateOf("") }
    val agentPrompt by AgentLoopController.pendingPrompt.collectAsStateWithLifecycle()
    var terminalConfirmation by remember { mutableStateOf<Triple<String, TerminalExecutionTarget, String>?>(null) }
    var agentReply by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var bannerMsg by remember { mutableStateOf<String?>(null) }
    var filesTick by remember { mutableStateOf(0) }
    val workspaceFiles = remember(filesTick, entries.size, showWorkspaceFiles) {
        if (showWorkspaceFiles) com.aslan.assistant.service.ChatAttachmentExporter.listWorkspaceFiles(context) else emptyList()
    }

    var installUbuntu by remember { mutableStateOf(false) }
    var showExtras by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { allowed ->
        AslanTerminalEngine.refreshStaticStatus(context)
        if (!allowed) {
            selectedTarget = TerminalExecutionTarget.EMBEDDED_SHELL
            bannerMsg = "Termux izni verilmedi. Yerleşik terminal kullanılabilir."
        } else bannerMsg = "Termux komut izni açık."
    }
    LaunchedEffect(Unit) { AslanTerminalEngine.refreshStaticStatus(context) }

    LaunchedEffect(selectedTarget) {
        if (terminalSettings.selectedTarget != selectedTarget)
            SettingsStore.updateTerminalSettings { it.copy(selectedTarget = selectedTarget) }
    }
    LaunchedEffect(entries.lastOrNull()?.id) {
        if (entries.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(entries.size - 1) }
        }
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        bannerMsg = "$label panoya kopyalandı."
    }

    if (installUbuntu) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { installUbuntu = false },
            title = { Text("Ubuntu 24.04.4 ve OpenCode 2.6.7") },
            text = { Text("APK içindeki ARM64 ortamı uygulama depolamasına açılır. En az 570 MB boş alan gerekir. Termux ve root gerekmez. OpenCode çalışma geçmişi oluşturabilir. Ubuntu komutları uygulamanın izinleriyle çalışır.") },
            confirmButton = { TextButton(onClick = {
                installUbuntu = false
                busy = true
                bannerMsg = "Ubuntu hazırlanıyor…"
                scope.launch {
                    try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.aslan.assistant.service.UbuntuTerminal.install(context)
                        }
                        selectedTarget = TerminalExecutionTarget.UBUNTU
                        bannerMsg = "Ubuntu açıldı. Başlangıç testi çalışıyor…"
                        val result = AslanTerminalEngine.runCommand(context, "cat /etc/os-release && opencode --version", TerminalExecutionTarget.UBUNTU)
                        bannerMsg = if (result.success) "Ubuntu ve OpenCode hazır." else "Başlatma başarısız. Terminal çıktısını kontrol edin."
                    } catch (e: Exception) { bannerMsg = "Kurulum tamamlanamadı: ${e.message}" }
                    finally { busy = false }
                }
            }) { Text("Kur ve denetle") } },
            dismissButton = { TextButton(onClick = { installUbuntu = false }) { Text("Vazgeç") } }
        )
    }

    fun executeCommand(command: String, target: TerminalExecutionTarget) {
        commandInput = ""
        busy = true
        scope.launch {
            try {
                val result = AslanTerminalEngine.runCommand(context, command, target = target)
                if (!result.success) bannerMsg = result.output.take(280)
                filesTick++
            } finally { busy = false }
        }
    }

    fun submitCommand(raw: String) {
        val clean = raw.trim()
        if (busy || clean.isBlank()) return
        if (!terminalSettings.terminalEnabled) {
            bannerMsg = "Terminal kapalı. Terminal ve OpenCode ayarlarından açabilirsiniz."
            return
        }
        val inspection = com.aslan.assistant.agent.TerminalAgent.inspection(
            com.aslan.assistant.agent.CommandIntent.terminalBody(clean), selectedTarget)
        if (autonomousMode || inspection != null || com.aslan.assistant.agent.CommandIntent.terminalTarget(clean) != null) {
            if (!terminalSettings.allowAgentTerminalExecution) {
                bannerMsg = "Ajanın terminal erişimi kapalı. Terminal ve OpenCode ayarlarından açabilirsiniz."
                return
            }
            commandInput = ""
            bannerMsg = "Komut hazırlanıyor • ${selectedTarget.displayLabel}"
            AgentLoopController.startGoal(
                context = context,
                goal = clean,
                terminalTarget = selectedTarget,
                onCompleted = { summary -> scope.launch { bannerMsg = if (summary.contains("Komut: ")) "İşlem sonucu terminal geçmişinde." else summary.take(360); filesTick++ } }
            )
            return
        }
        val confirmation = RiskGuard.checkTerminalConfirmationNeeded(clean, SettingsStore.securitySettings.value)
        if (confirmation != null) {
            terminalConfirmation = Triple(clean, selectedTarget, confirmation.first)
        } else {
            executeCommand(clean, selectedTarget)
        }
    }

    terminalConfirmation?.let { (command, target, message) ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { terminalConfirmation = null },
            title = { Text("Terminal onayı") },
            text = { Text(target.displayLabel + "\n" + commandPurpose(command) + "\n" + message) },
            confirmButton = {
                Button(onClick = {
                    terminalConfirmation = null
                    executeCommand(command, target)
                }) { Text("Çalıştır") }
            },
            dismissButton = { TextButton(onClick = { terminalConfirmation = null }) { Text("Vazgeç") } }
        )
    }

    agentPrompt?.takeIf { terminalConfirmation == null }?.let { prompt ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { AgentLoopController.submitUserConfirmation(false) },
            title = { Text(if (prompt.isConfirmation) "İşlem onayı" else "Aslan’ın sorusu") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(prompt.message)
                    if (!prompt.isConfirmation) OutlinedTextField(
                        value = agentReply, onValueChange = { agentReply = it },
                        label = { Text("Yanıt") }
                    )
                }
            },
            confirmButton = {
                Button(enabled = prompt.isConfirmation || agentReply.isNotBlank(), onClick = {
                    if (prompt.isConfirmation) AgentLoopController.submitUserConfirmation(true)
                    else AgentLoopController.submitUserReply(agentReply)
                    agentReply = ""
                }) { Text(if (prompt.isConfirmation) "İzin ver" else "Yanıtla") }
            },
            dismissButton = { TextButton(onClick = { AgentLoopController.submitUserConfirmation(false) }) { Text("Reddet") } }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("Yerleşik terminal", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { showOptions = true }) { Text("OpenCode") }
            TextButton(onClick = { showExtras = true }) { Text("Termux") }
        }
        if (showOptions) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showOptions = false },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) { OpenCodeOptions() } },
                confirmButton = { TextButton(onClick = { showOptions = false }) { Text("Kapat") } }
            )
        }
        if (showExtras) androidx.compose.material3.AlertDialog(
            onDismissRequest = { showExtras = false },
            confirmButton = { TextButton(onClick = { showExtras = false }) { Text("Kapat") } },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "Aslan Android Terminali",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val st = AslanTerminalEngine.probeLocalAgents(
                                    context,
                                    terminalSettings.openCodeServerUrl,
                                    terminalSettings.openClawGatewayUrl
                                )
                                filesTick++
                                bannerMsg = st.lastProbeNote
                                busy = false
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                    ) { Text("Yenile") }
                }

                Text(
                    envStatus.lastProbeNote + if (!terminalSettings.openCodeAgentEnabled) " • OpenCode Köprüsü KAPALI" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = terminalSettings.openCodeAgentEnabled,
                        onClick = {
                            val next = !terminalSettings.openCodeAgentEnabled
                            SettingsStore.updateTerminalSettings { it.copy(openCodeAgentEnabled = next) }
                            bannerMsg = if (next) "OpenCode/OpenClaw köprüsü açıldı." else "OpenCode/OpenClaw köprüsü kapatıldı."
                        },
                        label = { Text(if (terminalSettings.openCodeAgentEnabled) "OpenCode Köprüsü: Açık" else "OpenCode Köprüsü: Kapalı") },
                        modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                    )

                    if (terminalSettings.openCodeAgentEnabled && envStatus.openClawLocalOnline) {
                        Button(
                            onClick = {
                                SettingsStore.updateLlmSettings { it.copy(activeProvider = ProviderType.OPENCLAW_LOCAL) }
                                bannerMsg = "OpenClaw yerel ajan (127.0.0.1:18789) aktif yapay zekâ motoru olarak bağlandı!"
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                        ) { Text("OpenClaw'a Bağlan ✓") }
                    } else {
                        OutlinedButton(
                            onClick = {
                                copyToClipboard("OpenClaw kurulum komutu", AslanTerminalEngine.OPENCLAW_TERMUX_SETUP_SCRIPT)
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                        ) { Text("OpenClaw Kurulum Kopyala") }
                    }

                    OutlinedButton(
                        onClick = {
                            if (envStatus.termuxInstalled && envStatus.termuxRunPermissionGranted) {
                                scope.launch {
                                    busy = true
                                    AslanTerminalEngine.runCommand(
                                        context,
                                        AslanTerminalEngine.UBUNTU_PROOT_SETUP_SCRIPT,
                                        target = TerminalExecutionTarget.TERMUX
                                    )
                                    busy = false
                                }
                            } else {
                                copyToClipboard("Termux + Ubuntu kurulum komutu", AslanTerminalEngine.UBUNTU_PROOT_SETUP_SCRIPT)
                                val (_, msg) = AslanTerminalEngine.openTermuxOrDownloadPage(context)
                                bannerMsg = "$msg Kurulum komutu panoya kopyalandı, yapıştırıp çalıştırabilirsiniz."
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                    ) { Text(if (envStatus.termuxInstalled) "Ubuntu Kur / Aç" else "Termux + Ubuntu Kur") }

                    if (envStatus.termuxInstalled && !envStatus.termuxRunPermissionGranted) {
                        OutlinedButton(
                            onClick = { permission.launch(AslanTerminalEngine.TERMUX_RUN_COMMAND_PERMISSION) },
                            modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                        ) { Text("Termux İzni Ver") }
                    }
                }
            }
        }

            } }
        )
        bannerMsg?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp).then(Modifier.heightIn(max = 104.dp)).verticalScroll(rememberScrollState()))
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(selectedTarget.displayLabel, modifier = Modifier.weight(1f))
            FilterChip(selected = autonomousMode, onClick = { autonomousMode = !autonomousMode },
                label = { Text(if (autonomousMode) "Ajan açık" else "Ajanı aç") })
        }
        // Execution target selector
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TerminalExecutionTarget.entries.forEach { target ->
                FilterChip(
                    selected = selectedTarget == target,
                    onClick = {
                        if (target == TerminalExecutionTarget.UBUNTU) {
                            when {
                                !com.aslan.assistant.service.UbuntuTerminal.supported(context) -> bannerMsg = "Bu cihazda 64 bit ARM Ubuntu desteklenmiyor."
                                !com.aslan.assistant.service.UbuntuTerminal.installed(context) -> installUbuntu = true
                                else -> { selectedTarget = target; bannerMsg = null }
                            }
                        } else if (target != TerminalExecutionTarget.EMBEDDED_SHELL && !envStatus.termuxInstalled) {
                            selectedTarget = TerminalExecutionTarget.EMBEDDED_SHELL
                            bannerMsg = "Termux kurulu değil. Yerleşik kabuk hazır."
                        } else {
                            selectedTarget = target
                            bannerMsg = null
                            if (target != TerminalExecutionTarget.EMBEDDED_SHELL && !envStatus.termuxRunPermissionGranted) {
                                permission.launch(AslanTerminalEngine.TERMUX_RUN_COMMAND_PERMISSION)
                            }
                        }
                    },
                    label = { Text(target.displayLabel) },
                    modifier = Modifier.defaultMinSize(minHeight = 42.dp)
                )
            }
            FilterChip(
                selected = showWorkspaceFiles,
                onClick = {
                    showWorkspaceFiles = !showWorkspaceFiles
                    filesTick++
                },
                label = { Text("Dosyalar") },
                modifier = Modifier.defaultMinSize(minHeight = 42.dp)
            )
        }

        // Workspace Files Open/Download/Share Panel
        if (showWorkspaceFiles) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Terminal Çalışma Dosyaları (${workspaceFiles.size})",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    if (workspaceFiles.isEmpty()) {
                        Text(
                            "Henüz dosya yok. 'download <url> <ad>' veya terminal komutlarıyla oluşturduğunuz dosyalar burada açılabilir ve paylaşılabilir.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        workspaceFiles.take(8).forEach { file ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "${file.name} (${file.length() / 1024} KB)",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    bannerMsg = com.aslan.assistant.service.ChatAttachmentExporter.openFile(context, file).second
                                }) { Text("Aç") }
                                TextButton(onClick = {
                                    bannerMsg = com.aslan.assistant.service.ChatAttachmentExporter.saveFileToDownloads(context, file).second
                                }) { Text("İndir") }
                                TextButton(onClick = {
                                    bannerMsg = com.aslan.assistant.service.ChatAttachmentExporter.shareFile(context, file).second
                                }) { Text("Paylaş") }
                            }
                        }
                    }
                }
            }
        }

        // Quick command chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (!autonomousMode && selectedTarget == TerminalExecutionTarget.EMBEDDED_SHELL) {
                OutlinedButton(enabled = !busy, onClick = { submitCommand("opencode models") }) { Text("Zen modelleri") }
                OutlinedButton(enabled = !busy, onClick = { commandInput = "opencode run " }) { Text("OpenCode’a sor") }
                OutlinedButton(enabled = !busy, onClick = { commandInput = "free-ai " }) { Text("free-ai") }
            }
            if (selectedTarget == TerminalExecutionTarget.UBUNTU && !autonomousMode) {
                OutlinedButton(enabled = !busy, onClick = { submitCommand("opencode --version") }) { Text("Sürüm") }
                OutlinedButton(enabled = !busy, onClick = { submitCommand("opencode models --standalone") }) { Text("Modeller") }
                OutlinedButton(enabled = !busy, onClick = { commandInput = "opencode run --standalone " }) { Text("OpenCode") }
            }
            OutlinedButton(enabled = !busy, onClick = { submitCommand("Hangi paketler yüklü?") }) { Text("Paketler") }
            (if (autonomousMode) listOf("Çalışma klasörünü göster" to "Klasör", "Dosyaları listele" to "Dosyalar")
            else if (selectedTarget == TerminalExecutionTarget.TERMUX) listOf("uname -a" to "Sistem", "pwd" to "Klasör", "ls -la" to "Dosyalar")
            else if (selectedTarget == TerminalExecutionTarget.UBUNTU || selectedTarget == TerminalExecutionTarget.TERMUX_UBUNTU) listOf(
                "cat /etc/os-release" to "Ubuntu bilgisi", "ls -la" to "Dosyalar", "opencode --help" to "Yardım"
            ) else listOf(
                "sysinfo" to "Sistem Bilgisi",
                "ls -la" to "Dosya Listesi",
                "help" to "Komutlar",
                "clear" to "Temizle"
            )).forEach { (cmd, label) ->
                OutlinedButton(
                    enabled = !busy,
                    onClick = { submitCommand(cmd) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 38.dp)
                ) { Text(label, style = MaterialTheme.typography.labelMedium) }
            }
        }

        if (busy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        // Console Output Viewport (dark terminal styling)
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF0A0F1A),
            border = BorderStroke(1.dp, Color(0xFF1F2D4A)),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (entries.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "aslan@android:${currentPath.substringAfterLast('/')}$",
                        color = Color(0xFF4ADE80),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (autonomousMode) "Aslan bu ortamda komut çalıştıracak • ${selectedTarget.displayLabel}"
                        else if (selectedTarget == TerminalExecutionTarget.TERMUX || selectedTarget == TerminalExecutionTarget.TERMUX_UBUNTU)
                            "${selectedTarget.displayLabel} seçili. Sonuç için en fazla 90 saniye beklenir."
                        else if (selectedTarget == TerminalExecutionTarget.UBUNTU)
                            "Ubuntu 24.04.4 • opencode --version veya opencode models --standalone"
                        else "Termux gerekmez. ls -la, pwd veya help yazın.\nYapay zekâ için: free-ai Merhaba veya opencode run Merhaba. Bu sorular internet üzerinden gönderilir.",
                        color = Color(0xFF94A3B8),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(entries, key = { it.id }) { item ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(commandPurpose(item.command), color = Color(0xFFCBD5E1), fontSize = 12.sp)
                            androidx.compose.foundation.text.selection.SelectionContainer {
                                Text(
                                    text = "[${item.target.displayLabel}] $ ${item.command}",
                                    color = Color(0xFF60A5FA),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Row {
                                TextButton(onClick = { copyToClipboard("Komut", item.command) }) {
                                    Text("Komutu kopyala", color = Color(0xFF93C5FD), fontSize = 11.sp)
                                }
                                TextButton(
                                    onClick = { copyToClipboard("Terminal çıktısı", item.output) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.defaultMinSize(minHeight = 32.dp)
                                ) {
                                    Text("Çıktıyı kopyala", color = Color(0xFF93C5FD), fontSize = 11.sp)
                                }
                            }
                            Text(
                                text = item.output,
                                color = if (item.exitCode == 0) Color(0xFFE2E8F0) else Color(0xFFFCA5A5),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                            Text(
                                text = "çıkış=${item.exitCode} • ${item.durationMs} ms",
                                color = Color(0xFF64748B),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        }

        // Command Input Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { if (!busy) submitCommand(commandInput) }),
                value = commandInput,
                onValueChange = { commandInput = it },
                label = {
                    Text(
                        if (autonomousMode) "Aslan'a Türkçe terminal görevi ver..."
                        else "${selectedTarget.displayLabel} komutu yaz..."
                    )
                },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                enabled = !busy && commandInput.isNotBlank(),
                onClick = { submitCommand(commandInput) },
                modifier = Modifier.defaultMinSize(minHeight = 52.dp)
            ) { Text("Çalıştır") }
        }
        Spacer(modifier = Modifier.height(2.dp))
    }
}
