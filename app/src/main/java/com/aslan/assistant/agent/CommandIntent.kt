package com.aslan.assistant.agent

import com.aslan.assistant.service.AppMatchEngine
import com.aslan.assistant.service.TerminalExecutionTarget

/** Only commands in the user's own input enter the action path. */
object CommandIntent {
    fun screenQuery(input: String): Boolean {
        val n = AppMatchEngine.normalize(input).trimEnd('.')
        return Regex("""(?:(?:aslan|su an|su anda|simdi|bana|telefonda|telefonun|telefonumun|benim|lutfen) )*ekran(?:da|imda|inda|i|imi|ini|im|in)? (?:(?:su an|su anda|simdi|bana) )?(?:ne goruyorsun|neler goruyorsun|ne var|neler var|ne yaziyor|ne gorunuyor|oku|ozetle|anlat|tarif et|okur musun|gorebiliyor musun|ne oldugunu soyle)(?: lutfen)?""").matches(n)
    }
    private val question = Regex("""\b(nasil|neden|nedir|ne demek|ne ise yarar|anlat|acikla|ornek ver|yapilir|yapabilirim|gosterir misin)\b""")
    private val device = Regex("""\b(ekran\w*|telefon\w*|ayar\w*|rehber\w*|bildirim\w*|uygulama\w*|whatsapp\w*|sms\w*|mesaj\w*|gmail\w*|youtube\w*|muzik\w*|sarki\w*|kamera\w*|alarm\w*|zamanlayici\w*|bluetooth\w*|wifi\w*|fener\w*|konum\w*|saat|her gun|dakika sonra|dosya\w*|sarj\w*|pil\w*|fotograf\w*|ses\w*|hotspot\w*|spotify\w*|mail\w*|eposta\w*)\b""")
    private val operation = Regex("""\b(ayarla|sil|goster|listele|oku|yaz|kur|hatirlat|kaydet|cal|oynat|temizle|kontrol et|indir|bul|cek|kapat|artir|kis|ac|baslat|gonder|sustur|al|degistir|soyle|at|duraklat)$""")
    private val shell = Regex("""^(?:(?:aslan|senin|bizim|lütfen|lutfen|bu|kendi|bana)[, ]+)*(terminal(?:in)?(?:de|den|inde|inden|i| kullanarak)?|kabukta|ubuntu(?:['’]?da)?|termux(?:['’]?ta)?)\s*[:,]?\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val explicit = Regex("""\s+(?:komutunu\s+)?(?:çalıştır|calistir|yürüt|yurut|uygula)[.!]?$""", RegexOption.IGNORE_CASE)
    fun terminalBody(input: String): String = shell.matchEntire(input.trim())?.groupValues?.get(2)?.trim() ?: input.trim()
    fun selectedTarget(input: String, selected: TerminalExecutionTarget): TerminalExecutionTarget? {
        val target = terminalTarget(input) ?: return null
        return if (target == TerminalExecutionTarget.EMBEDDED_SHELL &&
            shell.matchEntire(input.trim())?.groupValues?.get(1)?.startsWith("terminal", true) == true) selected else target
    }
    fun isPhoneCall(input: String): Boolean {
        val n = AppMatchEngine.normalize(input).trimEnd('.')
        if (!Regex("""\s(ara|telefon et|cagri yap)$""").containsMatchIn(n)) return false
        if (Regex("""\b(google\w*|chrome\w*|youtube\w*|harita\w*|webde|internette|spotify\w*|instagram\w*|whatsapp\w*|gmail\w*|telegram\w*|uygulamada|tarayicida)\b""").containsMatchIn(n)) return false
        return !Regex("""\S['’](?:de|da|te|ta)\s""", RegexOption.IGNORE_CASE).containsMatchIn(input)
    }

    fun terminalTarget(input: String): TerminalExecutionTarget? {
        val hint = shell.matchEntire(input.trim())?.groupValues?.get(1)?.lowercase() ?: return null
        return when {
            hint.startsWith("termux") -> TerminalExecutionTarget.TERMUX
            hint.startsWith("ubuntu") -> TerminalExecutionTarget.UBUNTU
            else -> TerminalExecutionTarget.EMBEDDED_SHELL
        }
    }
    fun literalCommand(input: String): String? {
        if (terminalTarget(input) == null) return null
        val body = terminalBody(input)
        if (explicit.containsMatchIn(body)) return body.replace(explicit, "").trim().trim('`').takeIf { it.isNotEmpty() }
        return TerminalAgent.explicitShell(body)
    }
    fun isAction(input: String): Boolean {
        val raw = input.trim()
        val n = AppMatchEngine.normalize(raw).trimEnd('.')
        if (raw.length > 4096 || n.isBlank() || raw.contains("```")) return false
        if (screenQuery(raw)) return true
        if (AslanCapabilities.matches(raw)) return false
        if (com.aslan.assistant.service.BatteryAlerts.parse(raw) != null ||
            com.aslan.assistant.service.BatteryAlerts.looksLikeRequest(raw)) return true
        if (AssistantPreferences.parse(raw) != null) return true
        val terminal = terminalTarget(raw)
        if (terminal != null) {
            val body = terminalBody(raw)
            if (TerminalAgent.isExplanation(body) || AppMatchEngine.normalize(body) in setOf("hakkinda bilgi ver", "ne yapabilirsin", "kullanmayi ogret")) return false
            return TerminalAgent.inspection(body, terminal) != null || literalCommand(raw) != null ||
                !Regex("""\b(ne demek|hakkinda|egitim|ornek|tarif et|anlatir misin|ne yapabilirsin)\b""").containsMatchIn(n)
        }
        if (ContactDialogue.parse(raw) != null) return true
        if (n in setOf("ekranda ne var", "ekrani ozetle", "neredeyim", "pil yuzde kac", "pil kac", "sarjim kac", "pil sagligi", "sistem bilgisi", "sarj durumu")) return true
        if (n in setOf("zamanlanmis gorevlerim", "zamanlanmis kurallarim", "kurulu gorevler")) return true
        if ((n.startsWith("whatsapp") || n.startsWith("sms")) &&
            com.aslan.assistant.service.ContactReminder.parse(raw)?.second != null) return true
        if (question.containsMatchIn(n)) return false
        if (Regex("""\b(?:acar misin|acabilir misin|kapatir misin|tiklar misin|girer misin|geri gider misin|buradan cik|uygulamadan cik|geri cik|geri gel|buraya yaz|sunu yaz|uygulamasina gir|ekrana don|tikla|dokun|kaydir)(?: lutfen)?$""").containsMatchIn(n) ||
            Regex("""\b(?:ekran\w*|buraya|buradan|uygulama\w*|whatsapp\w*|alan\w*|kutu\w*|sohbet\w*)\b.*\b(?:gir|cik|yaz|yazar misin|yazabilir misin|git|sec|yapistir)\b""").containsMatchIn(n)) return true
        if (raw.endsWith('?')) return false
        if (n.startsWith("bana ") && n.endsWith(" yaz")) return false
        if (n.contains("terminalde") || n.contains("termux") || n.contains("ubuntu") || n.contains("kabukta")) {
            val scheduled = FastCommandRouter.parseNaturalTurkishSchedule(raw)?.remainingAction
            if (scheduled != null && terminalTarget(scheduled) != null) return isAction(scheduled)
        }
        return FastCommandRouter.isInstantSelfContainedCommand(raw) ||
            Regex("""\b(ara|telefon et|cagri yap|tikla|kaydir|geri git|geri don|ana ekrana git|bas|dokun|hatirlat|gonder|soylesene|soylesin|okusun)$""").containsMatchIn(n) ||
            (device.containsMatchIn(n) && operation.containsMatchIn(n))
    }
}
