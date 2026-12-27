package com.aslan.assistant.service

import android.Manifest
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.agent.FastCommandRouter
import com.aslan.assistant.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class ContactReminder(
    val phone: String,
    val message: String? = null,
    val sms: Boolean = false,
    val automatic: Boolean = false
) {
    fun dispatch(context: Context, id: Int) {
        if (!SettingsStore.capabilitySettings.value.allowContactsAndCalls) return
        val fullAuthority = SettingsStore.securitySettings.value.effectiveScreenFullAutonomous
        val error = if (automatic && fullAuthority) startAutomatic(context, id) else "Bildirimden tamamlayabilirsiniz."
        if (error != null) notify(context, id, error)
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun startAutomatic(context: Context, id: Int): String? {
        if (message == null) {
            val telecom = context.getSystemService(TelecomManager::class.java)
                ?: return "Telefon hizmeti kullanılamıyor."
            if (!PhoneAndContactsManager.hasCallPermission(context)) return "Telefon izni gerekiyor."
            return try {
                if (PhoneNumberUtils.isEmergencyNumber(phone)) return "Acil numarayı kendiniz arayın."
                telecom.placeCall(Uri.fromParts("tel", phone, null), Bundle())
                null
            } catch (e: RuntimeException) {
                AppLogger.warn("Routines", "Otomatik arama başlatılamadı (${e.javaClass.simpleName}).")
                "Android otomatik aramayı başlatamadı."
            }
        }
        if (!sms || !hasSmsSendPermission(context)) return "Otomatik SMS için gönderme izni gerekiyor."
        val manager = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
        if (manager == null) return "SMS hizmeti kullanılamıyor."
        return try {
            val parts = manager.divideMessage(message)
            val callbacks = ArrayList<PendingIntent>(parts.size)
            parts.indices.forEach { part ->
                val intent = Intent(context, SmsSendResultReceiver::class.java).apply {
                    data = Uri.parse("aslan-sms://result/$id/$part")
                }
                callbacks.add(PendingIntent.getBroadcast(context, id, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
            if (parts.size == 1) manager.sendTextMessage(phone, null, message, callbacks.first(), null)
            else manager.sendMultipartTextMessage(phone, null, parts, callbacks, null)
            null
        } catch (e: RuntimeException) {
            AppLogger.warn("Routines", "Otomatik SMS gönderilemedi (${e.javaClass.simpleName}).")
            "Android otomatik SMS’i gönderemedi."
        }
    }

    private fun notify(context: Context, id: Int, detail: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val action = if (message == null) Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null))
        else if (sms) Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", phone, null)).putExtra("sms_body", message)
        else Intent(Intent.ACTION_VIEW, Uri.Builder().scheme("https").authority("wa.me")
            .appendPath(FastCommandRouter.normalizePhoneForWhatsApp(phone))
            .appendQueryParameter("text", message).build()).setPackage("com.whatsapp")
        val pending = PendingIntent.getActivity(context, id, action,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Arama ve mesaj hatırlatmaları", NotificationManager.IMPORTANCE_HIGH))
        manager.notify(CHANNEL, id, Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentTitle(if (message == null) "Arama zamanı" else if (sms) "SMS taslağı hazır" else "WhatsApp mesajı hazır")
            .setContentText(detail)
            .setContentIntent(pending).setAutoCancel(true).build())
    }

    companion object {
        fun hasSmsSendPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

        private const val CHANNEL = "contact_reminders"
        private val call = Regex("""^(.+?)\s+(?:ara|telefon et)[.!?]?$""", RegexOption.IGNORE_CASE)
        private val draft = Regex("""^(?:sms|whatsapp)(?:['’]?(?:tan|dan|ta|da))?\s+(.+?)(?:['’](?:ya|ye|a|e)|:|\s+kişisine)\s+(.+?)\s+(?:yaz|(?:mesaj\s+)?(?:gönder|gonder|at))[.!?]?$""", RegexOption.IGNORE_CASE)

        internal fun parse(text: String): Pair<String, String?>? {
            val action = text.trim()
            draft.matchEntire(action)?.let { return it.groupValues[1] to it.groupValues[2] }
            val name = call.matchEntire(action)?.groupValues?.get(1) ?: return null
            if (!com.aslan.assistant.agent.CommandIntent.isPhoneCall(action) || name.startsWith("SMS ", true)) return null
            return name.substringBefore("'").substringBefore("’").trim() to null
        }

        private val immediateIds = AtomicInteger(-1)
        private val smsCommand = Regex("""^sms(?:['’]?(?:tan|dan|ta|da))?\s""", RegexOption.IGNORE_CASE)

        fun isSmsCommand(command: String) = smsCommand.containsMatchIn(command.trim())

        suspend fun sendSmsNow(context: Context, command: String, approved: Boolean = false): String? {
            val action = command.trim()
            if (!smsCommand.containsMatchIn(action)) return null
            val (name, body) = parse(action)
                ?: return "Alıcıyı ve mesajı belirtin. Örnek komut “SMS Ayşe: Yoldayım gönder”."
            if (body == null || body.isBlank() || body.length > 1600) return "1–1600 karakterlik bir SMS yazın."
            if (!SettingsStore.capabilitySettings.value.allowContactsAndCalls) return "Kişiler ve arama özelliği kapalı."
            val phone = withContext(Dispatchers.IO) { resolvePhone(context, name) }
                ?: return "Kişiyi tek bir numarayla eşleştiremedim. Kişiler iznini kontrol edin, tam ad veya numara yazın."
            if (!approved && !SettingsStore.securitySettings.value.effectiveScreenFullAutonomous) {
                if (!SettingsStore.llmSettings.value.allowCrossAppNavigation) return "SMS taslağını açmak için uygulamalar arası geçiş izni gerekir."
                val draft = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", phone, null))
                    .putExtra("sms_body", body).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return runCatching {
                    context.startActivity(draft)
                    "SMS taslağı açıldı."
                }.getOrElse { "SMS taslağı açılamadı." }
            }
            val request = ContactReminder(phone, body, sms = true, automatic = true)
            return request.startAutomatic(context, immediateIds.getAndDecrement())
                ?: "SMS gönderilmek üzere Android’e iletildi."
        }

        private fun resolvePhone(context: Context, name: String): String? {
            val direct = name.matches(Regex("""\+?[0-9 ()-]{7,24}"""))
            if (!direct && !PhoneAndContactsManager.hasContactsPermission(context)) return null
            val person = PhoneAndContactsManager.findContacts(context, name)
                .singleOrNull { direct || AppMatchEngine.normalize(it.displayName) == AppMatchEngine.normalize(name) }
                ?: return null
            val digits = person.phoneNumber.filter(Char::isDigit)
            if (digits.length !in 7..15) return null
            return if (person.phoneNumber.startsWith("+")) "+$digits" else digits
        }

        suspend fun schedule(context: Context, command: String): String? {
            val time = FastCommandRouter.parseNaturalTurkishSchedule(command) ?: return null
            val action = time.remainingAction
            val sms = smsCommand.containsMatchIn(action)
            val (name, body) = parse(action) ?: return if (sms || action.startsWith("whatsapp", true))
                "Örnek komut • Saat 18:30 WhatsApp Ali’ye eve geldim yaz. Kişi adından sonra iki nokta da kullanabilirsiniz." else null
            if (!SettingsStore.capabilitySettings.value.allowContactsAndCalls) return "Kişiler ve arama özelliği kapalı."
            if (!sms && body != null && runCatching { context.packageManager.getPackageInfo("com.whatsapp", 0) }.isFailure) return "WhatsApp bulunamadı. Hatırlatma kurulmadı."
            val fullAuthority = SettingsStore.securitySettings.value.effectiveScreenFullAutonomous
            val automatic = fullAuthority && (body == null || sms)
            if (automatic && body == null && !PhoneAndContactsManager.hasCallPermission(context))
                return "Telefonla arama izni yok. Ayarlar → Arama ve SMS bölümünden izin verin. Görev kaydedilmedi."
            if (automatic && sms && !hasSmsSendPermission(context))
                return "SMS gönderme izni yok. Ayarlar → Arama ve SMS bölümünden izin verin. Görev kaydedilmedi."
            val nm = context.getSystemService(NotificationManager::class.java)
            if (!automatic && (!nm.areNotificationsEnabled() || nm.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE))
                return "Önce Aslan bildirimlerini açın. Hatırlatma kurulmadı."
            val phone = withContext(Dispatchers.IO) { resolvePhone(context, name) }
                ?: return "Kişiyi tek bir numarayla eşleştiremedim. Kişiler iznini kontrol edin, tam ad veya numara yazın."
            if (sms && body != null && body.length > 1600) return "SMS metni çok uzun. En fazla 1600 karakter kullanın."
            if (automatic && body == null && PhoneNumberUtils.isEmergencyNumber(phone))
                return "Acil numara zamanlanamaz."
            val reminder = ContactReminder(phone, body, sms, automatic)
            val label = when {
                body == null -> "Arama"
                sms && automatic -> "SMS gönderimi"
                sms -> "SMS taslağı"
                else -> "WhatsApp taslağı"
            }
            AutomationRoutineManager.addRoutine(context, label, time.hour, time.minute,
                RoutineActionType.NOTIFY_AND_SPEAK, "", time.repeatDaily, reminder)
            val timeLabel = "%02d:%02d".format(time.hour, time.minute)
            return if (automatic) "$timeLabel için $label kaydedildi. Telefon izni ve Tam Yetki açık kaldığında otomatik çalışır. Android zamanlamayı geciktirebilir."
            else "$timeLabel için $label kaydedildi. Bildirime dokunup işlemi tamamlayın. Android zamanlamayı geciktirebilir."
        }
    }
}

class SmsSendResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (resultCode == Activity.RESULT_OK) return
        if (intent.data?.pathSegments?.firstOrNull()?.toIntOrNull() == null) return
        AppLogger.warn("Routines", "SMS gönderme hatası (kod $resultCode).")
        AssistantForegroundService.postResultFeedback(
            context, "SMS gönderilemedi", "SIM seçimini, hattınızı ve mesaj gönderme iznini kontrol edin. Tekrar göndermeden önce mesajlarınızı kontrol edin."
        )
    }
}
