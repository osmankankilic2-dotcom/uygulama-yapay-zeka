package com.aslan.assistant.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.aslan.assistant.agent.PendingUserPrompt
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.util.ErrorNotifier

/**
 * Draws an interactive confirmation overlay right over ANY external app (WhatsApp, Settings, etc.)
 * using TYPE_ACCESSIBILITY_OVERLAY (no SYSTEM_ALERT_WINDOW needed).
 * Offers 3 clear choices: "İzin Ver", "Her Zaman İzin Ver", and "Reddet".
 */
class ExternalApprovalOverlay(
    private val service: AccessibilityService,
    private val onAllowOnce: () -> Unit,
    private val onAllowAlways: () -> Unit,
    private val onDeny: () -> Unit
) {
    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: View? = null
    private var isShown: Boolean = false

    fun update(prompt: PendingUserPrompt?) {
        if (prompt == null || !prompt.isConfirmation) {
            hide()
            return
        }
        hide()
        show(prompt)
    }

    fun hide() {
        val view = rootView ?: return
        if (isShown) {
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: Throwable) {
            }
            isShown = false
        }
        rootView = null
    }

    private fun show(prompt: PendingUserPrompt) {
        val pad = dp(16)
        val container = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#111827"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(2), Color.parseColor("#F59E0B"))
            }
            elevation = dp(12).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        val titleView = TextView(service).apply {
            text = if (prompt.isConfirmation) "Aslan AI — İzin Onayı" else "Aslan AI — Yardım Gerekiyor"
            setTextColor(Color.parseColor("#FDE68A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, 0, 0, dp(6))
        }
        container.addView(titleView)

        val messageView = TextView(service).apply {
            text = prompt.message
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, 0, 0, dp(12))
        }
        container.addView(messageView)

        val buttonRow = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
        }

        val allowOnceBtn = makeActionButton("İzin Ver (Bu Sefer)", "#15803D", Color.WHITE) {
            hide()
            onAllowOnce()
        }
        buttonRow.addView(allowOnceBtn)

        if (prompt.ruleKey != null) {
            val allowAlwaysBtn = makeActionButton("Her Zaman İzin Ver", "#1D4ED8", Color.WHITE) {
                hide()
                onAllowAlways()
            }
            buttonRow.addView(allowAlwaysBtn)
        }

        val denyBtn = makeActionButton("Reddet / Durdur", "#B91C1C", Color.WHITE) {
            hide()
            onDeny()
        }
        buttonRow.addView(denyBtn)

        container.addView(buttonRow)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(48)
            setTitle(APPROVAL_WINDOW_TITLE)
        }

        try {
            windowManager.addView(container, params)
            rootView = container
            isShown = true
            AppLogger.info("ApprovalOverlay", "Dış onay penceresi gösterildi: ${prompt.message.take(60)}")
        } catch (err: Throwable) {
            ErrorNotifier.reportError("ApprovalOverlay", "Dış onay penceresi çizilemedi.", err)
        }
    }

    private fun makeActionButton(label: String, bgHex: String, textColor: Int, onClick: () -> Unit): Button {
        return Button(service).apply {
            text = label
            setTextColor(textColor)
            isAllCaps = false
            minHeight = dp(48)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(10).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
            setOnClickListener { onClick() }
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
        const val APPROVAL_WINDOW_TITLE = "AslanApprovalOverlay"
    }
}
