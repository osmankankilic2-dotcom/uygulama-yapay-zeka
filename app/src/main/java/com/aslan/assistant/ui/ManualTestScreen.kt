package com.aslan.assistant.ui

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.service.AccessibilityAction
import com.aslan.assistant.service.ActionExecutionResult
import com.aslan.assistant.service.AslanAccessibilityService
import com.aslan.assistant.service.ScreenSnapshot
import com.aslan.assistant.service.ScrollDirection
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ManualTestScreen(modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val allowScreenshot by SettingsStore.allowScreenshot.collectAsStateWithLifecycle()

    var snapshot by remember { mutableStateOf<ScreenSnapshot?>(null) }
    var lastResult by remember { mutableStateOf<ActionExecutionResult?>(null) }
    var busyLabel by remember { mutableStateOf<String?>(null) }

    var nodeIdText by rememberSaveable { mutableStateOf("1") }
    var inputText by rememberSaveable { mutableStateOf("Merhaba Aslan") }
    var appNameText by rememberSaveable { mutableStateOf("Ayarlar") }
    var coordXText by rememberSaveable { mutableStateOf("500") }
    var coordYText by rememberSaveable { mutableStateOf("800") }
    var selectedDirection by rememberSaveable { mutableStateOf(ScrollDirection.DOWN) }
    var delayedAction by rememberSaveable { mutableStateOf(false) }

    fun requireService(): AslanAccessibilityService? {
        val svc = AslanAccessibilityService.getInstance()
        if (svc == null) {
            ErrorNotifier.reportError(
                tag = "ManualTest",
                userMessage = "Erişilebilirlik servisi bağlı değil. Önce Durum sekmesinden servisi etkinleştirin."
            )
        }
        return svc
    }

    fun runAction(action: AccessibilityAction, includeSelf: Boolean = false) {
        val svc = requireService() ?: return
        scope.launch {
            busyLabel = "Eylem uygulanıyor: ${action.signatureKey()}..."
            if (delayedAction) {
                ErrorNotifier.speakInfo("3 saniye içinde hedef ekrana geçin.")
                delay(3_000L)
                svc.captureScreen(includeSelfApp = includeSelf)
            }
            val result = svc.performAction(action, includeSelfApp = includeSelf)
            lastResult = result
            result.afterSnapshot?.let { snapshot = it }
            if (!result.success) {
                ErrorNotifier.reportError("ManualTest", result.message)
            } else if (result.isStuck && result.stuckMessage != null) {
                ErrorNotifier.speakInfo(result.stuckMessage)
            }
            busyLabel = null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Screen Tree Reader Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Ekran Ağacı Okuyucu",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Diğer bir uygulamanın ekranını test etmek için '3 sn Sonra Dış Ekranı Oku'ya basıp hedef uygulamaya geçin. Yüzen düğme ve şifre içerikleri asla okunmaz.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(modifier = Modifier.height(10.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = busyLabel == null,
                        onClick = {
                            val svc = requireService() ?: return@Button
                            scope.launch {
                                busyLabel = "3 saniye bekleniyor..."
                                ErrorNotifier.speakInfo("3 saniye içinde okumak istediğiniz ekrana geçin.")
                                delay(3_000L)
                                val captured = svc.captureScreen(includeSelfApp = false)
                                snapshot = captured
                                AppLogger.info(
                                    "ManualTest",
                                    "Dış ekran okundu: ${captured.packageName}, ${captured.nodes.size} öğe, hash=${captured.screenHash}"
                                )
                                ErrorNotifier.speakInfo(
                                    captured.warningMessage ?: "Ekran okundu, ${captured.nodes.size} öğe bulundu."
                                )
                                busyLabel = null
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("3 sn Sonra Dış Ekranı Oku")
                    }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = {
                            val svc = requireService() ?: return@OutlinedButton
                            val captured = svc.captureScreen(includeSelfApp = true)
                            snapshot = captured
                            AppLogger.info(
                                "ManualTest",
                                "Mevcut ekran okundu: ${captured.packageName}, ${captured.nodes.size} öğe"
                            )
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Bu Ekranı Oku")
                    }
                }

                busyLabel?.let { status ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }

                snapshot?.let { snap ->
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Paket: ${snap.packageName} • Durum: ${snap.status.name} • Öğe: ${snap.nodes.size} • Hash: ${snap.screenHash}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                    snap.warningMessage?.let { warn ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = warn,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = snap.compactText,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(10.dp)
                        )
                    }
                }
            }
        }

        // Last Action Result Card
        lastResult?.let { res ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (res.success && !res.isStuck) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Son Eylem Sonucu: ${if (res.success) "Başarılı" else "Başarısız"}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(text = res.message, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "Ekran değişti: ${if (res.screenChanged) "Evet" else "Hayır"}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    res.stuckMessage?.let { stuck ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Takılma Uyarısı: $stuck",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (res.requiresUserHelp) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Kullanıcı yardımı gerekiyor (güvenli ekran, parola veya sistem diyaloğu).",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Action Executor Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Elle Eylem Testi",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Eylemleri 3 sn gecikmeli çalıştır",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = delayedAction,
                        onCheckedChange = { delayedAction = it },
                        modifier = Modifier.semantics {
                            contentDescription = "Eylemleri 3 saniye gecikmeli çalıştır"
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Ekran görüntüsü alma (API 30+, opsiyonel)",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = allowScreenshot,
                        onCheckedChange = { SettingsStore.setAllowScreenshot(it) },
                        modifier = Modifier.semantics {
                            contentDescription = "Ekran görüntüsü alma izni"
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = nodeIdText,
                        onValueChange = { nodeIdText = it.filter(Char::isDigit) },
                        label = { Text("Node ID") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        label = { Text("Yazılacak metin") },
                        singleLine = true,
                        modifier = Modifier.weight(2f)
                    )
                }

                OutlinedTextField(
                    value = appNameText,
                    onValueChange = { appNameText = it },
                    label = { Text("Uygulama adı veya paket adı (open_app)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = coordXText,
                        onValueChange = { coordXText = it.filter(Char::isDigit) },
                        label = { Text("X koordinatı") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = coordYText,
                        onValueChange = { coordYText = it.filter(Char::isDigit) },
                        label = { Text("Y koordinatı") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }

                Text(text = "Kaydırma / Swipe Yönü", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ScrollDirection.entries.forEach { dir ->
                        FilterChip(
                            selected = selectedDirection == dir,
                            onClick = { selectedDirection = dir },
                            label = { Text(dir.displayLabel) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = busyLabel == null,
                        onClick = {
                            val id = nodeIdText.toIntOrNull()
                            if (id == null) {
                                ErrorNotifier.reportError("ManualTest", "Geçerli bir Node ID girin.")
                            } else {
                                runAction(AccessibilityAction.Click(id), includeSelf = !delayedAction)
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Tıkla") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = {
                            val id = nodeIdText.toIntOrNull()
                            if (id == null) {
                                ErrorNotifier.reportError("ManualTest", "Geçerli bir Node ID girin.")
                            } else {
                                runAction(AccessibilityAction.LongClick(id), includeSelf = !delayedAction)
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Uzun Bas") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = {
                            val id = nodeIdText.toIntOrNull()
                            if (id == null) {
                                ErrorNotifier.reportError("ManualTest", "Geçerli bir Node ID girin.")
                            } else {
                                runAction(AccessibilityAction.Type(id, inputText), includeSelf = !delayedAction)
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Yaz") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = {
                            runAction(
                                AccessibilityAction.Scroll(nodeIdText.toIntOrNull(), selectedDirection),
                                includeSelf = !delayedAction
                            )
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Kaydır") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = {
                            runAction(AccessibilityAction.Swipe(selectedDirection), includeSelf = !delayedAction)
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Swipe") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = {
                            val x = coordXText.toIntOrNull()
                            val y = coordYText.toIntOrNull()
                            if (x == null || y == null) {
                                ErrorNotifier.reportError("ManualTest", "Geçerli X ve Y koordinatı girin.")
                            } else {
                                runAction(AccessibilityAction.TapXy(x, y), includeSelf = !delayedAction)
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Koordinata Dokun") }

                    Button(
                        enabled = busyLabel == null,
                        onClick = { runAction(AccessibilityAction.OpenApp(appNameText), includeSelf = false) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Uygulama Aç") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = { runAction(AccessibilityAction.Back) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Geri") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = { runAction(AccessibilityAction.Home) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Ana Ekran") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = { runAction(AccessibilityAction.Recents) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Son Uygulamalar") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = { runAction(AccessibilityAction.Notifications) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Bildirimler") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = { runAction(AccessibilityAction.QuickSettings) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Hızlı Ayarlar") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = { runAction(AccessibilityAction.Wait(1000L), includeSelf = !delayedAction) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("1 sn Bekle") }

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = {
                            runAction(
                                AccessibilityAction.TakeScreenshot(enabledByUser = allowScreenshot),
                                includeSelf = !delayedAction
                            )
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Ekran Görüntüsü") }
                }
            }
        }
    }
}
