package com.aslan.assistant.service

import android.content.Context
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.trigger.BatteryAlert
import com.aslan.assistant.trigger.TriggerSettings

internal val TriggerSettings.watchPower get() = chargeSpeech || lowAlert.enabled || highAlert.enabled

internal object BatteryAlerts {
    data class Request(val low: Boolean, val percent: Int, val phrase: String?)
    private val command = Regex("""^(?:(?:aslan|lutfen|telefonumun|telefonun|benim|dusuk|yuksek)\s+)*(?:sarj\w*|pil\w*|batarya\w*)(?:\s+(?:seviyem|seviyesi|durumu|yuzdesi|seviyemiz))?\s*(?:%|yuzde)?\s*(\d{1,3}|[a-z]+(?:\s+[a-z]+)?)\s*['’]?(?:y?[ae]|[dt][ae])?\s*(geldigi(?:nde| zaman)|gelince|oldugunda|olunca|olursa|ulasinca|ulastiginda|dusunce|dustugunde|duserse|yukseldiginde|yukselince|cikinca|ciktiginda|bulunca)[,: ]+(.+)$""")
    private val ending = Regex("""^(.+?)\s+(?:(?:diye|olarak)\s+)?(?:söyle|soyle|oku|de|seslendir|söylesin|soylesin|bildir|söyler misin|soyleyebilir misin|uyar)[.!?]*$""",RegexOption.IGNORE_CASE)
    private val ones = listOf("", "bir","iki","uc","dort","bes","alti","yedi","sekiz","dokuz")
    private val tens = listOf("", "on","yirmi","otuz","kirk","elli","altmis","yetmis","seksen","doksan")
    private fun number(s:String):Int? {
        s.toIntOrNull()?.let { return it }
        return (1..100).firstOrNull {
            val name = if (it == 100) "yuz" else (tens[it/10]+" "+ones[it%10]).trim()
            s == name || s == name+"e" || s == name+"a" || s == name+"ye" || s == name+"ya"
        }
    }

    fun looksLikeRequest(text: String): Boolean {
        val n = AppMatchEngine.normalize(text)
        return Regex("""\b(sarj\w*|pil\w*|batarya\w*)\b""").containsMatchIn(n) &&
            Regex("""\b(uyar|uyari|hatirlat|haber ver|de|soyle|bildir|oku|seslendir)\b""").containsMatchIn(n) &&
            (text.contains('%') || n.contains("yuzde") || n.contains("duserse") || n.contains("dusunce") ||
                n.contains("dolunca") || n.contains("seviyesine")) && !n.contains("nasil")
    }

    fun parse(text: String): Request? {
        if (text.length !in 8..400 || text.contains('\n')) return null
        val raw = text.trim()
        // One character in, one out, so the original phrase keeps its spelling and punctuation.
        val norm = raw.map { when(it.lowercaseChar()) {
            'ş' -> 's'; 'ğ' -> 'g'; 'ı' -> 'i'; 'ü' -> 'u'; 'ö' -> 'o'; 'ç' -> 'c'; else -> it.lowercaseChar()
        } }.joinToString("")
        val m = command.matchEntire(norm) ?: return null
        val level = number(m.groupValues[1]) ?: return null
        if (level !in 1..100) return null
        val event = m.groupValues[2]
        val low = event.startsWith("dus") || (!event.startsWith("yuksel") && !event.startsWith("cik") && level < 50)
        val rest = raw.substring(m.groups[3]!!.range.first).trim()
        val normalized = AppMatchEngine.normalize(rest).trimEnd('.')
        val phrase = if (normalized in setOf("uyar","beni uyar","uyari ver","uyari yap","haber ver","bana haber ver","bana uyari ver","bana bildir","bildir")) null
            else ending.matchEntire(rest)?.groupValues?.get(1)?.trim()?.trim('"','“','”','\'')?.removePrefix("bana ")?.takeIf { it.length in 1..200 } ?: return null
        return Request(low,level,phrase)
    }

    fun crossed(before: Int?, now: Int, alert: BatteryAlert, low: Boolean): Boolean {
        if (!alert.enabled || before == null || before !in 0..100 || now !in 0..100 || alert.percent !in 1..100) return false
        return if (low) before > alert.percent && now <= alert.percent else before < alert.percent && now >= alert.percent
    }

    fun update(low: Boolean, transform:(BatteryAlert)->BatteryAlert) {
        SettingsStore.updateTriggerSettings { if (low) it.copy(lowAlert=transform(it.lowAlert)) else it.copy(highAlert=transform(it.highAlert)) }
    }

    fun save(context: Context, request: Request): String {
        require(request.percent in 1..100)
        update(request.low) { it.copy(enabled=true,percent=request.percent,phrase=request.phrase ?: it.phrase) }
        ChargeAnnouncementService.update(context)
        val settings = SettingsStore.triggerSettings.value
        val alert = if (request.low) settings.lowAlert else settings.highAlert
        val content = if (alert.clip.file.isBlank()) "“${alert.phrase}”" else "Kayıt • ${alert.clip.label}. Cümleyi duymak için kaydı kaldırın."
        return "Pil %${alert.percent} seviyesine "+(if(request.low) "düşünce" else "yükselince")+" uyarı kaydedildi. $content"
    }
}
