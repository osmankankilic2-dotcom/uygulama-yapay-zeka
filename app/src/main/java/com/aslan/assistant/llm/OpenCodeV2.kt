package com.aslan.assistant.llm

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** v2 uses a queued prompt and separate message stream. Never replay a posted prompt on v1. */
internal class OpenCodeV2(private val base: String, private val auth: String?) {
    private val client = SharedHttpClient.withTimeout(16).newBuilder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

    private fun api(path: String, body: JsonObject? = null, probe: Boolean = false, delete: Boolean = false): JsonObject? {
        val req = Request.Builder().url("$base/api/$path").header("Accept","application/json")
            .header("Cache-Control","no-cache")
        if (auth != null) req.header("Authorization",auth)
        if (body != null) req.post(body.toString().toRequestBody("application/json".toMediaType()))
        if (delete) req.delete()
        client.newCall(req.build()).execute().use { response ->
            if (probe && response.code in setOf(404,405)) return null
            if (response.code in setOf(401,403)) throw LlmHttpException(response.code,"OpenCode sunucu parolası kabul edilmedi.")
            if (!response.isSuccessful) throw LlmHttpException(response.code, "OpenCode v2 • HTTP ${response.code}")
            if (delete) return null
            val raw = response.body.string().trim()
            if (probe && raw.startsWith("<")) return null
            return runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: throw IOException("OpenCode v2 geçerli bir JSON yanıtı vermedi.")
        }
    }

    suspend fun models(): List<ModelInfo>? {
        repeat(16) { i ->
            currentCoroutineContext().ensureActive()
            val root = api("model",probe=true) ?: return null
            if (root["data"] !is JsonArray) return null
            val list = parseModels(root)
            if (list.isNotEmpty()) return list
            if (i < 15) delay(if (i < 3) 500L else 1150L)
        }
        throw IOException("OpenCode çalışıyor ancak etkin model bildirmedi. Bağlantıyı ve sağlayıcıları kontrol edip yenileyin.")
    }

    suspend fun complete(model: String, request: LlmRequest, source: String): LlmResponse? {
        val start = System.nanoTime()
        val catalog = models() ?: return null
        val choice = catalog.firstOrNull { it.id == model }
            ?: throw IOException("$model bu sunucuda bulunamadı. OpenCode listesini yenileyin.")
        if (request.screenshotJpegBytes != null && !choice.supportsVision)
            throw LlmHttpException(415,"OpenCode modeli görsel desteklemiyor.")
        val create = buildJsonObject {
            put("title","Aslan")
            put("model",buildJsonObject {
                put("providerID",model.substringBefore('/'))
                put("id",model.substringAfter('/'))
            })
            // The Android dispatcher alone runs actions under the user's phone and shell policies.
            put("permissions",buildJsonArray { add(buildJsonObject {
                put("action","*"); put("resource","*"); put("effect","deny")
            }) })
        }
        val id = (api("session",create)?.get("data") as? JsonObject)?.string("id")
            ?.takeIf { Regex("""[A-Za-z0-9_-]+""").matches(it) } ?: throw IOException("OpenCode oturumu oluşturulamadı.")
        val path = "session/$id"
        try {
            val prompt = buildJsonObject {
                put("text",buildString {
                    appendLine("Aslan Android uygulaması adına yanıt ver. OpenCode araçlarını kendin kullanma. Uygulama işlemleri kendi yetkileriyle yürütür.")
                    appendLine(request.systemPrompt)
                    for (m in request.messages) appendLine("[${m.role}] ${m.content}")
                    if (request.expectJsonObject) appendLine("Yalnızca istenen JSON nesnesini döndür.")
                })
                request.screenshotJpegBytes?.let { bytes ->
                    put("files",buildJsonArray { add(buildJsonObject {
                        put("uri","data:image/jpeg;base64,"+java.util.Base64.getEncoder().encodeToString(bytes))
                        put("name","screen.jpg")
                    }) })
                }
            }
            currentCoroutineContext().ensureActive()
            api("$path/prompt",prompt)
            val sent = System.nanoTime()
            while ((System.nanoTime()-sent)/1_000_000 < request.timeoutSec.coerceIn(20,120)*1000L) {
                delay(450L)
                val data = api("$path/message?order=desc&limit=10")?.get("data") as? JsonArray ?: continue
                val result = completedText(data) ?: continue
                return LlmResponse(result,source,model,(System.nanoTime()-start)/1_000_000)
            }
            throw IOException("OpenCode zamanında yanıt vermedi. Aynı istek yinelenmedi.")
        } finally {
            // Only remove the session just created by this call.
            runCatching { api(path,delete=true) }
        }
    }

    companion object {
        private fun JsonObject.string(k:String) = (this[k] as? JsonPrimitive)?.contentOrNull
        fun parseModels(root: JsonObject): List<ModelInfo> =
            (root["data"] as? JsonArray).orEmpty().mapNotNull { item ->
                val m = item as? JsonObject ?: return@mapNotNull null
                if (m.string("enabled") == "false" || (m.string("type") ?: "chat") != "chat") return@mapNotNull null
                val p = m.string("providerID")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                val id = m.string("id")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                val caps = m["capabilities"] as? JsonObject
                val inputs = (caps?.get("input") as? JsonArray).orEmpty()
                val costs = (m["cost"] as? JsonArray).orEmpty()
                val free = costs.isNotEmpty() && costs.all { c -> c is JsonObject &&
                    c.string("input")?.toDoubleOrNull() == 0.0 && c.string("output")?.toDoubleOrNull() == 0.0 }
                ModelInfo("$p/$id", m.string("name") ?: id, supportsVision = JsonPrimitive("image") in inputs, isFreeTier = free)
            }.distinctBy { it.id }

        fun completedText(data: JsonArray): String? {
            val messages = data.filterIsInstance<JsonObject>()
            val idle = messages.firstOrNull { it.string("type") == "idle" } ?: return null
            val error = idle["error"] as? JsonObject ?: messages.firstNotNullOfOrNull { it["error"] as? JsonObject }
            if (error != null) {
                val code = error.string("status")?.toIntOrNull()
                if (code == 429 || error.string("type") == "provider.free-limit")
                    throw LlmHttpException(429,"OpenCode kullanım kotası doldu. Model listede olsa da şu anda yanıt veremiyor.")
                throw LlmHttpException(code ?: 400,"OpenCode • "+ (error.string("message") ?: "İstek tamamlanamadı.").take(200))
            }
            if (idle.string("outcome") != "succeeded") throw IOException("OpenCode isteği durduruldu.")
            return messages.filter { it.string("type")=="assistant" }.firstNotNullOfOrNull { msg ->
                (msg["content"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    .filter { it.string("type") == "text" }.mapNotNull { it.string("text") }
                    .joinToString("\n").trim().ifEmpty { null }
            } ?: throw IOException("OpenCode metin yanıtı vermedi.")
        }
    }
}
