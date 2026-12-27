package com.aslan.assistant.llm

import com.aslan.assistant.data.SettingsStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

val publicBackups = listOf(ProviderType.APISFREE, ProviderType.KILO, ProviderType.OVH, ProviderType.LLM7, ProviderType.OPENCODE_ZEN)
val personalBackups = ProviderType.entries.filter { it.keySlot != null && it !in listOf(
    ProviderType.OPENCODE_LOCAL, ProviderType.OPENCLAW_LOCAL, ProviderType.OPENCODE_ZEN) }

internal class Cooldowns(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val until = mutableMapOf<JobModel, Long>()
    @Synchronized fun ready(pick: JobModel) = (until[pick] ?: Long.MIN_VALUE) <= now()
    @Synchronized fun defer(pick: JobModel, ms: Long) {
        val t = now()
        until.entries.removeAll { it.value <= t }
        until[pick] = t + ms
    }
}

private val cooldowns = Cooldowns()

internal class QuotaRouting(
    private val first: LlmProvider,
    private val routes: List<JobModel>,
    private val waitList: Cooldowns = cooldowns,
    private val canSee: (JobModel) -> Boolean,
    private val visionRoutes: List<JobModel> = routes,
    private val resolve: (JobModel) -> LlmProvider
) : LlmProvider by first {
    override suspend fun complete(request: LlmRequest): LlmResponse {
        val vision = request.screenshotJpegBytes != null
        val available = if (vision) visionRoutes.distinct().filter(canSee) else routes.distinct()
        if (available.isEmpty()) throw LlmHttpException(415,
            "Seçilen modeller görsel kabul etmiyor. Modeller ve Yedekler bölümünde bir görsel model veya yedek seçin.")
        var last: LlmHttpException? = null
        val failures = mutableListOf<String>()
        for (pick in available) {
            currentCoroutineContext().ensureActive()
            if (!waitList.ready(pick)) continue
            val provider = if (pick == routes.first()) first else resolve(pick)
            try {
                return provider.complete(request)
            } catch (e: LlmHttpException) {
                val removed = e.statusCode == 404 && pick.provider == ProviderType.OPENROUTER && pick.model.endsWith(":free")
                val imageRejected = vision && e.statusCode in setOf(400, 404, 413, 415, 422)
                if (!removed && !imageRejected && !e.isFailoverEligible) throw e
                last = e
                if (vision) failures.add("${pick.model} (HTTP ${e.statusCode})")
                if (!imageRejected) waitList.defer(pick, if (e.statusCode == 429 || removed) 60_000 else 10_000)
            } catch (e: java.io.IOException) {
                if (!vision || e.message.orEmpty().contains("anahtar", true)) throw e
                currentCoroutineContext().ensureActive()
                failures.add("${pick.model} (${e.javaClass.simpleName})")
                last = LlmHttpException(502, "Görsel yanıt alınamadı.")
            }
        }
        if (vision && failures.isNotEmpty()) throw LlmHttpException(last?.statusCode ?: 415,
            "Görsel işlenemedi. Denenen modeller • " + failures.joinToString(", ") + ". " + last?.message.orEmpty().take(140))
        throw last ?: LlmHttpException(429, "Seçilen modeller geçici olarak beklemede. Bir dakika içinde yeniden deneyin.")
    }
}

internal fun LlmSettings.routeList(hasKey: (ProviderType) -> Boolean): List<JobModel> = buildList {
    val model = modelFor(activeProvider)
    add(JobModel(activeProvider, model))
    if (activeProvider == ProviderType.OPENROUTER && model.endsWith(":free"))
        add(JobModel(activeProvider, "openrouter/free"))
    if (!autoRoute || activeProvider !in publicBackups + personalBackups + ProviderType.OPENCODE_UBUNTU) return@buildList
    for (p in backupOrder.distinct()) {
        if (p == activeProvider || (activeProvider == ProviderType.OPENCODE_UBUNTU && p == ProviderType.OPENCODE_ZEN)) continue
        if (p in publicBackups && !onlyUseOwnApiKey && (p != ProviderType.OPENCODE_ZEN || !hasKey(p))) add(JobModel(p, p.defaultModel))
        if (p in personalBackups && hasKey(p)) add(JobModel(p, if (p == ProviderType.OPENROUTER) "openrouter/free" else modelFor(p)))
    }
}

private val ovhVision = listOf("Qwen3.5-9B", "qwen3-vl-30b-a3b", "Qwen2.5-VL-72B-Instruct")

internal fun JobModel.acceptsImage(catalog: List<ModelInfo>): Boolean {
    if (provider in setOf(ProviderType.APISFREE, ProviderType.KILO, ProviderType.LLM7, ProviderType.FAKE_LOCAL_TEST)) return false
    if (provider == ProviderType.OPENROUTER && model == "openrouter/free") return true
    val info = catalog.firstOrNull { it.id == model && !it.isPreviewCatalog }
    if (info != null) return info.supportsVision
    if (provider == ProviderType.OVH) return ovhVision.any { it.equals(model, true) } || model.contains("-vl", true)
    return provider in setOf(ProviderType.OPENAI, ProviderType.GEMINI, ProviderType.ANTHROPIC,
        ProviderType.CUSTOM_ENDPOINT, ProviderType.OLLAMA_LOCAL, ProviderType.OPENCODE_LOCAL, ProviderType.OPENCLAW_LOCAL) ||
        listOf("vision", "-vl", "gemini", "gpt-4o", "gpt-5", "claude", "qwen3.5").any { model.contains(it, true) }
}

internal fun imageChoices(routes: List<JobModel>, catalog: (ProviderType) -> List<ModelInfo>): List<JobModel> =
    routes.flatMap { pick ->
        val type = pick.provider
        val live = catalog(type).filter { !it.isPreviewCatalog }
        val extra = when {
            type == ProviderType.OVH -> live.filter { it.supportsVision && isOvhChat(it.id) }.map { it.id }
                .ifEmpty { ovhVision }
            type == ProviderType.OPENROUTER && (pick.model.endsWith(":free") || pick.model == "openrouter/free") ->
                listOf("openrouter/free") + live.filter { it.supportsVision && it.id.endsWith(":free") }.map { it.id }
            type == ProviderType.OPENCODE_ZEN -> live.filter { it.supportsVision && it.isFreeTier }.map { it.id }
            else -> emptyList()
        }
        listOf(pick) + extra.distinct().take(4).map { JobModel(type, it) }
    }.distinct()

internal fun routed(settings: LlmSettings, first: LlmProvider): LlmProvider {
    val routes = settings.routeList { it.keySlot?.let(SecureKeyStore::hasKey) == true }
    val cached = SettingsStore.cachedModels.value
    fun models(type: ProviderType) = cached[type.name].orEmpty()
    return QuotaRouting(first, routes, canSee = { it.acceptsImage(models(it.provider)) },
        visionRoutes = imageChoices(routes, ::models)) { pick ->
        LlmProviderFactory.createForType(pick.provider, settings.copy(selectedModels =
            settings.selectedModels + (pick.provider.name to pick.model)))
    }
}
