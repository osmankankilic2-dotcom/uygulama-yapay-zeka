package com.aslan.assistant.llm

import kotlinx.serialization.Serializable

enum class ModelJob(val title: String, val provider: ProviderType) {
    CHAT("Sohbet ve canlı konuşma", ProviderType.APISFREE),
    AGENT("Telefon ajanı ve araçlar", ProviderType.KILO),
    VISION("Fotoğraf, ekran ve video kareleri", ProviderType.OVH),
    WRITING("Araştırma ve içerik üretimi", ProviderType.LLM7)
}

@Serializable
data class JobModel(val provider: ProviderType, val model: String)

val taskSources = listOf(ProviderType.APISFREE, ProviderType.KILO, ProviderType.OVH,
    ProviderType.OPENCODE_UBUNTU, ProviderType.OPENCODE_ZEN, ProviderType.OPENCODE_LOCAL, ProviderType.LLM7, ProviderType.OLLAMA_LOCAL)

fun LlmSettings.choice(job: ModelJob): JobModel =
    jobModels[job.name] ?: JobModel(job.provider, job.provider.defaultModel)

fun LlmSettings.forJob(job: ModelJob): LlmSettings {
    if (!useJobModels || onlyUseOwnApiKey || activeProvider != ProviderType.DEFAULT_ENDPOINTS) return this
    val pick = choice(job)
    return copy(activeProvider = pick.provider, selectedModels = selectedModels + (pick.provider.name to pick.model))
}

fun isOvhChat(id: String): Boolean = listOf("nvr-", "whisper-", "stable-diffusion", "bge-", "qwen3-embedding", "qwen3guard").none {
    id.startsWith(it, ignoreCase = true)
}

internal object FreeChatPacer {
    private val lock = kotlinx.coroutines.sync.Mutex()
    private var last = 0L
    suspend fun awaitTurn() {
        lock.lock()
        try {
            val elapsed = (System.nanoTime() - last) / 1_000_000
            if (last != 0L && elapsed < 1010L) kotlinx.coroutines.delay(1010L - elapsed)
            last = System.nanoTime()
        } finally {
            lock.unlock()
        }
    }
}

suspend fun transcribeOvh(bytes: ByteArray, language: String, model: String): String {
    require(bytes.size <= 10_000_000) { "Ses parçası 10 MB sınırını aşıyor." }
    return OpenAiCompatibleProvider("OVHcloud", ProviderType.OVH.defaultBaseUrl, model, { null },
        apiKeyRequired = false).transcribeWhisperWav(bytes, model, language)
}

suspend fun fetchOvhSpeechModels() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val source = ProviderType.OVH
    val request = okhttp3.Request.Builder().url("${source.defaultBaseUrl}/models").build()
    SharedHttpClient.withTimeout(15).newCall(request).execute().use { response ->
        check(response.isSuccessful)
        OpenAiCompatibleProvider(source.displayLabel, source.defaultBaseUrl, "", { null }, apiKeyRequired = false)
            .parseModelsJson(response.body.string()).map { it.id }
            .filter { it.startsWith("whisper-", ignoreCase = true) }.also { check(it.isNotEmpty()) }
    }
}

/** Switch only the selected jobs, preserving the actual providers previously used by all others. */
internal fun LlmSettings.assignOpenCode(pick: JobModel, jobs: Set<ModelJob>): LlmSettings {
    require(!onlyUseOwnApiKey && jobs.isNotEmpty() && pick.model.isNotBlank())
    val updated = ModelJob.entries.associate { job ->
        val prior = if (activeProvider == ProviderType.DEFAULT_ENDPOINTS) choice(job)
            else JobModel(activeProvider, modelFor(activeProvider))
        job.name to if (job in jobs) pick else prior
    }
    return copy(activeProvider = ProviderType.DEFAULT_ENDPOINTS, useJobModels = true, jobModels = updated,
        selectedModels = selectedModels + (pick.provider.name to pick.model))
}
