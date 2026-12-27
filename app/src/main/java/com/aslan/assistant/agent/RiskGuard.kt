package com.aslan.assistant.agent

import com.aslan.assistant.service.ScreenSnapshot
import kotlinx.serialization.Serializable

@Serializable
enum class ConfirmationStrictness(val displayLabel: String) {
    LOW("Düşük (yalnızca ödeme/silme/güvenlik)"),
    MEDIUM("Orta (önerilen: ödeme, mesaj gönderme, silme, paylaşma, hesap)"),
    HIGH("Yüksek (her tıklama/gönderme/yazma öncesi sor)"),
    MODEL_ONLY("Yalnızca model CONFIRM isterse")
}

@Serializable
enum class ControlPermissionLevel(val displayLabel: String, val shortLabel: String) {
    ASK_EVERY_STEP("Her Adımda Sor", "Her Adımda"),
    CRITICAL_ONLY("Orta Yetki (Kritik İşlemlerde Sor)", "Orta (Kritik)"),
    FULL_AUTONOMOUS("Tam Yetkili (Otonom — Riskli)", "Tam Yetkili")
}

@Serializable
data class SecuritySettings(
    val confirmationStrictness: ConfirmationStrictness = ConfirmationStrictness.MEDIUM,
    val sensitiveAppsGuardEnabled: Boolean = true,
    val maskSensitiveData: Boolean = true,
    val sensitiveAppKeywords: List<String> = DEFAULT_SENSITIVE_APP_KEYWORDS,
    val alwaysAllowedRules: List<String> = emptyList(),
    val fullAuthorityAutonomousMode: Boolean = false,
    val allowScreenUiControl: Boolean = true,
    val screenControlPermissionLevel: ControlPermissionLevel = ControlPermissionLevel.CRITICAL_ONLY,
    val terminalPermissionLevel: ControlPermissionLevel = ControlPermissionLevel.CRITICAL_ONLY
) {
    val effectiveScreenFullAutonomous: Boolean
        get() = fullAuthorityAutonomousMode || screenControlPermissionLevel == ControlPermissionLevel.FULL_AUTONOMOUS

    val effectiveTerminalFullAutonomous: Boolean
        get() = terminalPermissionLevel == ControlPermissionLevel.FULL_AUTONOMOUS

    companion object {
        val DEFAULT_SENSITIVE_APP_KEYWORDS = listOf(
            "garanti", "isbank", "akbank", "yapikredi", "ziraat", "vakifbank",
            "halkbank", "qnb", "finansbank", "denizbank", "enpara", "papara",
            "tosla", "kuveytturk", "teb", "ingbank", "bank", "wallet",
            "bitwarden", "1password", "keepass", "lastpass", "dashlane",
            "authenticator", "authy", "edevlet", "turkiye.gov"
        )
    }
}

object RiskGuard {
    fun isScreenHelp(message: String): Boolean {
        val m = message.lowercase(java.util.Locale.forLanguageTag("tr"))
        return "flag_secure" in m || "güvenli pencere" in m || "korumalı ekran" in m ||
            Regex("""ekran.{0,48}(okunam|okuyam|görem|erişem|okuma izni|erişim izni)|(?:manuel olarak|elle) aç""").containsMatchIn(m)
    }
    private val approvalQuestion = Regex(
        """^(?:confirm\s*:|(?:ekranı okumak|ekranı kontrol etmek|devam etmek) için izin veriyor musunuz[?.! ]*$)|(?:onaylıyor musunuz|onaylıyor musun|devam edeyim mi|ekranı okuyabilir miyim|ekranı kontrol edebilir miyim)[?.! ]*$""",
        RegexOption.IGNORE_CASE
    )

    fun isApprovalQuestion(message: String) = approvalQuestion.containsMatchIn(message.trim())

    private val highRiskKeywords = listOf(
        "öde", "ödeme", "satın al", "onayla ve öde", "havale", "eft", "transfer",
        "pay", "purchase", "buy now", "checkout",
        "sil", "kalıcı sil", "hesabı sil", "kaldır", "sıfırla", "fabrika",
        "delete", "remove", "uninstall", "erase", "factory reset",
        "parola", "şifre değiştir", "2fa", "güvenlik", "izin ver", "yükle", "install"
    )

    private val mediumRiskKeywords = highRiskKeywords + listOf(
        "gönder", "send", "paylaş", "share", "yayınla", "post", "tweet",
        "yanıtla", "ilet", "forward", "arama yap", "ara", "call",
        "abone ol", "sipariş ver", "order"
    )

    private val criticalPatterns = mediumRiskKeywords.filterNot { it == "ara" }
        .map { Regex("""(?<![\p{L}\p{N}])${Regex.escape(it)}(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE) }

    fun isCriticalScreenAction(description: String): Boolean =
        criticalPatterns.any { it.containsMatchIn(description) }

    fun isSensitiveApp(packageName: String?, settings: SecuritySettings): Boolean {
        if (settings.effectiveScreenFullAutonomous) return false
        if (!settings.sensitiveAppsGuardEnabled || packageName.isNullOrBlank()) return false
        if ("app:$packageName" in settings.alwaysAllowedRules) return false
        val lower = packageName.lowercase()
        return settings.sensitiveAppKeywords.any { kw ->
            val clean = kw.trim().lowercase()
            clean.isNotEmpty() && lower.contains(clean)
        }
    }

    fun buildRuleKey(packageName: String?, action: String, targetText: String?): String {
        val pkg = packageName.orEmpty().ifBlank { "any" }
        val category = classifyRiskCategory(targetText.orEmpty().lowercase())
        return if (category != null) "cat:$pkg:$category" else "act:$pkg:$action:${targetText.orEmpty().trim().lowercase().take(20)}"
    }

    fun classifyRiskCategory(descriptorLower: String): String? {
        return when {
            descriptorLower.contains("öde") || descriptorLower.contains("satın al") ||
                descriptorLower.contains("pay") || descriptorLower.contains("havale") ||
                descriptorLower.contains("eft") || descriptorLower.contains("transfer") ||
                descriptorLower.contains("checkout") -> "payment"
            descriptorLower.contains("gönder") || descriptorLower.contains("send") ||
                descriptorLower.contains("paylaş") || descriptorLower.contains("share") ||
                descriptorLower.contains("yayınla") || descriptorLower.contains("post") -> "send_share"
            descriptorLower.contains("sil") || descriptorLower.contains("delete") ||
                descriptorLower.contains("kaldır") || descriptorLower.contains("uninstall") ||
                descriptorLower.contains("sıfırla") || descriptorLower.contains("erase") -> "delete"
            descriptorLower.contains("ara") || descriptorLower.contains("call") -> "call"
            descriptorLower.contains("şifre") || descriptorLower.contains("parola") ||
                descriptorLower.contains("güvenlik") || descriptorLower.contains("2fa") -> "security"
            else -> null
        }
    }

    private fun isSafeNotificationDismiss(packageName: String?, descriptorLower: String): Boolean {
        if (packageName != "com.android.systemui") return false
        return descriptorLower.contains("bildirim") ||
            descriptorLower.contains("notification") ||
            descriptorLower.contains("tümünü temizle") ||
            descriptorLower.contains("clear all") ||
            descriptorLower.contains("temizle") ||
            descriptorLower.contains("kapat") ||
            descriptorLower.contains("dismiss")
    }

    /**
     * Checks independent Terminal permission level (ASK_EVERY_STEP / CRITICAL_ONLY / FULL_AUTONOMOUS).
     * Returns (promptMessage, ruleKey) if user approval is required, or null if allowed immediately.
     */
    fun checkTerminalConfirmationNeeded(
        command: String,
        settings: SecuritySettings,
        sessionConfirmedCategories: Set<String> = emptySet()
    ): Pair<String, String>? {
        if (settings.effectiveTerminalFullAutonomous) return null
        val isHighImpact = com.aslan.assistant.service.AslanTerminalEngine.isHighImpactCommand(command)
        val cmdKey = "term:${command.trim().substringBefore(' ').lowercase().take(20)}"
        if (settings.terminalPermissionLevel != ControlPermissionLevel.ASK_EVERY_STEP && cmdKey in settings.alwaysAllowedRules) return null

        return when (settings.terminalPermissionLevel) {
            ControlPermissionLevel.FULL_AUTONOMOUS -> null
            ControlPermissionLevel.ASK_EVERY_STEP -> {
                "Terminal komutu çalıştırılsın mı?\n$command" to cmdKey
            }
            ControlPermissionLevel.CRITICAL_ONLY -> {
                if (cmdKey in sessionConfirmedCategories) return null
                if (isHighImpact) {
                    "Kritik terminal komutu (kurulum/silme/betik) onay gerektiriyor:\n$command" to cmdKey
                } else null
            }
        }
    }

    fun checkConfirmationNeeded(
        decision: AgentDecision,
        snapshot: ScreenSnapshot?,
        settings: SecuritySettings,
        alreadyConfirmedSignature: String?,
        sessionConfirmedCategories: Set<String> = emptySet()
    ): Pair<String, String>? {
        if (settings.effectiveScreenFullAutonomous) return null
        val sig = "${decision.action}:${decision.nodeId}:${decision.text.orEmpty().take(30)}"
        if (alreadyConfirmedSignature == sig) return null

        val targetNode = decision.nodeId?.let { id -> snapshot?.nodes?.firstOrNull { it.id == id } }
        val targetLabel = targetNode?.text ?: targetNode?.contentDescription ?: decision.thought
        val actualTarget = listOfNotNull(targetNode?.text, targetNode?.contentDescription,
            targetNode?.viewId?.substringAfterLast('/')?.replace('_', ' ')).joinToString(" ").trim()
        val nodeDescriptor = actualTarget.ifBlank { decision.thought }.lowercase()

        val ruleKey = buildRuleKey(snapshot?.packageName, decision.action, nodeDescriptor.ifBlank { targetLabel })
        if (settings.screenControlPermissionLevel == ControlPermissionLevel.ASK_EVERY_STEP &&
            decision.action in setOf("click", "long_click", "type", "tap_xy", "scroll", "swipe", "open_app",
                "open_settings_panel", "back", "home", "recents", "notifications", "quick_settings")
        ) {
            return "Her adımda onay açık: '${decision.action}' ($targetLabel) uygulansın mı?" to ruleKey
        }

        if (ruleKey in settings.alwaysAllowedRules) return null
        // Never nag for normal notification shade clearing in SystemUI under CRITICAL_ONLY
        if (isSafeNotificationDismiss(snapshot?.packageName, nodeDescriptor)) return null
        if (ruleKey in sessionConfirmedCategories) return null

        if (decision.action == "ask_user" &&
            decision.message?.trim()?.startsWith("CONFIRM:", ignoreCase = true) == true
        ) {
            val clean = decision.message.trim().removePrefix("CONFIRM:").removePrefix("confirm:").trim()
            return clean to ruleKey
        }

        if (decision.action !in setOf("click", "long_click", "type", "tap_xy")) return null
        val phoneSurface = snapshot?.packageName.orEmpty().let {
            it.contains("dialer") || it.contains("contacts") || it.contains("telecom")
        }
        val dial = phoneSurface && (nodeDescriptor == "ara" || nodeDescriptor.startsWith("ara "))
        return if (dial || isCriticalScreenAction(nodeDescriptor)) {
            "Kritik işlem. '$targetLabel' işlemini onaylıyor musunuz?" to ruleKey
        } else null
    }
}
