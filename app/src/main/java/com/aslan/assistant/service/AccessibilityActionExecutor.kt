package com.aslan.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.asExecutor
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

enum class ScrollDirection(val wireName: String, val displayLabel: String) {
    DOWN("down", "Aşağı"),
    UP("up", "Yukarı"),
    LEFT("left", "Sola"),
    RIGHT("right", "Sağa");

    companion object {
        fun fromString(raw: String?): ScrollDirection {
            return when (raw?.trim()?.lowercase()) {
                "up", "yukari", "yukarı" -> UP
                "left", "sol", "sola" -> LEFT
                "right", "sag", "sağ", "sağa" -> RIGHT
                else -> DOWN
            }
        }
    }
}

sealed interface AccessibilityAction {
    data class Click(val nodeId: Int) : AccessibilityAction
    data class LongClick(val nodeId: Int) : AccessibilityAction
    data class Type(val nodeId: Int, val text: String, val submit: Boolean = false) : AccessibilityAction
    data class Scroll(val nodeId: Int?, val direction: ScrollDirection) : AccessibilityAction
    data class Swipe(
        val direction: ScrollDirection,
        val startX: Int? = null,
        val startY: Int? = null,
        val endX: Int? = null,
        val endY: Int? = null
    ) : AccessibilityAction

    data class TapXy(val x: Int, val y: Int) : AccessibilityAction
    data object Back : AccessibilityAction
    data object Home : AccessibilityAction
    data object Recents : AccessibilityAction
    data object Notifications : AccessibilityAction
    data object QuickSettings : AccessibilityAction
    data class OpenApp(val app: String) : AccessibilityAction
    data class Wait(val durationMs: Long = 1000L) : AccessibilityAction
    data class TakeScreenshot(val enabledByUser: Boolean) : AccessibilityAction

    fun signatureKey(): String = when (this) {
        is Click -> "click:$nodeId"
        is LongClick -> "long_click:$nodeId"
        is Type -> "type:$nodeId:${text.take(24)}${if (submit) ":enter" else ""}"
        is Scroll -> "scroll:${nodeId ?: "any"}:${direction.wireName}"
        is Swipe -> "swipe:${direction.wireName}:$startX,$startY->$endX,$endY"
        is TapXy -> "tap_xy:$x,$y"
        Back -> "back"
        Home -> "home"
        Recents -> "recents"
        Notifications -> "notifications"
        QuickSettings -> "quick_settings"
        is OpenApp -> "open_app:${app.trim().lowercase()}"
        is Wait -> "wait:$durationMs"
        is TakeScreenshot -> "screenshot"
    }
}

data class ActionExecutionResult(
    val success: Boolean,
    val message: String,
    val screenChanged: Boolean,
    val isStuck: Boolean = false,
    val stuckMessage: String? = null,
    val requiresUserHelp: Boolean = false,
    val afterSnapshot: ScreenSnapshot? = null,
    val screenshotJpegBytes: ByteArray? = null
)

class AccessibilityActionExecutor(
    private val service: AccessibilityService,
    private val treeReader: ScreenTreeReader,
    private val getEventSeq: () -> Long = { 0L },
    private val awaitScreenChange: (suspend (Long, Long) -> Unit)? = null
) {
    private val stuckDetector = StuckDetector(repeatThreshold = 3)

    fun resetStuckTracking() {
        stuckDetector.reset()
    }

    suspend fun execute(
        action: AccessibilityAction,
        includeSelfApp: Boolean = false,
        postActionDelayMs: Long = DEFAULT_POST_ACTION_DELAY_MS
    ): ActionExecutionResult {
        val beforeCapture = treeReader.getLatestCapture() ?: treeReader.capture(includeSelfApp)
        val beforeHash = beforeCapture.snapshot.screenHash
        val seqBefore = getEventSeq()

        val outcome = try {
            performActionInternal(action)
        } catch (err: Throwable) {
            ErrorNotifier.reportError(
                tag = "ActionExecutor",
                userMessage = "Eylem uygulanırken hata oluştu (${action.signatureKey()}).",
                throwable = err
            )
            RawOutcome(
                success = false,
                message = "Hata: ${err.message ?: err::class.java.simpleName}"
            )
        }

        if (action is AccessibilityAction.TakeScreenshot) {
            return ActionExecutionResult(
                success = outcome.success,
                message = outcome.message,
                screenChanged = false,
                requiresUserHelp = outcome.requiresUserHelp,
                afterSnapshot = beforeCapture.snapshot,
                screenshotJpegBytes = outcome.screenshotBytes
            )
        }

        val maxSettle = when (action) {
            is AccessibilityAction.OpenApp -> maxOf(postActionDelayMs, 340L)
            is AccessibilityAction.Wait -> 80L
            else -> postActionDelayMs
        }
        val waiter = awaitScreenChange
        if (waiter != null && action !is AccessibilityAction.Wait) {
            waiter(seqBefore, maxSettle)
        } else {
            delay(maxSettle)
        }

        val afterCapture = treeReader.capture(includeSelfApp)
        val afterSnapshot = afterCapture.snapshot
        val stuckStatus = if (action is AccessibilityAction.Wait) {
            StuckDetector.StuckStatus(
                screenChanged = beforeHash != afterSnapshot.screenHash,
                isStuck = false,
                unchangedStreak = 0,
                sameActionStreak = 0,
                message = null
            )
        } else {
            stuckDetector.record(action.signatureKey(), beforeHash, afterSnapshot.screenHash)
        }

        var requiresHelp = outcome.requiresUserHelp
        if (afterSnapshot.status == ScreenReadStatus.BLOCKED_OR_SECURE) {
            requiresHelp = true
            val warn = afterSnapshot.warningMessage ?: "Korumalı pencere okunamıyor."
            AppLogger.warn("ActionExecutor", warn)
            ErrorNotifier.speakInfo(warn)
        } else if (afterSnapshot.status == ScreenReadStatus.SENSITIVE_SYSTEM_DIALOG && !stuckStatus.screenChanged) {
            requiresHelp = true
            val warn = afterSnapshot.warningMessage ?: "Sistem güvenlik diyaloğu kullanıcı onayı gerektiriyor."
            AppLogger.warn("ActionExecutor", warn)
            ErrorNotifier.speakInfo(warn)
        }

        if (stuckStatus.isStuck && stuckStatus.message != null) {
            AppLogger.warn("ActionExecutor", stuckStatus.message)
        }

        val logLine = "${action.signatureKey()} -> ${if (outcome.success) "OK" else "FAIL"} " +
            "(ekranDeğişti=${stuckStatus.screenChanged}): ${outcome.message}"
        if (outcome.success) {
            AppLogger.info("ActionExecutor", logLine)
        } else {
            AppLogger.warn("ActionExecutor", logLine)
        }

        return ActionExecutionResult(
            success = outcome.success,
            message = outcome.message,
            screenChanged = stuckStatus.screenChanged,
            isStuck = stuckStatus.isStuck,
            stuckMessage = stuckStatus.message,
            requiresUserHelp = requiresHelp,
            afterSnapshot = afterSnapshot
        )
    }

    private suspend fun performActionInternal(action: AccessibilityAction): RawOutcome {
        return when (action) {
            is AccessibilityAction.Click -> performClick(action.nodeId, longClick = false)
            is AccessibilityAction.LongClick -> performClick(action.nodeId, longClick = true)
            is AccessibilityAction.Type -> performType(action.nodeId, action.text, action.submit)
            is AccessibilityAction.Scroll -> performScroll(action.nodeId, action.direction)
            is AccessibilityAction.Swipe -> performSwipe(action)
            is AccessibilityAction.TapXy -> {
                val ok = dispatchTapGesture(action.x, action.y, TAP_DURATION_MS)
                RawOutcome(
                    success = ok,
                    message = if (ok) "Koordinata dokunuldu (${action.x}, ${action.y})."
                    else "Koordinata dokunulamadı (${action.x}, ${action.y})."
                )
            }
            AccessibilityAction.Back -> performGlobal(AccessibilityService.GLOBAL_ACTION_BACK, "Geri")
            AccessibilityAction.Home -> performGlobal(AccessibilityService.GLOBAL_ACTION_HOME, "Ana ekran")
            AccessibilityAction.Recents -> performGlobal(AccessibilityService.GLOBAL_ACTION_RECENTS, "Son uygulamalar")
            AccessibilityAction.Notifications -> performGlobal(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Bildirim paneli")
            AccessibilityAction.QuickSettings -> performGlobal(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, "Hızlı ayarlar")
            is AccessibilityAction.OpenApp -> {
                val res = AppLauncher.launchByNameOrPackage(service, action.app)
                RawOutcome(success = res.success, message = res.message)
            }
            is AccessibilityAction.Wait -> {
                val ms = action.durationMs.coerceIn(100L, 10_000L)
                delay(ms)
                RawOutcome(success = true, message = "${ms} ms beklendi.")
            }
            is AccessibilityAction.TakeScreenshot -> performOptionalScreenshot(action.enabledByUser)
        }
    }

    private suspend fun performClick(nodeId: Int, longClick: Boolean): RawOutcome {
        val node = treeReader.getNode(nodeId)
            ?: return RawOutcome(false, "Öğe #$nodeId güncel ekran ağacında bulunamadı.")

        val target = findAncestorMatching(node) {
            if (longClick) it.isLongClickable else it.isClickable
        } ?: findClickableChild(node, longClick) ?: node

        val actionConst = if (longClick) {
            AccessibilityNodeInfo.ACTION_LONG_CLICK
        } else {
            AccessibilityNodeInfo.ACTION_CLICK
        }

        val performed = withContext(Dispatchers.Main.immediate) {
            runCatching { target.performAction(actionConst) }.getOrDefault(false)
        }
        if (performed) {
            val verb = if (longClick) "uzun basıldı" else "tıklandı"
            return RawOutcome(true, "Öğe #$nodeId $verb.")
        }

        // Fallback to gesture tap/long-press on bounds center
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            val duration = if (longClick) LONG_PRESS_DURATION_MS else TAP_DURATION_MS
            val gestureOk = dispatchTapGesture(rect.centerX(), rect.centerY(), duration)
            if (gestureOk) {
                val verb = if (longClick) "koordinatla uzun basıldı" else "koordinatla dokunuldu"
                return RawOutcome(true, "Öğe #$nodeId $verb (${rect.centerX()}, ${rect.centerY()}).")
            }
        }
        return RawOutcome(false, "Öğe #$nodeId tıklanamadı.")
    }

    private fun findClickableChild(node: AccessibilityNodeInfo, longClick: Boolean): AccessibilityNodeInfo? {
        val count = node.childCount.coerceAtMost(8)
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (if (longClick) child.isLongClickable else child.isClickable) return child
        }
        return null
    }

    private suspend fun performType(nodeId: Int, text: String, submit: Boolean): RawOutcome {
        val node = treeReader.getNode(nodeId)
            ?: return RawOutcome(false, "Metin alanı #$nodeId bulunamadı.")

        if (node.isPassword) {
            val msg = "Parola alanına otomatik metin yazılmaz. Lütfen parolayı kendiniz girin."
            ErrorNotifier.speakInfo(msg)
            return RawOutcome(success = false, message = msg, requiresUserHelp = true)
        }

        val target = if (node.isEditable) node else (findAncestorMatching(node) { it.isEditable } ?: node)

        if (target.isPassword) return RawOutcome(false, "Parola alanına yazılamaz.", requiresUserHelp = true)
        suspend fun verifyText(): RawOutcome {
            repeat(6) {
                delay(80)
                val matches = runCatching {
                    target.refresh() && !target.isPassword && target.text?.toString() == text
                }.getOrDefault(false)
                if (matches) {
                    if (!submit) return RawOutcome(true, "Metin alanda doğrulandı.")
                    val entered = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && runCatching {
                        target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }.getOrDefault(false)
                    return if (entered) RawOutcome(true, "Metin doğrulandı. Enter isteği kabul edildi, gönderim doğrulanmadı.")
                    else RawOutcome(false, "Metin doğrulandı fakat Enter uygulanamadı.")
                }
            }
            return RawOutcome(false, "Metin alanda doğrulanamadı. Gönderim yapılmadı.")
        }
        val setOk = withContext(Dispatchers.Main.immediate) {
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val wrote = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }
                .getOrDefault(false)
            wrote
        }

        if (setOk) {
            return verifyText()
        }

        // Clipboard paste fallback for WebViews / custom editors
        val pasteOk = withContext(Dispatchers.Main.immediate) {
            runCatching {
                val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("AslanInput", text))
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                pasted
            }.getOrDefault(false)
        }
        return if (pasteOk) {
            verifyText()
        } else {
            RawOutcome(false, "Öğe #$nodeId içine metin yazılamadı (alan düzenlenebilir değil).")
        }
    }

    private suspend fun performScroll(nodeId: Int?, direction: ScrollDirection): RawOutcome {
        val candidateNode = if (nodeId != null) {
            treeReader.getNode(nodeId)?.let { n ->
                if (n.isScrollable) n else findAncestorMatching(n) { it.isScrollable }
            }
        } else {
            val latest = treeReader.getLatestCapture()
            val firstScrollId = latest?.snapshot?.nodes?.firstOrNull { it.isScrollable }?.id
            firstScrollId?.let { latest.nodeMap[it] }
        }

        val actionConst = when (direction) {
            ScrollDirection.DOWN, ScrollDirection.RIGHT -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            ScrollDirection.UP, ScrollDirection.LEFT -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }

        if (candidateNode != null) {
            val ok = withContext(Dispatchers.Main.immediate) {
                runCatching { candidateNode.performAction(actionConst) }.getOrDefault(false)
            }
            if (ok) {
                return RawOutcome(true, "${direction.displayLabel} kaydırıldı.")
            }
        }

        // Fallback to gesture swipe
        val swipeOk = performDirectionalSwipeGesture(direction)
        return RawOutcome(
            success = swipeOk,
            message = if (swipeOk) "${direction.displayLabel} hareketle kaydırıldı."
            else "${direction.displayLabel} kaydırma başarısız oldu."
        )
    }

    private suspend fun performSwipe(swipe: AccessibilityAction.Swipe): RawOutcome {
        val ok = if (swipe.startX != null && swipe.startY != null && swipe.endX != null && swipe.endY != null) {
            dispatchSwipeGesture(swipe.startX, swipe.startY, swipe.endX, swipe.endY, SWIPE_DURATION_MS)
        } else {
            performDirectionalSwipeGesture(swipe.direction)
        }
        return RawOutcome(
            success = ok,
            message = if (ok) "Kaydırma hareketi tamamlandı (${swipe.direction.displayLabel})."
            else "Kaydırma hareketi uygulanamadı."
        )
    }

    private suspend fun performDirectionalSwipeGesture(direction: ScrollDirection): Boolean {
        val metrics = service.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val cx = w / 2
        val cy = h / 2

        return when (direction) {
            // Scroll down = finger moves upward
            ScrollDirection.DOWN -> dispatchSwipeGesture(cx, (h * 0.76f).toInt(), cx, (h * 0.26f).toInt(), SWIPE_DURATION_MS)
            // Scroll up = finger moves downward
            ScrollDirection.UP -> dispatchSwipeGesture(cx, (h * 0.28f).toInt(), cx, (h * 0.78f).toInt(), SWIPE_DURATION_MS)
            // Scroll right = finger moves left
            ScrollDirection.RIGHT -> dispatchSwipeGesture((w * 0.80f).toInt(), cy, (w * 0.20f).toInt(), cy, SWIPE_DURATION_MS)
            // Scroll left = finger moves right
            ScrollDirection.LEFT -> dispatchSwipeGesture((w * 0.20f).toInt(), cy, (w * 0.80f).toInt(), cy, SWIPE_DURATION_MS)
        }
    }

    private fun performGlobal(globalAction: Int, label: String): RawOutcome {
        val ok = runCatching { service.performGlobalAction(globalAction) }.getOrDefault(false)
        return RawOutcome(
            success = ok,
            message = if (ok) "$label isteği Android’e iletildi." else "$label eylemi başarısız oldu."
        )
    }

    private suspend fun dispatchTapGesture(x: Int, y: Int, durationMs: Long): Boolean {
        val metrics = service.resources.displayMetrics
        val safeX = x.coerceIn(1, (metrics.widthPixels - 1).coerceAtLeast(1)).toFloat()
        val safeY = y.coerceIn(1, (metrics.heightPixels - 1).coerceAtLeast(1)).toFloat()
        val path = Path().apply { moveTo(safeX, safeY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        return dispatchGestureSuspend(gesture)
    }

    private suspend fun dispatchSwipeGesture(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long
    ): Boolean {
        val metrics = service.resources.displayMetrics
        val maxX = (metrics.widthPixels - 1).coerceAtLeast(1)
        val maxY = (metrics.heightPixels - 1).coerceAtLeast(1)
        val path = Path().apply {
            moveTo(x1.coerceIn(1, maxX).toFloat(), y1.coerceIn(1, maxY).toFloat())
            lineTo(x2.coerceIn(1, maxX).toFloat(), y2.coerceIn(1, maxY).toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        return dispatchGestureSuspend(gesture)
    }

    private suspend fun dispatchGestureSuspend(gesture: GestureDescription): Boolean {
        return withTimeoutOrNull(GESTURE_TIMEOUT_MS) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine { cont ->
                    val dispatched = service.dispatchGesture(
                        gesture,
                        object : AccessibilityService.GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(true)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(false)
                            }
                        },
                        null
                    )
                    if (!dispatched && cont.isActive) {
                        cont.resume(false)
                    }
                }
            }
        } ?: false
    }

    private suspend fun performOptionalScreenshot(enabledByUser: Boolean): RawOutcome {
        if (!enabledByUser) {
            return RawOutcome(
                success = false,
                message = "Ekran görüntüsü özelliği ayarlarda kapalı. Kullanmak için ayarlardan açın."
            )
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return RawOutcome(
                success = false,
                message = "Ekran görüntüsü alma özelliği Android 11 (API 30) ve üzeri cihazlarda desteklenir."
            )
        }

        val result = withTimeoutOrNull(5_000L) {
            suspendCancellableCoroutine<RawOutcome> { cont ->
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    kotlinx.coroutines.Dispatchers.Default.asExecutor(),
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            val bytes = runCatching {
                                val buffer = screenshot.hardwareBuffer
                                val colorSpace = screenshot.colorSpace
                                try {
                                    val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace)
                                        ?: return@runCatching null
                                    val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                    hwBitmap.recycle()
                                    val scaled = scaleDownBitmap(swBitmap, maxWidth = 720)
                                    if (scaled !== swBitmap) swBitmap.recycle()
                                    val out = ByteArrayOutputStream()
                                    // Kept strictly in RAM; never written to device storage
                                    scaled.compress(Bitmap.CompressFormat.JPEG, 62, out)
                                    scaled.recycle()
                                    out.toByteArray()
                                } finally {
                                    buffer.close()
                                }
                            }.getOrNull()

                            if (cont.isActive) {
                                if (bytes != null) {
                                    cont.resume(
                                        RawOutcome(
                                            success = true,
                                            message = "Ekran görüntüsü RAM'de alındı (${bytes.size / 1024} KB, depolamaya yazılmadı).",
                                            screenshotBytes = bytes
                                        )
                                    )
                                } else {
                                    cont.resume(RawOutcome(false, "Ekran görüntüsü işlenemedi."))
                                }
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            val msg = when (errorCode) {
                                AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                                    "Ekran görüntüsü çok sık istendi, kısa süre bekleyin."
                                AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                                    "Erişilebilirlik ekran görüntüsü izni mevcut değil."
                                else ->
                                    "Ekran görüntüsü alınamadı (hata kodu: $errorCode; güvenli pencere açık olabilir)."
                            }
                            if (cont.isActive) {
                                cont.resume(RawOutcome(false, msg, requiresUserHelp = true))
                            }
                        }
                    }
                )
            }
        } ?: RawOutcome(false, "Ekran görüntüsü alma zaman aşımına uğradı.")

        if (!result.success) {
            ErrorNotifier.reportError("Screenshot", result.message)
        }
        return result
    }

    private fun scaleDownBitmap(src: Bitmap, maxWidth: Int): Bitmap {
        if (src.width <= maxWidth) return src
        val ratio = maxWidth.toFloat() / src.width.toFloat()
        val targetH = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, maxWidth, targetH, true)
    }

    private fun findAncestorMatching(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < 6) {
            if (predicate(current)) return current
            current = current.parent
            hops++
        }
        return null
    }

    private data class RawOutcome(
        val success: Boolean,
        val message: String,
        val requiresUserHelp: Boolean = false,
        val screenshotBytes: ByteArray? = null
    )

    companion object {
        private const val DEFAULT_POST_ACTION_DELAY_MS = 80L
        private const val TAP_DURATION_MS = 22L
        private const val LONG_PRESS_DURATION_MS = 460L
        private const val SWIPE_DURATION_MS = 95L
        private const val GESTURE_TIMEOUT_MS = 1_800L
    }
}
