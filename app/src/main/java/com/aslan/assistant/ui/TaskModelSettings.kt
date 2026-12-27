package com.aslan.assistant.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.*
import com.aslan.assistant.speech.SttEngineMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskModelSettings() {
    val config by SettingsStore.llmSettings.collectAsStateWithLifecycle()
    val speech by SettingsStore.speechSettings.collectAsStateWithLifecycle()
    val cache by SettingsStore.cachedModels.collectAsStateWithLifecycle()
    val enabled = config.useJobModels && config.activeProvider == ProviderType.DEFAULT_ENDPOINTS && !config.onlyUseOwnApiKey
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf(ModelJob.CHAT) }
    var source by remember(job) { mutableStateOf(config.choice(job).provider) }
    var refresh by remember { mutableIntStateOf(0) }
    var search by remember(source, job) { mutableStateOf("") }
    var busy by remember(source) { mutableStateOf(false) }
    var note by remember(source) { mutableStateOf("") }
    val selected = config.choice(job)
    val sources = remember { taskSources + personalBackups.filter { it.keySlot?.let(SecureKeyStore::hasKey) == true } }
    val list = cache[source.name].orEmpty()
    val available = list.filter { (job != ModelJob.VISION || it.supportsVision) &&
        (it.id.contains(search, true) || it.displayName.contains(search, true)) }
    LaunchedEffect(source, refresh) {
        val target = source
        busy = true
        try {
            val models = LlmProviderFactory.createForType(target).fetchModels()
            if (models.isEmpty()) error("Boş liste")
            SettingsStore.cacheModelsForProvider(target, models)
            note = "${models.size} model alındı. Kullanım kotaları değişebilir."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            note = "Liste yenilenemedi. Kayıtlı seçim korundu. ${e.message}"
        } finally {
            busy = false
        }
    }
    Text("Göreve göre modeller", style = MaterialTheme.typography.titleLarge)
    Text("Seçilen servisler ilgili metinleri ve izin verdiğiniz görüntüleri alır. Hassas bilgi göndermeyin. Yedekleri aşağıdan belirleyin.")
    BackupOptions(config)
    HorizontalDivider()
    if (config.onlyUseOwnApiKey) {
        Text("Yalnızca kendi anahtarımı kullan açık. Bu ayarı Yapay zekâ bölümünden kapatmadan görev profili etkinleştirilemez.")
    }
    SettingSwitchRow(label = "Görev profilini kullan", checked = enabled, onCheckedChange = { on ->
        if (!config.onlyUseOwnApiKey) SettingsStore.updateLlmSettings {
            it.copy(useJobModels = on, activeProvider = ProviderType.DEFAULT_ENDPOINTS)
        }
    })
    Text(if (enabled) "Etkin görevler" else "Profil devre dışı. Tek sağlayıcı: ${config.activeProvider.shortLabel}")
    ModelJob.entries.forEach { item ->
        val choice = config.choice(item)
        Text("${item.title} • ${choice.provider.shortLabel} / ${choice.model}")
    }
    OutlinedButton(onClick = { SettingsStore.updateLlmSettings { it.copy(jobModels = emptyMap()) } }) {
        Text("Önerilen model seçimlerini geri yükle")
    }
    HorizontalDivider()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ModelJob.entries.forEach { item ->
            FilterChip(selected = item == job, onClick = { job = item }, label = { Text(item.title) })
        }
    }
    Text("Sağlayıcı seçin, ardından model adına dokunun.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        sources.filter { job != ModelJob.VISION || it !in listOf(ProviderType.APISFREE, ProviderType.KILO, ProviderType.LLM7) }.forEach { type ->
            FilterChip(selected = source == type, onClick = { source = type }, label = { Text(type.shortLabel) })
        }
    }
    if (source == ProviderType.OPENCODE_LOCAL) Text("Termux veya harici OpenCode sunucusunun açık olması gerekir.")
    if (source == ProviderType.OPENCODE_UBUNTU) Text("Terminal ve OpenCode bölümünde Ubuntu’yu kurun. Sunucu gerektiğinde otomatik başlar.")
    if (source == ProviderType.OPENCODE_ZEN) Text("Zen anahtarsız kullanımda yalnızca ücretsiz modelleri listeler. OpenCode kota uygulayabilir.")
    if (source == ProviderType.APISFREE) Text("free-ai metin sohbeti içindir. Parametre sayısı ve filtreleme politikası katalogda belirtilmiyor.")
    OutlinedButton(enabled = !busy, onClick = { refresh++ }) { Text(if (busy) "Alınıyor…" else "Canlı listeyi yenile") }
    Text(note)
    OutlinedTextField(value = search, onValueChange = { search = it }, label = { Text("Model ara • ${available.size} sonuç") }, singleLine = true)
    var limit by remember(source, search, job) { mutableIntStateOf(12) }
    available.take(limit).forEach { m ->
        FilterChip(
            selected = selected.provider == source && selected.model == m.id,
            onClick = {
                SettingsStore.updateLlmSettings { it.copy(jobModels = it.jobModels + (job.name to JobModel(source, m.id))) }
                note = "${m.id} kaydedildi." + if (enabled) "" else " Kullanmak için görev profilini açın."
            },
            label = { Text(m.id + if (m.supportsVision) " • Görsel" else "") }
        )
    }
    if (available.size > limit) TextButton(onClick = { limit += 20 }) { Text("Daha fazla göster") }
    HorizontalDivider()
    Text("Konuşmayı metne çevirme", style = MaterialTheme.typography.titleMedium)
    Text("Şu an: ${speech.sttEngineMode.displayLabel}. Whisper seçilirse mikrofon kaydı OVHcloud’a gönderilir.")
    var voices by remember { mutableStateOf(listOf("whisper-large-v3", "whisper-large-v3-turbo")) }
    var audioNote by remember { mutableStateOf("") }
    OutlinedButton(onClick = {
        scope.launch {
            try {
                voices = fetchOvhSpeechModels()
                audioNote = "Ses modelleri yenilendi."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { audioNote = "Ses listesi alınamadı. Önceki liste korundu." }
        }
    }) { Text("Whisper listesini yenile") }
    if (audioNote.isNotBlank()) Text(audioNote)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = speech.sttEngineMode == SttEngineMode.DEVICE_OFFLINE,
            onClick = { SettingsStore.updateSpeechSettings { it.copy(sttEngineMode = SttEngineMode.DEVICE_OFFLINE) } },
            label = { Text("Cihazda") })
        voices.forEach { id ->
            FilterChip(selected = speech.sttEngineMode == SttEngineMode.OVH_WHISPER && config.ovhWhisperModel == id,
                onClick = {
                    SettingsStore.updateLlmSettings { it.copy(ovhWhisperModel = id) }
                    SettingsStore.updateSpeechSettings { it.copy(sttEngineMode = SttEngineMode.OVH_WHISPER) }
                }, label = { Text(id) })
        }
    }
    VideoAnalysisPanel(config)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackupOptions(config: LlmSettings) {
    Text("Kota ve yedekler", style = MaterialTheme.typography.titleMedium)
    SettingSwitchRow("Kota, sunucu veya görsel hatasında yedeğe geç", config.autoRoute) { on ->
        SettingsStore.updateLlmSettings { it.copy(autoRoute = on) }
    }
    if (!config.autoRoute) return
    Text("İstek ve geçmiş yalnızca seçtiğiniz yedeklere sırayla iletilir. Görsel kabul etmeyenler atlanır. Aynı sağlayıcıdaki uygun ücretsiz görsel modelleri de denenir. Anahtar hatasında geçiş yapılmaz. Yerel ajanlar bu listenin dışındadır.")
    val connected = remember { personalBackups.filter { it.keySlot?.let(SecureKeyStore::hasKey) == true } }
    val anonymous = remember { publicBackups.filter { it.keySlot?.let(SecureKeyStore::hasKey) != true } }
    val groups = listOf("Anahtarsız servisler" to (if (config.onlyUseOwnApiKey) emptyList() else anonymous),
        "Bağlı hesaplar • ücret doğabilir" to connected)
    val order = config.backupOrder.filter { p -> groups.any { p in it.second } }
    Text(if (order.isEmpty()) "Henüz yedek seçmediniz." else order.joinToString(" → ") { it.shortLabel },
        color = MaterialTheme.colorScheme.primary)
    groups.forEach { (label, choices) ->
        if (choices.isNotEmpty()) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                choices.forEach { p ->
                    val index = order.indexOf(p)
                    FilterChip(selected = index >= 0, onClick = {
                        SettingsStore.updateLlmSettings { it.copy(backupOrder = if (index < 0) order + p else order - p) }
                    }, label = { Text((if (index >= 0) "${index+1}. " else "") + p.shortLabel) })
                }
            }
        }
    }
    Text("Sıra seçim sırasıdır. Anahtarsız servislerde varsayılan model, OpenRouter’da ücretsiz havuz, diğer hesaplarda kayıtlı model kullanılır.")
}
