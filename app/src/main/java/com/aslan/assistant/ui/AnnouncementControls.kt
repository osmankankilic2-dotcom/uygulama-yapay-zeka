package com.aslan.assistant.ui

import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.aslan.assistant.service.ChargeAudio
import com.aslan.assistant.service.ChargeAnnouncementService
import com.aslan.assistant.speech.EventSpeaker
import com.aslan.assistant.speech.TtsManager
import com.aslan.assistant.trigger.EventVoice
import com.aslan.assistant.trigger.TriggerSettings
import kotlinx.coroutines.launch

@Composable
fun ChargeChoice(connected: Boolean, settings: TriggerSettings, low: Boolean? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rule = low?.let { if(it) settings.lowAlert else settings.highAlert }
    val clip = rule?.clip ?: if (connected) settings.plugClip else settings.unplugClip
    val phrase = rule?.phrase ?: if (connected) settings.plugPhrase else settings.unplugPhrase
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            error = ""
            try { ChargeAudio.importClip(context, uri, connected, low) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { error = "Ses açılamadı. En fazla 20 MB, oynatılabilir bir kayıt seçin." }
            finally { busy = false }
        }
    }
    if (clip.file.isNotBlank()) Text("Kayıt • " + clip.label)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(enabled = !busy, onClick = { picker.launch(arrayOf("audio/*")) }) {
            Text(if (busy) "Ekleniyor…" else if (clip.file.isBlank()) "Ses seç" else "Değiştir")
        }
        OutlinedButton(enabled = clip.file.isNotEmpty() || phrase.isNotBlank(),
            onClick = { if(rule == null) ChargeAnnouncementService.preview(context, connected) else ChargeAnnouncementService.speakLevel(context,rule) }) { Text("Dene") }
        if (clip.file.isNotBlank()) TextButton(enabled = !busy, onClick = {
            ChargeAudio.replace(context, connected, low=low)
            error = ""
        }) { Text("Kaldır") }
    }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
}

@Composable
fun VoiceChoice(title: String, selected: EventVoice, sample: String, update: (EventVoice) -> Unit) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    val engines = remember(expanded) { TtsManager.listAvailableEngines() }
    val label = engines.firstOrNull { it.packageName == selected.engine }?.label
        ?: selected.engine.ifBlank { "Asistanın sesi" }
    Text(title, style = MaterialTheme.typography.titleSmall)
    Text(listOf(label, selected.voice).filter { it.isNotBlank() }.joinToString(" • "))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Kapat" else "Motor ve ses seç") }
        TextButton(onClick = { EventSpeaker.say(context, selected, sample) }) { Text("Dinle") }
    }
    if (!expanded) return
    Text("Telefonda yüklü motorlar gösterilir. Çevrimiçi sesler metni sağlayıcıya iletebilir.")
    TextButton(onClick = { update(EventVoice()) }) { Text("Asistanın sesini kullan") }
    engines.forEach { engine ->
        FilterChip(selected = selected.engine == engine.packageName,
            onClick = { update(EventVoice(engine.packageName)) }, label = { Text(engine.label) })
    }
    if (selected.engine.isBlank()) return
    var voices by remember(selected.engine) { mutableStateOf<List<android.speech.tts.Voice>?>(null) }
    DisposableEffect(selected.engine) {
        var alive = true
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext, { status ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (alive) voices = if (status != TextToSpeech.SUCCESS) emptyList() else runCatching {
                    engine?.voices.orEmpty().filter { it.locale.language == "tr" }.sortedBy { it.name }
                }.getOrDefault(emptyList())
            }
        }, selected.engine)
        onDispose { alive = false; engine.shutdown() }
    }
    if (voices == null) Text("Sesler yükleniyor…")
    else if (voices.isNullOrEmpty()) Text("Türkçe ses listesi yok. Motorun varsayılan sesi denenir.")
    voices.orEmpty().forEach { voice ->
        FilterChip(selected = voice.name == selected.voice, onClick = { update(selected.copy(voice = voice.name)) },
            label = { Text(voice.name + if (voice.isNetworkConnectionRequired) " • Çevrimiçi" else " • Cihazda") })
    }
}

@Composable
fun LevelAlertCard(low: Boolean, settings: TriggerSettings) {
    val context = LocalContext.current
    val rule = if (low) settings.lowAlert else settings.highAlert
    var number by remember(rule.percent) { mutableStateOf(rule.percent.toString()) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingSwitchRow((if (low) "Düşük pil" else "Yüksek pil")+" • %${rule.percent}",rule.enabled) { enabled ->
                com.aslan.assistant.service.BatteryAlerts.update(low) { it.copy(enabled=enabled) }
                ChargeAnnouncementService.update(context)
            }
            if (rule.enabled) {
                Text(if (low) "Pil bu seviyeye düştüğünde bir kez uyarır." else "Pil bu seviyeye yükseldiğinde bir kez uyarır.")
                OutlinedTextField(number,{ n ->
                    number = n.filter(Char::isDigit).take(3)
                },label={ Text("Yüzde • 1–100") },singleLine=true, isError = number.toIntOrNull() !in 1..100)
                if (number != rule.percent.toString()) OutlinedButton(enabled=number.toIntOrNull() in 1..100,
                    onClick={ com.aslan.assistant.service.BatteryAlerts.update(low) { it.copy(percent=number.toInt()) } }) {
                    Text("Yüzdeyi kaydet")
                }
                OutlinedTextField(rule.phrase,{ s ->
                    com.aslan.assistant.service.BatteryAlerts.update(low) { it.copy(phrase=s.take(200)) }
                },label = { Text("Cümle • {pil} güncel yüzdeyi okur") })
                ChargeChoice(false,settings,low)
                if (rule.clip.file.isEmpty()) VoiceChoice("Konuşma motoru ve ses",rule.voice,
                    rule.phrase.replace("{pil}","yüzde ${rule.percent}")) { voice ->
                    com.aslan.assistant.service.BatteryAlerts.update(low) { it.copy(voice=voice) }
                } else Text("Seçilen kayıt önceliklidir. Kaldırınca cümle okunur.")
            }
        }
    }
}
