package com.aslan.assistant.agent

/**
 * Masks sensitive personal and financial data before sending screen content to any LLM endpoint.
 */
object SensitiveDataMasker {
    private val ibanRegex = Regex("""\b[A-Z]{2}\d{2}(?:[\s-]?\d{4}){3,7}(?:[\s-]?\d{1,4})?\b""", RegexOption.IGNORE_CASE)
    private val cardRegex = Regex("""\b(?:\d[\s-]?){13,19}\b""")
    private val emailRegex = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val trPhoneRegex = Regex("""(?:\+?90[\s-]?)?0?5\d{2}[\s-]?\d{3}[\s-]?\d{2}[\s-]?\d{2}\b""")
    private val intlPhoneRegex = Regex("""\+\d{1,3}[\s-]?\(?\d{2,4}\)?[\s-]?\d{3,4}[\s-]?\d{3,4}\b""")
    private val otpContextRegex = Regex(
        """(?i)(doğrulama\s*kodu|onay\s*kodu|güvenlik\s*kodu|tek\s*kullanımlık|verification\s*code|otp|sms\s*kodu|pin\s*kodu|kodunuz|şifre(?:niz)?)\s*[:=\-]?\s*(\d{4,8})\b"""
    )
    private val otpLeadingRegex = Regex(
        """(?i)\b(\d{4,8})\s*(?:doğrulama|onay|güvenlik|otp|verification)\s*(?:kodu|code)"""
    )
    private val tcIdRegex = Regex("""\b[1-9]\d{10}\b""")

    fun mask(input: String, enabled: Boolean = true): String {
        if (!enabled || input.isBlank()) return input

        var out = input
        // 1. IBAN
        out = ibanRegex.replace(out, "[IBAN MASKELENDİ]")
        // 2. OTP / Verification codes in context
        out = otpContextRegex.replace(out) { m -> "${m.groupValues[1]}: [KOD MASKELENDİ]" }
        out = otpLeadingRegex.replace(out, "[KOD MASKELENDİ] doğrulama kodu")
        // 3. Payment card numbers (13-19 digits, avoiding screen bounds like [0,120,1080,240])
        out = cardRegex.replace(out) { m ->
            val digits = m.value.filter(Char::isDigit)
            if (digits.length in 13..19) "[KART NO MASKELENDİ]" else m.value
        }
        // 4. Email addresses
        out = emailRegex.replace(out, "[E-POSTA MASKELENDİ]")
        // 5. Phone numbers
        out = trPhoneRegex.replace(out, "[TELEFON MASKELENDİ]")
        out = intlPhoneRegex.replace(out, "[TELEFON MASKELENDİ]")
        // 6. 11-digit national ID numbers (when not inside coordinate brackets)
        out = tcIdRegex.replace(out) { m ->
            val prev = out.getOrNull(m.range.first - 1)
            val next = out.getOrNull(m.range.last + 1)
            if (prev == '[' || prev == ',' || next == ']' || next == ',') m.value else "[KİMLİK NO MASKELENDİ]"
        }
        return out
    }
}
