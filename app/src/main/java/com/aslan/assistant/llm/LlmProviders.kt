package com.aslan.assistant.llm

import android.util.Base64
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class LlmHttpException(
    val statusCode: Int,
    override val message: String
) : IOException(message) {
    val isFailoverEligible: Boolean
        get() = statusCode == 429 || statusCode in 500..599 || statusCode == 408
}

object SharedHttpClient {
    val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun withTimeout(timeoutSec: Int): OkHttpClient {
        val safeSec = timeoutSec.coerceIn(5, 90).toLong()
        return baseClient.newBuilder()
            .connectTimeout(safeSec.coerceAtMost(12), TimeUnit.SECONDS)
            .readTimeout(safeSec, TimeUnit.SECONDS)
            .writeTimeout(safeSec, TimeUnit.SECONDS)
            .build()
    }

    /** Silently pre-warms DNS + TLS pool while the user is speaking. */
    suspend fun prewarmUrl(url: String) = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://")) return@withContext
        runCatching {
            val req = Request.Builder().url(url).head().build()
            withTimeout(5).newCall(req).execute().close()
        }
    }
}

private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private val WAV_MEDIA_TYPE = "audio/wav".toMediaType()

/**
 * Ranks live models newest-first using server `createdAt` timestamps plus smart version scoring
 * so brand-new generations (Gemini 4 / Helium / 3.8, GPT-6 / 5.4, Claude 4, Grok 4, Gemma 4)
 * always appear at the top instead of being buried under old 1.5/2.0/2.5 models.
 */
object ModelCatalogSorter {
    private val versionRegex = Regex("""(\d+)(?:\.(\d+))?""")

    fun sortNewestFirst(models: List<ModelInfo>): List<ModelInfo> {
        return models.distinctBy { it.id }.sortedWith(
            compareByDescending<ModelInfo> { it.createdAt }
                .thenByDescending { generationScore(it.id) }
                .thenBy { it.id.lowercase() }
        )
    }

    internal fun generationScore(id: String): Int {
        val lower = id.lowercase()
        var score = 0
        if (lower.contains("helium")) score += 920
        if (lower.contains("neon") || lower.contains("hydrogen") || lower.contains("carbon") || lower.contains("argon")) score += 450
        if (lower.contains("latest")) score += 25
        if (lower.contains("flash")) score += 8
        if (lower.contains("deprecated") || lower.contains("legacy")) score -= 200
        if (lower.contains("embedding") || lower.contains("aqa") || lower.contains("tts")) score -= 300

        // Extract highest major.minor version pair (e.g. 4.0 -> 400, 3.8 -> 380, 2.5 -> 250, 5.4 -> 540)
        var maxVer = 0
        for (m in versionRegex.findAll(lower)) {
            val major = m.groupValues[1].toIntOrNull() ?: continue
            val minor = m.groupValues[2].toIntOrNull() ?: 0
            // Ignore giant parameter counts (70b, 405b, 2025, 001) when computing generation score
            if (major in 1..12) {
                val v = major * 100 + minor.coerceIn(0, 99)
                if (v > maxVer) maxVer = v
            }
        }
        return score + maxVer
    }
}

/**
 * Live keyless catalog preview backed by OpenRouter's public `/api/v1/models` endpoint.
 * Used ONLY when a user browses a provider BEFORE entering an API key (always marked `isPreviewCatalog = true`).
 * The moment the user saves their API key, models are fetched 100% directly from the provider's own `/models` API.
 */
object PublicLiveCatalogFallback {
    fun clearCache() { cachedRawBody = null }
    @Volatile
    private var cachedRawBody: String? = null
    @Volatile
    private var cachedAtMs: Long = 0L
    private const val CACHE_TTL_MS = 120_000L

    suspend fun fetchOpenRouterRawModels(): String = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cached = cachedRawBody
        if (cached != null && now - cachedAtMs < CACHE_TTL_MS) {
            return@withContext cached
        }
        val req = Request.Builder()
            .url("https://openrouter.ai/api/v1/models")
            .get()
            .header("Accept", "application/json")
            .header("HTTP-Referer", "https://aslan.local")
            .header("X-Title", "Aslan AI Asistan")
            .build()
        SharedHttpClient.withTimeout(25).newCall(req).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                throw LlmHttpException(resp.code, "Canlı katalog alınamadı (HTTP ${resp.code}): ${body.take(120)}")
            }
            cachedRawBody = body
            cachedAtMs = now
            body
        }
    }

    suspend fun fetchVendorPreview(providerType: ProviderType): List<ModelInfo> {
        val raw = fetchOpenRouterRawModels()
        val all = OpenAiCompatibleProvider(
            providerName = "OpenRouter",
            baseUrl = ProviderType.OPENROUTER.defaultBaseUrl,
            model = "",
            apiKeyProvider = { null },
            apiKeyRequired = false,
            isFreeProvider = false
        ).parseModelsJson(raw)

        if (providerType == ProviderType.OPENROUTER) {
            return all
        }
        val prefix = providerType.openRouterVendorPrefix ?: return emptyList()
        val vendorModels = all
            .filter { it.id.startsWith(prefix, ignoreCase = true) }
            .filterNot { it.id.endsWith(":batch", ignoreCase = true) || it.id.startsWith("~") }
            .map { m ->
                val cleanId = m.id
                    .removePrefix(prefix)
                    .substringBefore(":free")
                    .substringBefore(":extended")
                    .trim()
                val geminiFree = providerType == ProviderType.GEMINI &&
                    (cleanId.contains("flash", true) || cleanId.contains("gemma", true) || cleanId.contains("lite", true))
                m.copy(
                    id = cleanId,
                    isFreeTier = m.isFreeTier || geminiFree,
                    isPreviewCatalog = true
                )
            }
            .filter { it.id.isNotBlank() }
        return ModelCatalogSorter.sortNewestFirst(vendorModels)
    }
}

class OpenAiCompatibleProvider(
    override val providerName: String,
    private val baseUrl: String,
    private val model: String,
    private val apiKeyProvider: () -> String?,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val apiKeyRequired: Boolean = true,
    private val isFreeProvider: Boolean = false,
    private val fallbackVendorType: ProviderType? = null
) : LlmProvider {

    private fun normalizedBase(): String = normalizeModelBase(baseUrl)

    private fun sanitizedKey(): String? = cleanProviderKey(apiKeyProvider())

    private fun chatUrl(): String {
        val base = normalizedBase()
        return when {
            base.endsWith("/chat/completions") -> base
            base.contains("text.pollinations.ai") && base.endsWith("/openai") -> base
            else -> "$base/chat/completions"
        }
    }


    private fun audioTranscriptionsUrl(): String {
        val base = normalizedBase()
        return when {
            base.endsWith("/chat/completions") -> base.removeSuffix("/chat/completions") + "/audio/transcriptions"
            else -> "$base/audio/transcriptions"
        }
    }

    private fun buildChatPayload(request: LlmRequest, includeJsonMode: Boolean): String {
        return buildJsonObject {
            put("model", model)
            put("temperature", request.temperature.toDouble())
            put("max_tokens", request.maxTokens)
            if (includeJsonMode) {
                put("response_format", buildJsonObject {
                    put("type", "json_object")
                })
            }
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", request.systemPrompt)
                })
                request.messages.forEachIndexed { idx, msg ->
                    val attachImage = idx == request.messages.lastIndex &&
                        msg.role == "user" &&
                        request.screenshotJpegBytes != null
                    if (attachImage) {
                        val b64 = Base64.encodeToString(request.screenshotJpegBytes, Base64.NO_WRAP)
                        add(buildJsonObject {
                            put("role", msg.role)
                            put("content", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", msg.content)
                                })
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    put("image_url", buildJsonObject {
                                        put("url", "data:image/jpeg;base64,$b64")
                                    })
                                })
                            })
                        })
                    } else {
                        add(buildJsonObject {
                            put("role", msg.role)
                            put("content", msg.content)
                        })
                    }
                }
            })
        }.toString()
    }

    override suspend fun complete(request: LlmRequest): LlmResponse = withContext(Dispatchers.IO) {
        val key = sanitizedKey()
        if (apiKeyRequired && key.isNullOrBlank()) {
            throw IOException("$providerName için API anahtarı kayıtlı değil. Ayarlar > Yapay Zekâ bölümünden anahtarınızı girin.")
        }

        val url = chatUrl()
        if (request.screenshotJpegBytes != null && normalizedBase() in setOf(
                ProviderType.APISFREE.defaultBaseUrl, ProviderType.LLM7.defaultBaseUrl)) {
            throw IOException("Bu metin sağlayıcısına görsel gönderilmedi. Görsel destekli bir model seçin.")
        }
        val compatKey = "$url|$model"
        val tryJsonMode = request.expectJsonObject &&
            !url.contains("pollinations.ai") &&
            jsonModeUnsupportedCache[compatKey] != true
        val attempts = if (tryJsonMode) listOf(true, false) else listOf(false)

        var lastError: Throwable? = null
        for (withJsonMode in attempts) {
            if (normalizedBase() == ProviderType.APISFREE.defaultBaseUrl) FreeChatPacer.awaitTurn()
            val payloadStr = buildChatPayload(request, includeJsonMode = withJsonMode)
            val reqBuilder = Request.Builder()
                .url(url)
                .post(payloadStr.toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")

            if (key.isNullOrBlank() && normalizedBase() == ProviderType.OPENCODE_ZEN.defaultBaseUrl) {
                reqBuilder.header("Authorization", "Bearer public")
            } else if (!key.isNullOrBlank()) {
                if (normalizedBase() == ProviderType.OPENROUTER.defaultBaseUrl) reqBuilder.withModelKey(ProviderType.OPENROUTER, key)
                else reqBuilder.header("Authorization", "Bearer $key")
            }
            extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

            val startMs = System.currentTimeMillis()
            SharedHttpClient.withTimeout(request.timeoutSec).newCall(reqBuilder.build()).execute().use { resp ->
                val latency = System.currentTimeMillis() - startMs
                val bodyText = resp.body.string()
                if (!resp.isSuccessful) {
                    if (normalizedBase() == ProviderType.OPENCODE_ZEN.defaultBaseUrl) {
                        if (resp.code == 429 && bodyText.contains("FreeUsageLimitError")) {
                            throw LlmHttpException(429, "OpenCode ücretsiz kullanım sınırına ulaşıldı. Daha sonra tekrar deneyin veya ayarlardan başka bir sağlayıcı seçin.")
                        }
                        if (resp.code == 401 || resp.code == 403) {
                            throw LlmHttpException(resp.code, "OpenCode erişimi reddetti. Modelin erişim koşullarını ve API anahtarınızı kontrol edin.")
                        }
                    }
                    if (resp.code == 429) throw LlmHttpException(429, "$providerName kullanım sınırına ulaştı. Bir süre bekleyin veya Göreve göre modeller bölümünden başka model seçin.")
                    if (withJsonMode && (resp.code in listOf(400, 422) || (resp.code == 404 && model == "openrouter/free"))) {
                        jsonModeUnsupportedCache[compatKey] = true
                        lastError = LlmHttpException(resp.code, "HTTP ${resp.code}: ${bodyText.take(160)}")
                        return@use
                    }
                    throw LlmHttpException(resp.code, providerError(providerName, resp.code))
                }
                val rootEl = runCatching { jsonParser.parseToJsonElement(bodyText) }.getOrNull()
                val root = rootEl as? JsonObject
                    ?: throw IOException("Model geçersiz JSON döndürdü: ${bodyText.take(180)}")
                val embeddedError = (root["error"] as? JsonObject)?.get("message")?.let { (it as? JsonPrimitive)?.contentOrNull }
                    ?: (root["error"] as? JsonPrimitive)?.contentOrNull
                if (!embeddedError.isNullOrBlank()) {
                    val code = ((root["error"] as? JsonObject)?.get("code") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                    if (code != null && code in 400..599) throw LlmHttpException(code, providerError(providerName, code))
                    throw IOException("$providerName hatası: $embeddedError")
                }
                val msgObj = (root["choices"] as? JsonArray)
                    ?.firstOrNull()?.let { it as? JsonObject }
                    ?.get("message")?.let { it as? JsonObject }
                    ?: throw IOException("Yanıtta choices[0].message bulunamadı (${bodyText.take(160)}).")

                val content = extractOpenAiMessageText(msgObj)
                    ?: throw IOException("Model nihai yanıt vermedi. Düşünce bölümü atlandı.")

                return@withContext LlmResponse(
                    content = content,
                    providerName = providerName,
                    modelUsed = model,
                    latencyMs = latency
                )
            }
        }
        throw (lastError ?: IOException("$providerName yanıt vermedi."))
    }

    internal fun extractOpenAiMessageText(msgObj: JsonObject): String? {
        val text = when (val content = msgObj["content"]) {
            is JsonPrimitive -> content.contentOrNull
            is JsonArray -> content.filterIsInstance<JsonObject>().mapNotNull { part ->
                val type = (part["type"] as? JsonPrimitive)?.contentOrNull
                if (type != null && type !in setOf("text","output_text")) null
                else (part["text"] as? JsonPrimitive)?.contentOrNull
            }.joinToString("\n")
            else -> null
        }
        return visibleReply(text.orEmpty()).ifBlank { null }
    }

    suspend fun transcribeWhisperWav(
        wavBytes: ByteArray,
        whisperModel: String,
        languageTag: String
    ): String = withContext(Dispatchers.IO) {
        val key = sanitizedKey()
        if (apiKeyRequired && key.isNullOrBlank()) {
            throw IOException("$providerName ses tanıma için API anahtarı kayıtlı değil.")
        }
        val langCode = languageTag.substringBefore('-').lowercase().ifBlank { "tr" }
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "command.wav", wavBytes.toRequestBody(WAV_MEDIA_TYPE))
            .addFormDataPart("model", whisperModel)
            .addFormDataPart("language", langCode)
            .build()

        val reqBuilder = Request.Builder()
            .url(audioTranscriptionsUrl())
            .post(multipart)
            .header("Accept", "application/json")
        if (!key.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $key")
        }
        extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        SharedHttpClient.withTimeout(30).newCall(reqBuilder.build()).execute().use { resp ->
            val body = resp.body.string()
            if (resp.code == 429) throw LlmHttpException(429, "$providerName ses kotası doldu. Bir süre bekleyin veya cihaz içi dinlemeyi seçin.")
            if (!resp.isSuccessful) {
                throw LlmHttpException(resp.code, "$providerName ses tanıma HTTP ${resp.code}: ${body.take(180)}")
            }
            val root = jsonParser.parseToJsonElement(body) as? JsonObject
                ?: throw IOException("Ses tanıma geçersiz yanıt döndürdü.")
            (root["text"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: throw IOException("Ses tanıma yanıtında metin yok.")
        }
    }

    override suspend fun fetchModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val key = sanitizedKey()
        val base = normalizedBase()

        val publicCatalog = base in setOf(ProviderType.OPENROUTER.defaultBaseUrl, ProviderType.OPENCODE_ZEN.defaultBaseUrl)
        if (apiKeyRequired && key.isNullOrBlank() && !publicCatalog)
            throw IOException("$providerName için anahtar eksik. Anahtarınızı kaydedip tekrar deneyin.")

        val candidateUrls = buildList {
            if (base == "https://text.pollinations.ai/openai") {
                add("https://text.pollinations.ai/models")
            }
            add(catalogAddress(base, key))
            if (base == ProviderType.OPENCODE_ZEN.defaultBaseUrl) add("https://opencode.ai/zen/v1/models")
            if (!base.endsWith("/v1") && !base.endsWith("/openai")) {
                add("$base/v1/models")
            }
        }.distinct()

        var lastError: Throwable? = null
        for (url in candidateUrls) {
            val reqBuilder = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json")
            if (!key.isNullOrBlank()) {
                if (normalizedBase() == ProviderType.OPENROUTER.defaultBaseUrl) reqBuilder.withModelKey(ProviderType.OPENROUTER, key)
                else reqBuilder.header("Authorization", "Bearer $key")
            }
            extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
            reqBuilder.header("Cache-Control", "no-cache")

            try {
                SharedHttpClient.withTimeout(25).newCall(reqBuilder.build()).execute().use { resp ->
                    val bodyText = resp.body.string()
                    if (!resp.isSuccessful) {
                        val failure = LlmHttpException(resp.code, providerError(providerName, resp.code))
                        if (resp.code in setOf(401,403,429)) throw failure
                        lastError = failure
                        continue
                    }
                    val parsed = parseModelsJson(bodyText).filter {
                        when (base) {
                            ProviderType.OPENCODE_ZEN.defaultBaseUrl -> !key.isNullOrBlank() || it.isFreeTier
                            ProviderType.KILO.defaultBaseUrl -> it.id == "kilo-auto/free" || it.id.endsWith(":free") || it.id.endsWith("-free")
                            ProviderType.OVH.defaultBaseUrl -> isOvhChat(it.id)
                            else -> true
                        }
                    }
                    if (parsed.isNotEmpty()) return@withContext parsed
                    lastError = IOException("$providerName sohbet modeli döndürmedi.")
                }
            } catch (err: Throwable) {
                if (err is kotlinx.coroutines.CancellationException || (err is LlmHttpException && err.statusCode in setOf(401,403,429))) throw err
                lastError = err
            }
        }
        throw (lastError ?: IOException("Model listesi boş döndü ($providerName)."))
    }

    internal fun parseModelsJson(bodyText: String): List<ModelInfo> {
        val root = jsonParser.parseToJsonElement(bodyText)
        val dataArray: JsonArray = when (root) {
            is JsonObject -> (root["data"] as? JsonArray)
                ?: (root["models"] as? JsonArray)
                ?: JsonArray(emptyList())
            is JsonArray -> root
            else -> JsonArray(emptyList())
        }
        val out = ArrayList<ModelInfo>()
        for (el in dataArray) {
            when (el) {
                is JsonPrimitive -> {
                    val id = el.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: continue
                    out.add(buildModelInfo(id, id, null, null))
                }
                is JsonObject -> {
                    val id = (el["id"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                        ?: (el["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                        ?: (el["model"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                        ?: continue
                    // Skip non-chat OpenCode Zen catalog entries (embeddings, video/image gen, speech-only)
                    val recApi = (el["recommended_api"] as? JsonPrimitive)?.contentOrNull?.lowercase()
                    if (normalizedBase() == ProviderType.OPENCODE_ZEN.defaultBaseUrl &&
                        recApi != null && recApi != "chat-completions" &&
                        (el["api"] as? JsonObject)?.containsKey("chat-completions") != true) continue
                    val modelType = (el["type"] as? JsonPrimitive)?.contentOrNull?.lowercase()
                    if (recApi in setOf("embeddings", "images", "videos", "speech", "transcriptions", "systemone")) continue
                    if (modelType in setOf("embedding","embeddings","audio","image","transcription","video","rerank")) continue
                    if ((el["active"] as? JsonPrimitive)?.booleanOrNull == false) continue
                    // Skip OpenRouter non-interactive :batch duplicates & internal ~ router aliases
                    if (id.endsWith(":batch", ignoreCase = true) || id.startsWith("~")) continue
                    if (normalizedBase() == ProviderType.LLM7.defaultBaseUrl &&
                        (el["tier"] as? JsonPrimitive)?.contentOrNull != "turbo") continue
                    val display = (el["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: id
                    val pricing = el["pricing"] as? JsonObject
                    out.add(buildModelInfo(id, display, pricing, el))
                    val aliases = el["aliases"] as? JsonArray
                    aliases?.forEach { aliasEl ->
                        val aliasId = (aliasEl as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                        if (aliasId != null && aliasId != id) {
                            out.add(buildModelInfo(aliasId, "$aliasId ($display)", pricing, el))
                        }
                    }
                }
                else -> Unit
            }
        }
        return ModelCatalogSorter.sortNewestFirst(out)
    }

    private fun buildModelInfo(
        id: String,
        display: String,
        pricing: JsonObject?,
        rawObj: JsonObject?
    ): ModelInfo {
        val lower = id.lowercase()
        val promptPriceVal = (pricing?.get("prompt") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        val compPriceVal = (pricing?.get("completion") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        val pricingZero = promptPriceVal != null && promptPriceVal == 0.0 && (compPriceVal == null || compPriceVal == 0.0)

        val costs = (rawObj?.get("cost") as? JsonObject)?.get("text") as? JsonObject
        fun price(field: String) = ((costs?.get(field) as? JsonObject)
            ?.get("price") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        val tier = (rawObj?.get("tier") as? JsonPrimitive)?.contentOrNull
        val isFree = when {
            normalizedBase() == ProviderType.OPENROUTER.defaultBaseUrl && (id == "openrouter/free" || id.endsWith(":free")) -> true
            normalizedBase() == ProviderType.APISFREE.defaultBaseUrl -> true
            normalizedBase() == ProviderType.LLM7.defaultBaseUrl -> tier == "turbo"
            normalizedBase() == ProviderType.KILO.defaultBaseUrl && id == "kilo-auto/free" -> true
            costs != null -> price("input") == 0.0 && price("output") == 0.0
            pricing != null -> pricingZero
            else -> isFreeProvider || lower.endsWith(":free") || lower.endsWith("-free") || tier == "anonymous"
        }

        val createdAt = (rawObj?.get("created") as? JsonPrimitive)?.longOrNull
            ?: (rawObj?.get("created_at") as? JsonPrimitive)?.contentOrNull?.let { parseIsoEpochSeconds(it) }
            ?: (rawObj?.get("release_date") as? JsonPrimitive)?.contentOrNull?.let {
                runCatching { java.time.LocalDate.parse(it).atStartOfDay().toEpochSecond(java.time.ZoneOffset.UTC) }.getOrDefault(0L)
            }
            ?: 0L

        val inputModalities = (rawObj?.get("input_modalities") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }
            .orEmpty()
        val archModalities = ((rawObj?.get("architecture") as? JsonObject)
            ?.get("input_modalities") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }
            .orEmpty()
        val zenModalities = ((rawObj?.get("modalities") as? JsonObject)
            ?.get("input") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }
            .orEmpty()
        val allInputs = inputModalities + archModalities + zenModalities

        val audioCapable = allInputs.any { it == "audio" || it.startsWith("audio/") } ||
            lower.contains("whisper") ||
            lower.contains("transcribe") ||
            lower.contains("audio") ||
            lower.contains("realtime") ||
            lower.contains("gpt-4o") ||
            lower.contains("gemini") ||
            lower.contains("voxtral") ||
            lower.contains("omni")

        val visionCapable = lower.startsWith("qwen3.5-") || lower.startsWith("qwen3.6-") || allInputs.any { it == "image" || it.startsWith("image/") } ||
            lower.contains("vision") ||
            lower.contains("gpt-4o") ||
            lower.contains("gpt-4.1") ||
            lower.contains("gpt-5") ||
            lower.contains("gpt-6") ||
            lower.contains("claude-3") ||
            lower.contains("claude-4") ||
            lower.contains("gemini") ||
            lower.contains("grok-4") ||
            lower.contains("pixtral") ||
            lower.contains("llava") ||
            lower.contains("-vl") ||
            lower.contains("deepseek-v4") ||
            lower.contains("mimo-v2") ||
            lower.contains("llama-4") ||
            lower.contains("gemma-3") ||
            lower.contains("gemma-4")

        return ModelInfo(
            id = id,
            displayName = display,
            supportsAudioInput = audioCapable,
            supportsVision = if (id == "openrouter/free") true else if (allInputs.isEmpty()) visionCapable else allInputs.any { it == "image" || it.startsWith("image/") },
            isFreeTier = isFree,
            createdAt = createdAt
        )
    }

    override suspend fun testConnection(): EndpointTestResult {
        val start = System.currentTimeMillis()
        return runCatching {
            if (normalizedBase() == ProviderType.OPENROUTER.defaultBaseUrl) {
                if (sanitizedKey() == null) throw IOException("Önce OpenRouter anahtarınızı kaydedin.")
                val models = fetchModels()
                return EndpointTestResult(true, "OpenRouter anahtarı doğrulandı", System.currentTimeMillis() - start, "${models.size} hesap modeli alındı.")
            }
            val response = complete(
                LlmRequest(
                    systemPrompt = "Reply with only OK.",
                    messages = listOf(LlmMessage("user", "OK")),
                    temperature = 0.0f,
                    maxTokens = 512,
                    timeoutSec = 30
                )
            )
            EndpointTestResult(
                success = true,
                statusText = "Çalışıyor (${response.latencyMs} ms)",
                latencyMs = response.latencyMs,
                detail = response.content.take(80)
            )
        }.getOrElse { err ->
            val elapsed = System.currentTimeMillis() - start
            EndpointTestResult(
                success = false,
                statusText = "Hata (${elapsed} ms)",
                latencyMs = elapsed,
                detail = err.message ?: err::class.java.simpleName
            )
        }
    }

    companion object {
        private val jsonModeUnsupportedCache = ConcurrentHashMap<String, Boolean>()
    }
}

class AnthropicProvider(
    private val model: String,
    private val apiKeyProvider: () -> String?
) : LlmProvider {
    override val providerName: String = "Anthropic"

    private fun sanitizedKey(): String? = cleanProviderKey(apiKeyProvider())

    override suspend fun complete(request: LlmRequest): LlmResponse = withContext(Dispatchers.IO) {
        val key = sanitizedKey()
        if (key.isNullOrBlank()) throw IOException("Anthropic API anahtarı kayıtlı değil.")

        val payload = buildJsonObject {
            put("model", model)
            put("max_tokens", request.maxTokens)
            put("temperature", request.temperature.toDouble())
            put("system", request.systemPrompt)
            put("messages", buildJsonArray {
                request.messages.forEachIndexed { idx, msg ->
                    val attachImg = idx == request.messages.lastIndex &&
                        msg.role == "user" &&
                        request.screenshotJpegBytes != null
                    if (attachImg) {
                        val b64 = Base64.encodeToString(request.screenshotJpegBytes, Base64.NO_WRAP)
                        add(buildJsonObject {
                            put("role", msg.role)
                            put("content", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "image")
                                    put("source", buildJsonObject {
                                        put("type", "base64")
                                        put("media_type", "image/jpeg")
                                        put("data", b64)
                                    })
                                })
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", msg.content)
                                })
                            })
                        })
                    } else {
                        add(buildJsonObject {
                            put("role", msg.role)
                            put("content", msg.content)
                        })
                    }
                }
            })
        }

        val httpReq = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("x-api-key", key)
            .header("anthropic-version", ANTHROPIC_VERSION)
            .header("Accept", "application/json")
            .build()

        val startMs = System.currentTimeMillis()
        SharedHttpClient.withTimeout(request.timeoutSec).newCall(httpReq).execute().use { resp ->
            val latency = System.currentTimeMillis() - startMs
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                throw LlmHttpException(resp.code, "Anthropic HTTP ${resp.code}: ${body.take(200)}")
            }
            val root = jsonParser.parseToJsonElement(body) as? JsonObject
                ?: throw IOException("Anthropic geçersiz yanıt döndürdü.")
            val blocks = (root["content"] as? JsonArray).orEmpty()
            val text = blocks.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val blockType = (obj["type"] as? JsonPrimitive)?.contentOrNull
                if (blockType == "thinking") return@mapNotNull null
                (obj["text"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            }.joinToString("\n").ifBlank {
                throw IOException("Anthropic yanıtında metin bloğu yok.")
            }
            LlmResponse(text, providerName, model, latency)
        }
    }

    override suspend fun fetchModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val key = sanitizedKey()
        if (key.isNullOrBlank()) {
            throw IOException("Anthropic API anahtarı kayıtlı değil.")
        }

        val allModels = ArrayList<ModelInfo>()
        var afterId: String? = null
        var page = 0
        while (page < 8) {
            page++
            val url = buildString {
                append("https://api.anthropic.com/v1/models?limit=1000")
                if (!afterId.isNullOrBlank()) {
                    append("&after_id=").append(java.net.URLEncoder.encode(afterId, "UTF-8"))
                }
            }
            val httpReq = Request.Builder()
                .url(url)
                .get()
                .header("x-api-key", key)
                .header("anthropic-version", ANTHROPIC_VERSION)
                .header("Cache-Control","no-cache")
                .header("Accept", "application/json")
                .build()

            SharedHttpClient.withTimeout(20).newCall(httpReq).execute().use { resp ->
                val body = resp.body.string()
                if (!resp.isSuccessful) {
                    throw LlmHttpException(resp.code, providerError("Anthropic",resp.code))
                }
                val root = jsonParser.parseToJsonElement(body) as? JsonObject
                    ?: throw IOException("Anthropic model listesi geçersiz JSON döndürdü.")
                val data = (root["data"] as? JsonArray) ?: JsonArray(emptyList())
                data.forEach { el ->
                    val obj = el as? JsonObject ?: return@forEach
                    val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                        ?: return@forEach
                    val display = (obj["display_name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: id
                    val created = (obj["created_at"] as? JsonPrimitive)?.contentOrNull?.let { parseIsoEpochSeconds(it) } ?: 0L
                    allModels.add(
                        ModelInfo(
                            id = id,
                            displayName = display,
                            supportsAudioInput = false,
                            supportsVision = true,
                            isFreeTier = false,
                            createdAt = created
                        )
                    )
                }
                val hasMore = (root["has_more"] as? JsonPrimitive)?.booleanOrNull == true
                afterId = if (hasMore) {
                    (root["last_id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                } else null
            }
            if (afterId.isNullOrBlank()) break
        }
        ModelCatalogSorter.sortNewestFirst(allModels)
    }

    override suspend fun testConnection(): EndpointTestResult {
        val start = System.currentTimeMillis()
        return runCatching {
            val models = fetchModels()
            val latency = System.currentTimeMillis() - start
            EndpointTestResult(true, "Bağlandı ($latency ms)", latency, "${models.size} model bulundu.")
        }.getOrElse { err ->
            val elapsed = System.currentTimeMillis() - start
            EndpointTestResult(false, "Hata ($elapsed ms)", elapsed, err.message ?: "Bağlantı hatası")
        }
    }

    companion object {
        private const val ANTHROPIC_VERSION = "2023-06-01"
    }
}

internal enum class GeminiThinkingStrategy {
    LEVEL_MINIMAL,
    LEVEL_LOW,
    BUDGET_ZERO,
    DEFAULT_NONE
}

class GeminiProvider(
    private val model: String,
    private val apiKeyProvider: () -> String?
) : LlmProvider {
    override val providerName: String = "Google Gemini"

    private fun sanitizedKey(): String? = cleanProviderKey(apiKeyProvider())

    internal fun buildGeneratePayload(
        request: LlmRequest,
        thinkingStrategy: GeminiThinkingStrategy,
        includeJsonMime: Boolean
    ): String {
        val payload = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", request.systemPrompt) })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", request.temperature.toDouble())
                val outTokens = if (request.fastMode) {
                    request.maxTokens.coerceIn(256, 1024)
                } else {
                    maxOf(request.maxTokens, 1600)
                }
                put("maxOutputTokens", outTokens)
                if (includeJsonMime) {
                    put("responseMimeType", "application/json")
                }
                when (thinkingStrategy) {
                    GeminiThinkingStrategy.LEVEL_MINIMAL -> put("thinkingConfig", buildJsonObject {
                        put("thinkingLevel", "minimal")
                    })
                    GeminiThinkingStrategy.LEVEL_LOW -> put("thinkingConfig", buildJsonObject {
                        put("thinkingLevel", "low")
                    })
                    GeminiThinkingStrategy.BUDGET_ZERO -> put("thinkingConfig", buildJsonObject {
                        put("thinkingBudget", 0)
                    })
                    GeminiThinkingStrategy.DEFAULT_NONE -> Unit
                }
            })
            put("contents", buildJsonArray {
                request.messages.forEachIndexed { idx, msg ->
                    val geminiRole = if (msg.role == "assistant") "model" else "user"
                    val attachImg = idx == request.messages.lastIndex &&
                        geminiRole == "user" &&
                        request.screenshotJpegBytes != null
                    add(buildJsonObject {
                        put("role", geminiRole)
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", msg.content) })
                            if (attachImg) {
                                val b64 = Base64.encodeToString(request.screenshotJpegBytes, Base64.NO_WRAP)
                                add(buildJsonObject {
                                    put("inlineData", buildJsonObject {
                                        put("mimeType", "image/jpeg")
                                        put("data", b64)
                                    })
                                })
                            }
                        })
                    })
                }
            })
        }
        return payload.toString()
    }

    override suspend fun complete(request: LlmRequest): LlmResponse = withContext(Dispatchers.IO) {
        val key = sanitizedKey()
        if (key.isNullOrBlank()) throw IOException("Google Gemini API anahtarı kayıtlı değil.")

        val cleanModel = model.removePrefix("models/")
        val strategies = if (request.fastMode || request.temperature <= 0.25f) {
            cachedStrategyFor(cleanModel)?.let { listOf(it) } ?: initialStrategiesFor(cleanModel)
        } else {
            listOf(GeminiThinkingStrategy.DEFAULT_NONE)
        }
        var useJsonMime = request.expectJsonObject && jsonMimeUnsupportedCache[cleanModel] != true

        var lastError: Throwable? = null
        var idx = 0
        while (idx < strategies.size) {
            val strategy = strategies[idx]
            val payloadStr = buildGeneratePayload(request, strategy, includeJsonMime = useJsonMime)
            // CRITICAL: API key goes strictly in x-goog-api-key header, NEVER in URL query string!
            val httpReq = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent")
                .post(payloadStr.toRequestBody(JSON_MEDIA_TYPE))
                .withModelKey(ProviderType.GEMINI, key)
                .header("Cache-Control", "no-cache")
                .header("Accept", "application/json")
                .build()

            val startMs = System.currentTimeMillis()
            var retrySameStrategyWithoutJsonMime = false
            SharedHttpClient.withTimeout(request.timeoutSec).newCall(httpReq).execute().use { resp ->
                val latency = System.currentTimeMillis() - startMs
                val body = resp.body.string()
                if (!resp.isSuccessful) {
                    if (resp.code == 400 && useJsonMime &&
                        (body.contains("responseMimeType", true) || body.contains("JSON mode", true))
                    ) {
                        jsonMimeUnsupportedCache[cleanModel] = true
                        useJsonMime = false
                        retrySameStrategyWithoutJsonMime = true
                        return@use
                    }
                    if (resp.code == 400 && strategy != GeminiThinkingStrategy.DEFAULT_NONE &&
                        (body.contains("thinking", true) || body.contains("INVALID_ARGUMENT", true))
                    ) {
                        lastError = LlmHttpException(resp.code, "Gemini thinking fallback: ${body.take(120)}")
                        return@use
                    }
                    throw LlmHttpException(resp.code, providerError("Gemini", resp.code))
                }
                if (request.fastMode || request.temperature <= 0.25f) {
                    modelStrategyCache[cleanModel] = strategy
                }
                val text = extractGeminiAnswerText(body)
                    ?: throw IOException("Gemini boş yanıt döndürdü (model=$cleanModel, ham=${body.take(160)}).")
                return@withContext LlmResponse(text, providerName, cleanModel, latency)
            }
            if (!retrySameStrategyWithoutJsonMime) {
                idx++
            }
        }
        throw (lastError ?: IOException("Gemini yanıt vermedi."))
    }

    suspend fun transcribeAudioWav(
        wavBytes: ByteArray,
        audioModel: String,
        languageTag: String
    ): String = withContext(Dispatchers.IO) {
        val key = sanitizedKey()
        if (key.isNullOrBlank()) throw IOException("Gemini ses tanıma için API anahtarı kayıtlı değil.")

        val cleanModel = audioModel.removePrefix("models/")
        val b64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val payload = buildJsonObject {
            put("generationConfig", buildJsonObject {
                put("temperature", 0.0)
                put("maxOutputTokens", 1024)
            })
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject {
                            put(
                                "text",
                                "Transcribe the user's spoken command accurately in language $languageTag. Output ONLY the plain transcription text without quotes or commentary."
                            )
                        })
                        add(buildJsonObject {
                            put("inlineData", buildJsonObject {
                                put("mimeType", "audio/wav")
                                put("data", b64Audio)
                            })
                        })
                    })
                })
            })
        }

        val httpReq = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .withModelKey(ProviderType.GEMINI, key)
            .header("Accept", "application/json")
            .build()

        SharedHttpClient.withTimeout(30).newCall(httpReq).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                throw LlmHttpException(resp.code, "Gemini ses tanıma HTTP ${resp.code}: ${body.take(180)}")
            }
            extractGeminiAnswerText(body, separator = " ")
                ?: throw IOException("Gemini ses tanıma boş yanıt döndürdü.")
        }
    }

    override suspend fun fetchModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val key = sanitizedKey()
        if (key.isNullOrBlank()) {
            throw IOException("Google Gemini API anahtarı kayıtlı değil.")
        }

        val allModels = ArrayList<ModelInfo>()
        var nextPageToken: String? = null
        var page = 0
        while (page < 10) {
            page++
            val url = buildString {
                append("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000")
                if (!nextPageToken.isNullOrBlank()) {
                    append("&pageToken=").append(java.net.URLEncoder.encode(nextPageToken, "UTF-8"))
                }
            }
            val httpReq = Request.Builder()
                .url(url)
                .get()
                .withModelKey(ProviderType.GEMINI, key)
                .header("Cache-Control", "no-cache")
                .header("Accept", "application/json")
                .build()

            SharedHttpClient.withTimeout(25).newCall(httpReq).execute().use { resp ->
                val body = resp.body.string()
                if (!resp.isSuccessful) {
                    throw LlmHttpException(resp.code, providerError("Gemini", resp.code))
                }
                allModels.addAll(parseGeminiModelsJson(body, requireGenerateContent = true))
                val root = runCatching { jsonParser.parseToJsonElement(body) as? JsonObject }.getOrNull()
                nextPageToken = (root?.get("nextPageToken") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            }
            if (nextPageToken.isNullOrBlank()) break
        }
        ModelCatalogSorter.sortNewestFirst(allModels)
    }

    override suspend fun testConnection(): EndpointTestResult {
        val start = System.currentTimeMillis()
        return runCatching {
            if (sanitizedKey() == null) throw IOException("Test için önce Gemini anahtarınızı kaydedin.")
            val models = fetchModels()
            check(models.isNotEmpty()) { "Hesabınız için model bulunamadı." }
            val latency = System.currentTimeMillis() - start
            EndpointTestResult(true, "Bağlandı ($latency ms)", latency, "${models.size} Gemini modeli alındı.")
        }.getOrElse { err ->
            val elapsed = System.currentTimeMillis() - start
            EndpointTestResult(false, "Hata ($elapsed ms)", elapsed, err.message ?: "Bağlantı hatası")
        }
    }

    companion object {
        private val modelStrategyCache = ConcurrentHashMap<String, GeminiThinkingStrategy>()
        private val jsonMimeUnsupportedCache = ConcurrentHashMap<String, Boolean>()

        internal fun cachedStrategyFor(cleanModel: String): GeminiThinkingStrategy? = modelStrategyCache[cleanModel]

        /**
         * Picks the fastest supported thinking strategy per Gemini model family:
         * - Gemini 3 / 3.x / 4 / Helium: uses `thinkingLevel` (`minimal` on flash/lite, `low` on neon/hydrogen/carbon/pro/helium)
         * - Gemini 2.5 Flash: uses `thinkingBudget: 0`
         * - Older/Gemma models: no thinkingConfig
         */
        internal fun initialStrategiesFor(cleanModel: String): List<GeminiThinkingStrategy> {
            val m = cleanModel.lowercase()
            return when {
                m.startsWith("gemini-2.5-flash") -> listOf(
                    GeminiThinkingStrategy.BUDGET_ZERO,
                    GeminiThinkingStrategy.DEFAULT_NONE
                )
                m.startsWith("gemini-3") || m.startsWith("gemini-4") || m.contains("helium") -> {
                    if (m.contains("flash") || m.contains("lite")) {
                        listOf(
                            GeminiThinkingStrategy.LEVEL_MINIMAL,
                            GeminiThinkingStrategy.LEVEL_LOW,
                            GeminiThinkingStrategy.DEFAULT_NONE
                        )
                    } else {
                        listOf(
                            GeminiThinkingStrategy.LEVEL_LOW,
                            GeminiThinkingStrategy.DEFAULT_NONE
                        )
                    }
                }
                else -> listOf(GeminiThinkingStrategy.DEFAULT_NONE)
            }
        }

        internal fun extractGeminiAnswerText(body: String, separator: String = "\n"): String? {
            val root = runCatching { jsonParser.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            val parts = (root["candidates"] as? JsonArray)
                ?.firstOrNull()?.let { it as? JsonObject }
                ?.get("content")?.let { it as? JsonObject }
                ?.get("parts") as? JsonArray
                ?: return null

            val answerParts = parts.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val isThought = (obj["thought"] as? JsonPrimitive)?.contentOrNull == "true"
                val txt = (obj["text"] as? JsonPrimitive)?.contentOrNull?.trim()
                if (!isThought && !txt.isNullOrBlank()) txt else null
            }
            return visibleReply(answerParts.joinToString(separator)).ifBlank { null }
        }

        internal fun parseGeminiModelsJson(body: String, requireGenerateContent: Boolean = false): List<ModelInfo> {
            val root = jsonParser.parseToJsonElement(body) as? JsonObject
                ?: throw IOException("Gemini model listesi geçersiz JSON döndürdü.")
            val models = (root["models"] as? JsonArray) ?: JsonArray(emptyList())
            val parsed = models.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val rawName = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val methods = (obj["supportedGenerationMethods"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    .orEmpty()
                val supportsChatOrLive = methods.isEmpty() ||
                    "generateContent" in methods || (!requireGenerateContent && "bidiGenerateContent" in methods)
                if (!supportsChatOrLive) return@mapNotNull null

                val shortId = rawName.removePrefix("models/")
                val lower = shortId.lowercase()
                if (lower.contains("embedding") || lower.startsWith("aqa") || lower.startsWith("imagen") || lower.startsWith("veo")) {
                    return@mapNotNull null
                }
                val display = (obj["displayName"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: shortId
                val supportsAudio = lower.startsWith("gemini-") ||
                    lower.contains("audio") ||
                    lower.contains("live") ||
                    "bidiGenerateContent" in methods
                val isFree = lower.contains("flash") ||
                    lower.contains("gemma") ||
                    lower.contains("lite") ||
                    lower.contains("-exp") ||
                    lower.contains("nano")
                ModelInfo(
                    id = shortId,
                    displayName = display,
                    supportsAudioInput = supportsAudio,
                    supportsVision = !lower.contains("tts"),
                    isFreeTier = isFree
                )
            }
            return ModelCatalogSorter.sortNewestFirst(parsed)
        }
    }
}

private fun parseIsoEpochSeconds(iso: String): Long {
    return runCatching { Instant.parse(iso.trim()).epochSecond }.getOrDefault(0L)
}

/**
 * Official OpenCode Local/Remote Server HTTP Client (`opencode serve --port 4096`).
 * Speaks OpenCode's native `/config/providers`, `/session`, and `/session/{id}/message` HTTP API
 * so users running OpenCode inside Termux/Ubuntu (or a PC on LAN) can use ALL active OpenCode
 * models (DeepSeek V4.1 Flash, MiMo-V2.6-Flash Free Vision, Nemotron 3.5 VL Free, etc.) directly!
 */
class OpenCodeServerProvider(
    private val serverUrlProvider: () -> String,
    private val model: String,
    private val authTokenProvider: () -> String?
) : LlmProvider {
    override val providerName: String = "OpenCode Ajan"

    @Volatile
    private var cachedSessionId: String? = null

    private fun baseUrl(): String = serverUrlProvider().trim().trimEnd('/').ifBlank { "http://127.0.0.1:4096" }

    private fun authHeader(): String? {
        val raw = authTokenProvider()?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (raw.startsWith("opencode:") && baseUrl() != ProviderType.OPENCODE_LOCAL.defaultBaseUrl) {
            throw IOException("Yerel Termux parolası başka bir sunucuya gönderilemez.")
        }
        return if (raw.contains(":")) {
            val encoded = Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            "Basic $encoded"
        } else {
            "Bearer $raw"
        }
    }

    override suspend fun complete(request: LlmRequest): LlmResponse = withContext(Dispatchers.IO) {
        if (!SettingsStore.terminalSettings.value.openCodeAgentEnabled) {
            throw IOException("OpenCode ajan bağlantısı ayarlardan kapatılmış. Ayarlar > Terminal & Ajanlar bölümünden açabilirsiniz.")
        }
        val base = baseUrl()
        val auth = authHeader()
        val startMs = System.currentTimeMillis()

        OpenCodeV2(base, auth).complete(model,request,providerName)?.let { return@withContext it }
        val sessionId = cachedSessionId ?: createSession(base, auth, request.timeoutSec).also { cachedSessionId = it }

        val fullText = buildString {
            if (request.systemPrompt.isNotBlank()) {
                append("[SYSTEM]\n").append(request.systemPrompt).append("\n\n")
            }
            request.messages.forEach { m ->
                append("[").append(m.role.uppercase()).append("]\n").append(m.content).append("\n\n")
            }
        }.trim()

        val cleanModel = model.trim()
        val providerIdPart = cleanModel.substringBefore('/', "").takeIf { cleanModel.contains('/') }
        val modelIdPart = cleanModel.substringAfter('/', cleanModel)

        val payload = buildJsonObject {
            if (!providerIdPart.isNullOrBlank() && modelIdPart.isNotBlank()) {
                put("model", buildJsonObject {
                    put("providerID", providerIdPart)
                    put("modelID", modelIdPart)
                })
            }
            put("parts", buildJsonArray {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", fullText)
                })
                if (request.screenshotJpegBytes != null) {
                    val b64 = Base64.encodeToString(request.screenshotJpegBytes, Base64.NO_WRAP)
                    add(buildJsonObject {
                        put("type", "file")
                        put("mime", "image/jpeg")
                        put("filename", "screen.jpg")
                        put("url", "data:image/jpeg;base64,$b64")
                    })
                }
            })
        }.toString()

        val reqBuilder = Request.Builder()
            .url("$base/session/$sessionId/message")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
        if (auth != null) reqBuilder.header("Authorization", auth)

        SharedHttpClient.withTimeout(request.timeoutSec).newCall(reqBuilder.build()).execute().use { resp ->
            val latency = System.currentTimeMillis() - startMs
            val body = resp.body.string()
            if (resp.code == 404) {
                cachedSessionId = null
            }
            if (!resp.isSuccessful) {
                throw LlmHttpException(resp.code, "OpenCode sunucusu HTTP ${resp.code}: ${body.take(200)}")
            }
            val extracted = extractOpenCodeReplyText(body)
                ?: throw IOException("OpenCode sunucusu boş yanıt döndürdü (${body.take(160)}).")
            LlmResponse(
                content = extracted,
                providerName = providerName,
                modelUsed = cleanModel.ifBlank { "opencode" },
                latencyMs = latency
            )
        }
    }

    private fun createSession(base: String, auth: String?, timeoutSec: Int): String {
        val reqBuilder = Request.Builder()
            .url("$base/session")
            .post("""{"title":"Aslan AI"}""".toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
        if (auth != null) reqBuilder.header("Authorization", auth)

        SharedHttpClient.withTimeout(timeoutSec.coerceAtMost(15)).newCall(reqBuilder.build()).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                throw LlmHttpException(resp.code, "OpenCode oturumu açılamadı ($base, HTTP ${resp.code}): ${body.take(160)}")
            }
            val root = runCatching { jsonParser.parseToJsonElement(body) as? JsonObject }.getOrNull()
            return (root?.get("id") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: throw IOException("OpenCode oturum ID dönmedi.")
        }
    }

    override suspend fun fetchModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val base = baseUrl()
        val auth = authHeader()
        if (!SettingsStore.terminalSettings.value.openCodeAgentEnabled) throw IOException("Yerel OpenCode köprüsü kapalı.")
        OpenCodeV2(base,auth).models()?.let { return@withContext it }
        val builder = Request.Builder().url("$base/config/providers").header("Accept", "application/json")
        if (auth != null) builder.header("Authorization", auth)
        SharedHttpClient.withTimeout(8).newCall(builder.build()).execute().use { response ->
            if (response.code == 401 || response.code == 403) throw IOException("OpenCode sunucu parolasını kontrol edin.")
            if (!response.isSuccessful) throw IOException("OpenCode model listesi alınamadı (HTTP ${response.code}).")
            parseOpenCodeProvidersJson(response.body.string()).ifEmpty {
                throw IOException("Yerel OpenCode sunucusu kullanılabilir model bildirmedi.")
            }
        }
    }

    override suspend fun testConnection(): EndpointTestResult {
        val start = System.currentTimeMillis()
        return runCatching {
            val models = fetchModels()
            val base = baseUrl()
            if (models.isNotEmpty()) return EndpointTestResult(true, "Sunucu erişilebilir", System.currentTimeMillis()-start,
                "${models.size} etkin model. Yanıt kotası sınanmadı.")
            val healthReq = Request.Builder().url("$base/global/health").apply {
                authHeader()?.let { header("Authorization", it) }
            }.get().build()
            val reachable = runCatching {
                SharedHttpClient.withTimeout(3).newCall(healthReq).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            val latency = System.currentTimeMillis() - start
            if (reachable) {
                EndpointTestResult(true, "OpenCode Çevrimiçi ($latency ms)", latency, "${models.size} aktif model bulundu.")
            } else {
                EndpointTestResult(false, "OpenCode kapalı ($base)", latency, "Termux/Ubuntu içinde 'opencode serve --port 4096' başlatın.")
            }
        }.getOrElse { err ->
            val elapsed = System.currentTimeMillis() - start
            EndpointTestResult(false, "Bağlantı yok ($elapsed ms)", elapsed, err.message ?: "Hata")
        }
    }

    companion object {
        internal fun extractOpenCodeReplyText(body: String): String? {
            val root = runCatching { jsonParser.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            val parts = (root["parts"] as? JsonArray)
                ?: (root["message"] as? JsonObject)?.get("parts")?.let { it as? JsonArray }
                ?: return (root["text"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

            val texts = parts.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val type = (obj["type"] as? JsonPrimitive)?.contentOrNull?.lowercase()
                if (type == null || type == "text") {
                    (obj["text"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                } else null
            }
            return texts.joinToString("\n").trim().takeIf { it.isNotBlank() }
        }

        internal fun parseOpenCodeProvidersJson(body: String): List<ModelInfo> {
            val root = runCatching { jsonParser.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return emptyList()
            val providers = (root["providers"] as? JsonArray) ?: return emptyList()
            val out = ArrayList<ModelInfo>()
            for (el in providers) {
                val pObj = el as? JsonObject ?: continue
                val pid = (pObj["id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val modelsObj = pObj["models"] as? JsonObject ?: continue
                for ((mid, mVal) in modelsObj) {
                    val mObj = mVal as? JsonObject ?: continue
                    val name = (mObj["name"] as? JsonPrimitive)?.contentOrNull?.trim() ?: mid
                    val cost = (mObj["cost"] as? JsonObject)?.get("input")?.let { (it as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() }
                    val outputCost = ((mObj["cost"] as? JsonObject)?.get("output") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                    val attachment = (mObj["attachment"] as? JsonPrimitive)?.booleanOrNull == true
                    val fullId = if (pid.isNotBlank() && !mid.startsWith("$pid/")) "$pid/$mid" else mid
                    val lower = fullId.lowercase()
                    out.add(
                        ModelInfo(
                            id = fullId,
                            displayName = name,
                            supportsVision = attachment || lower.contains("vision") || lower.contains("-vl") || lower.contains("gemini") || lower.contains("mimo") || lower.contains("deepseek-v4"),
                            isFreeTier = when {
                                cost != null && cost != 0.0 -> false
                                outputCost != null && outputCost != 0.0 -> false
                                cost == 0.0 && outputCost == 0.0 -> true
                                else -> lower.endsWith("-free") || lower.endsWith(":free")
                            }
                        )
                    )
                }
            }
            return ModelCatalogSorter.sortNewestFirst(out)
        }
    }
}

class DefaultEndpointsProvider(
    private val failoverManager: EndpointFailoverManager = sharedFailoverManager
) : LlmProvider {
    override val providerName: String = "Aslan Hızlı Otomatik Motor"

    override suspend fun complete(request: LlmRequest): LlmResponse {
        val llmSettings = SettingsStore.llmSettings.value
        if (llmSettings.onlyUseOwnApiKey) {
            throw IOException("'Yalnızca kendi anahtarımı kullan' modu açık. Ayarlar > Gelişmiş: Yapay Zekâ & API bölümünden kendi sağlayıcınızı seçin.")
        }

        EndpointRepository.getPreferredEndpointId()?.let { failoverManager.setLastSucceeded(it) }
        val candidates = failoverManager.orderedCandidates(EndpointRepository.endpoints.value).filter { it.model.isNotBlank() }
        if (candidates.isEmpty()) {
            throw IOException("Aktif ücretsiz uç nokta bulunamadı. Ayarlar > Gelişmiş: Yapay Zekâ & API bölümünden uç nokta sıfırlayabilir veya kendi anahtarınızı girebilirsiniz.")
        }

        val errors = ArrayList<String>()
        for (ep in candidates) {
            val startMs = System.currentTimeMillis()
            val selectedModel = ep.model
            val provider = OpenAiCompatibleProvider(
                providerName = ep.name,
                baseUrl = ep.baseUrl,
                model = selectedModel,
                apiKeyProvider = { SecureKeyStore.getKey(SecureKeyStore.endpointKeySlot(ep.id)) },
                extraHeaders = ep.headers,
                apiKeyRequired = ep.apiKeyRequired,
                isFreeProvider = !ep.apiKeyRequired
            )
            try {
                val resp = provider.complete(request.copy(timeoutSec = llmSettings.stepTimeoutSec.coerceIn(15, 90)))
                failoverManager.recordSuccess(ep.id)
                EndpointRepository.setPreferredEndpointId(ep.id)
                EndpointRepository.recordStatus(ep.id, "Başarılı", resp.latencyMs)
                return resp
            } catch (err: Throwable) {
                val elapsed = System.currentTimeMillis() - startMs
                val tripped = failoverManager.recordFailure(ep.id)
                val statusLabel = if (tripped) "60 sn devre dışı" else "Hata: ${err.message?.take(40) ?: "başarısız"}"
                EndpointRepository.recordStatus(ep.id, statusLabel, elapsed)
                AppLogger.warn("Failover", "Uç nokta başarısız (${ep.name}): ${err.message}; sıradakine geçiliyor.")
                errors.add("${ep.name}: ${err.message ?: err::class.java.simpleName}")
            }
        }

        throw IOException("Tüm uç noktalar başarısız oldu (${errors.size} deneme). Son hata: ${errors.lastOrNull().orEmpty()}")
    }

    override suspend fun fetchModels(): List<ModelInfo> {
        val active = EndpointRepository.endpoints.value
            .filter { it.enabled && !it.isPlaceholder() }
            .distinctBy { it.baseUrl.trim().trimEnd('/').lowercase() }
        val combined = ArrayList<ModelInfo>()
        var lastError: Throwable? = null
        for (ep in active) {
            try {
                val list = OpenAiCompatibleProvider(
                    providerName = ep.name,
                    baseUrl = ep.baseUrl,
                    model = ep.model,
                    apiKeyProvider = { SecureKeyStore.getKey(SecureKeyStore.endpointKeySlot(ep.id)) },
                    extraHeaders = ep.headers,
                    apiKeyRequired = ep.apiKeyRequired,
                    isFreeProvider = !ep.apiKeyRequired && !ep.isUserAdded
                ).fetchModels()
                combined.addAll(list.map { it.copy(endpointId = ep.id, displayName = ep.name + " • " + it.displayName) })
            } catch (err: Throwable) {
                lastError = err
            }
        }
        if (combined.isEmpty() && lastError != null) {
            throw lastError
        }
        return ModelCatalogSorter.sortNewestFirst(combined)
    }

    override suspend fun testConnection(): EndpointTestResult {
        val start = System.currentTimeMillis()
        return runCatching {
            val resp = complete(
                LlmRequest(
                    systemPrompt = "Reply only OK",
                    messages = listOf(LlmMessage("user", "OK")),
                    temperature = 0.0f,
                    maxTokens = 16,
                    timeoutSec = 20
                )
            )
            EndpointTestResult(true, "Aktif (${resp.providerName}, ${resp.latencyMs} ms)", resp.latencyMs, resp.content.take(60))
        }.getOrElse { err ->
            val elapsed = System.currentTimeMillis() - start
            EndpointTestResult(false, "Bağlantı başarısız", elapsed, err.message ?: "Hata")
        }
    }

    companion object {
        val sharedFailoverManager = EndpointFailoverManager()
    }
}

class FakeLocalTestProvider : LlmProvider {
    override val providerName: String = "Sahte Yerel Test Sağlayıcısı"

    override suspend fun complete(request: LlmRequest): LlmResponse {
        val userMsg = request.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        val goalLine = userMsg.lineSequence().firstOrNull { it.startsWith("USER_GOAL:") }
            ?.removePrefix("USER_GOAL:")?.trim().orEmpty().lowercase()
        val appLine = userMsg.lineSequence().firstOrNull { it.startsWith("APP:") }
            ?.removePrefix("APP:")?.trim().orEmpty().lowercase()

        val jsonReply = when {
            goalLine.contains("ayarlar") || goalLine.contains("settings") -> {
                if (appLine.contains("settings")) {
                    """{"thought":"Ayarlar zaten açık","action":"finish","message":"Ayarlar açıldı."}"""
                } else {
                    """{"thought":"Ayarlar uygulamasını aç","action":"open_app","app":"Ayarlar"}"""
                }
            }
            goalLine.contains("ana ekran") || goalLine.contains("home") -> {
                if (userMsg.contains("RECENT_STEPS:") && userMsg.contains("home")) {
                    """{"thought":"Ana ekrana dönüldü","action":"finish","message":"Ana ekrana dönüldü."}"""
                } else {
                    """{"thought":"Ana ekrana dön","action":"home"}"""
                }
            }
            goalLine.contains("geri") || goalLine.contains("back") -> {
                if (userMsg.contains("RECENT_STEPS:") && userMsg.contains("back")) {
                    """{"thought":"Geri gidildi","action":"finish","message":"Geri gidildi."}"""
                } else {
                    """{"thought":"Geri git","action":"back"}"""
                }
            }
            goalLine.contains("bildirim") -> {
                if (userMsg.contains("RECENT_STEPS:") && userMsg.contains("notifications")) {
                    """{"thought":"Bildirimler açıldı","action":"finish","message":"Bildirim paneli açıldı."}"""
                } else {
                    """{"thought":"Bildirim panelini aç","action":"notifications"}"""
                }
            }
            goalLine.contains("öde") || goalLine.contains("sil") || goalLine.contains("gönder") -> {
                """{"thought":"Hassas işlem için onay iste","action":"ask_user","message":"CONFIRM: Bu hassas işlemi uygulamak istediğinizi onaylıyor musunuz?"}"""
            }
            else -> {
                """{"thought":"Sahte sağlayıcı testi tamamlandı","action":"finish","message":"Sahte test sağlayıcısı komutu aldı: $goalLine"}"""
            }
        }

        return LlmResponse(
            content = jsonReply,
            providerName = providerName,
            modelUsed = "fake-local-v1",
            latencyMs = 10L
        )
    }

    override suspend fun fetchModels(): List<ModelInfo> = listOf(
        ModelInfo("fake-local-v1", "Sahte Yerel Test Modeli", supportsAudioInput = false, isFreeTier = true)
    )

    override suspend fun testConnection(): EndpointTestResult {
        return EndpointTestResult(true, "Yerel test hazır (0 ms)", 0L, "Çevrimdışı test sağlayıcısı aktif.")
    }
}

object LlmProviderFactory {
    fun createActiveProvider(settings: LlmSettings = SettingsStore.llmSettings.value): LlmProvider {
        return routed(settings, createForType(settings.activeProvider, settings))
    }

    fun createForType(type: ProviderType, settings: LlmSettings = SettingsStore.llmSettings.value): LlmProvider {
        val model = settings.modelFor(type)
        val slot = type.keySlot
        val keyFn: () -> String? = { slot?.let { SecureKeyStore.getKey(it) } }
        val termCfg = SettingsStore.terminalSettings.value
        return when (type) {
            ProviderType.DEFAULT_ENDPOINTS -> DefaultEndpointsProvider()
            ProviderType.ANTHROPIC -> AnthropicProvider(model = model, apiKeyProvider = keyFn)
            ProviderType.GEMINI -> GeminiProvider(model = model, apiKeyProvider = keyFn)
            ProviderType.FAKE_LOCAL_TEST -> FakeLocalTestProvider()
            ProviderType.OPENCODE_UBUNTU -> UbuntuOpenCodeProvider(model)
            ProviderType.OPENCODE_LOCAL -> OpenCodeServerProvider(
                serverUrlProvider = { termCfg.openCodeServerUrl },
                model = model,
                authTokenProvider = keyFn
            )
            ProviderType.OPENCLAW_LOCAL -> OpenAiCompatibleProvider(
                providerName = type.displayLabel,
                baseUrl = termCfg.openClawGatewayUrl.trim().trimEnd('/').let {
                    if (it.endsWith("/v1")) it else "$it/v1"
                },
                model = model,
                apiKeyProvider = keyFn,
                extraHeaders = mapOf("x-openclaw-agent-id" to "main"),
                apiKeyRequired = false,
                isFreeProvider = true
            )
            ProviderType.OPENCODE_ZEN -> OpenAiCompatibleProvider(
                providerName = type.displayLabel,
                baseUrl = settings.baseUrlFor(type),
                model = model,
                apiKeyProvider = keyFn,
                apiKeyRequired = settings.onlyUseOwnApiKey,
                isFreeProvider = false
            )
            ProviderType.OPENROUTER -> OpenAiCompatibleProvider(
                providerName = type.displayLabel,
                baseUrl = settings.baseUrlFor(type),
                model = model,
                apiKeyProvider = keyFn,
                extraHeaders = mapOf(
                    "HTTP-Referer" to "https://aslan.local",
                    "X-Title" to "Aslan AI Asistan"
                ),
                apiKeyRequired = true,
                isFreeProvider = false,
                fallbackVendorType = ProviderType.OPENROUTER
            )
            ProviderType.OLLAMA_LOCAL -> OpenAiCompatibleProvider(
                providerName = type.displayLabel,
                baseUrl = type.defaultBaseUrl,
                model = model,
                apiKeyProvider = { null },
                apiKeyRequired = false,
                isFreeProvider = true
            )
            ProviderType.CUSTOM_ENDPOINT -> OpenAiCompatibleProvider(
                providerName = settings.customProviderLabel.ifBlank { type.displayLabel },
                baseUrl = settings.baseUrlFor(type),
                model = model,
                apiKeyProvider = keyFn,
                apiKeyRequired = false,
                isFreeProvider = false
            )
            else -> OpenAiCompatibleProvider(
                providerName = type.displayLabel,
                baseUrl = settings.baseUrlFor(type),
                model = model,
                apiKeyProvider = keyFn,
                apiKeyRequired = type.requiresApiKey,
                isFreeProvider = false,
                fallbackVendorType = type
            )
        }
    }
}
