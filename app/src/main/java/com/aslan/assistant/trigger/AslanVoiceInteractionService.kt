package com.aslan.assistant.trigger

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.aslan.assistant.agent.AgentLoopController
import com.aslan.assistant.agent.AslanLiveController
import com.aslan.assistant.agent.ChatSessionController
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.AssistantRunState
import com.aslan.assistant.service.AssistantForegroundService
import com.aslan.assistant.speech.SpeechController
import com.aslan.assistant.speech.TtsManager
import com.aslan.assistant.util.FeedbackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AslanVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        AppLogger.info("VoiceInteraction", "AslanVoiceInteractionService hazır (varsayılan dijital asistan).")
    }
}

class AslanVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return AslanVoiceInteractionSession(this)
    }
}

/**
 * Native system VoiceInteractionSession overlay that draws a sleek, compact dark bottom sheet
 * DIRECTLY ON TOP OF THE CURRENT APP (WhatsApp, Chrome, Home, etc.) when the user long-presses
 * Home or Power — NEVER leaving the current app and NEVER blocked by Android 14-16 BAL restrictions!
 */
class AslanVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var speechObserverJob: Job? = null

    private var statusView: TextView? = null
    private var inputField: EditText? = null
    private var micBtn: Button? = null

    override fun onCreateContentView(): View {
        val outer = FrameLayout(context).apply {
            setBackgroundColor(Color.parseColor("#55000000"))
            setOnClickListener { closeSessionCleanly() }
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#F50C0E14"))
                setStroke(dp(1), Color.parseColor("#3B82F6"))
            }
            isClickable = true
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(context).apply {
            text = "✦ Aslan AI Asistan"
            setTextColor(Color.parseColor("#93C5FD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val liveBtn = makePillButton("Aslan Canlı", "#1D4ED8") {
            SpeechController.stopListening()
            AslanLiveController.startLive(context.applicationContext, startExpanded = true)
            hide()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)).apply {
                marginEnd = dp(6)
            }
        }
        val closeBtn = makePillButton("Kapat", "#374151") {
            closeSessionCleanly()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42))
        }
        headerRow.addView(titleTv)
        headerRow.addView(liveBtn)
        headerRow.addView(closeBtn)
        card.addView(headerRow)

        val stTv = TextView(context).apply {
            text = "Konuşun veya yazın — bulunduğunuz uygulamadan çıkmadan işlem yapılır."
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(8), 0, dp(10))
        }
        statusView = stTv
        card.addView(stTv)

        val edit = EditText(context).apply {
            hint = "Aslan'a görev ver veya sor..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            maxLines = 3
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#181B24"))
                setStroke(dp(1), Color.parseColor("#2D3343"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        inputField = edit
        card.addView(edit)

        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val mBtn = makePillButton("Mikrofon", "#1E3A8A") {
            if (SpeechController.isDictating.value || SpeechController.isListening.value) {
                SpeechController.stopListening()
                statusView?.text = "Mikrofon duraklatıldı. Gönder'e basabilirsiniz."
            } else {
                startDictationIntoField()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) }
        }
        micBtn = mBtn

        val sendBtn = makePillButton("Gönder ve Yap", "#2563EB") {
            submitCommandAndRun()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1.2f)
        }
        actionRow.addView(mBtn)
        actionRow.addView(sendBtn)
        card.addView(actionRow)

        val cardParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            leftMargin = dp(12)
            rightMargin = dp(12)
            bottomMargin = dp(20)
        }
        outer.addView(card, cardParams)
        return outer
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        if (context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == true) {
            val unlock = android.content.Intent(context, AssistActivity::class.java)
            startAssistantActivity(unlock)
            hide()
            return
        }
        AppLogger.info("VoiceInteraction", "Ana ekran / güç tuşu ile uygulama üstü yerel asistan penceresi açıldı.")
        inputField?.setText("")
        speechObserverJob?.cancel()
        speechObserverJob = uiScope.launch {
            SpeechController.isDictating.collect { active ->
                micBtn?.text = if (active) "Mikrofonu Durdur" else "Mikrofon"
            }
        }

        if (SpeechController.hasMicPermission(context)) {
            FeedbackController.playStartFeedbackAndThen(context.applicationContext) {
                startDictationIntoField()
            }
        } else {
            FeedbackController.vibrate(context.applicationContext, 45L)
            statusView?.text = "Mikrofon izni kapalı. Yazarak komut verebilirsiniz."
        }
    }

    override fun onHide() {
        speechObserverJob?.cancel()
        speechObserverJob = null
        if (SpeechController.isDictating.value) {
            SpeechController.stopListening()
        }
        super.onHide()
    }

    private fun startDictationIntoField() {
        val current = inputField?.text?.toString().orEmpty()
        statusView?.text = "Sizi dinliyorum... Konuşun, bitince 'Gönder ve Yap'a basın."
        SpeechController.startDictation(context, existingText = current) { updated ->
            inputField?.setText(updated)
            inputField?.setSelection(updated.length)
            statusView?.text = "Dinleniyor... Hazır olunca 'Gönder ve Yap'a basın."
        }
    }

    private fun submitCommandAndRun() {
        val cmd = inputField?.text?.toString()?.trim().orEmpty()
        SpeechController.stopListening()
        if (cmd.isBlank()) {
            TtsManager.speak("Lütfen bir komut söyleyin veya yazın.", flush = true)
            return
        }
        val appCtx = context.applicationContext
        // Start foreground service before dismissing the overlay window!
        AssistantForegroundService.startOrUpdate(
            context = appCtx,
            runState = AssistantRunState.RUNNING,
            detail = "Komut çalıştırılıyor: $cmd",
            useMicrophoneType = false
        )
        hide()
        ChatSessionController.submitFromAssistant(appCtx, cmd)
    }

    private fun closeSessionCleanly() {
        SpeechController.stopListening()
        hide()
    }

    private fun makePillButton(label: String, bgHex: String, onClick: () -> Unit): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor(bgHex))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }
}
