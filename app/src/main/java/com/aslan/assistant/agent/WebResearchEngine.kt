package com.aslan.assistant.agent

import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.llm.SharedHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Request
import java.net.URLDecoder
import java.net.URLEncoder

data class WebSearchHit(
    val title: String,
    val url: String,
    val snippet: String
)

data class WebResearchBundle(
    val query: String,
    val hits: List<WebSearchHit>,
    val wikiSummary: String?,
    val fetchedExcerpts: List<Pair<String, String>>
) {
    fun toPromptContext(maxChars: Int = 5500): String = buildString {
        append("WEB ARAŞTIRMA SONUÇLARI (Sorgu: ").append(query).append(")\n")
        if (!wikiSummary.isNullOrBlank()) {
            append("\n[Ansiklopedi Özeti]\n").append(wikiSummary.take(900)).append('\n')
        }
        if (hits.isNotEmpty()) {
            append("\n[Arama Sonuçları]\n")
            hits.take(6).forEachIndexed { i, hit ->
                append("${i + 1}. ${hit.title}\n   URL: ${hit.url}\n   Özet: ${hit.snippet}\n")
            }
        }
        if (fetchedExcerpts.isNotEmpty()) {
            append("\n[Kaynak Sayfa İçerikleri]\n")
            fetchedExcerpts.forEach { (title, text) ->
                append("--- ").append(title).append(" ---\n")
                append(text.take(1500)).append("\n\n")
            }
        }
    }.take(maxChars)
}

/**
 * Lightweight, zero-dependency web research engine using OkHttp:
 * - Queries DuckDuckGo HTML + Turkish/English Wikipedia REST API
 * - Optionally fetches & cleans top source pages for deep multi-source synthesis
 */
object WebResearchEngine {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val researchHints = listOf(
        "araştır", "arastir", "internette ara", "webde ara", "haber", "son dakika",
        "bugün", "güncel", "fiyatı", "fiyati", "kaç lira", "dolar", "euro", "altın",
        "hava durumu", "kimdir", "nedir özetle", "kaynaklarıyla",
        "derin araştırma", "son gelişmeler"
    )

    fun looksLikeResearchQuery(query: String): Boolean {
        val lower = query.lowercase()
        return researchHints.any { lower.contains(it) }
    }

    suspend fun searchAndGather(
        query: String,
        deepFetchPages: Boolean = true
    ): WebResearchBundle = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        val wikiTask = async { runCatching { fetchWikipediaSummary(cleanQuery) }.getOrNull() }
        val hits = runCatching { searchDuckDuckGoHtml(cleanQuery) }.getOrDefault(emptyList())
        val excerpts = if (deepFetchPages) hits.take(2).filter { it.url.startsWith("http") }.map { hit ->
            async {
                runCatching { fetchReadablePageText(hit.url) }.getOrNull()
                    ?.takeIf { it.length > 120 }?.let { hit.title to it }
            }
        }.awaitAll().filterNotNull() else emptyList()
        val wiki = wikiTask.await()

        AppLogger.info("WebResearch", "Araştırma tamamlandı ('$cleanQuery'): ${hits.size} sonuç, ${excerpts.size} sayfa okundu.")
        WebResearchBundle(
            query = cleanQuery,
            hits = hits,
            wikiSummary = wiki,
            fetchedExcerpts = excerpts
        )
    }

    private fun searchDuckDuckGoHtml(query: String): List<WebSearchHit> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://html.duckduckgo.com/html/?q=$encoded&kl=tr-tr")
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "tr-TR,tr;q=0.9,en;q=0.7")
            .get()
            .build()

        SharedHttpClient.withTimeout(6).newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val html = resp.body.string()
            return parseDuckDuckGoHtml(html)
        }
    }

    internal fun parseDuckDuckGoHtml(html: String): List<WebSearchHit> {
        val linkRegex = Regex(
            """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        val snippetRegex = Regex(
            """<a[^>]*class="[^"]*result__snippet[^"]*"[^>]*>([\s\S]*?)</a>|<div[^>]*class="[^"]*result__snippet[^"]*"[^>]*>([\s\S]*?)</div>""",
            RegexOption.IGNORE_CASE
        )

        val links = linkRegex.findAll(html).toList()
        val snippets = snippetRegex.findAll(html).map { m ->
            stripHtml(m.groupValues[1].ifBlank { m.groupValues[2] })
        }.toList()

        return links.mapIndexedNotNull { idx, match ->
            val rawHref = decodeHtmlEntities(match.groupValues[1])
            val resolvedUrl = unwrapDuckDuckGoRedirect(rawHref)
            val title = stripHtml(match.groupValues[2])
            val snippet = snippets.getOrNull(idx).orEmpty()
            if (title.isBlank() || resolvedUrl.isBlank()) null
            else WebSearchHit(title = title, url = resolvedUrl, snippet = snippet)
        }.take(8)
    }

    private fun unwrapDuckDuckGoRedirect(href: String): String {
        val uddgMarker = "uddg="
        val idx = href.indexOf(uddgMarker)
        if (idx >= 0) {
            val encodedPart = href.substring(idx + uddgMarker.length).substringBefore('&')
            return runCatching { URLDecoder.decode(encodedPart, "UTF-8") }.getOrDefault(href)
        }
        return if (href.startsWith("//")) "https:$href" else href
    }

    private fun fetchWikipediaSummary(query: String): String? {
        val slug = URLEncoder.encode(query.trim().replace(' ', '_'), "UTF-8")
        val urls = listOf(
            "https://tr.wikipedia.org/api/rest_v1/page/summary/$slug",
            "https://en.wikipedia.org/api/rest_v1/page/summary/$slug"
        )
        for (url in urls) {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "AslanAiAsistan/4.0 (Android)")
                .header("Accept", "application/json")
                .get()
                .build()
            val summary = runCatching {
                SharedHttpClient.withTimeout(5).newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val obj = json.parseToJsonElement(resp.body.string()) as? JsonObject ?: return@use null
                    (obj["extract"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.length > 40 }
                }
            }.getOrNull()
            if (summary != null) return summary
        }
        return null
    }

    private fun fetchReadablePageText(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
            .get()
            .build()
        return SharedHttpClient.withTimeout(5).newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            if (contentType.isNotBlank() && !contentType.contains("text") && !contentType.contains("html") && !contentType.contains("json")) {
                return@use null
            }
            val raw = resp.body.string().take(120_000)
            stripHtml(raw).take(2200)
        }
    }

    internal fun stripHtml(raw: String): String {
        val withoutScripts = raw
            .replace(Regex("""<script[\s\S]*?</script>""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""<style[\s\S]*?</style>""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""<noscript[\s\S]*?</noscript>""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""<!--[\s\S]*?-->"""), " ")
        val withoutTags = withoutScripts.replace(Regex("""<[^>]+>"""), " ")
        return decodeHtmlEntities(withoutTags)
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun decodeHtmlEntities(text: String): String {
        return text
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
    }
}
