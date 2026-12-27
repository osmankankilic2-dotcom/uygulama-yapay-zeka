package com.aslan.assistant.agent

import android.content.Context
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.AssistantRunState
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.service.AppMatchEngine
import com.aslan.assistant.service.AslanAccessibilityService
import com.aslan.assistant.service.AssistantForegroundService
import com.aslan.assistant.speech.SpeechController
import com.aslan.assistant.speech.TtsManager
import com.aslan.assistant.trigger.TriggerStopWords
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class LivePhase(val label: String) {
    IDLE("Kapalı"),
    LISTENING("Dinliyor"),
    THINKING("Düşünüyor"),
    ACTING("İşlem Yapıyor"),
    SPEAKING("Yanıtlıyor"),
    MUTED("Sessizde")
}

data class AslanLiveState(
    val active: Boolean = false,
    val muted: Boolean = false,
    val expanded: Boolean = false,
    val phase: LivePhase = LivePhase.IDLE,
    val statusText: String = "Aslan Canlı kapalı",
    val lastHeard: String = ""
)

/**
 * Continuous hands-free Live Mode ("Aslan Canlı"):
 * - Stays open over Home screen and ALL apps until the user explicitly closes it.
 * - Executes phone actions OR answers questions/web research aloud, then seamlessly resumes listening.
 * - Never closes itself on silence.
 */
object AslanLiveController {
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var appContextRef: Context? = null
    private var resumeListenJob: Job? = null
    private var turn = 0L
    private var voicePrompt: PendingUserPrompt? = null
    private var lastSpoken = ""
    private var echoUntil = 0L

    private fun unlocked(ctx: Context) =
        ctx.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked != true

    internal fun speakPrompt(context: Context, prompt: PendingUserPrompt) {
        mainScope.launch {
            val current = turn
            fun valid() = current == turn && _state.value.active && !_state.value.muted &&
                AgentLoopController.pendingPrompt.value === prompt && unlocked(context)
            if (!valid()) return@launch
            voicePrompt = prompt
            _state.value = _state.value.copy(statusText = prompt.message)
            TtsManager.speakWithCallback(prompt.message) {
                mainScope.launch listen@{
                    delay(330L)
                    if (!valid() || voicePrompt !== prompt) return@listen
                    SpeechController.startListening(context, silenceOverrideMs = 12_000L,
                        liveConversation = true, onTranscriptReady = { text ->
                            mainScope.launch {
                                if (valid() && voicePrompt === prompt) {
                                    val echo = AppMatchEngine.normalize(text) == AppMatchEngine.normalize(prompt.message)
                                    when {
                                        echo || ContactDialogue.cancelled(text) -> AgentLoopController.submitUserConfirmation(false)
                                        prompt.isConfirmation -> AgentLoopController.submitUserConfirmation(ContactDialogue.approval(text))
                                        else -> AgentLoopController.submitUserReply(text)
                                    }
                                }
                            }
                        })
                }
            }
        }
    }

    internal fun endPrompt(prompt: PendingUserPrompt) {
        mainScope.launch {
            if (voicePrompt === prompt) {
                voicePrompt = null
                SpeechController.stopListening()
            }
        }
    }


    private val _state = MutableStateFlow(AslanLiveState())
    val state: StateFlow<AslanLiveState> = _state.asStateFlow()

    private val _isLiveActive = MutableStateFlow(false)
    val isLiveActive: StateFlow<Boolean> = _isLiveActive.asStateFlow()

    fun startLive(context: Context, startExpanded: Boolean = true) {
        val appCtx = context.applicationContext
        appContextRef = appCtx

        if (!SpeechController.hasMicPermission(appCtx)) {
            ErrorNotifier.reportError(
                tag = "AslanCanli",
                userMessage = "Aslan Canlı için mikrofon izni gerekiyor. Önce mikrofon izni verin."
            )
            return
        }

        if (_state.value.active) {
            _state.value = _state.value.copy(expanded = true)
            if (_state.value.muted) toggleMute(appCtx)
            return
        }

        AgentLoopController.cancelInternal()
        ChatSessionController.cancelChat()
        SpeechController.stopListening()

        _isLiveActive.value = true
        _state.value = AslanLiveState(
            active = true,
            muted = false,
            expanded = startExpanded,
            phase = LivePhase.SPEAKING,
            statusText = "Aslan Canlı açık — siz kapatmadan kapanmaz."
        )

        AssistantForegroundService.startOrUpdate(
            context = appCtx,
            runState = AssistantRunState.LISTENING,
            detail = "Aslan Canlı açık (kapatmak için Kapat'a basın)",
            useMicrophoneType = true
        )

        AppLogger.info("AslanCanli", "Aslan Canlı anında dinleme ile başlatıldı.")
        // Zero startup TTS lag: immediately vibrate/chime briefly and open microphone!
        com.aslan.assistant.util.FeedbackController.playStartFeedbackAndThen(appCtx) {
            if (_state.value.active && !_state.value.muted) {
                beginListenTurn(appCtx)
            }
        }
    }

    fun toggleMute(context: Context? = null) {
        val ctx = context?.applicationContext ?: appContextRef ?: return
        if (!_state.value.active) return
        val nextMuted = !_state.value.muted
        if (nextMuted) {
            turn++
            if (voicePrompt != null) AgentLoopController.submitUserConfirmation(false)
            resumeListenJob?.cancel()
            SpeechController.stopListening()
            _state.value = _state.value.copy(
                muted = true,
                phase = LivePhase.MUTED,
                statusText = "Mikrofon sessizde. Devam etmek için Sesi Aç'a dokunun."
            )
            AppLogger.info("AslanCanli", "Aslan Canlı sessize alındı.")
        } else {
            _state.value = _state.value.copy(
                muted = false,
                phase = LivePhase.LISTENING,
                statusText = "Dinliyorum..."
            )
            AppLogger.info("AslanCanli", "Aslan Canlı sesi açıldı.")
            beginListenTurn(ctx)
        }
    }

    fun toggleExpanded() {
        if (!_state.value.active) return
        _state.value = _state.value.copy(expanded = !_state.value.expanded)
    }

    fun setExpanded(expanded: Boolean) {
        if (!_state.value.active) return
        _state.value = _state.value.copy(expanded = expanded)
    }

    fun stopCurrentActionOnly(context: Context? = null) {
        val ctx = context?.applicationContext ?: appContextRef ?: return
        if (!_state.value.active) return
        turn++
        SpeechController.stopListening()
        AgentLoopController.cancelInternal()
        ChatSessionController.cancelChat()
        TtsManager.stopSpeaking()
        _state.value = _state.value.copy(
            phase = if (_state.value.muted) LivePhase.MUTED else LivePhase.LISTENING,
            statusText = "İşlem durduruldu, Aslan Canlı dinlemeye hazır."
        )
        if (!_state.value.muted) {
            scheduleNextListen(ctx, delayMs = 200L)
        }
    }

    fun stopLive(context: Context? = null, announce: Boolean = true) {
        val ctx = context?.applicationContext ?: appContextRef
        resumeListenJob?.cancel()
        resumeListenJob = null
        turn++
        voicePrompt = null
        _isLiveActive.value = false
        TtsManager.stopSpeaking()
        _state.value = AslanLiveState(active = false, phase = LivePhase.IDLE, statusText = "Aslan Canlı kapatıldı")

        SpeculativePreExecutor.resetForNewUtterance()
        SpeechController.stopListening()
        AgentLoopController.cancelInternal()
        ChatSessionController.cancelChat()
        if (ctx != null) {
            ServiceStateHolder.stopSession(ctx, announce = false)
            AssistantForegroundService.stop(ctx)
        }
        AppLogger.info("AslanCanli", "Aslan Canlı kullanıcı tarafından kapatıldı.")
        if (announce) {
            TtsManager.speak("Aslan Canlı kapatıldı.", flush = true)
        }
    }

    private fun beginListenTurn(context: Context) {
        if (!_state.value.active || _state.value.muted) return
        if (context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == true) {
            stopLive(context, announce = false)
            return
        }
        SpeculativePreExecutor.resetForNewUtterance()
        _state.value = _state.value.copy(
            phase = LivePhase.LISTENING,
            statusText = "Dinliyorum... Konuşurken arka planda hazırlanırım."
        )
        val current = ++turn
        SpeechController.startListening(
            hostContext = context,
            silenceOverrideMs = 5_000L,
            postSpeechCommitMs = 600L,
            liveConversation = true,
            onPartialSpeech = { partial ->
                if (_state.value.active && _state.value.phase == LivePhase.LISTENING) {
                    _state.value = _state.value.copy(lastHeard = partial)
                }
            },
            onTranscriptReady = { transcript ->
                mainScope.launch {
                    if (turn == current && _state.value.phase == LivePhase.LISTENING) {
                        resumeListenJob?.cancel()
                        turn++
                        handleLiveUtterance(context, transcript)
                    }
                }
            }
        )
        // Watchdog: if SpeechController finishes silently with empty text (timeout), keep Live open and restart cleanly!
        resumeListenJob?.cancel()
        resumeListenJob = mainScope.launch {
            while (_state.value.active && !_state.value.muted && _state.value.phase == LivePhase.LISTENING) {
                delay(450L)
                if (_state.value.active && !_state.value.muted &&
                    _state.value.phase == LivePhase.LISTENING &&
                    !SpeechController.isListening.value
                ) {
                    delay(140L)
                    if (_state.value.active && !_state.value.muted && _state.value.phase == LivePhase.LISTENING) {
                        beginListenTurn(context)
                    }
                    break
                }
            }
        }
    }

    private fun scheduleNextListen(context: Context, delayMs: Long = 120L) {
        resumeListenJob?.cancel()
        resumeListenJob = mainScope.launch {
            delay(delayMs)
            if (_state.value.active && !_state.value.muted) {
                beginListenTurn(context)
            }
        }
    }

    private fun handleLiveUtterance(context: Context, rawTranscript: String) {
        if (context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == true) {
            stopLive(context, announce = false)
            return
        }
        if (!_state.value.active) return
        val text = rawTranscript.trim()
        if (text.isBlank()) {
            scheduleNextListen(context, 120L)
            return
        }

        val norm = AppMatchEngine.normalize(text)
        if (android.os.SystemClock.elapsedRealtime() < echoUntil && norm == lastSpoken) {
            scheduleNextListen(context, 350L)
            return
        }
        _state.value = _state.value.copy(lastHeard = text)
        AppLogger.info("AslanCanli", "Canlı komut alındı: $text")

        // Explicit close Live voice commands
        if (norm.contains("canliyi kapat") ||
            norm.contains("canli modu kapat") ||
            norm.contains("aslan canli kapat") ||
            norm.contains("aslan canliyi kapat")
        ) {
            stopLive(context, announce = true)
            return
        }

        if (norm == "mikrofonu kapat" || norm == "canliyi sessize al") {
            toggleMute(context)
            TtsManager.speak("Mikrofon sessize alındı.", flush = true)
            return
        }

        if (TriggerStopWords.isStopCommand(text)) {
            stopCurrentActionOnly(context)
            return
        }

        val current = turn
        if (CommandIntent.isAction(text)) {
            _state.value = _state.value.copy(
                phase = LivePhase.ACTING,
                statusText = "Arka planda yapılıyor: ${text.take(45)}"
            )
            ChatSessionController.runTaskFromChat(context, text) { summary ->
                if (!_state.value.active) return@runTaskFromChat
                speakAndContinueListening(context, summary, current)
            }
        } else {
            _state.value = _state.value.copy(
                phase = LivePhase.THINKING,
                statusText = "Yanıt hazırlanıyor..."
            )
            ChatSessionController.sendChatMessage(
                context = context,
                userText = text,
                forceDeepResearch = WebResearchEngine.looksLikeResearchQuery(text),
                speakReply = false
            ) { reply ->
                if (!_state.value.active) return@sendChatMessage
                speakAndContinueListening(context, reply, current)
            }
        }
    }

    private fun speakAndContinueListening(context: Context, message: String, current: Long) {
        mainScope.launch {
            if (current != turn || !_state.value.active || _state.value.muted) return@launch
            if (!unlocked(context)) {
                stopLive(context, announce = false)
                return@launch
            }
            _state.value = _state.value.copy(phase = LivePhase.SPEAKING, statusText = message.take(80))
            lastSpoken = AppMatchEngine.normalize(message)
            TtsManager.speakWithCallback(message) {
                mainScope.launch {
                    if (current == turn && _state.value.active && !_state.value.muted) {
                        echoUntil = android.os.SystemClock.elapsedRealtime() + 2500L
                        scheduleNextListen(context, 330L)
                    }
                }
            }
        }
    }
}
