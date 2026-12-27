package com.aslan.assistant.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.aslan.assistant.data.AppLogger
import java.io.File

data class ExtractedCodeDeliverable(
    val language: String,
    val suggestedFileName: String,
    val mimeType: String,
    val content: String
)

/**
 * Extracts code/file blocks from assistant messages and handles one-tap:
 * - Copy to Clipboard
 * - Save/Download to phone Downloads/Aslan folder (MediaStore on Android 10+, zero storage permission!)
 * - Open with system app (browser for HTML, editor/viewer for code/txt/json/csv)
 * - Share via Android Share Sheet (WhatsApp, Mail, Drive, Telegram, etc.)
 */
object ChatAttachmentExporter {
    private val codeFenceRegex = Regex("""```([a-zA-Z0-9_+#.-]*)\s*\n([\s\S]*?)```""")

    fun extractCodeDeliverables(message: String): List<ExtractedCodeDeliverable> {
        val out = ArrayList<ExtractedCodeDeliverable>()
        codeFenceRegex.findAll(message).forEachIndexed { idx, match ->
            val rawLang = match.groupValues[1].trim().lowercase()
            val body = match.groupValues[2].trimEnd()
            if (body.isBlank()) return@forEachIndexed
            val (ext, mime) = resolveExtensionAndMime(rawLang, body)
            val suffix = if (idx == 0) "" else "_${idx + 1}"
            out.add(
                ExtractedCodeDeliverable(
                    language = rawLang.ifBlank { ext.uppercase() },
                    suggestedFileName = "aslan_dosya$suffix.$ext",
                    mimeType = mime,
                    content = body
                )
            )
        }
        return out
    }

    internal fun resolveExtensionAndMime(rawLang: String, body: String): Pair<String, String> {
        val lang = rawLang.trim().lowercase()
        return when {
            lang == "html" || lang == "htm" || body.trimStart().startsWith("<!DOCTYPE html", true) || body.trimStart().startsWith("<html", true) ->
                "html" to "text/html"
            lang == "json" -> "json" to "application/json"
            lang == "csv" -> "csv" to "text/csv"
            lang == "xml" -> "xml" to "application/xml"
            lang == "md" || lang == "markdown" -> "md" to "text/markdown"
            lang == "py" || lang == "python" -> "py" to "text/x-python"
            lang == "sh" || lang == "bash" || lang == "shell" -> "sh" to "text/x-shellscript"
            lang == "kt" || lang == "kotlin" -> "kt" to "text/plain"
            lang == "js" || lang == "javascript" -> "js" to "text/javascript"
            lang == "ts" || lang == "typescript" -> "ts" to "text/plain"
            lang == "css" -> "css" to "text/css"
            lang == "sql" -> "sql" to "text/plain"
            lang == "yaml" || lang == "yml" -> "yaml" to "text/plain"
            else -> "txt" to "text/plain"
        }
    }

    fun copyText(context: Context, label: String, text: String): Pair<Boolean, String> {
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            true to "Panoya kopyalandı."
        }.getOrElse { err ->
            false to "Kopyalanamadı: ${err.message}"
        }
    }

    fun writeExportFile(context: Context, fileName: String, content: String): File {
        val dir = File(context.filesDir, "aslan_exports").apply { mkdirs() }
        val safeName = fileName.replace(Regex("""[^a-zA-Z0-9._-]"""), "_").take(80).ifBlank { "aslan_dosya.txt" }
        val outFile = File(dir, safeName)
        outFile.writeText(content, Charsets.UTF_8)
        return outFile
    }

    fun saveToDownloads(
        context: Context,
        fileName: String,
        content: String,
        mimeType: String = "text/plain"
    ): Pair<Boolean, String> {
        val safeName = fileName.replace(Regex("""[^a-zA-Z0-9._-]"""), "_").take(80).ifBlank { "aslan_dosya.txt" }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Aslan")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return false to "İndirilenler klasörüne dosya oluşturulamadı."
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                AppLogger.info("Export", "Dosya İndirilenler/Aslan klasörüne kaydedildi: $safeName")
                true to "İndirilenler/Aslan/$safeName olarak kaydedildi."
            } else {
                @Suppress("DEPRECATION")
                val dlDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Aslan").apply { mkdirs() }
                val outFile = File(dlDir, safeName)
                outFile.writeText(content, Charsets.UTF_8)
                true to "Kaydedildi: ${outFile.absolutePath}"
            }
        }.getOrElse { err ->
            val fallback = writeExportFile(context, safeName, content)
            AppLogger.warn("Export", "Genel İndirilenler yazılamadı, uygulama alanına kaydedildi: ${err.message}")
            true to "Uygulama alanına kaydedildi: ${fallback.name} (Paylaş ile başka konuma aktarabilirsiniz)."
        }
    }

    fun saveFileToDownloads(
        context: Context,
        sourceFile: File,
        mimeType: String = guessMimeType(sourceFile.name)
    ): Pair<Boolean, String> {
        val safeName = sourceFile.name.replace(Regex("""[^a-zA-Z0-9._-]"""), "_").take(80).ifBlank { "aslan_dosya.bin" }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Aslan")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return false to "İndirilenler klasörüne dosya oluşturulamadı."
                resolver.openOutputStream(uri)?.use { out ->
                    sourceFile.inputStream().use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                AppLogger.info("Export", "Dosya İndirilenler/Aslan klasörüne kopyalandı: $safeName")
                true to "İndirilenler/Aslan/$safeName olarak indirildi."
            } else {
                @Suppress("DEPRECATION")
                val dlDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Aslan").apply { mkdirs() }
                val outFile = File(dlDir, safeName)
                sourceFile.copyTo(outFile, overwrite = true)
                true to "İndirildi: ${outFile.absolutePath}"
            }
        }.getOrElse { err ->
            AppLogger.warn("Export", "Dosya İndirilenler klasörüne kopyalanamadı: ${err.message}")
            shareFile(context, sourceFile, mimeType)
        }
    }

    fun openFile(context: Context, file: File, mimeType: String = guessMimeType(file.name)): Pair<Boolean, String> {
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Dosyayı Aç").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true to "${file.name} açılıyor."
        }.getOrElse { err ->
            false to "Dosya açılamadı: ${err.message}"
        }
    }

    fun shareFile(context: Context, file: File, mimeType: String = guessMimeType(file.name)): Pair<Boolean, String> {
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Dosyayı Paylaş").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true to "${file.name} paylaşım penceresi açıldı."
        }.getOrElse { err ->
            false to "Dosya paylaşılamadı: ${err.message}"
        }
    }

    fun listWorkspaceFiles(context: Context): List<File> {
        val workspace = File(File(context.filesDir, "aslan_home"), "workspace")
        if (!workspace.exists()) return emptyList()
        return workspace.listFiles()
            ?.filter { it.isFile }
            ?.sortedByDescending { it.lastModified() }
            ?.take(25)
            .orEmpty()
    }

    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "html", "htm" -> "text/html"
            "json" -> "application/json"
            "csv" -> "text/csv"
            "pdf" -> "application/pdf"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "mp4" -> "video/mp4"
            "mp3", "wav" -> "audio/*"
            "zip" -> "application/zip"
            else -> "text/plain"
        }
    }
}
