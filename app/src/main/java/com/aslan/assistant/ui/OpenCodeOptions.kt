package com.aslan.assistant.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.*
import com.aslan.assistant.service.AslanTerminalEngine
import com.aslan.assistant.service.TerminalExecutionTarget
import kotlinx.coroutines.launch

@Composable
fun OpenCodeOptions() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by SettingsStore.terminalSettings.collectAsStateWithLifecycle()
    val llm by SettingsStore.llmSettings.collectAsStateWithLifecycle()
    val local = ProviderType.OPENCODE_LOCAL
    var password by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun connect(type: ProviderType) {
        val server = config.openCodeServerUrl
        val newPassword = if (type == local) password.trim() else ""
        if (newPassword.isNotBlank()) {
            if (server.trim().trimEnd('/') != local.defaultBaseUrl) {
                status = "Termux parolası yalnızca ${local.defaultBaseUrl} için kaydedilebilir."
                return
            }
        }
        busy = true
        status = "Modeller alınıyor…"
        scope.launch {
            try {
                val provider = if (newPassword.isNotEmpty()) {
                    OpenCodeServerProvider({ local.defaultBaseUrl }, local.defaultModel, { "opencode:$newPassword" })
                } else LlmProviderFactory.createForType(type)
                val models = provider.fetchModels()
                if (models.isEmpty()) error("Sunucu model döndürmedi.")
                val latest = SettingsStore.terminalSettings.value
                if (type == local && (!latest.openCodeAgentEnabled || latest.openCodeServerUrl != server)) {
                    status = "Sunucu ayarı değişti. Yeniden bağlanın."
                    return@launch
                }
                if (newPassword.isNotEmpty()) {
                    if (!SecureKeyStore.saveKey(requireNotNull(local.keySlot), "opencode:$newPassword")) {
                        status = "Parola kaydedilemedi."
                        return@launch
                    }
                    password = ""
                }
                SettingsStore.cacheModelsForProvider(type, models)
                val current = SettingsStore.llmSettings.value.modelFor(type)
                val chosen = models.firstOrNull { it.id == current } ?: models.firstOrNull { it.isFreeTier }
                if (chosen == null) {
                    status = "Ücretsiz model doğrulanamadı. Yapay zekâ ayarlarından model seçin."
                    return@launch
                }
                SettingsStore.updateLlmSettings {
                    it.assignOpenCode(JobModel(type,chosen.id),setOf(ModelJob.CHAT))
                }
                status = "${models.size} model bulundu. Seçili model: ${chosen.id}. İstek kotası sağlayıcıya bağlıdır."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Bağlantı kurulamadı. ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    val ubuntu = ProviderType.OPENCODE_UBUNTU
    val zen = ProviderType.OPENCODE_ZEN
    val cache by SettingsStore.cachedModels.collectAsStateWithLifecycle()
    var source by remember { mutableStateOf(llm.forJob(ModelJob.CHAT).activeProvider.takeIf {
        it in listOf(ubuntu,zen,local)
    } ?: ubuntu) }
    var installed by remember { mutableStateOf(com.aslan.assistant.service.UbuntuTerminal.installed(context)) }
    var selected by remember(source) { mutableStateOf(llm.modelFor(source)) }
    var filter by remember(source) { mutableStateOf("") }
    var limit by remember(source,filter) { mutableIntStateOf(10) }
    var refreshed by remember(source) { mutableStateOf(false) }
    val models = cache[source.name].orEmpty().filterNot { it.isPreviewCatalog }
    val shown = models.filter { it.id.contains(filter,true) || it.displayName.contains(filter,true) }
    val allowed = !busy && !llm.onlyUseOwnApiKey && (source == zen ||
        (config.openCodeAgentEnabled && (source != ubuntu || config.terminalEnabled && installed)))
    fun refresh() {
        busy = true
        refreshed = false
        status = "${source.shortLabel} başlatılıyor, modeller bekleniyor…"
        scope.launch {
            try {
                val live = LlmProviderFactory.createForType(source).fetchModels()
                check(live.isNotEmpty()) { "Boş liste döndü." }
                SettingsStore.cacheModelsForProvider(source,live)
                if (live.none { it.id == selected }) selected = live.firstOrNull { it.isFreeTier }?.id.orEmpty()
                refreshed = true
                status = "${live.size} etkin model alındı. Yanıt kotası ayrıca sınanır."
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "Liste yenilenemedi." }
            finally { busy = false }
        }
    }
    fun assign(jobs: Set<ModelJob>) {
        SettingsStore.updateLlmSettings { it.assignOpenCode(JobModel(source,selected),jobs) }
        status = "$selected seçildi. Diğer görevler korundu."
    }
    Column(Modifier.fillMaxWidth()) {
        Text("OpenCode",style = MaterialTheme.typography.titleLarge)
        Text("Sohbet • ${llm.forJob(ModelJob.CHAT).let { it.activeProvider.shortLabel + " / " + it.modelFor(it.activeProvider) }}")
        Text("Görev • ${llm.forJob(ModelJob.AGENT).let { it.activeProvider.shortLabel + " / " + it.modelFor(it.activeProvider) }}")
        Text("Ubuntu çekirdeği telefonda çalışır. Modeller internet kullanır ve sağlayıcı kotasına tabidir. Termux isteğe bağlıdır.")
        if (llm.onlyUseOwnApiKey) Text("Görev seçmek için önce yalnızca kendi anahtarımı kullan seçeneğini kapatın.")
        for (item in listOf(ubuntu,zen,local)) {
            FilterChip(enabled = !busy, selected = item == source,
                onClick = { source = item; status = "" },
                label = { Text(when (item) {
                    ubuntu -> "Yerleşik Ubuntu • Termux gerekmez"
                    zen -> "Zen • doğrudan internet"
                    else -> "Termux veya harici sunucu"
                }) })
        }
        if (source == ubuntu) {
            Text(if (installed) "Ubuntu ve OpenCode kurulu. Bağlantı otomatik başlar."
                else "Ubuntu 24.04.4 ve OpenCode 2.6.7 pakette. ARM64 cihazda 570 MB boş alan gerekir.")
            if (!config.terminalEnabled || !config.openCodeAgentEnabled)
                Text("Terminal ve OpenCode bağlantısını etkinleştirin.")
            Button(enabled = !busy && config.terminalEnabled, onClick = {
                busy = true
                status = "Ubuntu hazırlanıyor…"
                scope.launch {
                    try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.aslan.assistant.service.UbuntuTerminal.install(context)
                        }
                        installed = true
                        val result = AslanTerminalEngine.runCommand(context,"opencode --version",TerminalExecutionTarget.UBUNTU)
                        status = if (result.success) "${result.output.trim()} hazır. Canlı listeyi yenileyin."
                            else "Çalıştırma hatası • ${result.output.take(240)}"
                    } catch (e: Exception) { status = e.message.orEmpty() }
                    finally { busy = false }
                }
            }) { Text(if (installed) "OpenCode sürümünü denetle" else "Ubuntu ve OpenCode’u kur") }
        }
        Button(enabled = allowed,onClick = { refresh() }) { Text("Canlı modelleri getir") }
        if (busy) LinearProgressIndicator()
        if (status.isNotEmpty()) Text(status)
        if (models.isNotEmpty()) {
            Text(if (refreshed) "Canlı liste" else "Kayıtlı liste • güncelliği doğrulanmadı")
            OutlinedTextField(value = filter, onValueChange = { filter = it }, singleLine = true,
                label = { Text("Model ara • ${shown.size}") })
            shown.take(limit).forEach { item ->
                FilterChip(selected = selected == item.id,enabled = !busy,
                    label = { Text(item.id + if (item.isFreeTier) " • ücretsiz" else " • ücretli olabilir") },
                    onClick = { selected = item.id; status = "" })
            }
            if (shown.size > limit) TextButton(onClick = { limit += 15 }) { Text("Daha fazla model") }
            if (models.any { it.id == selected }) {
                Text("$selected • Deneme seçilen modele kısa bir selam gönderir.")
                OutlinedButton(enabled=allowed,onClick={
                    busy = true
                    status = "Yanıt bekleniyor…"
                    scope.launch {
                        try {
                            val cfg = llm.copy(selectedModels = llm.selectedModels + (source.name to selected))
                            val response = LlmProviderFactory.createForType(source,cfg).complete(
                                LlmRequest("Yalnızca Merhaba yaz.",listOf(LlmMessage("user","Merhaba")),maxTokens=50,timeoutSec=60))
                            status = "${response.modelUsed} • ${response.content.take(120)}"
                        } catch(e:kotlinx.coroutines.CancellationException) { throw e }
                        catch(e:Exception) { status = e.message.orEmpty() }
                        finally { busy = false }
                    }
                }) { Text("Modeli dene") }
                Button(enabled=allowed,onClick={ assign(setOf(ModelJob.CHAT)) }) { Text("Sohbet ve Canlı’da kullan") }
                Button(enabled=allowed,onClick={ assign(setOf(ModelJob.AGENT)) }) { Text("Telefon ve terminal ajanı yap") }
                OutlinedButton(enabled=allowed,onClick={ assign(setOf(ModelJob.CHAT,ModelJob.AGENT)) }) { Text("İkisinde de kullan") }
            }
        }
        if (source == local) {
        Text("Termux için önce köprüyü açın. Kurulumda Termux paket deposu kullanılır. Sunucu 127.0.0.1:4096 adresinde çalışır. Durdurmak için Termux’ta Ctrl+C kullanın.")
        for (install in listOf(true, false)) {
            OutlinedButton(enabled = !busy && config.terminalEnabled && config.openCodeAgentEnabled,
                onClick = {
                    val command = if (install) AslanTerminalEngine.OPENCODE_INSTALL else AslanTerminalEngine.OPENCODE_START
                    scope.launch {
                        val result = AslanTerminalEngine.runCommand(context, command, TerminalExecutionTarget.TERMUX)
                        status = if (result.success) "Komut Termux’a gönderildi. Sonucu Termux’ta kontrol edin." else result.output
                    }
                }) { Text(if (install) "Termux’a OpenCode kur" else "Termux’ta OpenCode başlat") }
        }
        OutlinedButton(enabled = config.terminalEnabled, onClick = {
            scope.launch {
                val result = AslanTerminalEngine.runCommand(context, "opencode", TerminalExecutionTarget.TERMUX)
                status = result.output
            }
        }) { Text("Termux’ta tam OpenCode konsolunu aç") }
        Text("Yerleşik kabukta opencode models ve opencode run <soru> komutlarını doğrudan kullanabilirsiniz.")
        Text("Başlatırken Termux’ta bir parola belirleyin. Aynısını aşağıya girin. Boş bırakırsanız kayıtlı kimlik bilgisi kullanılır.")
        OutlinedTextField(value = password, onValueChange = { password = it },
            label = { Text("Termux sunucu parolası") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation())
        Button(enabled = !busy && config.openCodeAgentEnabled && !llm.onlyUseOwnApiKey, onClick = { connect(local) }) {
            Text("Yerel OpenCode’a bağlan ve seç")
        }
        }
        HorizontalDivider()
        OllamaOptions()
    }
}

@Composable
private fun OllamaOptions() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by SettingsStore.terminalSettings.collectAsStateWithLifecycle()
    val type = ProviderType.OLLAMA_LOCAL
    var status by remember { mutableStateOf("") }
    var waiting by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    fun send(command: String) {
        scope.launch {
            val result = AslanTerminalEngine.runCommand(context, command, TerminalExecutionTarget.TERMUX)
            status = if (result.success) "Komut gönderildi. İlerlemeyi Termux’ta kontrol edin." else result.output
        }
    }
    Text("Ollama • Qwen3.5 Abliterated 35B", style = MaterialTheme.typography.titleMedium)
    Text("Topluluk modeli, 24 GB indirme ve yüksek RAM gerektirir. Sunucuyu açık tutun. Daha küçük kurulu modelleri Yapay zekâ ayarlarından seçebilirsiniz.")
    OutlinedButton(enabled = config.terminalEnabled, onClick = {
        send("pkg update && pkg install ollama && OLLAMA_HOST=127.0.0.1:11434 ollama serve")
    }) { Text("Termux’ta Ollama kur ve başlat") }
    OutlinedButton(enabled = config.terminalEnabled, onClick = { confirm = true }) {
        Text("35B modelini indir (24 GB)")
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("24 GB model indirilsin mi?") },
        text = { Text("${type.defaultModel} Termux depolamasına kaydedilir. Wi-Fi önerilir. Önce Ollama sunucusunu başlatın.") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            send("OLLAMA_HOST=127.0.0.1:11434 ollama pull ${type.defaultModel}")
        }) { Text("İndir") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Vazgeç") } }
    )
    Button(enabled = !waiting, onClick = {
        waiting = true
        scope.launch {
            try {
                val models = LlmProviderFactory.createForType(type).fetchModels()
                SettingsStore.cacheModelsForProvider(type, models)
                if (models.any { it.id == type.defaultModel }) {
                    SettingsStore.updateLlmSettings {
                        it.copy(activeProvider = type, selectedModels = it.selectedModels + (type.name to type.defaultModel))
                    }
                    status = "Ollama 35B seçildi. İlk yanıt için modelin belleğe yüklenmesi gerekebilir."
                } else status = "35B modeli henüz yüklü değil. İndirme bittikten sonra tekrar deneyin."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                status = "Ollama model listesi alınamadı. Termux’ta sunucunun çalıştığını kontrol edin."
            } finally {
                waiting = false
            }
        }
    }) { Text("Kurulumu denetle ve 35B’yi seç") }
    if (status.isNotEmpty()) Text(status)
}
