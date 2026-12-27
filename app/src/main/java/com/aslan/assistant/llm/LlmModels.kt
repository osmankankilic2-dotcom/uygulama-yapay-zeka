package com.aslan.assistant.llm

import kotlinx.serialization.Serializable

@Serializable
enum class ProviderType(
    val displayLabel: String,
    val shortLabel: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val requiresApiKey: Boolean,
    val isOpenAiCompatible: Boolean,
    val supportsFreeCatalog: Boolean = false,
    val openRouterVendorPrefix: String? = null
) {
    DEFAULT_ENDPOINTS(
        displayLabel = "Ücretsiz Uç Nokta Havuzu (Anahtarsız)",
        shortLabel = "Ücretsiz Havuz",
        defaultBaseUrl = "",
        defaultModel = "free-ai",
        requiresApiKey = false,
        isOpenAiCompatible = true,
        supportsFreeCatalog = true
    ),
    GEMINI(
        displayLabel = "Google Gemini",
        shortLabel = "Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "gemini-3.8-flash",
        requiresApiKey = true,
        isOpenAiCompatible = false,
        supportsFreeCatalog = true,
        openRouterVendorPrefix = "google/"
    ),
    OPENAI(
        displayLabel = "OpenAI",
        shortLabel = "OpenAI",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4.1-mini",
        requiresApiKey = true,
        isOpenAiCompatible = true,
        openRouterVendorPrefix = "openai/"
    ),
    ANTHROPIC(
        displayLabel = "Anthropic (Claude)",
        shortLabel = "Anthropic",
        defaultBaseUrl = "https://api.anthropic.com/v1",
        defaultModel = "claude-sonnet-4-6",
        requiresApiKey = true,
        isOpenAiCompatible = false,
        openRouterVendorPrefix = "anthropic/"
    ),
    GROQ(
        displayLabel = "Groq (Ultra Hızlı)",
        shortLabel = "Groq",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        defaultModel = "llama-3.3-70b-versatile",
        requiresApiKey = true,
        isOpenAiCompatible = true,
        supportsFreeCatalog = true,
        openRouterVendorPrefix = "meta-llama/"
    ),
    OPENROUTER(
        displayLabel = "OpenRouter (Çoklu + :free Modeller)",
        shortLabel = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "openrouter/free",
        requiresApiKey = true,
        isOpenAiCompatible = true,
        supportsFreeCatalog = true
    ),
    XAI(
        displayLabel = "xAI (Grok)",
        shortLabel = "xAI Grok",
        defaultBaseUrl = "https://api.x.ai/v1",
        defaultModel = "grok-4-fast",
        requiresApiKey = true,
        isOpenAiCompatible = true,
        openRouterVendorPrefix = "x-ai/"
    ),
    MISTRAL(
        displayLabel = "Mistral AI",
        shortLabel = "Mistral",
        defaultBaseUrl = "https://api.mistral.ai/v1",
        defaultModel = "mistral-small-latest",
        requiresApiKey = true,
        isOpenAiCompatible = true,
        openRouterVendorPrefix = "mistralai/"
    ),
    DEEPSEEK(
        displayLabel = "DeepSeek",
        shortLabel = "DeepSeek",
        defaultBaseUrl = "https://api.deepseek.com/v1",
        defaultModel = "deepseek-chat",
        requiresApiKey = true,
        isOpenAiCompatible = true,
        openRouterVendorPrefix = "deepseek/"
    ),
    CEREBRAS(
        displayLabel = "Cerebras (Ultra Hızlı)",
        shortLabel = "Cerebras",
        defaultBaseUrl = "https://api.cerebras.ai/v1",
        defaultModel = "llama-3.3-70b",
        requiresApiKey = true,
        isOpenAiCompatible = true,
        supportsFreeCatalog = true,
        openRouterVendorPrefix = "meta-llama/"
    ),
    TOGETHER(
        displayLabel = "Together AI",
        shortLabel = "Together",
        defaultBaseUrl = "https://api.together.xyz/v1",
        defaultModel = "meta-llama/Llama-3.3-70B-Instruct-Turbo",
        requiresApiKey = true,
        isOpenAiCompatible = true,
        openRouterVendorPrefix = "meta-llama/"
    ),
    NVIDIA_NIM(
        displayLabel = "NVIDIA NIM",
        shortLabel = "NVIDIA",
        defaultBaseUrl = "https://integrate.api.nvidia.com/v1",
        defaultModel = "meta/llama-3.3-70b-instruct",
        requiresApiKey = true,
        isOpenAiCompatible = true,
        supportsFreeCatalog = true,
        openRouterVendorPrefix = "nvidia/"
    ),
    OPENCODE_ZEN(
        displayLabel = "OpenCode Zen (DeepSeek, Vision & Ücretsiz)",
        shortLabel = "OpenCode Zen",
        defaultBaseUrl = "https://opencode.ai/inference/openai/v1",
        defaultModel = "big-pickle",
        requiresApiKey = false,
        isOpenAiCompatible = true,
        supportsFreeCatalog = true
    ),
    OPENCODE_UBUNTU(
        displayLabel = "OpenCode • Yerleşik Ubuntu (ARM64)",
        shortLabel = "OpenCode Ubuntu",
        defaultBaseUrl = "",
        defaultModel = "opencode/big-pickle",
        requiresApiKey = false,
        isOpenAiCompatible = false,
        supportsFreeCatalog = true
    ),
    OPENCODE_LOCAL(
        displayLabel = "OpenCode • Harici sunucu / Termux",
        shortLabel = "OpenCode sunucusu",
        defaultBaseUrl = "http://127.0.0.1:4096",
        defaultModel = "opencode/mimo-v2.6-flash-free",
        requiresApiKey = false,
        isOpenAiCompatible = false,
        supportsFreeCatalog = true
    ),
    OPENCLAW_LOCAL(
        displayLabel = "OpenClaw Yerel Ajan (Terminal :18789)",
        shortLabel = "OpenClaw Ajan",
        defaultBaseUrl = "http://127.0.0.1:18789/v1",
        defaultModel = "openclaw/default",
        requiresApiKey = false,
        isOpenAiCompatible = true,
        supportsFreeCatalog = true
    ),
    LLM7("LLM7", "LLM7", "https://api.llm7.io/v1", "gemma4:31b",
        requiresApiKey = false, isOpenAiCompatible = true, supportsFreeCatalog = true),
    OVH("OVHcloud", "OVHcloud", "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1", "Qwen3.5-9B",
        requiresApiKey = false, isOpenAiCompatible = true, supportsFreeCatalog = true),
    KILO("Kilo Code", "Kilo Code", "https://api.kilo.ai/api/gateway", "kilo-auto/free",
        requiresApiKey = false, isOpenAiCompatible = true, supportsFreeCatalog = true),
    APISFREE("APIsFreeLLM", "APIsFreeLLM", "https://api.apisfreellm.com/v1", "free-ai",
        requiresApiKey = false, isOpenAiCompatible = true, supportsFreeCatalog = true),
    OLLAMA_LOCAL(
        displayLabel = "Ollama • Qwen3.5 Abliterated 35B (yerel)",
        shortLabel = "Ollama 35B",
        defaultBaseUrl = "http://127.0.0.1:11434/v1",
        defaultModel = "huihui_ai/qwen3.5-abliterated:35b",
        requiresApiKey = false,
        isOpenAiCompatible = true
    ),
    CUSTOM_ENDPOINT(
        displayLabel = "Özel Sağlayıcı / Tek Uç Nokta",
        shortLabel = "Özel URL",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4.1-mini",
        requiresApiKey = false,
        isOpenAiCompatible = true
    ),
    FAKE_LOCAL_TEST(
        displayLabel = "Sahte Yerel Test (Çevrimdışı)",
        shortLabel = "Yerel Test",
        defaultBaseUrl = "",
        defaultModel = "fake-local-v1",
        requiresApiKey = false,
        isOpenAiCompatible = false,
        supportsFreeCatalog = true
    );

    val keySlot: String?
        get() = when (this) {
            DEFAULT_ENDPOINTS, FAKE_LOCAL_TEST, OPENCODE_UBUNTU, OLLAMA_LOCAL, APISFREE, KILO, OVH, LLM7 -> null
            else -> "api_key_provider_${name.lowercase()}"
        }
}

@Serializable
data class EndpointConfig(
    val id: String,
    val name: String,
    val baseUrl: String,
    val model: String,
    val apiFormat: String = "openai",
    val apiKeyRequired: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val priority: Int = 1,
    val isUserAdded: Boolean = false,
    val lastStatus: String = "Test edilmedi",
    val lastLatencyMs: Long? = null
) {
    fun isPlaceholder(): Boolean {
        val trimmed = baseUrl.trim()
        return trimmed.isBlank() ||
            trimmed.contains("<BURAYA ADRES>", ignoreCase = true) ||
            trimmed.contains("<DOGRULANMADI>", ignoreCase = true) ||
            (!trimmed.startsWith("http://") && !trimmed.startsWith("https://"))
    }
}

@Serializable
data class ModelInfo(
    val id: String,
    val displayName: String = id,
    val supportsAudioInput: Boolean = false,
    val supportsVision: Boolean = false,
    val isFreeTier: Boolean = false,
    val createdAt: Long = 0L,
    val endpointId: String? = null,
    val isPreviewCatalog: Boolean = false
)

@Serializable
data class LlmSettings(
    val activeProvider: ProviderType = ProviderType.DEFAULT_ENDPOINTS,
    val autoRoute: Boolean = false,
    val backupOrder: List<ProviderType> = emptyList(),
    val useJobModels: Boolean = true,
    val ovhWhisperModel: String = "whisper-large-v3",
    val jobModels: Map<String, JobModel> = emptyMap(),
    val customBaseUrl: String = "https://api.openai.com/v1",
    val customProviderLabel: String = "Özel Sağlayıcı",
    val selectedModels: Map<String, String> = emptyMap(),
    val geminiAudioModel: String = "gemini-3.8-flash",
    val whisperAudioModel: String = "whisper-large-v3-turbo",
    val systemPrompt: String = DefaultSystemPrompt.VERBATIM_PROMPT,
    val temperature: Float = 0.2f,
    val maxSteps: Int = 25,
    val stepTimeoutSec: Int = 45,
    val onlyUseOwnApiKey: Boolean = false,
    val fastLocalPathEnabled: Boolean = true,
    val allowCrossAppNavigation: Boolean = true,
    val returnToPreviousAppAfterTask: Boolean = false,
    val autoWebResearchEnabled: Boolean = true,
    val userDisplayName: String = "",
    val screenLanguage: String = "tr-TR",
    val speechLanguage: String = "tr-TR"
) {
    fun modelFor(provider: ProviderType): String {
        return selectedModels[provider.name]?.takeIf { it.isNotBlank() } ?: provider.defaultModel
    }

    fun baseUrlFor(provider: ProviderType): String {
        return if (provider == ProviderType.CUSTOM_ENDPOINT) {
            customBaseUrl.trim()
        } else {
            provider.defaultBaseUrl
        }
    }
}

data class LlmMessage(
    val role: String,
    val content: String
)

data class LlmRequest(
    val systemPrompt: String,
    val messages: List<LlmMessage>,
    val temperature: Float = 0.2f,
    val maxTokens: Int = 1024,
    val timeoutSec: Int = 45,
    val screenshotJpegBytes: ByteArray? = null,
    val fastMode: Boolean = false,
    val expectJsonObject: Boolean = false
)

data class LlmResponse(
    val content: String,
    val providerName: String,
    val modelUsed: String,
    val latencyMs: Long
)

data class EndpointTestResult(
    val success: Boolean,
    val statusText: String,
    val latencyMs: Long,
    val detail: String
)

interface LlmProvider {
    val providerName: String
    suspend fun complete(request: LlmRequest): LlmResponse
    suspend fun fetchModels(): List<ModelInfo>
    suspend fun testConnection(): EndpointTestResult
}
