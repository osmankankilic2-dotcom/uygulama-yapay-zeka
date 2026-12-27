package com.aslan.assistant.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.overlay.FloatingButtonController
import java.util.concurrent.atomic.AtomicReference

data class CapturedScreen(
    val snapshot: ScreenSnapshot,
    val nodeMap: Map<Int, AccessibilityNodeInfo>
)

class ScreenTreeReader(private val service: AccessibilityService) {

    private val latestCapture = AtomicReference<CapturedScreen?>(null)

    fun getLatestCapture(): CapturedScreen? = latestCapture.get()

    fun getNode(nodeId: Int): AccessibilityNodeInfo? = latestCapture.get()?.nodeMap?.get(nodeId)

    fun capture(includeSelfApp: Boolean = false): CapturedScreen {
        val ownPackage = service.applicationContext.packageName
        val candidateRoots = if (includeSelfApp) {
            listOfNotNull(runCatching { service.rootInActiveWindow }.getOrNull())
        } else collectTargetRoots(ownPackage, false)

        if (candidateRoots.isEmpty()) {
            val activePkg = service.rootInActiveWindow?.packageName?.toString() ?: "bilinmiyor"
            val snapshot = ScreenSnapshot(
                capturedAtMs = System.currentTimeMillis(),
                packageName = activePkg,
                status = ScreenReadStatus.BLOCKED_OR_SECURE,
                nodes = emptyList(),
                compactText = if (activePkg == ownPackage && !includeSelfApp)
                    "(Aslan ön planda, kendi arayüzü hariç tutuldu)" else "(Ekran içeriği alınamadı)",
                screenHash = "blocked",
                hasPasswordFields = false,
                warningMessage = if (activePkg == ownPackage && !includeSelfApp) null else "Ekran içeriği alınamadı."
            )
            val result = CapturedScreen(snapshot, emptyMap())
            latestCapture.set(result)
            AppLogger.warn("ScreenTree", "Ekran ağacı boş/engelli (paket=$activePkg).")
            return result
        }

        val primaryPackage = candidateRoots.first().packageName?.toString() ?: "bilinmiyor"
        val nodes = ArrayList<ScreenNode>(64)
        val nodeMap = LinkedHashMap<Int, AccessibilityNodeInfo>(64)
        var nextId = 1
        var hasPassword = false

        val displayMetrics = service.resources.displayMetrics
        val screenWidth = displayMetrics.widthPixels
        val screenHeight = displayMetrics.heightPixels

        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_DEPTH || nodes.size >= MAX_NODES) return
            if (!node.isVisibleToUser) return

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val bounds = ScreenBounds(rect.left, rect.top, rect.right, rect.bottom)

            val onScreen = !bounds.isEmpty &&
                bounds.right > 0 &&
                bounds.bottom > 0 &&
                bounds.left < screenWidth &&
                bounds.top < screenHeight

            val isPassword = node.isPassword || isPasswordInputType(node.inputType)
            if (isPassword) {
                hasPassword = true
            }

            // CRITICAL: Never read text or hints from password fields.
            val rawText = if (isPassword) null else node.text?.toString()?.takeIf { it.isNotBlank() }
            val rawHint = if (isPassword) null else runCatching { node.hintText?.toString()?.takeIf { it.isNotBlank() } }.getOrNull()
            val rawDesc = node.contentDescription?.toString()?.takeIf { it.isNotBlank() }

            val isInteractive = node.isClickable ||
                node.isLongClickable ||
                node.isScrollable ||
                node.isEditable ||
                node.isCheckable ||
                node.isFocused

            if (onScreen && (isInteractive || rawText != null || rawHint != null || rawDesc != null || isPassword)) {
                val id = nextId++
                val screenNode = ScreenNode(
                    id = id,
                    className = node.className?.toString() ?: "View",
                    viewId = node.viewIdResourceName?.substringAfterLast('/'),
                    text = rawText,
                    contentDescription = rawDesc,
                    isClickable = node.isClickable,
                    isLongClickable = node.isLongClickable,
                    isScrollable = node.isScrollable,
                    isEditable = node.isEditable,
                    isCheckable = node.isCheckable,
                    isChecked = node.isChecked,
                    isFocused = node.isFocused,
                    isPassword = isPassword,
                    isEnabled = node.isEnabled,
                    bounds = bounds,
                    hintText = rawHint
                )
                nodes.add(screenNode)
                nodeMap[id] = node
            }

            val childCount = node.childCount
            for (i in 0 until childCount) {
                if (nodes.size >= MAX_NODES) break
                traverse(node.getChild(i), depth + 1)
            }
        }

        for (root in candidateRoots) {
            traverse(root, 0)
        }

        val isSensitiveSystemDialog = isSensitiveSystemPackage(primaryPackage)
        val status = when {
            nodes.isEmpty() -> ScreenReadStatus.BLOCKED_OR_SECURE
            isSensitiveSystemDialog -> ScreenReadStatus.SENSITIVE_SYSTEM_DIALOG
            else -> ScreenReadStatus.OK
        }

        val warning = when {
            status == ScreenReadStatus.BLOCKED_OR_SECURE ->
                "Pencerede okunabilir öğe bulunamadı."
            status == ScreenReadStatus.SENSITIVE_SYSTEM_DIALOG ->
                "Sistem izin veya güvenlik diyaloğu açık ($primaryPackage). Otomatik dokunma kısıtlanabilir; gerekirse elle onaylayın."
            hasPassword ->
                "Ekranda parola alanı algılandı; parola içeriği okunmadı ve modele gönderilmeyecek."
            else -> null
        }

        val compact = CompactScreenFormatter.formatTree(nodes)
        val hash = CompactScreenFormatter.computeHash(primaryPackage, nodes)
        val snapshot = ScreenSnapshot(
            capturedAtMs = System.currentTimeMillis(),
            packageName = primaryPackage,
            status = status,
            nodes = nodes,
            compactText = compact,
            screenHash = hash,
            hasPasswordFields = hasPassword,
            warningMessage = warning
        )

        val result = CapturedScreen(snapshot, nodeMap)
        latestCapture.set(result)
        return result
    }

    private fun collectTargetRoots(
        ownPackage: String,
        includeSelfApp: Boolean
    ): List<AccessibilityNodeInfo> {
        val roots = ArrayList<AccessibilityNodeInfo>(2)
        val windows = runCatching { service.windows }.getOrNull().orEmpty()

        val filtered = windows
            .filter { win ->
                // NEVER read our own accessibility overlays (floating dot or approval dialog)
                if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) return@filter false
                val titleStr = win.title?.toString()
                if (titleStr == FloatingButtonController.OVERLAY_WINDOW_TITLE ||
                    titleStr == com.aslan.assistant.overlay.ExternalApprovalOverlay.APPROVAL_WINDOW_TITLE ||
                    titleStr == com.aslan.assistant.overlay.LiveOverlayController.LIVE_OVERLAY_WINDOW_TITLE
                ) return@filter false
                if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return@filter false
                if (win.type == AccessibilityWindowInfo.TYPE_SYSTEM && !win.isActive && !win.isFocused) {
                    return@filter false
                }
                true
            }
            .sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.isFocused }
                    .thenByDescending { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                    .thenByDescending { it.layer }
            )

        for (win in filtered) {
            val root = runCatching { win.root }.getOrNull() ?: continue
            val pkg = root.packageName?.toString()
            if (!includeSelfApp && pkg == ownPackage) continue
            // Skip pure status/navigation bars when an application window is already captured
            if (roots.isNotEmpty() && pkg == SYSTEM_UI_PACKAGE && win.type == AccessibilityWindowInfo.TYPE_SYSTEM) {
                continue
            }
            roots.add(root)
            // Keep top active application window (plus at most one modal dialog on top)
            if (roots.size >= 2) break
        }

        if (roots.isEmpty()) {
            val fallback = runCatching { service.rootInActiveWindow }.getOrNull()
            if (fallback != null && (includeSelfApp || fallback.packageName?.toString() != ownPackage)) {
                roots.add(fallback)
            }
        }
        return roots
    }

    private fun isPasswordInputType(inputType: Int): Boolean {
        val typeClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (typeClass) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun isSensitiveSystemPackage(packageName: String): Boolean {
        return packageName in SENSITIVE_SYSTEM_PACKAGES
    }

    companion object {
        private const val MAX_NODES = 120
        private const val MAX_DEPTH = 28
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private val SENSITIVE_SYSTEM_PACKAGES = setOf(
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.vpndialogs",
            "com.android.credentialmanager"
        )
    }
}
