package com.aslan.assistant.agent

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.service.AccessibilityAction
import com.aslan.assistant.service.AppLauncher
import com.aslan.assistant.service.AppMatchEngine
import com.aslan.assistant.service.AslanAccessibilityService
import com.aslan.assistant.service.AslanNotificationListenerService
import com.aslan.assistant.service.AutomationRoutineManager
import com.aslan.assistant.service.BatteryHealthAnalyzer
import com.aslan.assistant.service.ContactMatch
import com.aslan.assistant.service.DeviceHardwareController
import com.aslan.assistant.service.DeviceRingerController
import com.aslan.assistant.service.GoogleWorkspaceTools
import com.aslan.assistant.service.HotspotAndDataLimitMonitor
import com.aslan.assistant.service.LocationAndRulesEngine
import com.aslan.assistant.service.LocationTriggerEvent
import com.aslan.assistant.service.PhoneAndContactsManager
import com.aslan.assistant.service.ProductivityTools
import com.aslan.assistant.service.RoutineActionType
import com.aslan.assistant.service.ScrollDirection
import com.aslan.assistant.service.SmsReader
import kotlinx.coroutines.delay
import java.net.URLEncoder
import java.util.Calendar

sealed interface FastRouteResult {
    /** Handled completely locally in <50 ms without any LLM roundtrip. */
    data class Completed(val message: String) : FastRouteResult

    /** Requires explicit user confirmation before executing a sensitive native action (e.g. calling someone). */
    data class ConfirmCall(val contact: ContactMatch, val promptMessage: String) : FastRouteResult

    data class ConfirmSms(val command: String) : FastRouteResult

    data class ConfirmTerminal(
        val command: String,
        val target: com.aslan.assistant.service.TerminalExecutionTarget,
        val prompt: String,
        val ruleKey: String
    ) : FastRouteResult

    /** Opened the target app/chat locally first, now hand remaining sub-goal to LLM agent loop. */
    data class AppPreOpenedContinueToLlm(val openedAppMessage: String, val remainingGoal: String) : FastRouteResult

    /** Not a simple local intent; send directly to LLM agent loop. */
    data object DelegateToLlm : FastRouteResult
}

/**
 * Ultra-fast (<50 ms) local command engine so everyday Android, Media, Ringer, Location,
 * Scheduled Lock-Screen, Hotspot Limit, Settings Panels, Google Workspace/Photos, Compound commands,
 * and WhatsApp direct send execute immediately without slow LLM roundtrips.
 */
object FastCommandRouter {
    internal fun explicitLaunch(goal: String): String? {
        val normalized = AppMatchEngine.normalize(goal).trimEnd('.')
            .replace(Regex(""" (?:acar|acabilir) misin$"""), " ac")
        return Regex("""^(?:lutfen )?(.+?) uygulamasini (?:bir |bi )?(?:ac|baslat)(?: lutfen)?$""")
            .matchEntire(normalized)?.groupValues?.get(1)
    }
    private val compoundSeparators = listOf(" ve ", ", ", " sonra ", " ardından ")
    private val openAppRegex = Regex("""^(.+?)(?:'?[ıiuü]y?[ıiuü]?)?\s+(?:uygulamasını\s+|uygulamasini\s+)?(?:aç|ac|başlat|baslat)$""")
    private val callRegex = Regex("""^(.+?)\s+(?:ara|telefon et|çağrı yap|cagri yap)[.!?]?$""")
    private val alarmRegex = Regex("""(?:saat\s+)?(\d{1,2})[:.](\d{2})(?:'?[ae])?\s*.*alarm""")
    private val timerMinRegex = Regex("""(\d{1,3})\s*(?:dakika|dk)\w*.*(?:zamanlayıcı|zamanlayici|sayaç|sayac|timer)""")
    private val timerSecRegex = Regex("""(\d{1,4})\s*(?:saniye|sn)\w*.*(?:zamanlayıcı|zamanlayici|sayaç|sayac|timer)""")
    private val youtubeSearchRegex = Regex("""^youtube(?:'?da|da|\s+da)?\s+(.+?)\s+(?:ara|bul|ac|aç)$""", RegexOption.IGNORE_CASE)
    private val googleSearchRegex = Regex("""^(?:google(?:'?da|da|\s+da)?|internette|webde|chrome(?:'?da|da)?)\s+(.+?)\s+(?:ara|bul|ac|aç)$""", RegexOption.IGNORE_CASE)
    private val mapsNavRegex = Regex("""^(.+?)(?:'?(?:e|a|ye|ya))?\s+(?:yol tarifi|rota|navigasyon|götür|gotur)(?:\s+(?:al|ac|aç|başlat|baslat|çiz|ciz))?$""", RegexOption.IGNORE_CASE)
    private val mapsSearchRegex = Regex("""^harita(?:da|larda)?\s+(.+?)\s+(?:ara|bul|göster|goster)$""", RegexOption.IGNORE_CASE)
    private val spotifySearchRegex = Regex("""^spotify(?:'?da|da|\s+da)?\s+(.+?)\s+(?:ara|çal|cal|ac|aç|oynat)$""", RegexOption.IGNORE_CASE)
    private val terminalRunRegex = Regex("""^(?:terminalde|kabukta|ubuntu(?:'?da|da)?|termux(?:'?ta|ta)?)\s+(.+?)(?:\s+(?:çalıştır|calistir|yap|uygula))?$""", RegexOption.IGNORE_CASE)
    private val savePlaceRegex = Regex("""(?:burayı|burayi|bu konumu|konumumu)\s+(.+?)\s+olarak\s+kaydet""", RegexOption.IGNORE_CASE)
    private val locationRuleRegex = Regex("""^(.+?)(?:'?(?:e|a|ye|ya|de|da|den|dan|ten|tan))?\s+(geldiğimde|geldigimde|gelince|varınca|varinca|girdiğimde|girdigimde|çıktığımda|ciktigimda|çıkınca|cikinca|ayrılınca|ayrilinca)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val hotspotLimitRegex = Regex("""(\d{1,5})\s*(mb|gb|megabayt|gigabayt)\s*.*(?:paylaşım|paylasim|hotspot|veri)\s*.*(?:sınır|sinir|limit|koy|yap|ayarla)""", RegexOption.IGNORE_CASE)
    private val whatsappDirectRegex = Regex("""^whatsapp(?:['’]?(?:ta|tan|da|dan)|['’]?ı\s+aç\s*(?:ve|,)?)?\s+(.{2,55}?)(?:['’](?:ye|ya|e|a)|:|\s+kişisine)\s+(.+?)\s+(?:yaz|(?:mesaj\s+)?(?:gönder|gonder|at))[.!]?$""", RegexOption.IGNORE_CASE)
    internal fun whatsappDraft(input: String): Pair<String,String>? =
        whatsappDirectRegex.matchEntire(input.trim())?.let { it.groupValues[1].trim() to it.groupValues[2].trim() }

    /**
     * Fast pure check used by SpeechController to commit complete everyday commands in ~180 ms!
     */
    fun isInstantSelfContainedCommand(raw: String): Boolean {
        val trimmed = raw.trim()
        val norm = AppMatchEngine.normalize(trimmed)
        if (norm.length < 4) return false
        return norm in INSTANT_FIXED_COMMANDS ||
            openAppRegex.matches(norm) ||
            youtubeSearchRegex.matches(trimmed) ||
            googleSearchRegex.matches(trimmed) ||
            mapsNavRegex.matches(trimmed) ||
            mapsSearchRegex.matches(trimmed) ||
            spotifySearchRegex.matches(trimmed) ||
            alarmRegex.containsMatchIn(norm) ||
            timerMinRegex.containsMatchIn(norm) ||
            timerSecRegex.containsMatchIn(norm)
    }

    private val INSTANT_FIXED_COMMANDS = setOf(
        "feneri ac", "flasi ac", "el fenerini ac", "isigi ac", "fener ac",
        "feneri kapat", "flasi kapat", "el fenerini kapat", "isigi kapat", "fener kapat",
        "telefonu sessize al", "sessize al", "sessiz moda al", "titresime al", "telefonu titresime al",
        "sesi normale al", "telefonu normale al", "sessizden cikar", "sesi artir", "sesi kis",
        "muzigi durdur", "sarkiyi durdur", "muzigi baslat", "sonraki sarki", "onceki sarki",
        "bildirimleri temizle", "tum bildirimleri temizle", "bildirimleri oku", "ekrani oku",
        "geri", "geri git", "ana ekran", "ana ekrana don", "son uygulamalar",
        "neredeyim", "pil durumu", "sarj durumu", "sistem bilgisi"
    )

    // Natural Turkish schedule patterns:
    // - "saat 22:00'de telefonu sessize al" / "her gün saat 22'de sessize al"
    // - "akşam 10'da telefonu sessize al" / "sabah 8 buçukta sesi normale al"
    // - "15 dakika sonra bana ilacı hatırlat"
    private val explicitHourMinRegex = Regex(
        """(?:her\s+gün\s+|her\s+gun\s+)?(?:(sabah|öğle|ogle|öğlen|oglen|akşam|aksam|gece)\s+)?(?:saat\s+)?(\d{1,2})(?:[:.](\d{2})|\s+buçuk|\s+bucuk)?(?:'?(?:de|da|te|ta|e|a))?\s+(.+)""",
        RegexOption.IGNORE_CASE
    )
    private val relativeMinRoutineRegex = Regex(
        """(\d{1,3})\s*(?:dakika|dk)\s+sonra\s+(.+)""",
        RegexOption.IGNORE_CASE
    )

    data class ParsedTimeAndRest(
        val hour: Int,
        val minute: Int,
        val remainingAction: String,
        val repeatDaily: Boolean
    )

    /** Pure, unit-tested natural Turkish time extractor for scheduled voice routines. */
    internal fun parseNaturalTurkishSchedule(
        rawText: String,
        nowHour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        nowMinute: Int = Calendar.getInstance().get(Calendar.MINUTE)
    ): ParsedTimeAndRest? {
        val trimmed = rawText.trim()
        val norm = AppMatchEngine.normalize(trimmed)
        if (norm.startsWith("whatsapp ") || norm.startsWith("whatsapptan ") || norm.startsWith("sms ") ||
            norm.startsWith("smsten ") || norm.startsWith("smstan ")) return null
        if (norm.contains("alarm") || norm.contains("zamanlayici") || norm.contains("sayac") || norm.contains("timer")) {
            return null
        }

        // 1. Relative: "15 dakika sonra telefonu sessize al"
        relativeMinRoutineRegex.find(trimmed)?.let { m ->
            val addMin = m.groupValues[1].toIntOrNull() ?: return null
            val rest = m.groupValues[2].trim()
            if (addMin in 1..720 && rest.isNotBlank()) {
                val totalMin = (nowHour * 60 + nowMinute + addMin) % (24 * 60)
                return ParsedTimeAndRest(
                    hour = totalMin / 60,
                    minute = totalMin % 60,
                    remainingAction = rest,
                    repeatDaily = false
                )
            }
        }

        // 2. Explicit clock / Turkish period: "akşam 10'da...", "sabah 8 buçukta...", "saat 22:30'da..."
        val hasTimeCue = norm.contains("saat ") ||
            norm.startsWith("aksam ") || norm.startsWith("sabah ") ||
            norm.startsWith("gece ") || norm.startsWith("oglen ") ||
            norm.startsWith("ogle ") || norm.startsWith("her gun ") ||
            Regex("""\b\d{1,2}[:.]\d{2}\b""").containsMatchIn(trimmed)
        if (!hasTimeCue) return null

        explicitHourMinRegex.find(trimmed)?.let { m ->
            val period = AppMatchEngine.normalize(m.groupValues[1])
            var h = m.groupValues[2].toIntOrNull() ?: return null
            val minStr = m.groupValues[3]
            val fullMatchLower = m.value.lowercase()
            val min = when {
                minStr.isNotBlank() -> minStr.toIntOrNull() ?: 0
                fullMatchLower.contains("buçuk") || fullMatchLower.contains("bucuk") -> 30
                else -> 0
            }
            val rest = m.groupValues[4].trim()
            if (rest.length < 3 || h !in 0..23 || min !in 0..59) return null

            if (period in setOf("aksam", "gece") && h in 1..11) {
                h = if (h == 12) 0 else h + 12
            } else if ((period == "ogle" || period == "oglen") && h in 1..6) {
                h += 12
            } else if (period == "gece" && h == 12) {
                h = 0
            }

            val repeatDaily = norm.contains("her gun") || norm.contains("her aksam") ||
                norm.contains("her sabah") || norm.contains("her gece")
            return ParsedTimeAndRest(hour = h, minute = min, remainingAction = rest, repeatDaily = repeatDaily)
        }
        return null
    }

    private val chargeAnnouncement = Regex(
        """^(?:telefonu(?:mu)?\s+)?(?:şarja|sarja)\s+(taktığımda|taktigimda|takınca|takinca|takıldığında|takildiginda)\s+(.+?)\s+(?:söyle(?:sene|sin)?|soyle(?:sene|sin)?|oku(?:sun)?)[.!?]?$""",
        RegexOption.IGNORE_CASE
    )
    private val unplugAnnouncement = Regex(
        """^(?:telefonu(?:mu)?\s+)?(?:şarjdan|sarjdan)\s+(çıkardığımda|cikardigimda|çıkarınca|cikarinca)\s+(.+?)\s+(?:söyle(?:sene|sin)?|soyle(?:sene|sin)?|oku(?:sun)?)[.!?]?$""",
        RegexOption.IGNORE_CASE
    )

    fun saveChargeAnnouncement(context: Context, command: String): String? {
        val action = command.trim()
        val connect = chargeAnnouncement.matchEntire(action)
        val match = connect ?: unplugAnnouncement.matchEntire(action) ?: return null
        val phrase = match.groupValues[2].trim().trim('"', '“', '”', '\'').trim()
        if (phrase.isEmpty() || phrase.length > 200) return "Şarj duyurusu için 1–200 karakterlik bir cümle söyleyin."
        SettingsStore.updateTriggerSettings { settings ->
            if (connect != null) settings.copy(chargeSpeech = true, plugPhrase = phrase)
            else settings.copy(chargeSpeech = true, unplugPhrase = phrase)
        }
        com.aslan.assistant.service.ChargeAnnouncementService.update(context)
        val saved = SettingsStore.triggerSettings.value
        if ((if (connect != null) saved.plugClip else saved.unplugClip).file.isNotBlank())
            return "Cümleyi kaydettim. Öncelik seçtiğiniz ses dosyasında. Cümleyi duymak için şarj ayarlarından kaydı kaldırın."
        return if (connect != null) "Şarja takılınca okunacak cümleyi kaydettim."
        else "Şarjdan çıkarılınca okunacak cümleyi kaydettim."
    }

    suspend fun tryHandle(
        context: Context,
        rawGoal: String,
        service: AslanAccessibilityService?,
        allowCompoundSplit: Boolean = true,
        confirmEachPhoneAction: (suspend (String) -> Boolean)? = null
    ): FastRouteResult {
        val cleanGoal = rawGoal.trim()
        CommandIntent.terminalTarget(cleanGoal)?.let { target ->
            val cfg = SettingsStore.terminalSettings.value
            if (!cfg.terminalEnabled || !cfg.allowAgentTerminalExecution)
                return FastRouteResult.Completed("Aslan’ın terminal erişimi kapalı. Terminal ve OpenCode ayarlarından açabilirsiniz.")
            val command = CommandIntent.literalCommand(cleanGoal) ?: return FastRouteResult.DelegateToLlm
            val confirm = RiskGuard.checkTerminalConfirmationNeeded(command, SettingsStore.securitySettings.value)
            if (confirm != null) return FastRouteResult.ConfirmTerminal(command, target, target.displayLabel + "\n" + com.aslan.assistant.service.commandPurpose(command) + "\n" + confirm.first, confirm.second)
            val result = com.aslan.assistant.service.AslanTerminalEngine.runCommand(context, command, target)
            return FastRouteResult.Completed(result.report(command))
        }
        val scheduled = parseNaturalTurkishSchedule(cleanGoal)
        val scheduling = scheduled != null
        val isCharge = chargeAnnouncement.matches(cleanGoal) || unplugAnnouncement.matches(cleanGoal)
        val namedApp = if (!scheduling) explicitLaunch(cleanGoal) else null
        val recognized = namedApp != null || CommandIntent.screenQuery(cleanGoal) || isCharge || scheduling || isInstantSelfContainedCommand(cleanGoal)
        if (confirmEachPhoneAction != null && recognized &&
            !com.aslan.assistant.service.ContactReminder.isSmsCommand(cleanGoal) &&
            !terminalRunRegex.matches(cleanGoal) &&
            !confirmEachPhoneAction(cleanGoal)
        ) return FastRouteResult.Completed("İşlem iptal edildi.")
        if (CommandIntent.screenQuery(cleanGoal)) {
            if (service == null) return FastRouteResult.Completed("Ekranı okuyamıyorum. Aslan ekran kontrolünü ve Android erişilebilirlik hizmetini kontrol edin.")
            val snap = service.captureScreen(includeSelfApp = true)
            if (snap.status != com.aslan.assistant.service.ScreenReadStatus.OK || snap.packageName != AppLauncher.foreground())
                return FastRouteResult.Completed("Ön plandaki ekranın içeriğini doğrulayamadım.")
            val spoken = snap.nodes.asSequence().filter { !it.isPassword }
                .mapNotNull { it.text?.takeIf(String::isNotBlank) ?: it.contentDescription }
                .filter(String::isNotBlank).distinct().take(15).joinToString(", ")
            return FastRouteResult.Completed(if (spoken.isBlank()) "Ekranda okunabilir yazı bulamadım."
                else "Ekranda okuyabildiklerim: " + SensitiveDataMasker.mask(spoken, SettingsStore.securitySettings.value.maskSensitiveData))
        }
        if (namedApp != null && SettingsStore.llmSettings.value.allowCrossAppNavigation) {
            return FastRouteResult.Completed(AppLauncher.launchByNameOrPackage(context, namedApp).message)
        }
        saveChargeAnnouncement(context, rawGoal)?.let { return FastRouteResult.Completed(it) }
        com.aslan.assistant.service.ContactReminder.schedule(context, rawGoal)?.let {
            return FastRouteResult.Completed(it)
        }
        if (scheduled != null && CommandIntent.terminalTarget(scheduled.remainingAction) != null) {
            val cfg = SettingsStore.terminalSettings.value
            if (!cfg.terminalEnabled || !cfg.allowAgentTerminalExecution)
                return FastRouteResult.Completed("Terminal erişimi kapalı. Zamanlama kaydedilmedi.")
            val command = CommandIntent.literalCommand(scheduled.remainingAction)
            val description = command?.let { com.aslan.assistant.service.commandPurpose(it) }
                ?: "Aslan bu isteğe uygun komutu çalıştırma saatinde hazırlayacak."
            AutomationRoutineManager.addRoutine(context, scheduled.remainingAction.take(36), scheduled.hour, scheduled.minute,
                RoutineActionType.RUN_ASLAN_TASK, scheduled.remainingAction, scheduled.repeatDaily)
            val whenText = if (scheduled.repeatDaily) "Her gün" else "Bir kez"
            return FastRouteResult.Completed("%s %02d:%02d • %s\n%s\nTerminal için seçtiğiniz onay ayarı çalıştırma anında uygulanır."
                .format(whenText, scheduled.hour, scheduled.minute, scheduled.remainingAction, description))
        }
        val security = SettingsStore.securitySettings.value
        if (com.aslan.assistant.service.ContactReminder.isSmsCommand(rawGoal)) {
            val recipient = com.aslan.assistant.service.ContactReminder.parse(rawGoal)?.first
                ?: return FastRouteResult.Completed("Alıcı ve metni belirtin. Örnek • SMS Ali: Yoldayım gönder")
            if (!SettingsStore.capabilitySettings.value.allowContactsAndCalls)
                return FastRouteResult.Completed("Kişiler ve arama özelliği kapalı.")
            if (!com.aslan.assistant.service.ContactReminder.hasSmsSendPermission(context))
                return FastRouteResult.Completed("SMS gönderme izni yok. Ayarlar → Arama ve SMS bölümünden izin verin.")
            if (!recipient.matches(Regex("""\+?[0-9 ()-]{7,24}""")) && !PhoneAndContactsManager.hasContactsPermission(context))
                return FastRouteResult.Completed("Kişiler izni yok. İzin verin veya telefon numarasını yazın.")
            if (!security.effectiveScreenFullAutonomous) return FastRouteResult.ConfirmSms(rawGoal)
        }
        com.aslan.assistant.service.ContactReminder.sendSmsNow(context, rawGoal)?.let {
            return FastRouteResult.Completed(it)
        }
        val wantsCall = CommandIntent.isPhoneCall(cleanGoal)
        if (wantsCall && !SettingsStore.capabilitySettings.value.allowContactsAndCalls)
            return FastRouteResult.Completed("Kişiler ve arama özelliği kapalı. Ayarlar → Arama ve SMS bölümünü açın.")
        if (wantsCall && !PhoneAndContactsManager.hasCallPermission(context))
            return FastRouteResult.Completed(PhoneAndContactsManager.CALL_PERMISSION_MESSAGE)
        if (!SettingsStore.llmSettings.value.fastLocalPathEnabled && !wantsCall && !cleanGoal.startsWith("whatsapp", true)) {
            return FastRouteResult.DelegateToLlm
        }

        val trimmed = rawGoal.trim()
        val norm = AppMatchEngine.normalize(trimmed).trimEnd('.')
            .replace(Regex(""" (?:acar|acabilir) misin$"""), " ac")
        val caps = SettingsStore.capabilitySettings.value
        // A phone intent must never fall through to unrelated screen actions.
        if (caps.allowContactsAndCalls && wantsCall) {
            callRegex.matchEntire(trimmed.lowercase(java.util.Locale.forLanguageTag("tr-TR")))?.let { m ->
                val targetRaw = m.groupValues[1].replace(Regex("""['’]y?[ıiuü]$"""), "").trim()
                if (targetRaw.length >= 2) {
                    val matches = PhoneAndContactsManager.findContacts(context, targetRaw)
                    if (matches.isNotEmpty()) {
                        val first = PhoneAndContactsManager.singleContact(matches, targetRaw)
                            ?: return FastRouteResult.Completed("Birden fazla eşleşme var. Kişinin tam adını veya numarasını söyleyin.")
                        if (SettingsStore.securitySettings.value.effectiveScreenFullAutonomous) {
                            val (_, msg) = PhoneAndContactsManager.placeCall(context, first.phoneNumber)
                            return FastRouteResult.Completed(msg)
                        }
                        return FastRouteResult.ConfirmCall(
                            contact = first,
                            promptMessage = "${first.displayName} (${first.phoneNumber}) numarasını aramamı onaylıyor musunuz?"
                        )
                    } else if (!PhoneAndContactsManager.hasContactsPermission(context)) {
                        return FastRouteResult.Completed("'$targetRaw' kişisini bulmak için Kişiler izni gerekiyor. Ayarlar → Arama ve SMS bölümünden Kişiler iznini açın.")
                    }
                }
            }
            return FastRouteResult.Completed("Kişi bulunamadı. Kayıtlı tam ad veya telefon numarası belirtin.")
        }
        if (confirmEachPhoneAction != null && !recognized && !trimmed.startsWith("whatsapp", true) &&
            !terminalRunRegex.matches(trimmed) && !callRegex.matches(norm) &&
            !whatsappDirectRegex.matches(trimmed)) return FastRouteResult.DelegateToLlm

        // 0I. Ultra-Fast WhatsApp Direct Pre-Fill + Local Auto-Send in Full Authority Mode (ZERO LLM!)
        if (trimmed.startsWith("whatsapp", true) && Regex("""\b(yaz|gonder|at)$""").containsMatchIn(norm.trimEnd('.'))) {
            if (!caps.allowContactsAndCalls) return FastRouteResult.Completed("Kişiler ve arama özelliği kapalı.")
            if (!SettingsStore.llmSettings.value.allowCrossAppNavigation) return FastRouteResult.Completed("WhatsApp’a geçiş ayarlardan kapalı.")
            if (whatsappDraft(trimmed) == null) return FastRouteResult.Completed("Alıcı ve metni ayırın. Örnek • WhatsApp Ali: Yoldayım gönder")
            if (confirmEachPhoneAction != null && !recognized && !confirmEachPhoneAction(cleanGoal))
                return FastRouteResult.Completed("İşlem iptal edildi.")
            val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
                context.packageManager.getLaunchIntentForPackage(it) != null
            } ?: return FastRouteResult.Completed("WhatsApp veya WhatsApp Business kurulu değil.")
            whatsappDirectRegex.find(trimmed)?.let { m ->
                val person = m.groupValues[1].trim()
                val textMsg = m.groupValues[2].trim().trim('"', '\'')
                if (person.length >= 2 && textMsg.isNotBlank()) {
                    val contacts = PhoneAndContactsManager.findContacts(context, person)
                    if (contacts.isEmpty()) return FastRouteResult.Completed(if (!PhoneAndContactsManager.hasContactsPermission(context))
                        "Kişiler izni yok. Ayarlar → Arama ve SMS bölümünden izin verin veya numarayı yazın."
                        else "Kişi bulunamadı. Tam ad veya telefon numarası yazın.")
                    val first = PhoneAndContactsManager.singleContact(contacts, person)
                    if (contacts.isNotEmpty() && first == null) {
                        return FastRouteResult.Completed("Birden fazla eşleşme var. Kişinin tam adını veya numarasını söyleyin.")
                    }
                    if (first != null) {
                        val waDigits = normalizePhoneForWhatsApp(first.phoneNumber)
                        if (waDigits.length >= 10) {
                            val encMsg = Uri.encode(textMsg)
                            val uri = Uri.parse("https://api.whatsapp.com/send?phone=$waDigits&text=$encMsg")
                            val waIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                                setPackage(pkg)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            val launched = runCatching {
                                if (waIntent.resolveActivity(context.packageManager) != null) {
                                    context.startActivity(waIntent)
                                } else {
                                    return FastRouteResult.Completed("WhatsApp bu bağlantıyı açamadı.")
                                }
                                true
                            }.getOrDefault(false)
                            if (launched) {
                                AppLogger.info("FastPath", "WhatsApp taslağı açıldı.")
                                // If Full Authority Mode is on and Accessibility is connected, tap Send locally in <500 ms with ZERO LLM!
                                if (service != null && SettingsStore.securitySettings.value.allowScreenUiControl && SettingsStore.securitySettings.value.effectiveScreenFullAutonomous) {
                                    repeat(6) {
                                        delay(320L)
                                        val snap = service.captureScreen(includeSelfApp = false)
                                        val security = SettingsStore.securitySettings.value
                                        if (snap.packageName != pkg || !security.allowScreenUiControl ||
                                            !security.effectiveScreenFullAutonomous ||
                                            snap.nodes.none { it.isEditable && it.text?.trim() == textMsg } ||
                                            snap.nodes.none { !it.isEditable && it.text?.trim()?.equals(first.displayName, true) == true }
                                        ) return@repeat
                                        val sendNode = snap.nodes.firstOrNull { n ->
                                            val rid = n.viewId?.lowercase().orEmpty()
                                            val desc = n.contentDescription?.lowercase().orEmpty()
                                            rid.substringAfterLast("/") == "send" || desc == "gönder" || desc == "send"
                                        }
                                        if (sendNode != null) {
                                            val clickRes = service.performAction(AccessibilityAction.Click(sendNode.id), postActionDelayMs = 120L)
                                            if (clickRes.success) {
                                                return FastRouteResult.Completed("WhatsApp'tan ${first.displayName} için Gönder düğmesine basıldı. Teslimat doğrulanmadı.")
                                            }
                                        }
                                    }
                                }
                                return FastRouteResult.Completed("WhatsApp’ta ${first.displayName} için taslak açıldı. Gönderim yapılmadı. Alıcıyı kontrol edip Gönder’e dokunun.")
                            }
                        }
                    }
                }
            }
            return FastRouteResult.Completed("WhatsApp açılamadı. Telefon numarasını ve uygulamayı kontrol edin.")
        }

        // 0. Try 2-part independent local compound command ("feneri aç ve telefonu sessize al")
        if (!wantsCall && !scheduling && !trimmed.startsWith("whatsapp", true) && allowCompoundSplit && trimmed.contains(" ve ", ignoreCase = true)) {
            val parts = trimmed.split(Regex("""\s+ve\s+""", RegexOption.IGNORE_CASE))
            if (parts.size == 2 && parts[0].length >= 4 && parts[1].length >= 4) {
                val p1Norm = AppMatchEngine.normalize(parts[0])
                // Don't split WhatsApp/App+Task commands here — handled cleanly below
                val isAppThenTask = openAppRegex.matches(p1Norm)
                if (!isAppThenTask) {
                    val r1 = tryHandle(context, parts[0], service, allowCompoundSplit = false)
                    if (r1 is FastRouteResult.Completed) {
                        val r2 = tryHandle(context, parts[1], service, allowCompoundSplit = false)
                        if (r2 is FastRouteResult.Completed) {
                            return FastRouteResult.Completed("${r1.message} ${r2.message}")
                        }
                    }
                }
            }
        }

        // 0A. On-demand Battery/Charge query ONLY (no automatic charge announcements!)
        if (norm.contains("pil sagligi") || norm.contains("batarya sagligi") ||
            norm.contains("pilimi hesapla") || norm.contains("pil raporu") ||
            norm.contains("pilim") || norm.contains("sarjim") || norm.contains("sarj kac") ||
            norm.contains("batarya durumu") || norm == "pil durumu" || norm == "sarj durumu"
        ) {
            val report = BatteryHealthAnalyzer.inspect(context)
            return FastRouteResult.Completed(report.toSpokenReport())
        }

        // 0B. Instant Lock-Screen-Capable Ringer & DND Controls (<20 ms, runs in background!)
        if (norm in setOf(
                "telefonu sessize al", "sessize al", "sessiz moda al", "sessiz modu ac",
                "rahatsiz etme modunu ac", "rahatsiz etmeyi ac"
            )
        ) {
            val (_, msg) = DeviceRingerController.setSilentMode(context)
            return FastRouteResult.Completed(msg)
        }
        if (norm in setOf("titresime al", "telefonu titresime al", "titresim moduna al")) {
            val (_, msg) = DeviceRingerController.setVibrateMode(context)
            return FastRouteResult.Completed(msg)
        }
        if (norm in setOf(
                "sesi normale al", "telefonu normale al", "normal moda al",
                "sessizden cikar", "sessiz modu kapat", "rahatsiz etmeyi kapat", "sesi ac"
            )
        ) {
            val (_, msg) = DeviceRingerController.setNormalMode(context)
            return FastRouteResult.Completed(msg)
        }

        // 0C. Instant Background Media Playback Controls (<20 ms, never leaves current app!)
        if (norm in setOf("muzigi durdur", "sarkiyi durdur", "medyayi durdur", "muzigi duraklat", "videoyu duraklat")) {
            val (_, msg) = DeviceRingerController.dispatchBackgroundMediaKey(context, KeyEvent.KEYCODE_MEDIA_PAUSE, "Medya arka planda duraklatıldı.")
            return FastRouteResult.Completed(msg)
        }
        if (norm in setOf("muzigi baslat", "muzigi devam ettir", "sarkiyi devam ettir", "oynat", "cal")) {
            val (_, msg) = DeviceRingerController.dispatchBackgroundMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY, "Medya arka planda devam ettirildi.")
            return FastRouteResult.Completed(msg)
        }
        if (norm in setOf("sonraki sarki", "sonraki muzik", "sarkiyi gec", "sonraki parca", "ileri gec")) {
            val (_, msg) = DeviceRingerController.dispatchBackgroundMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT, "Sonraki parçaya geçildi.")
            return FastRouteResult.Completed(msg)
        }
        if (norm in setOf("onceki sarki", "onceki muzik", "onceki parca", "geri al")) {
            val (_, msg) = DeviceRingerController.dispatchBackgroundMediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Önceki parçaya dönüldü.")
            return FastRouteResult.Completed(msg)
        }

        // 0D. Location & Geofencing Voice Commands (Save, Rule, List, Delete!)
        if (norm in setOf("neredeyim", "su an neredeyim", "konumum ne", "adresim ne", "hangi konumdayim")) {
            val (_, msg) = LocationAndRulesEngine.describeCurrentLocation(context)
            return FastRouteResult.Completed(msg)
        }
        if (norm.contains("konum kurallarim") || norm.contains("kayitli konumlar") || norm.contains("kayitli yerler")) {
            val places = LocationAndRulesEngine.places.value
            val rules = LocationAndRulesEngine.rules.value
            val msg = buildString {
                if (places.isEmpty()) append("Kayıtlı konum yok. ")
                else append("Kayıtlı yerler: ${places.joinToString(", ") { it.name }}. ")
                if (rules.isEmpty()) append("Aktif konum kuralı yok.")
                else append("Kurallar: ${rules.joinToString("; ") { "${it.placeName} (${it.triggerEvent.displayLabel}) -> ${it.actionType.displayLabel}" }}.")
            }
            return FastRouteResult.Completed(msg)
        }
        if (norm.contains("konum kurallarini sil") || norm.contains("tum konum kurallarini sil")) {
            if (!security.effectiveScreenFullAutonomous) return FastRouteResult.DelegateToLlm
            val existing = LocationAndRulesEngine.rules.value
            existing.forEach { LocationAndRulesEngine.deleteLocationRule(context, it.id) }
            return FastRouteResult.Completed("${existing.size} konum kuralı silindi.")
        }
        savePlaceRegex.find(trimmed)?.let { m ->
            val placeName = m.groupValues[1].trim().trim('"', '\'')
            if (placeName.isNotBlank()) {
                val (_, msg) = LocationAndRulesEngine.saveCurrentLocationAsPlace(context, placeName)
                return FastRouteResult.Completed(msg)
            }
        }
        locationRuleRegex.find(trimmed)?.let { m ->
            val placeQuery = m.groupValues[1].trim()
            val eventWord = AppMatchEngine.normalize(m.groupValues[2])
            val actionRaw = m.groupValues[3].trim()
            if (placeQuery.length >= 2 && actionRaw.isNotBlank()) {
                val trigger = if (eventWord.contains("cik") || eventWord.contains("ayril")) {
                    LocationTriggerEvent.EXIT
                } else {
                    LocationTriggerEvent.ENTER
                }
                var place = LocationAndRulesEngine.findPlaceByName(placeQuery)
                if (place == null) {
                    val geocoded = LocationAndRulesEngine.geocodePlaceName(placeQuery)
                    if (geocoded != null) {
                        place = LocationAndRulesEngine.addOrUpdatePlace(
                            name = placeQuery.replaceFirstChar { it.uppercase() },
                            latitude = geocoded.first,
                            longitude = geocoded.second,
                            addressLabel = geocoded.third
                        )
                    }
                }
                if (place == null) {
                    return FastRouteResult.Completed(
                        "'$placeQuery' konumu kayıtlı değil ve haritada bulunamadı. Oraya gittiğinizde 'Burayı $placeQuery olarak kaydet' diyerek kaydedebilirsiniz."
                    )
                }
                val actionType = detectRoutineActionType(actionRaw)
                LocationAndRulesEngine.addLocationRule(
                    context = context,
                    place = place,
                    triggerEvent = trigger,
                    actionType = actionType,
                    payload = actionRaw
                )
                val evText = if (trigger == LocationTriggerEvent.ENTER) "geldiğinizde" else "çıktığınızda"
                return FastRouteResult.Completed(
                    "Konum kuralı kuruldu: '${place.name}' konumuna $evText '${actionType.displayLabel}' çalışacak (ekran kilitliyken de aktif)."
                )
            }
        }

        // 0E. Scheduled Routines List / Delete / Natural Turkish Creation
        if (norm.contains("zamanlanmis gorevlerim") || norm.contains("zamanlanmis kurallarim") || norm.contains("kurulu gorevler")) {
            val list = AutomationRoutineManager.routines.value
            val msg = if (list.isEmpty()) {
                "Kayıtlı zamanlanmış görev yok. Örneğin 'Akşam 10'da telefonu sessize al' diyerek ekleyebilirsiniz."
            } else {
                "Zamanlanmış görevleriniz: " + list.joinToString("; ") {
                    val what = if (it.actionType == RoutineActionType.RUN_ASLAN_TASK) it.payload else it.title
                    "%02d:%02d %s (%s)".format(it.hour, it.minute, what, if (it.repeatDaily) "her gün" else "bir kez")
                }
            }
            return FastRouteResult.Completed(msg)
        }
        if (norm.contains("zamanlanmis gorevleri sil") || norm.contains("tum zamanlanmis") || norm.contains("zamanlanmis kurallari sil")) {
            if (!security.effectiveScreenFullAutonomous) return FastRouteResult.DelegateToLlm
            val list = AutomationRoutineManager.routines.value
            list.forEach { AutomationRoutineManager.deleteRoutine(context, it.id) }
            return FastRouteResult.Completed("${list.size} zamanlanmış görev silindi.")
        }
        parseNaturalTurkishSchedule(trimmed)?.let { parsed ->
            val actionType = detectRoutineActionType(parsed.remainingAction)
            AutomationRoutineManager.addRoutine(
                context = context,
                title = parsed.remainingAction.take(36),
                hour = parsed.hour,
                minute = parsed.minute,
                actionType = actionType,
                payload = parsed.remainingAction,
                repeatDaily = parsed.repeatDaily
            )
            val repLabel = if (parsed.repeatDaily) " (her gün)" else ""
            return FastRouteResult.Completed(
                "Saat %02d:%02d%s için otomatik kural kuruldu (%s): %s".format(
                    parsed.hour, parsed.minute, repLabel, actionType.displayLabel, parsed.remainingAction
                )
            )
        }

        // 0F. Hotspot / Internet Sharing Settings & MB Limit Watcher
        if (norm in setOf(
                "hotspot ayarlarini ac", "internet paylasimini ac", "internet paylasimi ayarlarini ac",
                "erisim noktasi ayarlarini ac", "paylasim ayarlarini ac"
            )
        ) {
            val (_, msg) = HotspotAndDataLimitMonitor.openHotspotSettings(context)
            return FastRouteResult.Completed(msg)
        }
        if (norm.contains("paylasim sinirini durdur") || norm.contains("hotspot sinirini durdur") || norm.contains("veri sinirini kapat")) {
            return FastRouteResult.Completed(HotspotAndDataLimitMonitor.stopMonitoring())
        }
        if (norm.contains("paylasim durumu") || norm.contains("kac mb paylasildi") || norm.contains("hotspot durumu")) {
            val snap = HotspotAndDataLimitMonitor.snapshot.value
            return FastRouteResult.Completed(snap.statusNote)
        }
        hotspotLimitRegex.find(trimmed)?.let { m ->
            val num = m.groupValues[1].toIntOrNull()
            val unit = m.groupValues[2].lowercase()
            if (num != null && num > 0) {
                val mb = if (unit.startsWith("g")) (num * 1024).coerceAtMost(50_000) else num.coerceIn(10, 50_000)
                val (_, msg) = HotspotAndDataLimitMonitor.startMonitoring(context, customLimitMb = mb)
                return FastRouteResult.Completed(msg)
            }
        }

        // 0G. Instant System Settings Panels (<30 ms!)
        val panelKey = when {
            norm in setOf("wifi ayarlarini ac", "wi-fi ayarlarini ac", "internet ayarlarini ac", "wifi panelini ac") -> "internet"
            norm in setOf("bluetooth ayarlarini ac", "bluetooth panelini ac") -> "bluetooth"
            norm in setOf("konum ayarlarini ac", "gps ayarlarini ac") -> "location"
            norm in setOf("ekran ayarlarini ac", "parlaklik ayarlarini ac") -> "display"
            norm in setOf("ses ayarlarini ac") -> "sound"
            norm in setOf("pil ayarlarini ac", "batarya ayarlarini ac") -> "battery"
            else -> null
        }
        if (panelKey != null) {
            val (_, msg) = openSettingsPanel(context, panelKey)
            return FastRouteResult.Completed(msg)
        }

        // 0H. Instant Maps, Google Search, Spotify, YouTube, Drive, Gmail, Photos & Terminal Voice Shortcuts (<30 ms!)
        if (norm == "sistem bilgisi" || norm == "cihaz bilgisi") {
            val res = com.aslan.assistant.service.AslanTerminalEngine.runCommand(context, "sysinfo")
            return FastRouteResult.Completed(res.output)
        }
        googleSearchRegex.find(trimmed)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotBlank()) {
                val url = "https://www.google.com/search?q=${URLEncoder.encode(q, "UTF-8")}"
                val ok = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }.getOrDefault(false)
                if (ok) return FastRouteResult.Completed("Google'da '$q' araması açıldı.")
            }
        }
        mapsNavRegex.find(trimmed)?.let { m ->
            val dest = m.groupValues[1].trim()
            if (dest.length >= 2) {
                val enc = URLEncoder.encode(dest, "UTF-8")
                val navIntent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$enc")).apply {
                    setPackage("com.google.android.apps.maps")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val ok = runCatching {
                    if (navIntent.resolveActivity(context.packageManager) != null) {
                        context.startActivity(navIntent)
                    } else {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$enc")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    true
                }.getOrDefault(false)
                if (ok) return FastRouteResult.Completed("'$dest' için yol tarifi başlatıldı.")
            }
        }
        mapsSearchRegex.find(trimmed)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotBlank()) {
                val enc = URLEncoder.encode(q, "UTF-8")
                val ok = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$enc")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }.getOrDefault(false)
                if (ok) return FastRouteResult.Completed("Haritada '$q' aranıyor.")
            }
        }
        spotifySearchRegex.find(trimmed)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotBlank()) {
                val enc = URLEncoder.encode(q, "UTF-8")
                val spIntent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$enc")).apply {
                    setPackage("com.spotify.music")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val ok = runCatching {
                    if (spIntent.resolveActivity(context.packageManager) != null) {
                        context.startActivity(spIntent)
                    } else {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/$enc")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    true
                }.getOrDefault(false)
                if (ok) return FastRouteResult.Completed("Spotify'da '$q' açıldı.")
            }
        }
        if (norm.contains("youtube studio") || norm.contains("youtube studyo")) {
            val (_, msg) = ProductivityTools.openYouTubeStudio(context)
            return FastRouteResult.Completed(msg)
        }
        if (norm.contains("youtube kanalim") || norm.contains("youtube videolarim") || norm.contains("son youtube videolarim")) {
            val (_, msg) = GoogleWorkspaceTools.fetchYouTubeChannelSummary()
            return FastRouteResult.Completed(msg)
        }
        youtubeSearchRegex.find(trimmed)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotBlank()) {
                val (_, msg) = ProductivityTools.openYouTubeSearch(context, q)
                return FastRouteResult.Completed(msg)
            }
        }
        if (norm.contains("gmail oku") || norm.contains("son mailler") || norm.contains("e-postalarimi oku") || norm.contains("epostalarimi oku") || norm.contains("maillerimi oku")) {
            val (_, msg) = GoogleWorkspaceTools.fetchRecentGmailSummary(5)
            return FastRouteResult.Completed(msg)
        }
        if (norm.contains("drive dosyalarim") || norm.contains("google drive dosyalarim") || norm.contains("drivedaki dosyalar")) {
            val (_, msg) = GoogleWorkspaceTools.fetchDriveFilesSpokenSummary(context, 6)
            return FastRouteResult.Completed(msg)
        }
        if (norm in setOf("e-posta yaz", "eposta yaz", "mail yaz", "yeni e-posta", "yeni mail")) {
            val (_, msg) = ProductivityTools.openEmailComposer(context)
            return FastRouteResult.Completed(msg)
        }
        if (norm in setOf("google drive ac", "google drive'i ac", "drive ac", "drive'i ac")) {
            val (_, msg) = GoogleWorkspaceTools.openGoogleDriveApp(context)
            return FastRouteResult.Completed(msg)
        }
        if (norm in setOf("gmail ac", "gmail'i ac")) {
            val (_, msg) = GoogleWorkspaceTools.openGmailApp(context)
            return FastRouteResult.Completed(msg)
        }
        if (norm in setOf("fotograflari ac", "google fotograflari ac", "google fotograflar ac", "fotograflar ac")) {
            val (_, msg) = GoogleWorkspaceTools.openGooglePhotosApp(context)
            return FastRouteResult.Completed(msg)
        }

        // 1. Hardware: Flashlight, Volume, Alarm & Timer
        if (caps.allowHardwareControls) {
            if (norm in setOf("feneri ac", "flasi ac", "el fenerini ac", "isigi ac", "fener ac")) {
                val (_, msg) = DeviceHardwareController.setFlashlight(context, true)
                return FastRouteResult.Completed(msg)
            }
            if (norm in setOf("feneri kapat", "flasi kapat", "el fenerini kapat", "isigi kapat", "fener kapat")) {
                val (_, msg) = DeviceHardwareController.setFlashlight(context, false)
                return FastRouteResult.Completed(msg)
            }
            if (norm in setOf("sesi artir", "sesi yukselt")) {
                val (_, msg) = DeviceHardwareController.adjustVolume(context, AudioManager.ADJUST_RAISE)
                return FastRouteResult.Completed(msg)
            }
            if (norm in setOf("sesi kis", "sesi azalt", "sesi dusur")) {
                val (_, msg) = DeviceHardwareController.adjustVolume(context, AudioManager.ADJUST_LOWER)
                return FastRouteResult.Completed(msg)
            }
            if (norm in setOf("sesi kapat", "sesi sustur", "medya sesini kapat")) {
                val (_, msg) = DeviceRingerController.muteMedia(context)
                return FastRouteResult.Completed(msg)
            }
            alarmRegex.find(norm)?.let { m ->
                val h = m.groupValues[1].toIntOrNull()
                val min = m.groupValues[2].toIntOrNull()
                if (h != null && min != null) {
                    val (_, msg) = DeviceHardwareController.setAlarm(context, h, min)
                    return FastRouteResult.Completed(msg)
                }
            }
            timerMinRegex.find(norm)?.let { m ->
                val mins = m.groupValues[1].toIntOrNull()
                if (mins != null) {
                    val (_, msg) = DeviceHardwareController.setTimer(context, mins * 60)
                    return FastRouteResult.Completed(msg)
                }
            }
            timerSecRegex.find(norm)?.let { m ->
                val secs = m.groupValues[1].toIntOrNull()
                if (secs != null) {
                    val (_, msg) = DeviceHardwareController.setTimer(context, secs)
                    return FastRouteResult.Completed(msg)
                }
            }
        }

        // 2. Notifications & SMS reading / instant clearing
        if (norm.contains("bildirimleri temizle") ||
            norm.contains("tum bildirimleri temizle") ||
            norm.contains("bildirimleri sil") ||
            norm.contains("tum bildirimleri sil") ||
            norm.contains("bildirimleri kapat")
        ) {
            if (AslanNotificationListenerService.isConnected) {
                val (_, msg) = AslanNotificationListenerService.clearAllNotifications()
                return FastRouteResult.Completed(msg)
            }
            if (service != null) {
                service.performAction(AccessibilityAction.Notifications, postActionDelayMs = 200L)
                val snap = service.captureScreen(includeSelfApp = false)
                val clearNode = snap.nodes.firstOrNull { n ->
                    val label = listOfNotNull(n.text, n.contentDescription).joinToString(" ").lowercase()
                    label.contains("tümünü temizle") || label.contains("tumunu temizle") ||
                        label.contains("hepsini temizle") || label.contains("clear all") ||
                        label.contains("tümünü kapat") || label == "temizle"
                }
                if (clearNode != null) {
                    val res = service.performAction(AccessibilityAction.Click(clearNode.id), postActionDelayMs = 140L)
                    if (res.success) {
                        return FastRouteResult.Completed("Tüm bildirimler tek dokunuşla temizlendi.")
                    }
                }
                return FastRouteResult.AppPreOpenedContinueToLlm(
                    openedAppMessage = "Bildirim paneli açıldı.",
                    remainingGoal = "Bildirim panelindeki 'Tümünü temizle' veya 'Clear all' düğmesine tek seferde bas. Tek tek kaydırma yapma; temizle düğmesi yoksa bitir."
                )
            }
            return FastRouteResult.Completed("Bildirimleri anında temizlemek için Ayarlar → Arama ve SMS bölümünden Bildirim Erişimi iznini açın.")
        }

        if (norm.contains("bildirimleri oku") || norm.contains("son bildirim")) {
            return if (!AslanNotificationListenerService.isPermissionGranted(context)) {
                FastRouteResult.Completed("Bildirim erişimi kapalı. Ayarlar → Arama ve SMS bölümünden Bildirim Erişimi iznini açın.")
            } else if (!AslanNotificationListenerService.isConnected) {
                AslanNotificationListenerService.reconnect(context)
                FastRouteResult.Completed("Bildirim okuyucu bağlı değildi. Yeniden bağlantı istedim, birkaç saniye sonra tekrar deneyin.")
            } else {
                FastRouteResult.Completed(AslanNotificationListenerService.summarizeRecentForSpeech(5))
            }
        }
        if (norm.contains("sms oku") || norm.contains("son mesajlari oku") || norm.contains("mesajlari oku")) {
            val (_, msg) = SmsReader.readRecentInboxSummary(context, 5)
            return FastRouteResult.Completed(msg)
        }

        // 3. Read current screen aloud
        if (service != null && (norm == "ekrani oku" || norm == "ekranda ne var" || norm == "ekrani ozetle")) {
            val snap = service.captureScreen(includeSelfApp = false)
            val maskOn = SettingsStore.securitySettings.value.maskSensitiveData
            val spoken = snap.nodes
                .filter { !it.isPassword }
                .mapNotNull { it.text ?: it.contentDescription }
                .distinct()
                .take(15)
                .joinToString(", ")
                .let { SensitiveDataMasker.mask(it, maskOn) }
            val result = if (spoken.isBlank()) {
                snap.warningMessage ?: "Ekranda okunabilir metin bulunamadı."
            } else {
                "Ekranda şunlar var: $spoken"
            }
            return FastRouteResult.Completed(result)
        }

        // 4. Instant global navigation
        if (service != null) {
            when (norm) {
                "geri", "geri git", "geri don", "buradan cik", "geri cik", "geri gel" -> {
                    val r = service.performAction(AccessibilityAction.Back)
                    return FastRouteResult.Completed(r.message)
                }
                "ana ekran", "ana ekrana don", "ana ekrana git" -> {
                    val r = service.performAction(AccessibilityAction.Home)
                    return FastRouteResult.Completed(r.message)
                }
                "son uygulamalar", "son uygulamalari ac" -> {
                    val r = service.performAction(AccessibilityAction.Recents)
                    return FastRouteResult.Completed(r.message)
                }
                "bildirimleri ac", "bildirim panelini ac" -> {
                    val r = service.performAction(AccessibilityAction.Notifications)
                    return FastRouteResult.Completed(r.message)
                }
                "hizli ayarlari ac" -> {
                    val r = service.performAction(AccessibilityAction.QuickSettings)
                    return FastRouteResult.Completed(r.message)
                }
                "asagi kaydir" -> {
                    val r = service.performAction(AccessibilityAction.Scroll(null, ScrollDirection.DOWN))
                    return FastRouteResult.Completed(r.message)
                }
                "yukari kaydir" -> {
                    val r = service.performAction(AccessibilityAction.Scroll(null, ScrollDirection.UP))
                    return FastRouteResult.Completed(r.message)
                }
            }
        }

        val allowCrossApp = SettingsStore.llmSettings.value.allowCrossAppNavigation

        // 6. Compound command pre-open ("WhatsApp'ı aç ve Ahmet'e geliyorum yaz" -> skip re-launch if already speculatively opened!)
        if (allowCrossApp) {
            for (sep in compoundSeparators) {
                val idx = trimmed.lowercase().indexOf(sep)
                if (idx > 2 && idx + sep.length < trimmed.length - 2) {
                    val firstPart = trimmed.substring(0, idx).trim()
                    val restPart = trimmed.substring(idx + sep.length).trim()
                    val firstNorm = AppMatchEngine.normalize(firstPart)
                    val openMatch = openAppRegex.matchEntire(firstNorm)
                    if (openMatch != null) {
                        val appName = openMatch.groupValues[1].trim()
                        if (appName !in NON_APP_OPEN_TARGETS) {
                            if (SpeculativePreExecutor.wasRecentlyPreOpened(appName)) {
                                return FastRouteResult.AppPreOpenedContinueToLlm(
                                    openedAppMessage = "$appName zaten arka planda hazır açıldı.",
                                    remainingGoal = restPart
                                )
                            }
                            val launchRes = AppLauncher.launchByNameOrPackage(context, appName)
                            if (launchRes.success) {
                                AppLogger.info("FastPath", "Bileşik komutta uygulama anında açıldı: $appName -> kalan: $restPart")
                                return FastRouteResult.AppPreOpenedContinueToLlm(
                                    openedAppMessage = launchRes.message,
                                    remainingGoal = trimmed
                                )
                            }
                        }
                    }
                }
            }

            // 7. Single-step direct app launch ("Ayarları aç", "WhatsApp'ı aç")
            openAppRegex.matchEntire(norm)?.let { m ->
                val appQuery = m.groupValues[1].trim()
                if (appQuery !in NON_APP_OPEN_TARGETS) {
                    if (SpeculativePreExecutor.wasRecentlyPreOpened(appQuery)) {
                        return FastRouteResult.Completed("$appQuery açıldı.")
                    }
                    val launchRes = AppLauncher.launchByNameOrPackage(context, appQuery)
                    if (!launchRes.success && launchRes.launchedPackage != null)
                        return FastRouteResult.Completed(launchRes.message)
                    if (launchRes.success) {
                        AppLogger.info("FastPath", "Uygulama yerel hızlı yolla açıldı (<50 ms): ${launchRes.message}")
                        return FastRouteResult.Completed(launchRes.message)
                    }
                }
            }
        }

        return FastRouteResult.DelegateToLlm
    }

    fun openSettingsPanel(context: Context, panelKey: String): Pair<Boolean, String> {
        val key = panelKey.trim().lowercase()
        val action = when (key) {
            "wifi", "wi-fi", "internet" ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY
                else Settings.ACTION_WIFI_SETTINGS
            "volume", "ses" ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_VOLUME
                else Settings.ACTION_SOUND_SETTINGS
            "nfc" ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_NFC
                else Settings.ACTION_NFC_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "location", "konum", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "display", "ekran", "parlaklik" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery", "pil" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "apps", "uygulamalar" -> Settings.ACTION_APPLICATION_SETTINGS
            "hotspot", "tethering" -> return HotspotAndDataLimitMonitor.openHotspotSettings(context)
            else -> Settings.ACTION_SETTINGS
        }
        return runCatching {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true to "$key ayar paneli açıldı."
        }.getOrElse { err ->
            false to "Ayar paneli açılamadı: ${err.message}"
        }
    }

    internal fun detectRoutineActionType(actionText: String): RoutineActionType {
        if (CommandIntent.terminalTarget(actionText) != null) return RoutineActionType.RUN_ASLAN_TASK
        val n = AppMatchEngine.normalize(actionText)
        return when {
            n.contains("sessize al") || n.contains("sessiz mod") || n.contains("rahatsiz etme") ->
                RoutineActionType.SILENT_MODE
            n.contains("titresime al") || n.contains("titresim mod") ->
                RoutineActionType.VIBRATE_MODE
            n.contains("normale al") || n.contains("normal mod") || n.contains("sessizden cikar") || n.contains("sesi ac") ->
                RoutineActionType.NORMAL_RING_MODE
            n.contains("medya sesini kapat") || n.contains("medyayi sustur") ->
                RoutineActionType.MUTE_MEDIA
            n.contains("bildirim") || n.contains("hatirlat") || n.contains("soyle") ->
                RoutineActionType.NOTIFY_AND_SPEAK
            else -> RoutineActionType.RUN_ASLAN_TASK
        }
    }

    internal fun normalizePhoneForWhatsApp(rawPhone: String): String {
        val digits = rawPhone.filter(Char::isDigit)
        return when {
            digits.startsWith("00") -> digits.drop(2)
            digits.startsWith("0") && digits.length == 11 -> "9$digits"
            digits.startsWith("5") && digits.length == 10 -> "90$digits"
            else -> digits
        }
    }

    private val NON_APP_OPEN_TARGETS = setOf(
        "wi-fi", "wifi", "bluetooth", "konum", "gps", "ucak modu", "mobil veri",
        "karanlik mod", "otomatik dondurme", "hotspot", "erisim noktasi"
    )
}
