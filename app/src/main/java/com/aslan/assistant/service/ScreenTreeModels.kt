package com.aslan.assistant.service

import java.security.MessageDigest

data class ScreenBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun toCompactString(): String = "[$left,$top,$right,$bottom]"
}

data class ScreenNode(
    val id: Int,
    val className: String,
    val viewId: String?,
    val text: String?,
    val contentDescription: String?,
    val isClickable: Boolean,
    val isLongClickable: Boolean,
    val isScrollable: Boolean,
    val isEditable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isFocused: Boolean,
    val isPassword: Boolean,
    val isEnabled: Boolean,
    val bounds: ScreenBounds,
    val hintText: String? = null
) {
    fun flagsString(): String {
        val flags = ArrayList<String>(8)
        if (isClickable) flags.add("clk")
        if (isLongClickable) flags.add("lclk")
        if (isScrollable) flags.add("scr")
        if (isEditable) flags.add("edit")
        if (isCheckable) flags.add(if (isChecked) "chk=1" else "chk=0")
        if (isFocused) flags.add("foc")
        if (isPassword) flags.add("pwd")
        if (!isEnabled) flags.add("dis")
        return flags.joinToString(",")
    }
}

enum class ScreenReadStatus {
    OK,
    SERVICE_DISCONNECTED,
    BLOCKED_OR_SECURE,
    SENSITIVE_SYSTEM_DIALOG
}

data class ScreenSnapshot(
    val capturedAtMs: Long,
    val packageName: String,
    val status: ScreenReadStatus,
    val nodes: List<ScreenNode>,
    val compactText: String,
    val screenHash: String,
    val hasPasswordFields: Boolean,
    val warningMessage: String? = null
)

object CompactScreenFormatter {
    const val PASSWORD_REDACTED_PLACEHOLDER = "[PAROLA ALANI]"
    private const val MAX_TEXT_LENGTH = 110
    private const val MAX_DESC_LENGTH = 90

    fun simplifyClassName(fullClassName: String?): String {
        if (fullClassName.isNullOrBlank()) return "View"
        return fullClassName.substringAfterLast('.').ifBlank { "View" }
    }

    fun sanitizeField(raw: String?, maxLen: Int, isPassword: Boolean): String {
        if (isPassword) return PASSWORD_REDACTED_PLACEHOLDER
        if (raw.isNullOrBlank()) return ""
        val cleaned = raw
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('|', '/')
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.length > maxLen) {
            cleaned.take(maxLen - 1) + "…"
        } else {
            cleaned
        }
    }

    fun formatNodeLine(node: ScreenNode): String {
        val shortClass = simplifyClassName(node.className)
        val rawMain = sanitizeField(node.text, MAX_TEXT_LENGTH, node.isPassword)
        val safeText = if (rawMain.isNotBlank() || node.isPassword) {
            rawMain
        } else {
            val hint = sanitizeField(node.hintText, 50, isPassword = false)
            if (hint.isNotBlank()) "[hint:$hint]" else ""
        }
        val baseDesc = sanitizeField(node.contentDescription, MAX_DESC_LENGTH, isPassword = false)
        val shortRid = node.viewId?.takeIf {
            it.isNotBlank() && it.length <= 28 &&
                (baseDesc.isBlank() || node.isEditable || node.isCheckable || (node.isClickable && safeText.isBlank()))
        }
        val safeDesc = when {
            shortRid == null -> baseDesc
            baseDesc.isBlank() -> "rid=$shortRid"
            else -> "$baseDesc (rid=$shortRid)"
        }
        val flags = node.flagsString()
        val bounds = node.bounds.toCompactString()
        return "${node.id} | $shortClass | $safeText | $safeDesc | $flags | $bounds"
    }

    fun formatTree(nodes: List<ScreenNode>): String {
        if (nodes.isEmpty()) return "(okunabilir öğe yok)"
        return nodes.joinToString("\n") { formatNodeLine(it) }
    }

    fun computeHash(packageName: String, nodes: List<ScreenNode>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(packageName.toByteArray())
        for (node in nodes) {
            val signature = buildString {
                append(simplifyClassName(node.className)).append('|')
                append(sanitizeField(node.text, 60, node.isPassword)).append('|')
                append(sanitizeField(node.contentDescription, 60, false)).append('|')
                append(node.flagsString()).append('|')
                append(node.bounds.toCompactString()).append('\n')
            }
            digest.update(signature.toByteArray())
        }
        return digest.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    fun formatDeltaOrFull(previous: ScreenSnapshot?, current: ScreenSnapshot): String {
        if (previous == null || previous.packageName != current.packageName) {
            return current.compactText
        }
        if (previous.screenHash == current.screenHash) {
            return "(ekran önceki adımla aynı; ${current.nodes.size} öğe)"
        }
        val prevSignatures = previous.nodes.mapTo(HashSet(previous.nodes.size)) { nodeSignatureWithoutId(it) }
        val changedOrAdded = current.nodes.filter { nodeSignatureWithoutId(it) !in prevSignatures }
        // If most of the screen changed or diff is empty (pure removal), send full compact tree.
        if (changedOrAdded.isEmpty() || changedOrAdded.size > (current.nodes.size * 2) / 3) {
            return current.compactText
        }
        val header = "(değişen/yeni ${changedOrAdded.size}/${current.nodes.size} öğe; mevcut tüm aktif id'ler güncel)"
        return header + "\n" + formatTree(changedOrAdded)
    }

    private fun nodeSignatureWithoutId(node: ScreenNode): String {
        return "${simplifyClassName(node.className)}|${sanitizeField(node.text, 80, node.isPassword)}|" +
            "${sanitizeField(node.contentDescription, 80, false)}|${node.flagsString()}|${node.bounds.toCompactString()}"
    }
}

class StuckDetector(private val repeatThreshold: Int = 3) {
    private var lastActionKey: String? = null
    private var lastScreenHash: String? = null
    private var consecutiveUnchangedCount: Int = 0
    private var consecutiveSameActionSameScreenCount: Int = 0

    data class StuckStatus(
        val screenChanged: Boolean,
        val isStuck: Boolean,
        val unchangedStreak: Int,
        val sameActionStreak: Int,
        val message: String?
    )

    fun record(actionKey: String, beforeHash: String, afterHash: String): StuckStatus {
        val screenChanged = beforeHash != afterHash
        if (!screenChanged) {
            consecutiveUnchangedCount++
            if (actionKey == lastActionKey && beforeHash == lastScreenHash) {
                consecutiveSameActionSameScreenCount++
            } else {
                consecutiveSameActionSameScreenCount = 1
            }
        } else {
            consecutiveUnchangedCount = 0
            consecutiveSameActionSameScreenCount = 0
        }
        lastActionKey = actionKey
        lastScreenHash = beforeHash

        val stuckByRepeat = consecutiveSameActionSameScreenCount >= repeatThreshold
        val stuckByNoChange = consecutiveUnchangedCount >= repeatThreshold
        val isStuck = stuckByRepeat || stuckByNoChange
        val msg = when {
            stuckByRepeat -> "Aynı eylem aynı ekranda $consecutiveSameActionSameScreenCount kez değişiklik yapmadı (takılma algılandı)."
            stuckByNoChange -> "Ekran art arda $consecutiveUnchangedCount eylemdir değişmiyor (takılma algılandı)."
            else -> null
        }
        return StuckStatus(
            screenChanged = screenChanged,
            isStuck = isStuck,
            unchangedStreak = consecutiveUnchangedCount,
            sameActionStreak = consecutiveSameActionSameScreenCount,
            message = msg
        )
    }

    fun reset() {
        lastActionKey = null
        lastScreenHash = null
        consecutiveUnchangedCount = 0
        consecutiveSameActionSameScreenCount = 0
    }
}
