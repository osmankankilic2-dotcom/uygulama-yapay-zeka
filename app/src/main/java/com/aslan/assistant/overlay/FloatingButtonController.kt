package com.aslan.assistant.overlay

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.AssistantRunState
import com.aslan.assistant.data.FloatingVisibilityMode
import com.aslan.assistant.data.OverlaySettings
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.util.ErrorNotifier
import kotlin.math.abs

class FloatingButtonController(
    private val service: AccessibilityService,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit
) {
    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(service).scaledTouchSlop

    private var containerView: FrameLayout? = null
    private var badgeView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isAttached: Boolean = false

    private var lastSettings: OverlaySettings = SettingsStore.overlaySettings.value
    private var lastRunState: AssistantRunState = AssistantRunState.IDLE

    fun update(runState: AssistantRunState, settings: OverlaySettings) {
        lastRunState = runState
        lastSettings = settings

        val shouldShow = when (settings.visibilityMode) {
            FloatingVisibilityMode.HIDDEN -> false
            FloatingVisibilityMode.ALWAYS -> true
            FloatingVisibilityMode.WHEN_RUNNING -> runState.isActiveSession || runState == AssistantRunState.ERROR
        }

        if (!shouldShow) {
            hide()
            return
        }

        if (!isAttached) {
            attach(runState, settings)
        } else {
            applyVisualState(runState, settings)
            applyLayoutSettings(settings)
        }
    }

    fun hide() {
        val view = containerView ?: return
        if (isAttached) {
            runCatching {
                windowManager.removeViewImmediate(view)
            }.onFailure { err ->
                AppLogger.warn("Overlay", "Yüzen düğme kaldırılırken uyarı: ${err.message}")
            }
            isAttached = false
        }
        containerView = null
        badgeView = null
        layoutParams = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attach(runState: AssistantRunState, settings: OverlaySettings) {
        val sizePx = dpToPx(settings.size.sizeDp)
        val (xPx, yPx) = resolvePosition(settings, sizePx)

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            x = xPx
            y = yPx
            title = OVERLAY_WINDOW_TITLE
        }

        val root = FrameLayout(service).apply {
            isClickable = true
            isLongClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            elevation = dpToPx(6).toFloat()
        }

        val label = TextView(service).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (settings.size.sizeDp <= 40) 14f else 18f)
            includeFontPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        root.addView(
            label,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        root.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
                val clickLabel = when (lastRunState) {
                    AssistantRunState.IDLE, AssistantRunState.ERROR -> "Asistanı başlat"
                    AssistantRunState.PAUSED -> "Devam ettir"
                    AssistantRunState.LISTENING, AssistantRunState.RUNNING -> "Duraklat"
                }
                info.addAction(
                    AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_CLICK,
                        clickLabel
                    )
                )
                info.addAction(
                    AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_LONG_CLICK,
                        "Tamamen durdur"
                    )
                )
            }
        }

        root.setOnClickListener { onTap() }
        root.setOnLongClickListener {
            vibrateShort()
            onLongPress()
            true
        }

        setupDragAndTapTouchListener(root, params)

        containerView = root
        badgeView = label
        layoutParams = params

        applyVisualState(runState, settings)

        runCatching {
            windowManager.addView(root, params)
            isAttached = true
            AppLogger.info("Overlay", "Yüzen düğme eklendi (${settings.size.sizeDp}dp, konum=${params.x},${params.y}).")
        }.onFailure { err ->
            isAttached = false
            containerView = null
            badgeView = null
            layoutParams = null
            ErrorNotifier.reportError(
                tag = "Overlay",
                userMessage = "Yüzen düğme ekrana çizilemedi. Erişilebilirlik servisini kapatıp tekrar açmayı deneyin.",
                throwable = err
            )
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDragAndTapTouchListener(root: View, params: WindowManager.LayoutParams) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var isDragging = false
        var longPressTriggered = false

        val longPressRunnable = Runnable {
            if (!isDragging) {
                longPressTriggered = true
                vibrateShort()
                onLongPress()
            }
        }

        root.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    isDragging = false
                    longPressTriggered = false
                    mainHandler.postDelayed(longPressRunnable, LONG_PRESS_TIMEOUT_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (isDragging) {
                        val metrics = service.resources.displayMetrics
                        val maxX = (metrics.widthPixels - params.width).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - params.height).coerceAtLeast(0)
                        params.x = (startX + dx).coerceIn(0, maxX)
                        params.y = (startY - dy).coerceIn(0, maxY)
                        if (isAttached) {
                            runCatching { windowManager.updateViewLayout(view, params) }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (isDragging) {
                        SettingsStore.saveOverlayPosition(params.x, params.y)
                    } else if (!longPressTriggered) {
                        view.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    true
                }
                else -> false
            }
        }
    }

    private fun applyVisualState(runState: AssistantRunState, settings: OverlaySettings) {
        val root = containerView ?: return
        val label = badgeView ?: return

        val (bgColor, strokeColor, symbol, a11yText) = when (runState) {
            AssistantRunState.IDLE -> VisualSpec(
                bgColor = Color.parseColor("#1B3A4B"),
                strokeColor = Color.parseColor("#F4A261"),
                symbol = "●",
                contentDescription = "Aslan Asistan sol alt noktası, hazır. Başlatmak için dokunun, taşımak için sürükleyin."
            )
            AssistantRunState.LISTENING -> VisualSpec(
                bgColor = Color.parseColor("#D97706"),
                strokeColor = Color.WHITE,
                symbol = "●",
                contentDescription = "Aslan Asistan dinliyor. Durdurmak için dokunun, duraklatmak için uzun basın."
            )
            AssistantRunState.RUNNING -> VisualSpec(
                bgColor = Color.parseColor("#DC2626"),
                strokeColor = Color.WHITE,
                symbol = "■",
                contentDescription = "Aslan Asistan çalışıyor. Asistanı hemen durdurmak için dokunun, duraklatmak için uzun basın."
            )
            AssistantRunState.PAUSED -> VisualSpec(
                bgColor = Color.parseColor("#1D4ED8"),
                strokeColor = Color.parseColor("#FDE047"),
                symbol = "▶",
                contentDescription = "Aslan Asistan duraklatıldı. Durdurmak için dokunun, devam ettirmek için uzun basın."
            )
            AssistantRunState.ERROR -> VisualSpec(
                bgColor = Color.parseColor("#B91C1C"),
                strokeColor = Color.WHITE,
                symbol = "!",
                contentDescription = "Aslan Asistan hata durumunda. Kapatmak için dokunun."
            )
        }

        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(bgColor)
            setStroke(dpToPx(2), strokeColor)
        }
        root.background = circle
        root.alpha = settings.alpha.coerceIn(0.30f, 1.0f)
        root.contentDescription = a11yText
        label.text = symbol
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (settings.size.sizeDp <= 40) 14f else 18f)
    }

    private fun applyLayoutSettings(settings: OverlaySettings) {
        val root = containerView ?: return
        val params = layoutParams ?: return
        if (!isAttached) return

        val sizePx = dpToPx(settings.size.sizeDp)
        val (xPx, yPx) = resolvePosition(settings, sizePx)
        val changed = params.width != sizePx || params.height != sizePx || params.x != xPx || params.y != yPx
        if (changed) {
            params.width = sizePx
            params.height = sizePx
            params.x = xPx
            params.y = yPx
            runCatching {
                windowManager.updateViewLayout(root, params)
            }.onFailure { err ->
                AppLogger.warn("Overlay", "Yüzen düğme düzeni güncellenemedi: ${err.message}")
            }
        }
    }

    private fun resolvePosition(settings: OverlaySettings, sizePx: Int): Pair<Int, Int> {
        val metrics = service.resources.displayMetrics
        val maxX = (metrics.widthPixels - sizePx).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - sizePx).coerceAtLeast(0)
        return if (settings.position.isCustom) {
            settings.position.xPx.coerceIn(0, maxX) to settings.position.yPx.coerceIn(0, maxY)
        } else {
            dpToPx(DEFAULT_MARGIN_START_DP).coerceIn(0, maxX) to dpToPx(DEFAULT_MARGIN_BOTTOM_DP).coerceIn(0, maxY)
        }
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            service.resources.displayMetrics
        ).toInt()
    }

    private fun vibrateShort() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = service.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                manager.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                service.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private data class VisualSpec(
        val bgColor: Int,
        val strokeColor: Int,
        val symbol: String,
        val contentDescription: String
    )

    companion object {
        const val OVERLAY_WINDOW_TITLE = "AslanFloatingOverlay"
        private const val DEFAULT_MARGIN_START_DP = 14
        private const val DEFAULT_MARGIN_BOTTOM_DP = 32
        private const val LONG_PRESS_TIMEOUT_MS = 550L
    }
}
