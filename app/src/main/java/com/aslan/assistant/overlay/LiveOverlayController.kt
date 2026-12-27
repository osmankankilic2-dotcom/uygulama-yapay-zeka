package com.aslan.assistant.overlay

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.aslan.assistant.agent.AslanLiveState
import com.aslan.assistant.agent.LivePhase
import com.aslan.assistant.data.AppLogger
import kotlin.math.abs

/**
 * Collapsible floating overlay for "Aslan Canlı" anchored in the BOTTOM-RIGHT corner.
 * - Uses TYPE_ACCESSIBILITY_OVERLAY (no extra SYSTEM_ALERT_WINDOW needed).
 * - Excluded from ScreenTreeReader via LIVE_OVERLAY_WINDOW_TITLE.
 * - Collapsed: tiny sleek draggable pill in bottom-right corner; tap expands into the full Live control panel.
 * - Expanded: shows live status, Mute/Unmute mic, Stop current action, Minimize, and Close Live.
 */
class LiveOverlayController(
    private val service: AccessibilityService,
    private val onToggleExpanded: () -> Unit,
    private val onToggleMute: () -> Unit,
    private val onStopAction: () -> Unit,
    private val onCloseLive: () -> Unit
) {
    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val touchSlop = ViewConfiguration.get(service).scaledTouchSlop

    private var rootView: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var isAttached = false
    private var currentExpanded: Boolean? = null

    private var savedX = -1
    private var savedY = -1

    private var statusTextView: TextView? = null
    private var heardTextView: TextView? = null
    private var muteButton: Button? = null
    private var compactBadgeView: TextView? = null

    fun update(state: AslanLiveState) {
        if (!state.active) {
            hide()
            return
        }
        if (!isAttached || currentExpanded != state.expanded) {
            hide()
            if (state.expanded) {
                attachExpanded(state)
            } else {
                attachCollapsed(state)
            }
            currentExpanded = state.expanded
        } else {
            bindState(state)
        }
    }

    fun hide() {
        val v = rootView ?: return
        if (isAttached) {
            runCatching { windowManager.removeViewImmediate(v) }
            isAttached = false
        }
        rootView = null
        params = null
        currentExpanded = null
        statusTextView = null
        heardTextView = null
        muteButton = null
        compactBadgeView = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachCollapsed(state: AslanLiveState) {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = if (savedX >= 0) savedX else dp(14)
            y = if (savedY >= 0) savedY else dp(32)
            title = LIVE_OVERLAY_WINDOW_TITLE
        }

        val pill = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            elevation = dp(8).toFloat()
            isClickable = true
            isLongClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Aslan Canlı mini pencere, sağ alt. Büyük kontrol penceresini açmak için dokunun, kapatmak için uzun basın."
        }

        val badge = TextView(service).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pill.addView(badge)
        compactBadgeView = badge

        pill.setOnClickListener { onToggleExpanded() }
        pill.setOnLongClickListener {
            onCloseLive()
            true
        }
        attachDragSupport(pill, lp, allowTap = true)

        rootView = pill
        params = lp
        bindState(state)
        runCatching {
            windowManager.addView(pill, lp)
            isAttached = true
        }.onFailure { err ->
            AppLogger.warn("LiveOverlay", "Küçük canlı pencere çizilemedi: ${err.message}")
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachExpanded(state: AslanLiveState) {
        val lp = WindowManager.LayoutParams(
            dp(274),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = dp(12)
            y = dp(28)
            title = LIVE_OVERLAY_WINDOW_TITLE
        }

        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            elevation = dp(12).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#F011131A"))
                setStroke(dp(2), Color.parseColor("#4B8BFF"))
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        // Top row: Title + Minimize button
        val headerRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(service).apply {
            text = "✦ Aslan Canlı"
            setTextColor(Color.parseColor("#93C5FD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val minBtn = makeActionButton("Küçült", "#232838", Color.WHITE) { onToggleExpanded() }.apply {
            contentDescription = "Aslan Canlı penceresini sağ alt köşede küçült"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40))
        }
        headerRow.addView(titleTv)
        headerRow.addView(minBtn)
        card.addView(headerRow)

        val statusTv = TextView(service).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(6), 0, dp(2))
        }
        val heardTv = TextView(service).apply {
            setTextColor(Color.parseColor("#A1A7B3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 2
            setPadding(0, 0, 0, dp(10))
        }
        card.addView(statusTv)
        card.addView(heardTv)
        statusTextView = statusTv
        heardTextView = heardTv

        // Row 1: Mute/Unmute + Stop current action
        val row1 = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val muteBtn = makeActionButton("Sessize Al", "#1E3A8A", Color.WHITE) { onToggleMute() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) }
        }
        val stopActBtn = makeActionButton("Durdur", "#374151", Color.WHITE) { onStopAction() }.apply {
            contentDescription = "Sadece mevcut işlemi durdur, Aslan Canlı açık kalsın"
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f)
        }
        row1.addView(muteBtn)
        row1.addView(stopActBtn)
        card.addView(row1)
        muteButton = muteBtn

        // Row 2: Close Live completely
        val closeBtn = makeActionButton("Aslan Canlı'yı Kapat", "#B91C1C", Color.WHITE) { onCloseLive() }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply {
                topMargin = dp(8)
            }
        }
        card.addView(closeBtn)

        attachDragSupport(headerRow, lp, allowTap = false)

        rootView = card
        params = lp
        bindState(state)
        runCatching {
            windowManager.addView(card, lp)
            isAttached = true
        }.onFailure { err ->
            AppLogger.warn("LiveOverlay", "Büyük canlı pencere çizilemedi: ${err.message}")
        }
    }

    private fun bindState(state: AslanLiveState) {
        val pillBg = when (state.phase) {
            LivePhase.LISTENING -> "#1D4ED8"
            LivePhase.THINKING, LivePhase.ACTING -> "#7C3AED"
            LivePhase.SPEAKING -> "#0F766E"
            LivePhase.MUTED -> "#475569"
            LivePhase.IDLE -> "#1E293B"
        }
        compactBadgeView?.let { badge ->
            val icon = when (state.phase) {
                LivePhase.MUTED -> "🔇"
                LivePhase.ACTING, LivePhase.THINKING -> "⚡"
                else -> "✦"
            }
            badge.text = "$icon ${state.phase.label}"
            rootView?.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor(pillBg))
                setStroke(dp(2), Color.parseColor("#93C5FD"))
            }
        }
        statusTextView?.text = "${state.phase.label} • ${state.statusText}"
        heardTextView?.text = if (state.lastHeard.isNotBlank()) "Son komut: ${state.lastHeard}" else "Ana ekranda veya başka uygulamalarda konuşabilirsiniz."
        muteButton?.text = if (state.muted) "Sesi Aç" else "Sessize Al"
    }

    private fun makeActionButton(
        label: String,
        bgHex: String,
        textColor: Int,
        onClick: () -> Unit
    ): Button {
        return Button(service).apply {
            text = label
            isAllCaps = false
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor(bgHex))
            }
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragSupport(handle: View, lp: WindowManager.LayoutParams, allowTap: Boolean) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        handle.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val metrics = service.resources.displayMetrics
                        // Gravity is BOTTOM|END so increasing x moves left and increasing y moves up
                        lp.x = (startX - dx).coerceIn(0, (metrics.widthPixels - dp(60)).coerceAtLeast(0))
                        lp.y = (startY - dy).coerceIn(0, (metrics.heightPixels - dp(60)).coerceAtLeast(0))
                        savedX = lp.x
                        savedY = lp.y
                        rootView?.let { rv ->
                            if (isAttached) runCatching { windowManager.updateViewLayout(rv, lp) }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging && allowTap) {
                        v.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            service.resources.displayMetrics
        ).toInt()
    }

    companion object {
        const val LIVE_OVERLAY_WINDOW_TITLE = "AslanLiveFloatingOverlay"
    }
}
