package com.aslan.assistant.ui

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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.LlmProviderFactory
import com.aslan.assistant.llm.ProviderType
import com.aslan.assistant.llm.SecureKeyStore
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioModelsSettingsSection() {
    val scope = rememberCoroutineScope()
    val llmSettings by SettingsStore.llmSettings.collectAsStateWithLifecycle()
    val cachedModels by SettingsStore.cachedModels.collectAsStateWithLifecycle()

    var selectedAudioProvider by rememberSaveable { mutableStateOf(ProviderType.GEMINI) }
    var audioSearch by rememberSaveable { mutableStateOf("") }
    var onlyFreeAudio by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    val audioProviders = remember {
        listOf(
            ProviderType.GEMINI,
            ProviderType.GROQ,
            ProviderType.OPENAI,
            ProviderType.OPENROUTER,
            ProviderType.CUSTOM_ENDPOINT
        )
    }

    val allAudioModels = remember(cachedModels, selectedAudioProvider) {
        com.aslan.assistant.llm.ModelCatalogSorter.sortNewestFirst(
            cachedModels[selectedAudioProvider.name].orEmpty().filter { it.supportsAudioInput }
        )
    }
    val freeAudioCount = remember(allAudioModels) { allAudioModels.count { it.isFreeTier } }
    val filteredAudioModels = remember(allAudioModels, audioSearch, onlyFreeAudio) {
        allAudioModels.filter { m ->
            val okFree = !onlyFreeAudio || m.isFreeTier
            val okSearch = audioSearch.isBlank() ||
                m.id.contains(audioSearch, ignoreCase = true) ||
                m.displayName.contains(audioSearch, ignoreCase = true)
            okFree && okSearch
        }
    }

    val currentAudioModel = if (selectedAudioProvider == ProviderType.GEMINI) {
        llmSettings.geminiAudioModel
    } else {
        llmSettings.whisperAudioModel
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Explicit Quota Warning Banner
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Ses Modelleri — Kota Uyarısı",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    "Bulut ses modelleri (Gemini, Groq Whisper, OpenAI Transcribe) her ses kaydında API kotanızdan harcar ve sık kullanımda kotanız çabuk dolabilir. Kotasız kullanım için 'Ses & Dinleme' sekmesinden 'Cihaz İçi Çevrimdışı' motorunu seçebilirsiniz.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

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

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Ses Sağlayıcısı Seçin",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    audioProviders.forEach { p ->
                        val hasKey = p.keySlot?.let { SecureKeyStore.hasKey(it) } == true
                        FilterChip(
                            selected = selectedAudioProvider == p,
                            onClick = { selectedAudioProvider = p },
                            label = { Text(if (hasKey) "${p.shortLabel} ✓" else p.shortLabel) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = currentAudioModel,
                    onValueChange = { m ->
                        SettingsStore.updateLlmSettings { s ->
                            if (selectedAudioProvider == ProviderType.GEMINI) s.copy(geminiAudioModel = m)
                            else s.copy(whisperAudioModel = m)
                        }
                    },
                    label = { Text("Seçili ${selectedAudioProvider.shortLabel} Ses Modeli (elle yazılabilir)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                runCatching {
                                    val list = LlmProviderFactory.createForType(selectedAudioProvider).fetchModels()
                                    SettingsStore.cacheModelsForProvider(selectedAudioProvider, list)
                                    val audioCount = list.count { it.supportsAudioInput }
                                    statusBanner = "${selectedAudioProvider.shortLabel}: $audioCount ses modeli canlı çekildi ve alfabetik sıralandı."
                                }.onFailure { err ->
                                    statusBanner = "Hata: ${err.message}"
                                    ErrorNotifier.reportError(
                                        "AudioModels",
                                        "${selectedAudioProvider.shortLabel} ses modelleri çekilemedi: ${err.message}",
                                        err
                                    )
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text(if (busy) "Çekiliyor..." else "Canlı Ses Modellerini Çek") }

                    FilterChip(
                        selected = onlyFreeAudio,
                        onClick = { onlyFreeAudio = !onlyFreeAudio },
                        label = { Text("Sadece Ücretsiz ($freeAudioCount)") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    )
                }

                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (allAudioModels.isNotEmpty()) {
                    OutlinedTextField(
                        value = audioSearch,
                        onValueChange = { audioSearch = it },
                        label = { Text("Ses modeli ara (${filteredAudioModels.size}/${allAudioModels.size}, A→Z)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        filteredAudioModels.forEach { m ->
                            val selected = currentAudioModel == m.id
                            val tag = if (m.isFreeTier) " • Ücretsiz" else ""
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = if (selected) {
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
                                            text = m.id,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                        )
                                        Text(
                                            text = "${m.displayName}$tag",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            SettingsStore.updateLlmSettings { s ->
                                                if (selectedAudioProvider == ProviderType.GEMINI) s.copy(geminiAudioModel = m.id)
                                                else s.copy(whisperAudioModel = m.id)
                                            }
                                            statusBanner = "Ses modeli seçildi: ${m.id}"
                                        },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) { Text(if (selected) "Seçili ✓" else "Seç") }
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        "Önbellekte ses modeli yok. Önce 'Yapay Zekâ' sekmesinden ${selectedAudioProvider.shortLabel} anahtarınızı kaydedin, sonra 'Canlı Ses Modellerini Çek'e dokunun.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}
