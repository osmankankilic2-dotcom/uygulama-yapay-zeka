package com.aslan.assistant.llm

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun cleanProviderKey(value: String?): String? {
    val key = value?.trim()?.trim('"', '\'')?.trim() ?: return null
    return key.replace(Regex("(?i)^(authorization|x-goog-api-key|x-api-key)\\s*:\\s*"), "")
        .replace(Regex("(?i)^bearer\\s+"), "").trim().trim('"', '\'').trim()
        .takeIf { it.isNotEmpty() && it.all { c -> c.code in 33..126 } }
}

internal fun catalogAddress(base: String, key: String?): String {
    val normalized = normalizeModelBase(base)
    return if (normalized == ProviderType.OPENROUTER.defaultBaseUrl && !key.isNullOrBlank())
        "$normalized/models/user" else "$normalized/models"
}

internal fun providerError(provider: String, code: Int): String = when (code) {
    401, 403 -> "$provider anahtarı veya erişim izni kabul edilmedi (HTTP $code). Anahtarı, bölgeyi ve proje izinlerini kontrol edin."
    429 -> "$provider kotası doldu (HTTP 429). Daha sonra tekrar deneyin."
    404 -> "$provider modeli veya adresi bulunamadı (HTTP 404). Canlı model listesini yenileyin."
    else -> "$provider isteği başarısız (HTTP $code)."
}

internal fun okhttp3.Request.Builder.withModelKey(type: ProviderType, raw: String): okhttp3.Request.Builder {
    val key = requireNotNull(cleanProviderKey(raw)) { "API anahtarı geçersiz. Başlık veya boşluk eklemeden yapıştırın." }
    return when (type) {
        ProviderType.GEMINI -> header("x-goog-api-key", key)
        ProviderType.OPENROUTER -> header("Authorization", "Bearer $key")
        else -> error("Bu sağlayıcı farklı kimlik doğrulaması kullanıyor.")
    }
}

private val thoughts = Regex("""(?is)<(think|analysis|reasoning|thinking)\b[^>]*>.*?</\1\s*>""")
internal fun visibleReply(raw: String): String {
    val visible = raw.replace(thoughts,"").trim()
    if (Regex("""(?i)</?(?:think|thinking|analysis|reasoning)\b""").containsMatchIn(visible)) return ""
    return visible
}

internal fun normalizeModelBase(raw: String): String = raw.trim().trimEnd('/')
    .removeSuffix("/chat/completions").removeSuffix("/models/user").removeSuffix("/models")

internal fun validatedEndpoint(raw: String): String? {
    val url = raw.trim().toHttpUrlOrNull() ?: return null
    if (!url.isHttps && url.host !in setOf("localhost","127.0.0.1")) return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
    return normalizeModelBase(url.toString())
}
