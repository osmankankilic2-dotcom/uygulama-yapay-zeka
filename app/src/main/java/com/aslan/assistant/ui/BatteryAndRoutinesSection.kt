package com.aslan.assistant.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.service.AutomationRoutineManager
import com.aslan.assistant.service.BatteryHealthAnalyzer
import com.aslan.assistant.service.DeviceRingerController
import com.aslan.assistant.service.HotspotAndDataLimitMonitor
import com.aslan.assistant.service.LocationAndRulesEngine
import com.aslan.assistant.service.LocationTriggerEvent
import com.aslan.assistant.service.RoutineActionType
import com.aslan.assistant.speech.TtsManager
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BatteryAndRoutinesSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val routines by AutomationRoutineManager.routines.collectAsStateWithLifecycle()
    val places by LocationAndRulesEngine.places.collectAsStateWithLifecycle()
    val locRules by LocationAndRulesEngine.rules.collectAsStateWithLifecycle()
    val lastLocationText by LocationAndRulesEngine.lastKnownSummary.collectAsStateWithLifecycle()
    val hotspotSettings by SettingsStore.hotspotSettings.collectAsStateWithLifecycle()
    val hotspotSnap by HotspotAndDataLimitMonitor.snapshot.collectAsStateWithLifecycle()

    var statusMsg by remember { mutableStateOf<String?>(null) }
    var permTick by remember { mutableIntStateOf(0) }
    var locBusy by remember { mutableStateOf(false) }

    // Location permissions launchers
    val fgLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permTick++
        val granted = results.values.any { it }
        statusMsg = if (granted) {
            LocationAndRulesEngine.armAllGeofences(context)
            "Konum izni verildi. Ekran kilitliyken de çalışması için Arka Plan Konumu ('Her zaman izin ver') iznini açabilirsiniz."
        } else {
            "Konum izni reddedildi."
        }
    }

    val bgLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permTick++
        statusMsg = if (granted) {
            LocationAndRulesEngine.armAllGeofences(context)
            "Arka plan konum izni verildi! Konum kuralları telefon kilitliyken bile çalışır."
        } else {
            "Arka plan konumu için Uygulama Ayarları > İzinler > Konum > 'Her zaman izin ver' seçin."
        }
    }

    // Location & Geofence form states
    var placeNameInput by rememberSaveable { mutableStateOf("İş") }
    var placeAddressInput by rememberSaveable { mutableStateOf("") }
    var placeRadius by rememberSaveable { mutableIntStateOf(150) }
    var selectedPlaceId by rememberSaveable { mutableStateOf("") }
    var selectedLocTrigger by rememberSaveable { mutableStateOf(LocationTriggerEvent.ENTER) }
    var selectedLocAction by rememberSaveable { mutableStateOf(RoutineActionType.SILENT_MODE) }
    var locPayloadInput by rememberSaveable { mutableStateOf("") }

    // Scheduled routine form states
    var timeInput by rememberSaveable { mutableStateOf("22:00") }
    var payloadInput by rememberSaveable { mutableStateOf("") }
    var selectedActionType by rememberSaveable { mutableStateOf(RoutineActionType.SILENT_MODE) }
    var repeatDaily by rememberSaveable { mutableStateOf(true) }

    // Hotspot limit custom MB
    var customMbDraft by rememberSaveable(hotspotSettings.limitMb) { mutableStateOf(hotspotSettings.limitMb.toString()) }

    val hasLoc = remember(permTick) { LocationAndRulesEngine.hasLocationPermission(context) }
    val hasBgLoc = remember(permTick) { LocationAndRulesEngine.hasBackgroundLocationPermission(context) }
    val hasDnd = remember(permTick) { DeviceRingerController.hasDndPolicyAccess(context) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val trigger by SettingsStore.triggerSettings.collectAsStateWithLifecycle()
        Text("Pil uyarıları",style=MaterialTheme.typography.titleLarge)
        Text("Aslan’a “Şarjım yüzde 80’e geldiğinde hazır de” veya “Pilim %20’ye düşünce beni uyar” diyebilirsiniz.")
        LevelAlertCard(true,trigger)
        LevelAlertCard(false,trigger)
        if (!trigger.chargeSpeech && (trigger.lowAlert.enabled || trigger.highAlert.enabled)) {
            val running by com.aslan.assistant.service.ChargeAnnouncementService.running.collectAsStateWithLifecycle()
            if (!running) OutlinedButton(onClick = { com.aslan.assistant.service.ChargeAnnouncementService.update(context) }) {
                Text("Pil takibi kapalı • Yeniden başlat")
            }
        }
        SettingSwitchRow("Şarj bağlantısını sesli duyur", trigger.chargeSpeech) { v ->
            SettingsStore.updateTriggerSettings { it.copy(chargeSpeech = v) }
            com.aslan.assistant.service.ChargeAnnouncementService.update(context)
        }
        if (trigger.chargeSpeech) {
            val watching by com.aslan.assistant.service.ChargeAnnouncementService.running.collectAsStateWithLifecycle()
            Text(if (watching) "Şarj izleme açık." else "Şarj izleme başlatılamadı veya henüz başlamadı.")
            if (!watching) OutlinedButton(onClick = { com.aslan.assistant.service.ChargeAnnouncementService.update(context) }) {
                Text("Şarj izlemeyi başlat")
            }
            Text("Kayıt seçerseniz her bağlantıda önce o çalar. Kaldırınca veya dosya açılamazsa cümle okunur. Pil yüzdesi için {pil} yazın. Sessizlik için ikisini de boş bırakın.")
            OutlinedTextField(trigger.plugPhrase, { v -> SettingsStore.updateTriggerSettings { it.copy(plugPhrase = v.take(200)) } }, label = { Text("Şarja takınca") })
            ChargeChoice(true, trigger)
            OutlinedTextField(trigger.unplugPhrase, { v -> SettingsStore.updateTriggerSettings { it.copy(unplugPhrase = v.take(200)) } }, label = { Text("Şarjdan çıkarınca") })
            ChargeChoice(false, trigger)
            OutlinedButton(onClick = { com.aslan.assistant.service.ChargeAudio.stop() }) { Text("Kaydı durdur") }
            VoiceChoice("Şarj cümlelerinin sesi", trigger.chargeVoice, "Şarj başladı.") { voice ->
                SettingsStore.updateTriggerSettings { it.copy(chargeVoice = voice) }
            }
        }
        statusMsg?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                Text(msg, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
            }
        }

        // ==================== 1. LOCATION & LOCK-SCREEN GEOFENCING ====================
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Konum Bazlı Otomasyonlar (Kilitli Ekranda Çalışır)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    "Belirli bir yere geldiğinizde veya çıktığınızda telefonunuz kilitliyken bile otomatik sessize alır, titreşime geçirir veya sesi normale döndürür. Sesle de kurabilirsiniz: 'Burayı iş olarak kaydet', 'İşe geldiğimde telefonu sessize al'.",
                    style = MaterialTheme.typography.bodySmall
                )

                Text(
                    "İzin Durumu: Konum ${if (hasLoc) "AÇIK" else "KAPALI"} • Arka Plan ${if (hasBgLoc) "AÇIK" else "KAPALI"} • Rahatsız Etme (Sessiz Mod) ${if (hasDnd) "AÇIK" else "KAPALI"}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!hasLoc) {
                        Button(
                            onClick = {
                                fgLocationLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        ) { Text("Konum İzni Ver") }
                    }
                    if (hasLoc && !hasBgLoc && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        OutlinedButton(
                            onClick = { bgLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        ) { Text("Arka Plan Konumu (Her Zaman)") }
                    }
                    if (!hasDnd) {
                        OutlinedButton(
                            onClick = {
                                val (_, msg) = DeviceRingerController.openDndPolicySettings(context)
                                statusMsg = "$msg — Listeden Aslan AI Asistan'ı açın."
                                permTick++
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        ) { Text("Sessiz Mod (DND) İzni Ver") }
                    }
                    OutlinedButton(
                        enabled = !locBusy,
                        onClick = {
                            scope.launch {
                                locBusy = true
                                val (_, msg) = LocationAndRulesEngine.describeCurrentLocation(context)
                                statusMsg = msg
                                TtsManager.speak(msg, flush = true)
                                locBusy = false
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                    ) { Text("Neredeyim?") }
                }

                Text(lastLocationText, style = MaterialTheme.typography.bodySmall)

                // Save place (current GPS or searched address)
                OutlinedTextField(
                    value = placeNameInput,
                    onValueChange = { placeNameInput = it },
                    label = { Text("Konum Adı (örn. Ev, İş, Okul, Cami)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = placeAddressInput,
                    onValueChange = { placeAddressInput = it },
                    label = { Text("İsteğe bağlı adres ara (boşsa şu anki GPS konumunuz kaydedilir)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(100, 150, 300, 500).forEach { r ->
                        FilterChip(
                            selected = placeRadius == r,
                            onClick = { placeRadius = r },
                            label = { Text("${r} m") },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        )
                    }
                }
                Button(
                    enabled = !locBusy,
                    onClick = {
                        scope.launch {
                            locBusy = true
                            val cleanName = placeNameInput.trim().ifBlank { "Konum" }
                            if (placeAddressInput.isNotBlank()) {
                                val geo = LocationAndRulesEngine.geocodePlaceName(placeAddressInput)
                                if (geo != null) {
                                    val saved = LocationAndRulesEngine.addOrUpdatePlace(
                                        name = cleanName,
                                        latitude = geo.first,
                                        longitude = geo.second,
                                        addressLabel = geo.third,
                                        radiusMeters = placeRadius
                                    )
                                    selectedPlaceId = saved.id
                                    statusMsg = "'${saved.name}' adresten kaydedildi: ${geo.third}"
                                    placeAddressInput = ""
                                } else {
                                    statusMsg = "Adres haritada bulunamadı. Daha açık yazın veya boş bırakıp mevcut GPS konumunu kaydedin."
                                }
                            } else {
                                val (ok, msg) = LocationAndRulesEngine.saveCurrentLocationAsPlace(context, cleanName, placeRadius)
                                if (ok) {
                                    LocationAndRulesEngine.findPlaceByName(cleanName)?.let { selectedPlaceId = it.id }
                                }
                                statusMsg = msg
                            }
                            locBusy = false
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text(if (placeAddressInput.isBlank()) "Şu Anki Konumu Kaydet" else "Adresten Konum Kaydet") }

                if (places.isNotEmpty()) {
                    Text(
                        "Kayıtlı Konumlar (${places.size}) — kural eklemek için seçin:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        places.forEach { p ->
                            FilterChip(
                                selected = selectedPlaceId == p.id || (selectedPlaceId.isBlank() && p == places.first()),
                                onClick = { selectedPlaceId = p.id },
                                label = { Text("${p.name} (${p.radiusMeters}m)") },
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            )
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LocationTriggerEvent.entries.forEach { ev ->
                            FilterChip(
                                selected = selectedLocTrigger == ev,
                                onClick = { selectedLocTrigger = ev },
                                label = { Text(ev.displayLabel) },
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RoutineActionType.entries.forEach { act ->
                            FilterChip(
                                selected = selectedLocAction == act,
                                onClick = { selectedLocAction = act },
                                label = { Text(act.displayLabel) },
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            )
                        }
                    }

                    if (selectedLocAction == RoutineActionType.NOTIFY_AND_SPEAK || selectedLocAction == RoutineActionType.RUN_ASLAN_TASK) {
                        OutlinedTextField(
                            value = locPayloadInput,
                            onValueChange = { locPayloadInput = it },
                            label = { Text("Mesaj veya çalıştırılacak komut") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val targetPlace = places.firstOrNull { it.id == selectedPlaceId } ?: places.firstOrNull()
                                if (targetPlace != null) {
                                    LocationAndRulesEngine.addLocationRule(
                                        context = context,
                                        place = targetPlace,
                                        triggerEvent = selectedLocTrigger,
                                        actionType = selectedLocAction,
                                        payload = locPayloadInput
                                    )
                                    statusMsg = "Konum kuralı eklendi: ${targetPlace.name} (${selectedLocTrigger.displayLabel}) -> ${selectedLocAction.displayLabel}"
                                    locPayloadInput = ""
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Konum Kuralı Ekle") }

                        val currentSelected = places.firstOrNull { it.id == selectedPlaceId } ?: places.firstOrNull()
                        if (currentSelected != null) {
                            TextButton(
                                onClick = {
                                    LocationAndRulesEngine.deletePlace(context, currentSelected.id)
                                    selectedPlaceId = ""
                                    statusMsg = "'${currentSelected.name}' konumu silindi."
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            ) { Text("Seçili Konumu Sil") }
                        }
                    }
                }

                if (locRules.isNotEmpty()) {
                    Text(
                        "Aktif Konum Kuralları (${locRules.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    locRules.forEach { lr ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${lr.placeName} • ${lr.triggerEvent.displayLabel}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        lr.actionType.displayLabel + if (lr.payload.isNotBlank()) ": ${lr.payload}" else "",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Switch(
                                    checked = lr.enabled,
                                    onCheckedChange = { LocationAndRulesEngine.toggleLocationRule(context, lr.id, it) }
                                )
                                TextButton(
                                    onClick = { LocationAndRulesEngine.deleteLocationRule(context, lr.id) },
                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                ) { Text("Sil") }
                            }
                        }
                    }
                }
            }
        }

        // ==================== 2. SCHEDULED LOCK-SCREEN ROUTINES ====================
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Zamanlanmış Otomatik Görevler",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    "Sessize al, titreşim, normal ses ve hatırlatma kuralları telefon kilitliyken bile Android AlarmManager ile pil tüketmeden çalışır. Sesle de ekleyebilirsiniz: 'Saat 22:00'de telefonu sessize al'.",
                    style = MaterialTheme.typography.bodySmall
                )

                OutlinedTextField(
                    value = timeInput,
                    onValueChange = { timeInput = it },
                    label = { Text("Saat (SS:DD, örn. 22:00)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RoutineActionType.entries.forEach { t ->
                        FilterChip(
                            selected = selectedActionType == t,
                            onClick = { selectedActionType = t },
                            label = { Text(t.displayLabel) },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        )
                    }
                }

                if (selectedActionType == RoutineActionType.NOTIFY_AND_SPEAK || selectedActionType == RoutineActionType.RUN_ASLAN_TASK) {
                    OutlinedTextField(
                        value = payloadInput,
                        onValueChange = { payloadInput = it },
                        label = {
                            Text(
                                if (selectedActionType == RoutineActionType.NOTIFY_AND_SPEAK) {
                                    "Bildirim ve sesli okuma mesajı"
                                } else {
                                    "Çalıştırılacak Aslan komutu (örn. Bildirimleri oku)"
                                }
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                SettingSwitchRow(
                    label = "Her gün aynı saatte tekrarla",
                    checked = repeatDaily,
                    onCheckedChange = { repeatDaily = it }
                )

                Button(
                    onClick = {
                        val parts = timeInput.trim().split(':', '.')
                        val h = parts.getOrNull(0)?.toIntOrNull()
                        val m = parts.getOrNull(1)?.toIntOrNull()
                        val needsText = selectedActionType == RoutineActionType.NOTIFY_AND_SPEAK ||
                            selectedActionType == RoutineActionType.RUN_ASLAN_TASK
                        if (h == null || m == null || h !in 0..23 || m !in 0..59) {
                            ErrorNotifier.reportError("Routines", "Lütfen saati SS:DD biçiminde girin (örn. 22:00).")
                        } else if (needsText && payloadInput.isBlank()) {
                            ErrorNotifier.reportError("Routines", "Lütfen bildirim mesajı veya görev komutu yazın.")
                        } else {
                            val title = payloadInput.trim().ifBlank { selectedActionType.displayLabel }
                            AutomationRoutineManager.addRoutine(
                                context = context,
                                title = title.take(36),
                                hour = h,
                                minute = m,
                                actionType = selectedActionType,
                                payload = payloadInput.trim(),
                                repeatDaily = repeatDaily
                            )
                            statusMsg = "Saat %02d:%02d için kural kuruldu (${selectedActionType.displayLabel}).".format(h, m)
                            payloadInput = ""
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Zamanlanmış Kural Ekle") }

                if (routines.isNotEmpty()) {
                    Text(
                        "Kayıtlı Zamanlanmış Kurallar (${routines.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    routines.forEach { r ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "%02d:%02d • %s%s".format(
                                            r.hour,
                                            r.minute,
                                            r.title,
                                            if (r.repeatDaily) " (Her gün)" else ""
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        r.actionType.displayLabel + if (r.payload.isNotBlank()) ": ${r.payload}" else "",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Switch(
                                    checked = r.enabled,
                                    onCheckedChange = { AutomationRoutineManager.toggleRoutine(context, r.id, it) }
                                )
                                TextButton(
                                    onClick = { AutomationRoutineManager.deleteRoutine(context, r.id) },
                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                ) { Text("Sil") }
                            }
                        }
                    }
                }
            }
        }

        // ==================== 3. HOTSPOT / DATA SHARING LIMIT WATCHER ====================
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "İnternet Paylaşımı (Hotspot) & Veri Sınırı",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    hotspotSnap.statusNote,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (hotspotSnap.isMonitoring) {
                    LinearProgressIndicator(
                        progress = { (hotspotSnap.percentUsed / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(100, 250, 500, 1024, 2048).forEach { mb ->
                        FilterChip(
                            selected = hotspotSettings.limitMb == mb,
                            onClick = {
                                SettingsStore.updateHotspotSettings { it.copy(limitMb = mb) }
                                customMbDraft = mb.toString()
                            },
                            label = { Text(if (mb >= 1024) "${mb / 1024} GB" else "$mb MB") },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = customMbDraft,
                    onValueChange = { raw ->
                        customMbDraft = raw.filter(Char::isDigit)
                        customMbDraft.toIntOrNull()?.takeIf { it >= 10 }?.let { mb ->
                            SettingsStore.updateHotspotSettings { it.copy(limitMb = mb.coerceAtMost(50_000)) }
                        }
                    },
                    label = { Text("Özel Veri Paylaşım Sınırı (MB)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                SettingSwitchRow(
                    label = "Sınır dolunca Hotspot'u Erişilebilirlik ile otomatik kapat",
                    checked = hotspotSettings.autoTurnOffViaAccessibility,
                    onCheckedChange = { v -> SettingsStore.updateHotspotSettings { it.copy(autoTurnOffViaAccessibility = v) } }
                )
                SettingSwitchRow(
                    label = "Sınırın %80'ine ulaşınca sesli uyar",
                    checked = hotspotSettings.warnAt80Percent,
                    onCheckedChange = { v -> SettingsStore.updateHotspotSettings { it.copy(warnAt80Percent = v) } }
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!hotspotSnap.isMonitoring) {
                        Button(
                            onClick = {
                                val (_, msg) = HotspotAndDataLimitMonitor.startMonitoring(context)
                                statusMsg = msg
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Veri Sınırı İzlemeyi Başlat") }
                    } else {
                        Button(
                            onClick = { statusMsg = HotspotAndDataLimitMonitor.stopMonitoring() },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("İzlemeyi Durdur") }
                    }

                    OutlinedButton(
                        onClick = {
                            val (_, msg) = HotspotAndDataLimitMonitor.openHotspotSettings(context)
                            statusMsg = msg
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Hotspot Ayarlarını Aç") }
                }

                Text(
                    "Android Kısıtlaması (Şeffaflık): Root olmayan telefonlarda Android güvenlik kuralları üçüncü parti uygulamaların hotspot'a bağlı belirli cihazları MAC adresiyle engellemesine izin vermez. Aslan bunun yerine canlı MB veri paylaşım sınırı, %80/%100 sesli uyarı ve sınır dolunca otomatik Hotspot kapatma sunar.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // ==================== 4. ON-DEMAND BATTERY CHECK ONLY ====================
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "İsteğe Bağlı Pil Raporu (Arka Plan İzleme Yok)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "Otomatik şarj duyuruları kaldırıldı. Pil durumunu yalnızca 'Pilim kaç?' veya 'Pil sağlığım nasıl?' diye sorduğunuzda hesaplar.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    onClick = {
                        val rep = BatteryHealthAnalyzer.inspect(context).toSpokenReport()
                        statusMsg = rep
                        TtsManager.speak(rep, flush = true)
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                ) { Text("Pil Durumunu Şimdi Oku") }
            }
        }
    }
}
