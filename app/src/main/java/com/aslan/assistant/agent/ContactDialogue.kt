package com.aslan.assistant.agent

import com.aslan.assistant.service.AppMatchEngine
import com.aslan.assistant.service.ContactReminder

/** Gather missing fields locally. Never send an incomplete call or message to a model. */
internal object ContactDialogue {
    data class Request(val call: Boolean, val person: String?, val channel: String? = null, val body: String? = null)
    private val generic = setOf("", "birini", "birisini", "birine", "birisine", "bir kisiye", "bir kisiyi", "bir kisi", "bir arkadasimi", "bir arkadasima", "bir numara", "bir numarayi", "bir numaraya", "biri", "birini telefonla", "birine bir", "bir")
    private val call = Regex("""^(?:(.+?)\s+)?(?:ara|arar m[ıi]s[ıi]n|arayabilir misin|telefon et|çağrı yap|cagri yap)$""", RegexOption.IGNORE_CASE)
    private val message = Regex("""^(?:(.+?)\s+)?(?:bir\s+)?(?:mesaj(?:ı|i)?|sms)\s+(?:at|gönder|gonder|yaz|atar m[ıi]s[ıi]n|gönderir misin|gonderir misin|yazar m[ıi]s[ıi]n)(?:\s*[:;,]\s*(.+))?$""", RegexOption.IGNORE_CASE)
    private val channelWord = Regex("""(?:^|\s)(whats\s*app|sms)(?:['’]?(?:tan|dan|ta|da))?(?=\s|$)""",RegexOption.IGNORE_CASE)
    private val suffix = Regex("""['’](?:y?[aeıiuü])$""", RegexOption.IGNORE_CASE)
    private fun person(raw: String): String? {
        val clean = raw.trim().replace(suffix, "").trim()
        val norm = AppMatchEngine.normalize(clean)
        if (norm in generic) return null
        return when (norm) {
            "annemi", "anneme" -> "Annem"
            "babami", "babama" -> "Babam"
            else -> clean
        }
    }
    private fun channel(raw: String) = when (AppMatchEngine.normalize(raw).replace(" ", "")) {
        "sms", "kisamesaj", "normalmesaj", "smsile" -> "SMS"
        "whatsapp", "whatsapptan", "whatsappile", "whatsap" -> "WhatsApp"
        else -> null
    }

    fun parse(input: String): Request? {
        val line = input.trim().trimEnd('.', '!', '?').replace(Regex("""^(?:aslan|lütfen|lutfen)[ ,]+""", RegexOption.IGNORE_CASE), "")
        val norm = AppMatchEngine.normalize(line)
        if (line.length > 1800 || line.contains('\n') || line.isBlank()) return null
        if ((line.any(Char::isDigit) && FastCommandRouter.parseNaturalTurkishSchedule(line) != null) ||
            Regex("""^(?:her gun|yarin|simdi degil|saat|eger|aksam|sabah)\b""").containsMatchIn(norm)) return null
        if (norm.startsWith("whatsapp") || norm.startsWith("sms")) {
            val parsed = ContactReminder.parse(line)
            if (parsed?.second != null) return Request(false, person(parsed.first),
                if (norm.startsWith("sms")) "SMS" else "WhatsApp", parsed.second?.takeUnless { AppMatchEngine.normalize(it) in setOf("mesaj","bir mesaj") })
        }
        if (Regex("""\b(nasil|ornek|neden|ne demek|tarif|anlat|yapilir|kimseye|kimseyi)\b""").containsMatchIn(norm)) return null
        call.matchEntire(line)?.let { match ->
            val name = match.groupValues[1].trim()
            if (name.isNotEmpty() && !CommandIntent.isPhoneCall("$name ara")) return null
            if (name.contains(" ve ",true) || name.contains(':')) return null
            return Request(true, person(name))
        }
        val m = message.matchEntire(line)
        val explicit = channelWord.find(line)
        val medium = explicit?.groupValues?.get(1)?.let(::channel)
        if (m != null) {
            val left = m.groupValues[1].replace(channelWord, " ").trim().removeSuffix(" bir").trim()
            if (AppMatchEngine.normalize(left).let { it.startsWith("bana ") || it.contains("telegram") || it.contains("instagram") }) return null
            val halves = left.split(Regex("""['’](?:ye|ya|e|a)\s+|:\s*""", RegexOption.IGNORE_CASE), limit=2)
            val body = m.groupValues[2].ifBlank { halves.getOrNull(1)?.removeSuffix(" diye").orEmpty() }
            return Request(false, person(halves.first()),medium,body.trim().takeIf { it.isNotBlank() })
        }
        if (medium != null && Regex("""\s(?:yaz|at|gönder|gonder)$""", RegexOption.IGNORE_CASE).containsMatchIn(line)) {
            val cleaned = line.replace(channelWord, " ").trim().substringBeforeLast(" ").trim()
            val parts = cleaned.split(Regex("""['’](?:ye|ya|e|a)\s+|:\s*""", RegexOption.IGNORE_CASE), limit=2)
            if (parts.size == 2) return Request(false,person(parts.first()),medium,parts.last())
            if (cleaned.split(" ").size == 1) return Request(false,person(cleaned),medium)
        }
        return null
    }

    fun cancelled(answer: String) = AppMatchEngine.normalize(answer).trimEnd('.') in
        setOf("", "hayir", "dur", "vazgec", "iptal", "iptal et", "gonderme", "arama", "reddedildi", "rejected")
    fun approval(answer: String) = AppMatchEngine.normalize(answer).trimEnd('.') in
        setOf("evet", "evet ara", "evet gonder", "onayliyorum", "onayla")

    suspend fun complete(request: Request, ask: suspend (String) -> String?): String? {
        suspend fun reply(question: String) = ask(question)?.trim()?.takeUnless(::cancelled)
        val name = request.person ?: person(reply(if (request.call) "Kimi arayayım?" else "Kime mesaj göndereyim?") ?: return null) ?: return null
        if (name.length !in 2..55 || name.any { it in ":\n\r;" } || name.contains(" ve ",true)) return null
        if (request.call) return "$name ara"
        val via = request.channel ?: channel(reply("SMS mi, WhatsApp mı?") ?: return null) ?: return null
        val text = request.body ?: reply("$name için mesajın ne olsun?") ?: return null
        if (text.isBlank() || text.length > 1600 || text.contains('\n')) return null
        return "$via $name: $text gönder"
    }
}
