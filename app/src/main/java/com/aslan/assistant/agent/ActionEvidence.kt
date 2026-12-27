package com.aslan.assistant.agent

internal class ActionEvidence {
    var last: String? = null
        private set
    var canLearn = true
        private set
    fun screen(action: String, ok: Boolean, changed: Boolean, detail: String) {
        val verified = ok && action in setOf("open_app", "type")
        if (!verified) canLearn = false
        last = when {
            !ok || verified -> detail
            changed -> "Ekran değişti. İstenen sonucun gerçekleştiğini doğrulayamadım."
            else -> "İstek iletildi ancak ekranda bir değişiklik doğrulayamadım."
        }
    }
    fun native(detail: String) {
        last = detail
        canLearn = false
    }
}
