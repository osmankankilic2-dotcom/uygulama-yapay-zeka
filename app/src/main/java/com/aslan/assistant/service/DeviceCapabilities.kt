package com.aslan.assistant.service

import com.aslan.assistant.llm.ModelJob
import com.aslan.assistant.llm.forJob
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.aslan.assistant.agent.SensitiveDataMasker
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.LlmMessage
import com.aslan.assistant.llm.LlmProviderFactory
import com.aslan.assistant.llm.LlmRequest
import com.aslan.assistant.llm.ProviderType
import com.aslan.assistant.llm.SecureKeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File

@Serializable
data class DeviceCapabilitySettings(
    val autoReadIncomingNotifications: Boolean = false,
    val autoReadMessagingOnly: Boolean = true,
    val allowContactsAndCalls: Boolean = true,
    val allowSmsReading: Boolean = false,
    val allowCameraVision: Boolean = true,
    val allowHardwareControls: Boolean = true
)

data class ContactMatch(
    val displayName: String,
    val phoneNumber: String
)

enum class VisionMode(val title: String, val prompt: String) {
    INVOICE_RECEIPT(
        title = "Fatura / Fiş Oku",
        prompt = "Bu fotoğraftaki fatura veya fişi Türkçe olarak net ve konuşulabilir biçimde özetle: firma/kurum adı, tarih, son ödeme tarihi (varsa), toplam tutar ve önemli kalemleri söyle. Markdown ve madde işareti kullanma, akıcı cümlelerle anlat."
    ),
    READ_TEXT(
        title = "Yazı / Belge Oku",
        prompt = "Bu fotoğraftaki tüm okunabilir yazıları eksiksiz ve akıcı Türkçe ile oku. Parola veya kart numarası görünüyorsa tam rakamları okuma, yalnızca var olduğunu belirt. Markdown kullanma."
    ),
    DESCRIBE_SCENE(
        title = "Kameradaki Sahneyi Anlat",
        prompt = "Bu fotoğrafı görme engelli bir kullanıcıya anlatır gibi net, kısa ve faydalı Türkçe cümlelerle tarif et. Üzerinde yazı, ürün adı, son kullanma tarihi veya fiyat varsa mutlaka söyle. Markdown kullanma."
    )
}

object PhoneAndContactsManager {
    fun hasContactsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun hasCallPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    fun findContacts(context: Context, query: String): List<ContactMatch> {
        val clean = query.trim()
        if (clean.isBlank()) return emptyList()

        // Direct phone number entered
        val digits = clean.filter { it.isDigit() || it == '+' }
        if (clean.matches(Regex("""\+?[0-9 ()-]{7,24}""")) && digits.count(Char::isDigit) in 7..15) {
            return listOf(ContactMatch(displayName = digits, phoneNumber = digits))
        }

        if (!hasContactsPermission(context)) return emptyList()

        val normQuery = AppMatchEngine.normalize(clean)
        val matches = ArrayList<ContactMatch>()
        runCatching {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                    if (name.isBlank() || num.isBlank()) continue
                    val normName = AppMatchEngine.normalize(name)
                    if (normName == normQuery || normName.startsWith("$normQuery ") || normName.endsWith(" $normQuery")) {
                        matches.add(ContactMatch(name, num.trim()))
                    }
                }
            }
        }.onFailure { err ->
            AppLogger.error("Contacts", "Kişi araması başarısız", err)
        }
        return matches.sortedByDescending { AppMatchEngine.normalize(it.displayName) == normQuery }
            .distinctBy { it.phoneNumber.filter(Char::isDigit) }.take(5)
    }

    internal fun singleContact(matches: List<ContactMatch>, query: String): ContactMatch? {
        val exact = matches.filter { AppMatchEngine.normalize(it.displayName) == AppMatchEngine.normalize(query) }
        return if (exact.isNotEmpty()) exact.singleOrNull() else matches.singleOrNull()
    }

    const val CALL_PERMISSION_MESSAGE = "Telefonla arama izni yok. Ayarlar → Arama ve SMS bölümünden arama izni verin."
    @SuppressLint("MissingPermission")
    fun placeCall(context: Context, phoneNumber: String): Pair<Boolean, String> {
        val uri = Uri.parse("tel:${Uri.encode(phoneNumber.trim())}")
        if (!hasCallPermission(context)) return false to CALL_PERMISSION_MESSAGE
        val action = Intent.ACTION_CALL
        val intent = Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            val msg = "$phoneNumber için arama isteği telefona iletildi."
            AppLogger.info("Call", msg)
            true to msg
        }.getOrElse { err ->
            AppLogger.error("Call", "Arama başlatılamadı", err)
            false to "Arama başlatılamadı: ${err.message}"
        }
    }
}

object SmsReader {
    fun hasSmsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun readRecentInboxSummary(context: Context, limit: Int = 5): Pair<Boolean, String> {
        if (!SettingsStore.capabilitySettings.value.allowSmsReading) {
            return false to "SMS okuma özelliği ayarlarda kapalı. Ayarlar > Telefon Yetenekleri bölümünden açabilirsiniz."
        }
        if (!hasSmsPermission(context)) {
            return false to "SMS okuma izni verilmemiş. Ayarlar > Telefon Yetenekleri bölümünden SMS izni verin."
        }
        val maskOn = SettingsStore.securitySettings.value.maskSensitiveData
        val lines = ArrayList<String>()
        runCatching {
            val projection = arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY)
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    val sender = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else "Bilinmeyen"
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    val safeBody = SensitiveDataMasker.mask(body, maskOn).replace('\n', ' ').take(120)
                    lines.add("$sender gönderdi: $safeBody")
                    count++
                }
            }
        }.onFailure { err ->
            AppLogger.error("SMS", "SMS okunamadı", err)
            return false to "SMS mesajları okunamadı: ${err.message}"
        }
        return if (lines.isEmpty()) {
            true to "Gelen kutusunda okunacak SMS bulunamadı."
        } else {
            true to lines.joinToString(". ")
        }
    }
}

object DeviceHardwareController {
    @Volatile
    private var torchOn: Boolean = false

    fun setFlashlight(context: Context, enable: Boolean): Pair<Boolean, String> {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return false to "Kamera servisi bulunamadı."
        return runCatching {
            val rearFlashId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val isBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && isBack
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false to "Bu cihazda el feneri destekleyen flaş bulunamadı."

            cm.setTorchMode(rearFlashId, enable)
            torchOn = enable
            val msg = if (enable) "El feneri açıldı." else "El feneri kapatıldı."
            AppLogger.info("Hardware", msg)
            true to msg
        }.getOrElse { err ->
            AppLogger.error("Hardware", "Fener değiştirilemedi", err)
            false to "El feneri kontrol edilemedi: ${err.message}"
        }
    }

    fun isTorchOn(): Boolean = torchOn

    fun adjustVolume(context: Context, direction: Int, mute: Boolean = false): Pair<Boolean, String> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false to "Ses yöneticisi bulunamadı."
        return runCatching {
            if (mute) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                true to "Medya sesi kapatıldı."
            } else {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
                val label = if (direction == AudioManager.ADJUST_RAISE) "Ses artırıldı." else "Ses kısıldı."
                true to label
            }
        }.getOrElse { err ->
            false to "Ses seviyesi ayarlanamadı: ${err.message}"
        }
    }

    fun readBatteryStatus(context: Context): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val charging = bm?.isCharging == true
        return if (pct in 0..100) {
            val state = if (charging) "şarj oluyor" else "pil üzerinde"
            "Pil seviyeniz yüzde $pct, cihaz şu an $state."
        } else {
            "Pil seviyesi okunamadı."
        }
    }

    fun setAlarm(context: Context, hour: Int, minute: Int, label: String = "Aslan Alarm"): Pair<Boolean, String> {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true to "Saat %02d:%02d için alarm ayarlandı.".format(hour, minute)
        }.getOrElse { err ->
            false to "Alarm kurulamadı: ${err.message}"
        }
    }

    fun setTimer(context: Context, seconds: Int, label: String = "Aslan Zamanlayıcı"): Pair<Boolean, String> {
        val safeSec = seconds.coerceIn(1, 86_400)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, safeSec)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            val mins = safeSec / 60
            val rem = safeSec % 60
            val desc = if (mins > 0 && rem == 0) "$mins dakikalık" else "$safeSec saniyelik"
            true to "$desc zamanlayıcı başlatıldı."
        }.getOrElse { err ->
            false to "Zamanlayıcı kurulamadı: ${err.message}"
        }
    }
}

object VisionAnalyzer {
    fun createTempCameraUri(context: Context): Uri {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    fun cleanupTempCameraCache(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, "camera")
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    suspend fun analyzePhotoUri(
        context: Context,
        uri: Uri,
        mode: VisionMode,
        customQuestion: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val jpegBytes = try {
            runCatching { compressUriToJpeg(context, uri, maxDim = 960, quality = 72) }.getOrNull()
        } finally {
            // Immediately remove any temporary camera file from device storage
            cleanupTempCameraCache(context)
        } ?: return@withContext (false to "Fotoğraf okunamadı veya sıkıştırılamadı.")

        try {
            val llmSettings = SettingsStore.llmSettings.value.forJob(ModelJob.VISION)
            val provider = when {
                llmSettings.activeProvider == ProviderType.FAKE_LOCAL_TEST ->
                    return@withContext (false to "Fotoğraf okumak için Ayarlar > Yapay Zekâ bölümünden görsel destekli bir sağlayıcı (Gemini, OpenAI, Anthropic, OpenRouter vb.) seçin.")
                llmSettings.activeProvider == ProviderType.DEFAULT_ENDPOINTS &&
                    SecureKeyStore.hasKey(SecureKeyStore.SLOT_GEMINI) ->
                    LlmProviderFactory.createActiveProvider(llmSettings.copy(activeProvider = ProviderType.GEMINI))
                else -> LlmProviderFactory.createActiveProvider(llmSettings)
            }

            val prompt = customQuestion?.takeIf { it.isNotBlank() } ?: mode.prompt
            runCatching {
                val response = provider.complete(
                    LlmRequest(
                        systemPrompt = "Sen görme desteği ve belge/fatura analizi yapan yardımcı bir Türkçe asistansın. Kısa, doğru ve sesli okumaya uygun Türkçe yanıt ver.",
                        messages = listOf(LlmMessage("user", prompt)),
                        temperature = 0.2f,
                        maxTokens = 600,
                        timeoutSec = 40,
                        screenshotJpegBytes = jpegBytes
                    )
                )
                AppLogger.info("Vision", "${mode.title} tamamlandı (${response.providerName}, ${response.latencyMs} ms; görsel RAM'den silindi).")
                true to response.content.trim()
            }.getOrElse { err ->
                AppLogger.error("Vision", "Görüntü analizi başarısız", err)
                false to "Görüntü analiz edilemedi (${provider.providerName}): ${err.message}. Görsel destekli bir model (örn. Gemini Flash veya GPT-4o) seçtiğinizden emin olun."
            }
        } finally {
            jpegBytes.fill(0)
        }
    }

    private fun compressUriToJpeg(context: Context, uri: Uri, maxDim: Int, quality: Int): ByteArray? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var sample = 1
        while (boundsOpts.outWidth / sample > maxDim * 2 || boundsOpts.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

        val maxSide = maxOf(decoded.width, decoded.height)
        val scaled = if (maxSide > maxDim) {
            val scale = maxDim.toFloat() / maxSide.toFloat()
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else decoded
        if (scaled !== decoded) decoded.recycle()

        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        scaled.recycle()
        return out.toByteArray()
    }
}
