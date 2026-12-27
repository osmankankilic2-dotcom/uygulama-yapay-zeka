package com.aslan.assistant.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.LlmHttpException
import com.aslan.assistant.llm.SecureKeyStore
import com.aslan.assistant.llm.SharedHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder

@Serializable
data class GoogleToolsSettings(
    val youtubeEnabled: Boolean = true,
    val googleDriveEnabled: Boolean = true,
    val gmailEnabled: Boolean = true,
    val googlePhotosEnabled: Boolean = true,
    val googleEmailAccount: String = "",
    val defaultYouTubeChannelHandle: String = ""
)

data class YouTubeVideoSummary(
    val videoId: String,
    val title: String,
    val description: String,
    val publishedAt: String
)

data class DriveFileSummary(
    val id: String,
    val name: String,
    val mimeType: String
)

data class GmailMessageSummary(
    val id: String,
    val from: String,
    val subject: String,
    val snippet: String
)

/**
 * Unified YouTube, Google Drive, Gmail, and Google Photos tools:
 * - Zero-setup device Google account + keyless YouTube RSS + native app handoff + notification Gmail reader
 * - Full OAuth 2.0 PKCE auto-refreshing REST API support via GoogleOAuthManager
 */
object GoogleWorkspaceTools {
    const val SLOT_YOUTUBE_API_KEY = "api_key_tool_youtube"
    const val SLOT_GOOGLE_OAUTH_TOKEN = "api_key_tool_google_oauth"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private fun getCleanToken(slot: String): String? = SecureKeyStore.getKey(slot)
        ?.replace("\r", "")
        ?.replace("\n", "")
        ?.trim()
        ?.trim('"', '\'')
        ?.takeIf { it.isNotBlank() }

    private suspend fun getOAuthBearer(): String? = GoogleOAuthManager.getValidAccessToken()

    // ======================== GOOGLE PHOTOS ========================

    private suspend fun readToken(scope: String): String? = withContext(Dispatchers.IO) {
        val granted = GoogleReadAccess.scopes()
        if (granted.isEmpty()) return@withContext getOAuthBearer()
        if (scope !in granted) return@withContext null
        GoogleReadAccess.token(granted)
    }

    fun openGooglePhotosApp(context: Context): Pair<Boolean, String> {
        val pkg = "com.google.android.apps.photos"
        val launch = context.packageManager.getLaunchIntentForPackage(pkg)
        return runCatching {
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                true to "Google Fotoğraflar açıldı."
            } else {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://photos.google.com"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true to "Google Fotoğraflar tarayıcıda açıldı."
            }
        }.getOrElse { err ->
            false to "Google Fotoğraflar açılamadı: ${err.message}"
        }
    }

    // ======================== YOUTUBE (OAUTH API + KEYLESS RSS) ========================

    suspend fun fetchYouTubeChannelSummary(channelHandleOrId: String? = null): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            if (!SettingsStore.googleToolsSettings.value.youtubeEnabled) {
                return@withContext false to "YouTube altyapısı ayarlarda kapalı."
            }
            val oauth = readToken(GoogleReadAccess.YOUTUBE)
            val apiKey = getCleanToken(SLOT_YOUTUBE_API_KEY)
            val rawHandle = (channelHandleOrId ?: SettingsStore.googleToolsSettings.value.defaultYouTubeChannelHandle)
                .trim()
            val handle = rawHandle.removePrefix("@")

            // If API key or OAuth token is present, use official Data API v3 first
            if (oauth != null || (apiKey != null && handle.isNotBlank())) {
                val url = when {
                    oauth != null && handle.isBlank() ->
                        "https://www.googleapis.com/youtube/v3/channels?part=snippet,statistics&mine=true"
                    else -> {
                        val enc = URLEncoder.encode(handle, "UTF-8")
                        val base = "https://www.googleapis.com/youtube/v3/channels?part=snippet,statistics&forHandle=$enc"
                        if (oauth == null && apiKey != null) "$base&key=${URLEncoder.encode(apiKey, "UTF-8")}" else base
                    }
                }
                val req = Request.Builder().url(url).get().header("Accept", "application/json").apply {
                    if (oauth != null) header("Authorization", "Bearer $oauth")
                }.build()
                val apiResult = runCatching {
                    SharedHttpClient.withTimeout(20).newCall(req).execute().use { resp ->
                        val body = resp.body.string()
                        if (!resp.isSuccessful) throw LlmHttpException(resp.code, "YouTube HTTP ${resp.code}: ${body.take(160)}")
                        parseYouTubeChannelJson(body)
                    }
                }.getOrNull()
                if (apiResult != null && apiResult.first) {
                    return@withContext apiResult
                }
            }

            // Keyless public RSS feed fallback — works with ONLY a @kanaladi or UC... channel ID, ZERO API keys!
            if (handle.isNotBlank()) {
                return@withContext fetchPublicYouTubeFeedKeyless(handle, limit = 5)
            }

            false to "Kanal bilgisi alınamadı. Gmail ve YouTube bölümünde Google hesabını bağlayın veya herkese açık bir kanal adı girin."
        }

    suspend fun fetchPublicYouTubeFeedKeyless(handleOrId: String, limit: Int = 5): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val clean = handleOrId.trim().removePrefix("@")
            if (clean.isBlank()) return@withContext false to "YouTube kanal adı veya ID boş."

            val channelId = if (clean.startsWith("UC") && clean.length >= 20) {
                clean
            } else {
                resolveYouTubeChannelIdKeyless(clean)
                    ?: return@withContext false to "'@$clean' YouTube kanalı çözümlenemedi. Kanal adını kontrol edin veya 'UC...' kanal kimliğini yazın."
            }

            val rssUrl = "https://www.youtube.com/feeds/videos.xml?channel_id=${URLEncoder.encode(channelId, "UTF-8")}"
            val req = Request.Builder()
                .url(rssUrl)
                .get()
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AslanAiAsistan/6.0")
                .build()

            runCatching {
                SharedHttpClient.withTimeout(15).newCall(req).execute().use { resp ->
                    val xml = resp.body.string()
                    if (!resp.isSuccessful) throw LlmHttpException(resp.code, "YouTube RSS HTTP ${resp.code}")
                    val (channelTitle, videos) = parseYouTubeAtomFeed(xml, limit)
                    if (videos.isEmpty()) {
                        true to "$channelTitle kanalında herkese açık yeni video bulunamadı (Anahtarsız RSS)."
                    } else {
                        val list = videos.mapIndexed { idx, v -> "${idx + 1}. ${v.title}" }.joinToString(" | ")
                        true to "$channelTitle (Anahtarsız RSS — son ${videos.size} video): $list"
                    }
                }
            }.getOrElse { err ->
                false to "YouTube RSS akışı okunamadı: ${err.message}"
            }
        }

    private fun resolveYouTubeChannelIdKeyless(handle: String): String? {
        val url = "https://www.youtube.com/@${URLEncoder.encode(handle, "UTF-8")}"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            .header("Cookie", "SOCS=CAI")
            .build()
        return runCatching {
            SharedHttpClient.withTimeout(15).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val html = resp.body.string()
                extractChannelIdFromHtml(html)
            }
        }.getOrNull()
    }

    internal fun extractChannelIdFromHtml(html: String): String? {
        val patterns = listOf(
            Regex("""(?:externalId|channelId|browseId)"\s*:\s*"(UC[A-Za-z0-9_-]{20,})""""),
            Regex("""https://www\.youtube\.com/channel/(UC[A-Za-z0-9_-]{20,})""")
        )
        for (p in patterns) {
            p.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        }
        return null
    }

    internal fun parseYouTubeAtomFeed(xml: String, limit: Int = 5): Pair<String, List<YouTubeVideoSummary>> {
        val feedTitle = Regex("""<feed[\s\S]*?<title>([\s\S]*?)</title>""")
            .find(xml)?.groupValues?.getOrNull(1)?.let(::unescapeXml)?.trim()
            ?: "YouTube Kanalı"

        val entries = Regex("""<entry>([\s\S]*?)</entry>""").findAll(xml).take(limit.coerceIn(1, 15))
        val videos = entries.mapNotNull { m ->
            val block = m.groupValues[1]
            val vid = Regex("""<yt:videoId>([^<]+)</yt:videoId>""").find(block)?.groupValues?.getOrNull(1)?.trim()
                ?: return@mapNotNull null
            val title = Regex("""<title>([\s\S]*?)</title>""").find(block)?.groupValues?.getOrNull(1)?.let(::unescapeXml)?.trim()
                ?: vid
            val published = Regex("""<published>([^<]+)</published>""").find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val desc = Regex("""<media:description>([\s\S]*?)</media:description>""")
                .find(block)?.groupValues?.getOrNull(1)?.let(::unescapeXml)?.trim().orEmpty().take(160)
            YouTubeVideoSummary(videoId = vid, title = title, description = desc, publishedAt = published)
        }.toList()

        return feedTitle to videos
    }

    private fun unescapeXml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")

    internal fun parseYouTubeChannelJson(body: String): Pair<Boolean, String> {
        val root = json.parseToJsonElement(body) as? JsonObject
            ?: return false to "Geçersiz YouTube yanıtı."
        val item = (root["items"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: return false to "YouTube kanalı bulunamadı."
        val snippet = item["snippet"] as? JsonObject
        val stats = item["statistics"] as? JsonObject
        val title = (snippet?.get("title") as? JsonPrimitive)?.contentOrNull ?: "Kanal"
        val subs = (stats?.get("subscriberCount") as? JsonPrimitive)?.contentOrNull ?: "?"
        val videos = (stats?.get("videoCount") as? JsonPrimitive)?.contentOrNull ?: "?"
        val views = (stats?.get("viewCount") as? JsonPrimitive)?.contentOrNull ?: "?"
        return true to "$title kanalı: $subs abone, $videos video, toplam $views görüntülenme."
    }

    suspend fun updateYouTubeVideoMetadata(
        videoId: String,
        newTitle: String,
        newDescription: String,
        categoryId: String = "22"
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!SettingsStore.googleToolsSettings.value.youtubeEnabled) {
            return@withContext false to "YouTube altyapısı ayarlarda kapalı."
        }
        val oauth = getOAuthBearer()
            ?: return@withContext false to "Video düzenlemek için yazma izni gerekir. Google bağlantısı yalnızca okuma içindir."

        val payload = buildJsonObject {
            put("id", videoId.trim())
            put("snippet", buildJsonObject {
                put("title", newTitle.trim().take(100))
                put("description", newDescription.trim().take(4800))
                put("categoryId", categoryId)
            })
        }
        val req = Request.Builder()
            .url("https://www.googleapis.com/youtube/v3/videos?part=snippet")
            .put(payload.toString().toRequestBody(JSON_MEDIA))
            .header("Authorization", "Bearer $oauth")
            .header("Accept", "application/json")
            .build()

        runCatching {
            SharedHttpClient.withTimeout(25).newCall(req).execute().use { resp ->
                val body = resp.body.string()
                if (!resp.isSuccessful) throw LlmHttpException(resp.code, "YouTube güncelleme HTTP ${resp.code}: ${body.take(160)}")
                AppLogger.info("YouTubeAPI", "Video güncellendi: $videoId")
                true to "YouTube videosu ($videoId) başlık ve açıklaması güncellendi."
            }
        }.getOrElse { err ->
            false to "YouTube video güncellenemedi: ${err.message}"
        }
    }

    // ======================== GOOGLE DRIVE ========================

    fun openGoogleDriveApp(context: Context): Pair<Boolean, String> {
        val pkg = "com.google.android.apps.docs"
        val launch = context.packageManager.getLaunchIntentForPackage(pkg)
        return runCatching {
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                true to "Google Drive uygulaması açıldı."
            } else {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://drive.google.com"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true to "Google Drive tarayıcıda açıldı."
            }
        }.getOrElse { err ->
            false to "Google Drive açılamadı: ${err.message}"
        }
    }

    suspend fun listGoogleDriveFiles(limit: Int = 10): Pair<Boolean, List<DriveFileSummary>> =
        withContext(Dispatchers.IO) {
            if (!SettingsStore.googleToolsSettings.value.googleDriveEnabled) {
                return@withContext false to emptyList()
            }
            val oauth = getOAuthBearer()
                ?: return@withContext false to emptyList()
            val req = Request.Builder()
                .url("https://www.googleapis.com/drive/v3/files?pageSize=${limit.coerceIn(1, 50)}&fields=files(id,name,mimeType)&orderBy=modifiedTime%20desc&q=trashed%3Dfalse")
                .get()
                .header("Authorization", "Bearer $oauth")
                .header("Accept", "application/json")
                .build()
            runCatching {
                SharedHttpClient.withTimeout(20).newCall(req).execute().use { resp ->
                    val body = resp.body.string()
                    if (!resp.isSuccessful) throw LlmHttpException(resp.code, "Drive HTTP ${resp.code}: ${body.take(160)}")
                    true to parseDriveFilesJson(body)
                }
            }.getOrElse { false to emptyList() }
        }

    suspend fun fetchDriveFilesSpokenSummary(context: Context, limit: Int = 6): Pair<Boolean, String> {
        val (ok, files) = listGoogleDriveFiles(limit)
        if (ok) {
            return if (files.isEmpty()) {
                true to "Google Drive'da son dosya bulunamadı."
            } else {
                val names = files.mapIndexed { idx, f -> "${idx + 1}. ${f.name}" }.joinToString(", ")
                true to "Son ${files.size} Google Drive dosyanız: $names"
            }
        }
        val (_, openMsg) = openGoogleDriveApp(context)
        return true to "$openMsg (Arka planda sessiz Drive listeleme için Ayarlar > Otomasyon & Araçlar bölümünden Google ile giriş yapabilirsiniz.)"
    }

    internal fun parseDriveFilesJson(body: String): List<DriveFileSummary> {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val arr = root["files"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: id
            val mime = (obj["mimeType"] as? JsonPrimitive)?.contentOrNull ?: ""
            DriveFileSummary(id, name, mime)
        }
    }

    suspend fun uploadFileToGoogleDrive(
        context: Context,
        uri: Uri,
        fileName: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!SettingsStore.googleToolsSettings.value.googleDriveEnabled) {
            return@withContext false to "Google Drive altyapısı ayarlarda kapalı."
        }
        val oauth = getOAuthBearer()
        if (oauth == null) {
            return@withContext ProductivityTools.shareFileUri(
                context = context,
                uri = uri,
                caption = fileName,
                targetPackage = "com.google.android.apps.docs"
            )
        }
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull() ?: return@withContext false to "Seçilen dosya okunamadı."
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"

        val boundary = "aslan_drive_boundary_${System.currentTimeMillis()}"
        val metaJson = buildJsonObject { put("name", fileName) }.toString()
        val bodyStream = java.io.ByteArrayOutputStream().apply {
            write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metaJson\r\n".toByteArray())
            write("--$boundary\r\nContent-Type: $mime\r\n\r\n".toByteArray())
            write(bytes)
            write("\r\n--$boundary--\r\n".toByteArray())
        }
        val req = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
            .post(bodyStream.toByteArray().toRequestBody("multipart/related; boundary=$boundary".toMediaType()))
            .header("Authorization", "Bearer $oauth")
            .build()

        runCatching {
            SharedHttpClient.withTimeout(45).newCall(req).execute().use { resp ->
                val respBody = resp.body.string()
                if (!resp.isSuccessful) throw LlmHttpException(resp.code, "Drive yükleme HTTP ${resp.code}: ${respBody.take(160)}")
                AppLogger.info("DriveAPI", "Dosya Drive'a yüklendi: $fileName")
                true to "'$fileName' Google Drive'a başarıyla yüklendi."
            }
        }.getOrElse { err ->
            false to "Google Drive yüklemesi başarısız: ${err.message}"
        }
    }

    // ======================== GMAIL ========================

    fun openGmailApp(context: Context): Pair<Boolean, String> {
        val pkg = "com.google.android.gm"
        val launch = context.packageManager.getLaunchIntentForPackage(pkg)
        return runCatching {
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                true to "Gmail uygulaması açıldı."
            } else {
                ProductivityTools.openEmailComposer(context)
            }
        }.getOrElse { err ->
            false to "Gmail açılamadı: ${err.message}"
        }
    }

    internal fun buildGmailRawBase64Url(to: String, subject: String, body: String): String {
        val mime = buildString {
            append("To: ").append(to.trim()).append("\r\n")
            append("Subject: ").append(subject.trim()).append("\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n\r\n")
            append(body.trim())
        }
        return java.util.Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(mime.toByteArray(Charsets.UTF_8))
    }

    suspend fun sendGmailViaApiOrIntent(
        context: Context,
        to: String,
        subject: String,
        body: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!SettingsStore.googleToolsSettings.value.gmailEnabled) {
            return@withContext false to "Gmail altyapısı ayarlarda kapalı."
        }
        val oauth = getOAuthBearer()
        if (oauth == null) {
            return@withContext ProductivityTools.openEmailComposer(context, to, subject, body)
        }
        val raw = buildGmailRawBase64Url(to, subject, body)
        val payload = buildJsonObject { put("raw", raw) }
        val req = Request.Builder()
            .url("https://gmail.googleapis.com/gmail/v1/users/me/messages/send")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .header("Authorization", "Bearer $oauth")
            .header("Accept", "application/json")
            .build()

        runCatching {
            SharedHttpClient.withTimeout(25).newCall(req).execute().use { resp ->
                val respBody = resp.body.string()
                if (!resp.isSuccessful) throw LlmHttpException(resp.code, "Gmail HTTP ${resp.code}: ${respBody.take(160)}")
                AppLogger.info("GmailAPI", "E-posta Gmail API ile gönderildi: $to")
                true to "E-posta $to adresine Gmail API üzerinden gönderildi."
            }
        }.getOrElse { err ->
            false to "Gmail gönderimi başarısız: ${err.message}"
        }
    }

    suspend fun fetchRecentGmailSummary(limit: Int = 5): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!SettingsStore.googleToolsSettings.value.gmailEnabled) {
            return@withContext false to "Gmail altyapısı ayarlarda kapalı."
        }
        val oauth = readToken(GoogleReadAccess.GMAIL)
        if (oauth == null) {
            // Instant zero-token fallback: read recent Gmail notifications from NotificationListener!
            val gmailNotifs = AslanNotificationListenerService.recentNotifications.value
                .filter { it.packageName == "com.google.android.gm" }
                .take(limit)
            if (gmailNotifs.isNotEmpty()) {
                val summary = gmailNotifs.mapIndexed { idx, n ->
                    "${idx + 1}. ${n.title}: ${n.text.take(90)}"
                }.joinToString(" | ")
                return@withContext true to "Son Gmail bildirimleriniz: $summary"
            }
            return@withContext false to "Gmail gelen kutusunu arka planda okumak için Ayarlar > Gmail ve YouTube bölümünden Google ile bağlan bağlantısını kurun veya 'Gmail'i aç' deyin."
        }

        val listReq = Request.Builder()
            .url("https://gmail.googleapis.com/gmail/v1/users/me/messages?labelIds=INBOX&maxResults=${limit.coerceIn(1, 10)}")
            .get()
            .header("Authorization", "Bearer $oauth")
            .header("Accept", "application/json")
            .build()

        runCatching {
            val ids = SharedHttpClient.withTimeout(20).newCall(listReq).execute().use { resp ->
                val body = resp.body.string()
                if (!resp.isSuccessful) throw LlmHttpException(resp.code, "Gmail liste HTTP ${resp.code}: ${body.take(160)}")
                val root = json.parseToJsonElement(body) as? JsonObject
                (root?.get("messages") as? JsonArray).orEmpty().mapNotNull {
                    ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull
                }
            }
            if (ids.isEmpty()) return@runCatching true to "Gmail gelen kutusunda mesaj bulunamadı."
            val summaries = coroutineScope {
                ids.take(limit.coerceIn(1, 10)).map { id ->
                    async(Dispatchers.IO) {
                        val msgReq = Request.Builder()
                            .url("https://gmail.googleapis.com/gmail/v1/users/me/messages/$id?format=metadata&metadataHeaders=From&metadataHeaders=Subject")
                            .get()
                            .header("Authorization", "Bearer $oauth")
                            .build()
                        SharedHttpClient.withTimeout(15).newCall(msgReq).execute().use { mResp ->
                            if (!mResp.isSuccessful) return@use null
                            val mObj = json.parseToJsonElement(mResp.body.string()) as? JsonObject ?: return@use null
                            val snippet = (mObj["snippet"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(90)
                            val headers = ((mObj["payload"] as? JsonObject)?.get("headers") as? JsonArray).orEmpty()
                            var from = ""
                            var subject = ""
                            headers.forEach { h ->
                                val ho = h as? JsonObject ?: return@forEach
                                val n = (ho["name"] as? JsonPrimitive)?.contentOrNull
                                val v = (ho["value"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                if (n.equals("From", true)) from = v.substringBefore('<').trim().ifBlank { v }
                                if (n.equals("Subject", true)) subject = v
                            }
                            "$from — $subject" + if (snippet.isBlank()) "" else " • $snippet"
                        }
                    }
                }.awaitAll().filterNotNull()
            }
            if (summaries.isEmpty()) return@runCatching false to "Gmail ileti ayrıntıları alınamadı. Hesap iznini kontrol edin."
            true to summaries.joinToString("\n")
        }.getOrElse { err ->
            false to "Gmail okunamadı: ${err.message}"
        }
    }
}
