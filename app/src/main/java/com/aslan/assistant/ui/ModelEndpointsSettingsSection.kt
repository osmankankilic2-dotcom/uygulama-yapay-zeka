package com.aslan.assistant.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.DefaultSystemPrompt
import com.aslan.assistant.llm.EndpointConfig
import com.aslan.assistant.llm.EndpointRepository
import com.aslan.assistant.llm.LlmProviderFactory
import com.aslan.assistant.llm.ModelCatalogSorter
import com.aslan.assistant.llm.OpenAiCompatibleProvider
import com.aslan.assistant.llm.ProviderType
import com.aslan.assistant.llm.cleanProviderKey
import com.aslan.assistant.llm.validatedEndpoint
import kotlinx.coroutines.ensureActive
import com.aslan.assistant.llm.SecureKeyStore
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelEndpointsSettingsSection() {
    val scope = rememberCoroutineScope()
    val llmSettings by SettingsStore.llmSettings.collectAsStateWithLifecycle()
    val endpoints by EndpointRepository.endpoints.collectAsStateWithLifecycle()
    val cachedModels by SettingsStore.cachedModels.collectAsStateWithLifecycle()
    val allowScreenshot by SettingsStore.allowScreenshot.collectAsStateWithLifecycle()

    var statusBanner by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var keyRevision by remember { mutableIntStateOf(0) }
    var fetchJob by remember { mutableStateOf<Job?>(null) }

    var keyTargetProvider by remember(llmSettings.activeProvider) {
        mutableStateOf(
            if (llmSettings.activeProvider.keySlot != null) llmSettings.activeProvider
            else ProviderType.GEMINI
        )
    }
    var apiKeyInput by remember(keyTargetProvider) { mutableStateOf("") }
    var showKeyPlain by remember(keyTargetProvider) { mutableStateOf(false) }

    // Live model selector filters — reset search & free filter cleanly when provider changes!
    val activeProvider = llmSettings.activeProvider
    var fresh by remember(activeProvider, keyRevision) { mutableStateOf(false) }
    var expandedProviders by remember { mutableStateOf(false) }
    val activeModel = llmSettings.modelFor(activeProvider)
    var only35B by remember(activeProvider) { mutableStateOf(false) }
    var modelSearch by remember(activeProvider) { mutableStateOf("") }
    var onlyFreeModels by remember(activeProvider) { mutableStateOf(false) }
    var sortAlphabetical by rememberSaveable { mutableStateOf(false) }
    var showAdvancedPrompt by rememberSaveable { mutableStateOf(false) }
    var showEndpointPool by rememberSaveable {
        mutableStateOf(llmSettings.activeProvider == ProviderType.DEFAULT_ENDPOINTS)
    }

    fun triggerLiveModelFetch(target: ProviderType, reportErrors: Boolean = true) {
        fetchJob?.cancel()
        fresh = false
        fetchJob = scope.launch {
            busy = true
            statusBanner = "${target.shortLabel} canlı modelleri çekiliyor..."
            try {
                val settings = SettingsStore.llmSettings.value
                val list = LlmProviderFactory.createForType(target, settings).fetchModels().filterNot { it.isPreviewCatalog }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val latest = SettingsStore.llmSettings.value
                if (latest.activeProvider != target || settings.baseUrlFor(target) != latest.baseUrlFor(target)) return@launch
                if (list.isEmpty()) error("Sağlayıcı boş liste döndürdü. Önceki liste korundu.")
                SettingsStore.cacheModelsForProvider(target, list)
                fresh = true
                val freeFound = list.count { it.isFreeTier }
                val isPreview = list.firstOrNull()?.isPreviewCatalog == true ||
                    (target == ProviderType.OPENROUTER && !SecureKeyStore.hasKey(requireNotNull(target.keySlot)))
                val prefs = SettingsStore.llmSettings.value
                val missing = list.none { it.id == prefs.modelFor(target) }
                if (!isPreview && missing && target in listOf(ProviderType.GEMINI, ProviderType.OPENROUTER) &&
                    prefs.selectedModels[target.name].isNullOrBlank()) {
                    val safeDefault = if (target == ProviderType.OPENROUTER) list.firstOrNull { it.id.endsWith(":free") }
                        else list.firstOrNull { it.id.startsWith("gemini-") && it.id.endsWith("-flash") }
                    if (safeDefault != null) SettingsStore.updateLlmSettings {
                        it.copy(selectedModels = it.selectedModels + (target.name to safeDefault.id))
                    }
                }
                val topSample = list.take(3).joinToString(", ") { it.id }
                statusBanner = if (isPreview) {
                    "${target.shortLabel} canlı katalog önizlemesi (${list.size} model, örn: $topSample). API anahtarınızı kaydettiğinizde hesabınızdaki tüm modeller doğrudan çekilir."
                } else if (list.none { it.id == SettingsStore.llmSettings.value.modelFor(target) }) {
                    "${target.shortLabel}: ${list.size} model alındı. Seçili model listede yok. Aşağıdan yeni model seçin."
                } else {
                    "${target.shortLabel}: ${list.size} canlı model doğrudan çekildi ($freeFound ücretsiz). En yeniler: $topSample"
                }
            } catch (_: CancellationException) {
                // Superseded by newer provider selection
            } catch (err: Throwable) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                statusBanner = "${target.shortLabel} canlı model çekilemedi: ${err.message}"
                if (reportErrors) {
                    ErrorNotifier.reportError(
                        "ModelList",
                        "Canlı modeller çekilemedi (${target.shortLabel}): ${err.message}",
                        err
                    )
                }
            } finally {
                if (kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive == true) busy = false
            }
        }
    }

    // Automatically refresh live models when opening AI settings or switching provider
    LaunchedEffect(activeProvider, keyRevision, llmSettings.customBaseUrl) {
        triggerLiveModelFetch(activeProvider, reportErrors = false)
    }

    if (activeProvider == ProviderType.OPENCODE_ZEN) {
        Text("Anahtarsız listede yalnızca ücretsiz sohbet modelleri gösterilir. Sağlayıcı oturum veya anahtar isteyebilir. Verileriniz OpenCode’a gönderilir.")
    }
    val allProviderModels = remember(cachedModels, activeProvider, sortAlphabetical) {
        val raw = cachedModels[activeProvider.name].orEmpty()
        if (sortAlphabetical) raw.sortedBy { it.id.lowercase() }
        else ModelCatalogSorter.sortNewestFirst(raw)
    }
    val hasPreviewCatalog = remember(allProviderModels) { allProviderModels.any { it.isPreviewCatalog } }
    val freeCount = remember(allProviderModels) { allProviderModels.count { it.isFreeTier } }
    val filteredModels = remember(allProviderModels, modelSearch, onlyFreeModels, only35B) {
        allProviderModels.filter { m ->
            val matchesFree = (!onlyFreeModels || m.isFreeTier) && (!only35B || is35BModel(m.id, m.displayName))
            val matchesSearch = modelSearch.isBlank() ||
                m.id.contains(modelSearch, ignoreCase = true) ||
                m.displayName.contains(modelSearch, ignoreCase = true)
            matchesFree && matchesSearch
        }
    }

    // Add new endpoint form
    var newEpName by rememberSaveable { mutableStateOf("") }
    var newEpUrl by rememberSaveable { mutableStateOf("") }
    var newEpModel by rememberSaveable { mutableStateOf("") }
    var newEpKey by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        statusBanner?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                Text(msg, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
            }
        }

        // 1. Provider Picker (14 built-in choices)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "1. Sağlayıcı Seçin",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    if (activeProvider == ProviderType.DEFAULT_ENDPOINTS && llmSettings.useJobModels && !llmSettings.onlyUseOwnApiKey)
                        "Göreve göre modeller etkin. Her işin modelini Modeller ve Yedekler sekmesinden seçin."
                    else "Aktif: ${activeProvider.displayLabel} • Model: $activeModel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ProviderType.entries.filterNot { it == ProviderType.FAKE_LOCAL_TEST }.filter { expandedProviders || it == activeProvider || it in listOf(
                        ProviderType.DEFAULT_ENDPOINTS, ProviderType.GEMINI, ProviderType.OPENROUTER, ProviderType.OPENAI, ProviderType.ANTHROPIC, ProviderType.GROQ, ProviderType.CUSTOM_ENDPOINT)
                    }.forEach { type ->
                        val hasKey = remember(type, keyRevision) {
                            type.keySlot?.let { SecureKeyStore.hasKey(it) } == true
                        }
                        val label = if (hasKey) "${type.shortLabel} ✓" else type.shortLabel
                        FilterChip(
                            selected = activeProvider == type,
                            onClick = {
                                SettingsStore.updateLlmSettings { it.copy(activeProvider = type) }
                                if (type.keySlot != null) keyTargetProvider = type
                                if (type == ProviderType.DEFAULT_ENDPOINTS) showEndpointPool = true
                                if (activeProvider == type) triggerLiveModelFetch(type, reportErrors = false)
                            },
                            label = { Text(label) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                    }
                }

                OutlinedButton(onClick = { expandedProviders = !expandedProviders }) {
                    Text(if (expandedProviders) "Listeyi daralt" else "Diğer sağlayıcılar")
                }
                if (activeProvider == ProviderType.OPENROUTER) {
                    Text("Ücretsiz havuz için OpenRouter anahtarı gerekir. OpenRouter isteğe uygun ücretsiz modeli seçer. Hesap kotaları geçerlidir.")
                    OutlinedButton(onClick = {
                        SettingsStore.updateLlmSettings { it.copy(selectedModels = it.selectedModels + (activeProvider.name to "openrouter/free")) }
                    }) { Text("Ücretsiz havuzu kullan") }
                }
                if (activeProvider == ProviderType.OLLAMA_LOCAL) {
                    Text("Ollama yalnızca bu cihazdaki 127.0.0.1:11434 sunucusuna bağlanır. Kurulum için Terminal ve OpenCode ayarlarını açın.")
                }
                // Custom Provider / Single Endpoint URL fields
                if (activeProvider == ProviderType.CUSTOM_ENDPOINT) {
                    OutlinedTextField(
                        value = llmSettings.customProviderLabel,
                        onValueChange = { v -> SettingsStore.updateLlmSettings { it.copy(customProviderLabel = v) } },
                        label = { Text("Sağlayıcı Adı (isteğe bağlı)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    var address by remember(llmSettings.customBaseUrl) { mutableStateOf(llmSettings.customBaseUrl) }
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it },
                        label = { Text("Tek Uç Nokta / Base URL (örn. https://.../v1)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (address != llmSettings.customBaseUrl) {
                        Text("Yeni adresi kaydedince eski özel anahtar silinir. Ardından yeni anahtarı girin.")
                        OutlinedButton(onClick = {
                            val url = validatedEndpoint(address)
                            if (url == null) {
                                statusBanner = "HTTPS veya yerel sunucu adresi girin. Adrese anahtar eklemeyin."
                            } else {
                                fetchJob?.cancel()
                                SecureKeyStore.deleteKey(requireNotNull(activeProvider.keySlot))
                                apiKeyInput = ""
                                SettingsStore.cacheModelsForProvider(activeProvider, emptyList())
                                SettingsStore.updateLlmSettings { it.copy(customBaseUrl = url, selectedModels = it.selectedModels - activeProvider.name,
                                    backupOrder = it.backupOrder - activeProvider) }
                                keyRevision++
                            }
                        }) { Text("Adresi kaydet ve listeyi yenile") }
                    }
                }

                SettingSwitchRow(
                    label = "Yerel Hızlı Yol (<100 ms: bildirim temizle, uygulama aç, arama, fener, pil)",
                    checked = llmSettings.fastLocalPathEnabled,
                    onCheckedChange = { v -> SettingsStore.updateLlmSettings { it.copy(fastLocalPathEnabled = v) } }
                )

                SettingSwitchRow(
                    label = "Başka uygulamalara geçerek işlem yap (kapalıysa mevcut uygulamadan çıkmaz)",
                    checked = llmSettings.allowCrossAppNavigation,
                    onCheckedChange = { v -> SettingsStore.updateLlmSettings { it.copy(allowCrossAppNavigation = v) } }
                )

                SettingSwitchRow(
                    label = "İşlem bitince önceki uygulamaya otomatik geri dön",
                    checked = llmSettings.returnToPreviousAppAfterTask,
                    onCheckedChange = { v -> SettingsStore.updateLlmSettings { it.copy(returnToPreviousAppAfterTask = v) } }
                )

                SettingSwitchRow(
                    label = "Ekran görüntüsünü sağlayıcıya gönder (telefonda dosya oluşturulmaz, sağlayıcının saklama kuralları geçerlidir)",
                    checked = allowScreenshot,
                    onCheckedChange = { SettingsStore.setAllowScreenshot(it) }
                )

                SettingSwitchRow(
                    label = "Sorularda otomatik derin web araştırması yap",
                    checked = llmSettings.autoWebResearchEnabled,
                    onCheckedChange = { v -> SettingsStore.updateLlmSettings { it.copy(autoWebResearchEnabled = v) } }
                )

                SettingSwitchRow(
                    label = "Yalnızca kendi API anahtarımı kullan (ücretsiz uç noktaları kapat)",
                    checked = llmSettings.onlyUseOwnApiKey,
                    onCheckedChange = { v -> SettingsStore.updateLlmSettings { it.copy(onlyUseOwnApiKey = v) } }
                )

                OutlinedTextField(
                    value = llmSettings.userDisplayName,
                    onValueChange = { v -> SettingsStore.updateLlmSettings { it.copy(userDisplayName = v) } },
                    label = { Text("Karşılama Adınız (isteğe bağlı, örn. Osman)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // 2. ALWAYS-VISIBLE API Key Management Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "2. API Anahtarı (Şifreli — Android Keystore)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )

                if (activeProvider.keySlot == null && expandedProviders) {
                    Text(
                        "Ücretsiz havuzda anahtar gerekmez. Kendi anahtarınızı girmek için aşağıdan bir sağlayıcı seçin:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            ProviderType.GEMINI,
                            ProviderType.OPENAI,
                            ProviderType.ANTHROPIC,
                            ProviderType.GROQ,
                            ProviderType.OPENROUTER,
                            ProviderType.XAI,
                            ProviderType.MISTRAL,
                            ProviderType.DEEPSEEK,
                            ProviderType.OPENCODE_ZEN,
                            ProviderType.CUSTOM_ENDPOINT
                        ).forEach { p ->
                            FilterChip(
                                selected = keyTargetProvider == p,
                                onClick = { keyTargetProvider = p },
                                label = { Text(p.shortLabel) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }

                val slot = keyTargetProvider.keySlot.takeIf { expandedProviders || activeProvider.keySlot != null }
                if (slot != null) {
                    val preview = remember(slot, keyRevision) { SecureKeyStore.maskedPreview(slot) }
                    Text(
                        "${keyTargetProvider.displayLabel} Anahtarı: $preview",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text("${keyTargetProvider.shortLabel} API Anahtarını Yapıştırın") },
                        singleLine = true,
                        visualTransformation = if (showKeyPlain) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val value = cleanProviderKey(apiKeyInput)
                                if (value.isNullOrBlank()) {
                                    ErrorNotifier.reportError("ApiKey", "Kaydetmek için önce API anahtarını yapıştırın.")
                                } else if (SecureKeyStore.saveKey(slot, value) && SecureKeyStore.getKey(slot) == value) {
                                    SettingsStore.cacheModelsForProvider(keyTargetProvider, emptyList())
                                    apiKeyInput = ""
                                    keyRevision++
                                    SettingsStore.updateLlmSettings { it.copy(activeProvider = keyTargetProvider) }
                                } else {
                                    statusBanner = "Anahtar cihazda doğrulanamadı. Android Keystore erişimini kontrol edin."
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Kaydet ve Modelleri Çek") }

                        OutlinedButton(
                            onClick = { showKeyPlain = !showKeyPlain },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text(if (showKeyPlain) "Gizle" else "Göster") }

                        OutlinedButton(
                            onClick = {
                                SecureKeyStore.deleteKey(slot)
                                SettingsStore.cacheModelsForProvider(keyTargetProvider, emptyList())
                                apiKeyInput = ""
                                keyRevision++
                                statusBanner = "${keyTargetProvider.shortLabel} anahtarı silindi."
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Sil") }

                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    val target = keyTargetProvider
                                    val res = LlmProviderFactory.createForType(target).testConnection()
                                    statusBanner = "${target.shortLabel}: ${res.statusText} — ${res.detail}"
                                    if (!res.success) ErrorNotifier.reportError("ProviderTest", res.detail)
                                    else if (target == activeProvider) triggerLiveModelFetch(target)
                                    busy = false
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Bağlantıyı Test Et") }
                    }
                }
            }
        }

        // 3. Live Full-Catalog Model Fetcher (ALL providers, newest-first default, zero truncation!)
        var onlyVisionModels by remember(activeProvider) { mutableStateOf(false) }
        val displayedModels = remember(filteredModels, onlyVisionModels) {
            if (!onlyVisionModels) filteredModels else filteredModels.filter { it.supportsVision }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "3. Canlı Modelleri Çek ve Seç (${activeProvider.shortLabel})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )

                if (hasPreviewCatalog) {
                    Text(
                        "Şu an canlı genel katalog önizlemesi gösteriliyor. Yukarıdan ${activeProvider.shortLabel} API anahtarınızı kaydettiğinizde hesabınızdaki tüm güncel modeller doğrudan sağlayıcıdan çekilir.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                OutlinedTextField(
                    value = activeModel,
                    onValueChange = { manual ->
                        SettingsStore.updateLlmSettings { s ->
                            val nextMap = s.selectedModels.toMutableMap().apply { put(activeProvider.name, manual) }
                            s.copy(selectedModels = nextMap)
                        }
                    },
                    label = { Text("Seçili Model (elle serbest metin de girebilirsiniz)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = !busy,
                        onClick = { triggerLiveModelFetch(activeProvider, reportErrors = true) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text(if (busy) "Çekiliyor..." else "Canlı Modelleri Çek") }

                    FilterChip(selected = only35B, onClick = { only35B = !only35B }, label = { Text("35B") })
                    FilterChip(
                        selected = onlyFreeModels,
                        onClick = { onlyFreeModels = !onlyFreeModels },
                        label = { Text("Sadece Ücretsiz ($freeCount)") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    )

                    FilterChip(
                        selected = onlyVisionModels,
                        onClick = { onlyVisionModels = !onlyVisionModels },
                        label = { Text("Görsel / Kamera") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    )

                    FilterChip(
                        selected = !sortAlphabetical,
                        onClick = { sortAlphabetical = !sortAlphabetical },
                        label = { Text(if (sortAlphabetical) "Sıra: A→Z" else "Sıra: En Yeni") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    )
                }

                if (busy) {
                    androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (allProviderModels.isNotEmpty()) {
                    Text(if (fresh) "Doğrudan alınan liste • ${allProviderModels.size} model" else "Kayıtlı liste • bu oturumda doğrulanmadı")
                    if (displayedModels.isEmpty()) TextButton(onClick = {
                        modelSearch = ""; only35B = false; onlyFreeModels = false; onlyVisionModels = false
                    }) { Text("Sonuç yok • Filtreleri temizle") }
                    OutlinedTextField(
                        value = modelSearch,
                        onValueChange = { modelSearch = it },
                        label = {
                            val orderLabel = if (sortAlphabetical) "A→Z" else "En Yeni Önce"
                            Text("Model ara (${displayedModels.size}/${allProviderModels.size} • $orderLabel)")
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 420.dp)
                    ) {
                        items(displayedModels, key = { it.id }) { modelInfo ->
                            val isSelected = activeModel == modelInfo.id
                            val tags = buildList {
                                if (modelInfo.isFreeTier) add("Ücretsiz")
                                if (modelInfo.supportsVision) add("Görsel")
                                if (modelInfo.supportsAudioInput) add("Ses")
                                if (modelInfo.isPreviewCatalog) add("Önizleme")
                            }.joinToString(" • ")

                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isSelected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    }
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (modelInfo.endpointId != null) modelInfo.displayName else modelInfo.id,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                        )
                                        if (tags.isNotBlank()) {
                                            Text(text = tags, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            if (activeProvider == ProviderType.DEFAULT_ENDPOINTS) {
                                                val ep = endpoints.firstOrNull { it.id == modelInfo.endpointId && it.enabled }
                                                if (ep == null) { statusBanner = "Uç noktayı doğrulamak için listeyi yenileyin."; return@OutlinedButton }
                                                EndpointRepository.updateEndpoint(ep.copy(model=modelInfo.id))
                                                EndpointRepository.setPreferredEndpointId(ep.id)
                                            }
                                            SettingsStore.updateLlmSettings { s ->
                                                val nextMap = s.selectedModels.toMutableMap().apply {
                                                    put(activeProvider.name, modelInfo.id)
                                                }
                                                s.copy(selectedModels = nextMap, useJobModels = if(activeProvider == ProviderType.DEFAULT_ENDPOINTS) false else s.useJobModels)
                                            }
                                            statusBanner = "Aktif model seçildi: ${modelInfo.id}"
                                        },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) { Text(if (isSelected) "Seçili ✓" else "Seç") }
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        "Canlı model listesini getirmek için 'Canlı Modelleri Çek' düğmesine dokunun (Gemini, OpenAI, Anthropic, OpenRouter, Groq, xAI, Mistral, DeepSeek vb. tüm sağlayıcılar canlı çekilir).",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // 4. Collapsible Free/Multi-Endpoint Failover Pool
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Ücretsiz / Yedek Uç Nokta Havuzu (${endpoints.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() }
                    )
                    TextButton(
                        onClick = { showEndpointPool = !showEndpointPool },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text(if (showEndpointPool) "Gizle" else "Yönet") }
                }

                if (showEndpointPool) {
                    TextButton(
                        onClick = {
                            EndpointRepository.resetToAssetDefaults()
                            statusBanner = "Uç nokta havuzu varsayılana sıfırlandı."
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Varsayılan Uç Noktaları Geri Yükle") }

                    endpoints.forEach { ep ->
                        EndpointItemCard(
                            endpoint = ep,
                            busy = busy,
                            onToggle = { EndpointRepository.setEnabled(ep.id, it) },
                            onMoveUp = { EndpointRepository.movePriority(ep.id, moveUp = true) },
                            onMoveDown = { EndpointRepository.movePriority(ep.id, moveUp = false) },
                            onDelete = { EndpointRepository.deleteEndpoint(ep.id) },
                            onSaveEdit = { updated -> EndpointRepository.updateEndpoint(updated) },
                            onTest = {
                                scope.launch {
                                    busy = true
                                    val res = if (ep.isPlaceholder()) {
                                        EndpointRepository.recordStatus(ep.id, "Yer tutucu (adres girilmedi)", null)
                                        statusBanner = "${ep.name}: Geçerli bir URL adresi girin."
                                        null
                                    } else {
                                        OpenAiCompatibleProvider(
                                            providerName = ep.name,
                                            baseUrl = ep.baseUrl,
                                            model = ep.model,
                                            apiKeyProvider = { SecureKeyStore.getKey(SecureKeyStore.endpointKeySlot(ep.id)) },
                                            extraHeaders = ep.headers,
                                            apiKeyRequired = ep.apiKeyRequired
                                        ).testConnection()
                                    }
                                    if (res != null) {
                                        EndpointRepository.recordStatus(ep.id, res.statusText, res.latencyMs)
                                        statusBanner = "${ep.name} -> ${res.statusText} (${res.detail})"
                                        if (!res.success) AppLogger.warn("EndpointTest", "${ep.name}: ${res.detail}")
                                    }
                                    busy = false
                                }
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Havuza Yeni Uç Nokta Ekle", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = newEpName,
                        onValueChange = { newEpName = it },
                        label = { Text("Ad") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newEpUrl,
                        onValueChange = { newEpUrl = it },
                        label = { Text("Base URL (örn. https://.../v1)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newEpModel,
                        onValueChange = { newEpModel = it },
                        label = { Text("Model adı") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newEpKey,
                        onValueChange = { newEpKey = it },
                        label = { Text("İsteğe bağlı API anahtarı") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            val normalized = validatedEndpoint(newEpUrl)
                            if (normalized == null || (newEpKey.isNotBlank() && cleanProviderKey(newEpKey) == null)) {
                                ErrorNotifier.reportError("Endpoints", "Geçerli bir HTTPS veya yerel sunucu adresi ve anahtar girin.")
                            } else {
                                runCatching { EndpointRepository.addEndpoint(
                                    name = newEpName,
                                    baseUrl = normalized,
                                    model = newEpModel,
                                    apiKeyRequired = newEpKey.isNotBlank(),
                                    optionalApiKey = cleanProviderKey(newEpKey)
                                ) }.onFailure { statusBanner = it.message; return@Button }
                                newEpName = ""
                                newEpUrl = ""
                                newEpKey = ""
                                statusBanner = "Uç nokta eklendi. Model seçmek için Düzenle’ye dokunun."
                                if (activeProvider == ProviderType.DEFAULT_ENDPOINTS) triggerLiveModelFetch(activeProvider)
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Uç Nokta Ekle") }
                }
            }
        }

        // 5. Collapsible Advanced System Prompt & Parameters
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Gelişmiş: Sistem İstemi ve Parametreler",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() }
                    )
                    TextButton(
                        onClick = { showAdvancedPrompt = !showAdvancedPrompt },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text(if (showAdvancedPrompt) "Gizle" else "Aç") }
                }

                if (showAdvancedPrompt) {
                    OutlinedTextField(
                        value = llmSettings.systemPrompt,
                        onValueChange = { p -> SettingsStore.updateLlmSettings { it.copy(systemPrompt = p) } },
                        label = { Text("Sistem İstemi") },
                        minLines = 5,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            SettingsStore.updateLlmSettings { it.copy(systemPrompt = DefaultSystemPrompt.VERBATIM_PROMPT) }
                            statusBanner = "Sistem istemi varsayılana döndürüldü."
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Sistem İstemini Varsayılana Döndür") }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = llmSettings.temperature.toString(),
                            onValueChange = { raw ->
                                raw.toFloatOrNull()?.let { v ->
                                    SettingsStore.updateLlmSettings { it.copy(temperature = v.coerceIn(0f, 1.5f)) }
                                }
                            },
                            label = { Text("Sıcaklık (0.2)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = llmSettings.maxSteps.toString(),
                            onValueChange = { raw ->
                                raw.toIntOrNull()?.let { v ->
                                    SettingsStore.updateLlmSettings { it.copy(maxSteps = v.coerceIn(1, 50)) }
                                }
                            },
                            label = { Text("Maks. Adım") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = llmSettings.stepTimeoutSec.toString(),
                            onValueChange = { raw ->
                                raw.toIntOrNull()?.let { v ->
                                    SettingsStore.updateLlmSettings { it.copy(stepTimeoutSec = v.coerceIn(5, 60)) }
                                }
                            },
                            label = { Text("Süre (sn)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = llmSettings.screenLanguage,
                            onValueChange = { v -> SettingsStore.updateLlmSettings { it.copy(screenLanguage = v) } },
                            label = { Text("Ekran Dili") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = llmSettings.speechLanguage,
                            onValueChange = { v -> SettingsStore.updateLlmSettings { it.copy(speechLanguage = v) } },
                            label = { Text("Konuşma Dili") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    SettingSwitchRow(
                        label = "Modele ekran görüntüsü gönder (API 30+, varsayılan KAPALI)",
                        checked = allowScreenshot,
                        onCheckedChange = { SettingsStore.setAllowScreenshot(it) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EndpointItemCard(
    endpoint: EndpointConfig,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
    onSaveEdit: (EndpointConfig) -> Unit,
    onTest: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var note by remember(endpoint.id, endpoint.baseUrl) { mutableStateOf("") }
    var remoteModels by remember(endpoint.id, endpoint.baseUrl) { mutableStateOf(emptyList<String>()) }
    var loading by remember(endpoint.id, endpoint.baseUrl) { mutableStateOf(false) }
    var editing by remember(endpoint.id) { mutableStateOf(false) }
    var urlDraft by remember(endpoint.id, endpoint.baseUrl) { mutableStateOf(endpoint.baseUrl) }
    var modelDraft by remember(endpoint.id, endpoint.model) { mutableStateOf(endpoint.model) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "#${endpoint.priority} • ${endpoint.name}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text("${endpoint.baseUrl} (${endpoint.model})", style = MaterialTheme.typography.bodySmall)
                    val latency = endpoint.lastLatencyMs?.let { " • $it ms" }.orEmpty()
                    Text("Durum: ${endpoint.lastStatus}$latency", style = MaterialTheme.typography.labelSmall)
                }
                Switch(
                    checked = endpoint.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.semantics { contentDescription = "${endpoint.name} etkinleştir" }
                )
            }

            if (editing) {
                if (endpoint.apiKeyRequired) Text("Anahtar kayıtlı adrese bağlı. Farklı bir adres için yeni uç nokta ekleyin.")
                OutlinedButton(enabled = !loading && urlDraft == endpoint.baseUrl, onClick = {
                    loading = true
                    note = "Katalog alınıyor…"
                    scope.launch {
                        try {
                            remoteModels = OpenAiCompatibleProvider(endpoint.name,endpoint.baseUrl,endpoint.model,
                                { SecureKeyStore.getKey(SecureKeyStore.endpointKeySlot(endpoint.id)) },
                                extraHeaders=endpoint.headers,apiKeyRequired=endpoint.apiKeyRequired).fetchModels().map { it.id }
                            note = "${remoteModels.size} model alındı. Modeli seçip kaydedin."
                        } catch(e:CancellationException) { throw e }
                        catch(e:Exception) { remoteModels=emptyList(); note = e.message.orEmpty() }
                        finally { loading=false }
                    }
                }) { Text("Bu adresten modelleri getir") }
                if (note.isNotBlank()) Text(note)
                if (remoteModels.isNotEmpty() && urlDraft == endpoint.baseUrl) {
                    var search by remember { mutableStateOf("") }
                    OutlinedTextField(search,{ search=it },label={ Text("Listede ara") }, singleLine=true)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max=240.dp)) {
                        items(remoteModels.filter { it.contains(search,true) }) { id ->
                            FilterChip(selected = modelDraft==id,onClick={modelDraft=id},label={Text(id)})
                        }
                    }
                }
                OutlinedTextField(
                    value = urlDraft,
                    onValueChange = { urlDraft = it },
                    label = { Text("Uç Nokta URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = modelDraft,
                    onValueChange = { modelDraft = it },
                    label = { Text("Model") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        val normalized = validatedEndpoint(urlDraft)
                        if (normalized == null || modelDraft.isBlank()) { note = "Geçerli adres ve model girin."; return@Button }
                        if ((endpoint.apiKeyRequired || endpoint.headers.isNotEmpty()) && normalized != validatedEndpoint(endpoint.baseUrl)) {
                            note = "Yeni adres için ayrı bir uç nokta ekleyin."
                            return@Button
                        }
                        onSaveEdit(endpoint.copy(baseUrl = normalized, model = modelDraft.trim()))
                        editing = false
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Kaydet") }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    enabled = !busy,
                    onClick = onTest,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Test Et") }
                OutlinedButton(
                    onClick = { editing = !editing },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text(if (editing) "Vazgeç" else "Düzenle") }
                OutlinedButton(
                    onClick = onMoveUp,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Yukarı") }
                OutlinedButton(
                    onClick = onMoveDown,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Aşağı") }
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Sil") }
            }
        }
    }
}

@Composable
fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = label }
        )
    }
}

private val size35B = Regex("(?i)(?<![0-9.])35[ -]?b(?![a-z0-9])")
internal fun is35BModel(id: String, title: String) = size35B.containsMatchIn("$id $title")
