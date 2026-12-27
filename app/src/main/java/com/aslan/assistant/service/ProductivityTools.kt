package com.aslan.assistant.service

import com.aslan.assistant.llm.ModelJob
import com.aslan.assistant.llm.forJob
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.LlmMessage
import com.aslan.assistant.llm.LlmProviderFactory
import com.aslan.assistant.llm.LlmRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder

/**
 * Real Android intent & AI-assisted tools for Email drafting, File Sharing/Reading, and YouTube / YouTube Studio workflows.
 */
object ProductivityTools {

    fun openEmailComposer(
        context: Context,
        recipient: String = "",
        subject: String = "",
        body: String = "",
        attachmentUri: Uri? = null
    ): Pair<Boolean, String> {
        return runCatching {
            val intent = if (attachmentUri != null) {
                Intent(Intent.ACTION_SEND).apply {
                    type = context.contentResolver.getType(attachmentUri) ?: "*/*"
                    if (recipient.isNotBlank()) putExtra(Intent.EXTRA_EMAIL, arrayOf(recipient.trim()))
                    if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
                    if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
                    putExtra(Intent.EXTRA_STREAM, attachmentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                val uri = Uri.parse("mailto:${Uri.encode(recipient.trim())}")
                Intent(Intent.ACTION_SENDTO, uri).apply {
                    if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
                    if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            val chooser = Intent.createChooser(intent, "E-posta uygulamasını seçin").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            AppLogger.info("EmailTool", "E-posta taslağı açıldı (alıcı=${recipient.ifBlank { "seçilecek" }}).")
            true to "E-posta taslağı e-posta uygulamanızda açıldı."
        }.getOrElse { err ->
            AppLogger.error("EmailTool", "E-posta açılamadı", err)
            false to "E-posta uygulaması açılamadı: ${err.message}"
        }
    }

    fun shareFileUri(
        context: Context,
        uri: Uri,
        caption: String = "",
        targetPackage: String? = null
    ): Pair<Boolean, String> {
        return runCatching {
            val mime = context.contentResolver.getType(uri) ?: "*/*"
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                if (caption.isNotBlank()) putExtra(Intent.EXTRA_TEXT, caption)
                if (!targetPackage.isNullOrBlank()) setPackage(targetPackage)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launch = if (!targetPackage.isNullOrBlank() && send.resolveActivity(context.packageManager) != null) {
                send
            } else {
                Intent.createChooser(send, "Dosyayı paylaş").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(launch)
            AppLogger.info("FileShare", "Dosya paylaşımı başlatıldı ($mime).")
            true to "Dosya paylaşım penceresi açıldı."
        }.getOrElse { err ->
            AppLogger.error("FileShare", "Dosya paylaşılamadı", err)
            false to "Dosya paylaşılamadı: ${err.message}"
        }
    }

    suspend fun readTextFileFromUri(context: Context, uri: Uri, maxChars: Int = 8000): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                    val buf = CharArray(maxChars)
                    val read = reader.read(buf, 0, maxChars)
                    if (read > 0) String(buf, 0, read) else ""
                }.orEmpty().trim()
                if (text.isBlank()) {
                    false to "Seçilen dosyadan okunabilir düz metin çıkarılamadı (ikili veya şifreli dosya olabilir)."
                } else {
                    true to text
                }
            }.getOrElse { err ->
                false to "Dosya okunamadı: ${err.message}"
            }
        }

    fun openYouTubeSearch(context: Context, query: String): Pair<Boolean, String> {
        val clean = query.trim()
        return runCatching {
            val encoded = URLEncoder.encode(clean, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true to "YouTube'da '$clean' araması açıldı."
        }.getOrElse { err ->
            false to "YouTube açılamadı: ${err.message}"
        }
    }

    fun openYouTubeStudio(context: Context): Pair<Boolean, String> {
        val studioPkg = "com.google.android.apps.youtube.creator"
        val launchIntent = context.packageManager.getLaunchIntentForPackage(studioPkg)
        return runCatching {
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                true to "YouTube Studio uygulaması açıldı."
            } else {
                val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://studio.youtube.com")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(web)
                true to "YouTube Studio tarayıcıda açıldı."
            }
        }.getOrElse { err ->
            false to "YouTube Studio açılamadı: ${err.message}"
        }
    }

    fun shareVideoToYouTubeUpload(
        context: Context,
        videoUri: Uri,
        title: String = "",
        description: String = ""
    ): Pair<Boolean, String> {
        return runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "video/*"
                putExtra(Intent.EXTRA_STREAM, videoUri)
                if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
                if (description.isNotBlank()) putExtra(Intent.EXTRA_TEXT, description)
                setPackage("com.google.android.youtube")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val finalIntent = if (intent.resolveActivity(context.packageManager) != null) {
                intent
            } else {
                intent.setPackage(null)
                Intent.createChooser(intent, "Videoyu YouTube'a yükle").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(finalIntent)
            AppLogger.info("YouTubeTool", "Video YouTube yükleme ekranına aktarıldı.")
            true to "Video YouTube yükleme ekranına gönderildi."
        }.getOrElse { err ->
            AppLogger.error("YouTubeTool", "YouTube video aktarımı başarısız", err)
            false to "Video YouTube'a aktarılamadı: ${err.message}"
        }
    }

    suspend fun generateYouTubeVideoMetadata(topicOrNotes: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val llmSettings = SettingsStore.llmSettings.value.forJob(ModelJob.WRITING)
                val provider = LlmProviderFactory.createActiveProvider(llmSettings)
                val resp = provider.complete(
                    LlmRequest(
                        systemPrompt = "Sen uzman bir Türkçe YouTube kanal yöneticisisin. Verilen video konusu için dikkat çekici 3 başlık önerisi, SEO uyumlu tam video açıklaması, önerilen zaman damgaları (bölümler) ve virgülle ayrılmış 15 etiket hazırla.",
                        messages = listOf(LlmMessage("user", "Video konusu / notlar: $topicOrNotes")),
                        temperature = 0.5f,
                        maxTokens = 1200,
                        timeoutSec = llmSettings.stepTimeoutSec.coerceIn(20, 90)
                    )
                )
                true to resp.content.trim()
            }.getOrElse { err ->
                false to "YouTube içeriği üretilemedi: ${err.message}"
            }
        }
}
