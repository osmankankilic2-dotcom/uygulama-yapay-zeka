package com.aslan.assistant.speech

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.aslan.assistant.agent.AgentLoopController
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.AssistantRunState
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.GeminiProvider
import com.aslan.assistant.llm.OpenAiCompatibleProvider
import com.aslan.assistant.llm.ProviderType
import com.aslan.assistant.llm.SecureKeyStore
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * True patient voice controller that overcomes Android SpeechRecognizer's ~2-second early cutoff:
 * - Maintains an application-level silence watchdog (default 10 full seconds!)
 * - Automatically restarts the recognizer across brief pauses / NO_MATCH / SPEECH_TIMEOUT
 *   while accumulating spoken sentences until EITHER:
 *     1) User taps "Hemen Gönder"
 *     2) User says a stop word ("dur"/"durdur"/"iptal")
 *     3) Full silence window (default 10s) elapses with no new speech
 */
object SpeechController {
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var activeRecognizer: SpeechRecognizer? = null
    private var silenceWatchdogJob: Job? = null
    private var restartJob: Job? = null
    private var geminiRecordJob: Job? = null
    private var geminiRecorder: GeminiAudioRecorder? = null

    private var activeResultCallback: ((String) -> Unit)? = null
    private var activeLiveUpdateCallback: ((String) -> Unit)? = null
    private var activePartialCallback: ((String) -> Unit)? = null
    private var sessionActive: Boolean = false
    private var dictationMode: Boolean = false
    private var hasReceivedSpeechInSession: Boolean = false
    private var lastActivityAtMs: Long = 0L
    private var accumulatedSegments = StringBuilder()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isDictating = MutableStateFlow(false)
    val isDictating: StateFlow<Boolean> = _isDictating.asStateFlow()

    private val _partialText = MutableStateFlow("")
    val partialText: StateFlow<String> = _partialText.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    private val _remainingSilenceSec = MutableStateFlow(6)
    val remainingSilenceSec: StateFlow<Int> = _remainingSilenceSec.asStateFlow()

    private val _statusHint = MutableStateFlow("Konuşabilirsiniz...")
    val statusHint: StateFlow<String> = _statusHint.asStateFlow()

    private val _needsOfflinePackDownload = MutableStateFlow(false)
    val needsOfflinePackDownload: StateFlow<Boolean> = _needsOfflinePackDownload.asStateFlow()

    fun hasMicPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Dictation mode for the input bar microphone button:
     * Continuously listens and streams accumulated speech into [onTextChanged].
     * NEVER auto-sends on silence — user can talk as long as they want and tap Send when ready!
     */
    fun startDictation(
        hostContext: Context,
        existingText: String = "",
        onTextChanged: (String) -> Unit
    ) {
        val appContext = hostContext.applicationContext
        if (!hasMicPermission(appContext)) {
            ErrorNotifier.reportError(
                tag = "Speech",
                userMessage = "Mikrofon izni verilmemiş. İzin verdikten sonra tekrar deneyin."
            )
            return
        }
        TtsManager.stopSpeaking()
        stopListening()
        _needsOfflinePackDownload.value = false
        _rmsLevel.value = 0f
        accumulatedSegments = StringBuilder(existingText.trim())
        _partialText.value = existingText.trim()

        val speechSettings = SettingsStore.speechSettings.value
        dictationMode = true
        hasReceivedSpeechInSession = false
        _isDictating.value = true
        activeLiveUpdateCallback = onTextChanged
        activePartialCallback = null
        activeResultCallback = { text -> onTextChanged(text) }
        sessionActive = true
        lastActivityAtMs = System.currentTimeMillis()

        when (speechSettings.sttEngineMode) {
            SttEngineMode.GOOGLE_SPEECH, SttEngineMode.DEVICE_OFFLINE -> startPatientDeviceSession(
                hostContext = hostContext,
                appContext = appContext,
                settings = speechSettings,
                preferOffline = speechSettings.sttEngineMode == SttEngineMode.DEVICE_OFFLINE,
                silenceOverrideMs = null,
                postSpeechCommitMs = null,
                onResult = { text -> onTextChanged(text) }
            )
            SttEngineMode.OVH_WHISPER, SttEngineMode.GEMINI_API, SttEngineMode.GROQ_WHISPER, SttEngineMode.OPENAI_WHISPER -> {
                startCloudAudioRecognition(appContext, speechSettings, speechSettings.sttEngineMode) { transcript ->
                    val prefix = existingText.trim()
                    val combined = if (prefix.isBlank()) transcript else "$prefix $transcript"
                    _isDictating.value = false
                    dictationMode = false
                    onTextChanged(combined.trim())
                }
            }
        }
    }

    fun startListening(
        hostContext: Context,
        forceOnlineOnce: Boolean = false,
        silenceOverrideMs: Long? = null,
        postSpeechCommitMs: Long? = 900L,
        liveConversation: Boolean = false,
        onPartialSpeech: ((String) -> Unit)? = null,
        onTranscriptReady: ((String) -> Unit)? = null
    ) {
        val appContext = hostContext.applicationContext
        if (!hasMicPermission(appContext)) {
            ErrorNotifier.reportError(
                tag = "Speech",
                userMessage = "Mikrofon izni verilmemiş. İzin verdikten sonra tekrar deneyin veya yazılı komut girin."
            )
            _statusHint.value = "Mikrofon izni gerekli."
            return
        }

        TtsManager.stopSpeaking()
        stopListening()
        _needsOfflinePackDownload.value = false
        _partialText.value = ""
        _rmsLevel.value = 0f
        accumulatedSegments = StringBuilder()

        val speechSettings = SettingsStore.speechSettings.value.let {
            if (liveConversation) it.copy(continuousLongListening = false) else it
        }
        val callback: (String) -> Unit = onTranscriptReady ?: { transcript ->
            handleRecognizedCommand(appContext, transcript)
        }
        dictationMode = false
        hasReceivedSpeechInSession = false
        _isDictating.value = false
        activeLiveUpdateCallback = null
        activePartialCallback = onPartialSpeech
        activeResultCallback = callback
        sessionActive = true
        lastActivityAtMs = System.currentTimeMillis()

        // Pre-warm active LLM TLS connection while user speaks!
        com.aslan.assistant.agent.SpeculativePreExecutor.prewarmActiveLlm()

        if (forceOnlineOnce) {
            startPatientDeviceSession(
                hostContext, appContext, speechSettings,
                preferOffline = false,
                silenceOverrideMs = silenceOverrideMs,
                postSpeechCommitMs = postSpeechCommitMs,
                onResult = callback
            )
            return
        }

        when (speechSettings.sttEngineMode) {
            SttEngineMode.GOOGLE_SPEECH, SttEngineMode.DEVICE_OFFLINE -> startPatientDeviceSession(
                hostContext, appContext, speechSettings,
                preferOffline = speechSettings.sttEngineMode == SttEngineMode.DEVICE_OFFLINE,
                silenceOverrideMs = silenceOverrideMs,
                postSpeechCommitMs = postSpeechCommitMs,
                onResult = callback
            )
            SttEngineMode.OVH_WHISPER -> startCloudAudioRecognition(appContext, speechSettings, SttEngineMode.OVH_WHISPER, callback)
            SttEngineMode.GEMINI_API -> startCloudAudioRecognition(appContext, speechSettings, SttEngineMode.GEMINI_API, callback)
            SttEngineMode.GROQ_WHISPER -> startCloudAudioRecognition(appContext, speechSettings, SttEngineMode.GROQ_WHISPER, callback)
            SttEngineMode.OPENAI_WHISPER -> startCloudAudioRecognition(appContext, speechSettings, SttEngineMode.OPENAI_WHISPER, callback)
        }
    }

    fun finishAndSubmitNow() {
        val current = buildFullTranscript()
        val cb = activeResultCallback
        if (geminiRecorder != null) {
            geminiRecorder?.requestStop()
            return
        }
        stopListening()
        if (current.isNotBlank() && cb != null) {
            AppLogger.info("Speech", "Komut gönderiliyor: $current")
            cb(current)
        }
    }

    fun stopListening() {
        sessionActive = false
        activeResultCallback = null
        dictationMode = false
        hasReceivedSpeechInSession = false
        _isListening.value = false
        _isDictating.value = false
        activeLiveUpdateCallback = null
        activePartialCallback = null
        _rmsLevel.value = 0f
        silenceWatchdogJob?.cancel()
        silenceWatchdogJob = null
        restartJob?.cancel()
        restartJob = null
        geminiRecorder?.requestStop()
        geminiRecordJob?.cancel()
        geminiRecordJob = null
        geminiRecorder = null

        mainScope.launch {
            cleanupRecognizer()
        }
    }

    private fun buildFullTranscript(): String {
        val acc = accumulatedSegments.toString().trim()
        val live = _partialText.value.trim()
        return when {
            acc.isBlank() -> live
            live.isBlank() -> acc
            live.startsWith(acc) -> live
            else -> "$acc $live"
        }.trim()
    }

    private fun startPatientDeviceSession(
        hostContext: Context,
        appContext: Context,
        settings: SpeechSettings,
        preferOffline: Boolean,
        silenceOverrideMs: Long?,
        postSpeechCommitMs: Long?,
        onResult: (String) -> Unit
    ) {
        val noSpeechLimitMs = (silenceOverrideMs ?: settings.completeSilenceMs).coerceIn(2_500L, 20_000L)
        val fastCommitMs = postSpeechCommitMs?.coerceIn(600L, noSpeechLimitMs) ?: noSpeechLimitMs
        _remainingSilenceSec.value = (noSpeechLimitMs / 1000L).toInt()
        _isListening.value = true
        _statusHint.value = when {
            dictationMode -> "Konuşun, metin kutuya yazılıyor. Bitince Gönder'e basın..."
            settings.continuousLongListening -> "Uzun dinleme açık — siz 'Hemen Gönder' diyene kadar dinliyorum..."
            else -> "Dinliyorum (${noSpeechLimitMs / 1000} sn). Konuşunca hemen arka planda başlarım..."
        }

        // Dual-timer watchdog:
        // - Before user speaks: full 6s countdown so user isn't rushed.
        // - After speech is recognized & user pauses: fast 0.85s–1.45s commit so execution starts IMMEDIATELY!
        silenceWatchdogJob?.cancel()
        silenceWatchdogJob = mainScope.launch {
            while (isActive && sessionActive) {
                delay(150L)
                if (!sessionActive) break
                if (dictationMode || settings.continuousLongListening) {
                    _remainingSilenceSec.value = 99
                    continue
                }
                val hasText = hasReceivedSpeechInSession && buildFullTranscript().isNotBlank()
                val activeLimit = if (hasText) fastCommitMs else noSpeechLimitMs
                val elapsed = System.currentTimeMillis() - lastActivityAtMs
                val remainingMs = (activeLimit - elapsed).coerceAtLeast(0L)
                _remainingSilenceSec.value = ((remainingMs + 999L) / 1000L).toInt()

                if (remainingMs <= 0L) {
                    val captured = buildFullTranscript()
                    val cb = activeResultCallback
                    stopListening()
                    if (captured.isNotBlank() && cb != null) {
                        _statusHint.value = "Komut alındı: $captured"
                        AppLogger.info("Speech", "Hızlı sonlandırma ile komut gönderildi: $captured")
                        cb(captured)
                    } else {
                        _statusHint.value = "${noSpeechLimitMs / 1000} saniye ses algılanmadı, dinleme durduruldu."
                        AppLogger.info("Speech", "Sessizlik zaman aşımı; dinleme temiz şekilde kapatıldı.")
                        if (silenceOverrideMs == null) {
                            ErrorNotifier.speakInfo("Ses algılanmadı, dinleme durduruldu.")
                        }
                    }
                    break
                }
            }
        }

        launchRecognizerCycle(hostContext, appContext, settings, preferOffline, onResult)
    }

    private fun launchRecognizerCycle(
        hostContext: Context,
        appContext: Context,
        settings: SpeechSettings,
        preferOffline: Boolean,
        onResult: (String) -> Unit
    ) {
        mainScope.launch {
            if (!sessionActive) return@launch
            cleanupRecognizer()

            val useOnDeviceApi = preferOffline &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(hostContext) }.getOrDefault(false)

            val recognizer = try {
                when {
                    settings.sttEngineMode == SttEngineMode.GOOGLE_SPEECH -> {
                        val service = hostContext.packageManager.queryIntentServices(
                            android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0
                        ).mapNotNull { it.serviceInfo }.firstOrNull {
                            it.exported && it.packageName in setOf("com.google.android.googlequicksearchbox", "com.google.android.tts")
                        }
                        if (service == null) {
                            stopListening()
                            ErrorNotifier.reportError("Speech", "Google ses hizmeti bulunamadı. Google uygulamasını etkinleştirin veya cihaz içi dinlemeyi seçin.")
                            return@launch
                        }
                        SpeechRecognizer.createSpeechRecognizer(hostContext, android.content.ComponentName(service.packageName, service.name))
                    }
                    useOnDeviceApi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(hostContext)
                    }
                    SpeechRecognizer.isRecognitionAvailable(hostContext) -> {
                        SpeechRecognizer.createSpeechRecognizer(hostContext)
                    }
                    else -> {
                        stopListening()
                        ErrorNotifier.reportError(
                            tag = "Speech",
                            userMessage = "Cihazda konuşma tanıma servisi bulunamadı. Yazılı komut kullanabilirsiniz."
                        )
                        return@launch
                    }
                }
            } catch (err: Throwable) {
                stopListening()
                ErrorNotifier.reportError("Speech", "Konuşma tanıyıcı oluşturulamadı.", err)
                return@launch
            }

            activeRecognizer = recognizer
            _isListening.value = true

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (activeRecognizer !== recognizer || !sessionActive) return
                    if (accumulatedSegments.isEmpty()) {
                        _statusHint.value = "Sizi dinliyorum..."
                    }
                }

                override fun onBeginningOfSpeech() {
                    if (activeRecognizer !== recognizer || !sessionActive) return
                    lastActivityAtMs = System.currentTimeMillis()
                    _statusHint.value = "Konuşma algılandı..."
                }

                override fun onRmsChanged(rmsdB: Float) {
                    if (activeRecognizer !== recognizer || !sessionActive) return
                    // Display live mic meter ONLY — NEVER reset silence timer from ambient RMS noise!
                    val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    _rmsLevel.value = normalized
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    if (activeRecognizer !== recognizer || !sessionActive) return
                    _rmsLevel.value = 0f
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (activeRecognizer !== recognizer || !sessionActive) return
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotBlank()) {
                        hasReceivedSpeechInSession = true
                        val prefix = accumulatedSegments.toString().trim()
                        val combined = if (prefix.isBlank()) partial else "$prefix $partial"
                        if (combined != _partialText.value) {
                            lastActivityAtMs = System.currentTimeMillis()
                            _partialText.value = combined
                            activeLiveUpdateCallback?.invoke(combined)
                            activePartialCallback?.invoke(combined)
                        }
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (activeRecognizer !== recognizer || !sessionActive) return
                    val segment = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()

                    cleanupRecognizer()
                    if (!sessionActive) return

                    if (segment.isNotBlank()) {
                        hasReceivedSpeechInSession = true
                        lastActivityAtMs = System.currentTimeMillis()
                        if (!dictationMode && !com.aslan.assistant.agent.AslanLiveController.isLiveActive.value && SettingsStore.triggerSettings.value.voiceStopEnabled && TriggerStopWords.isStopCommand(segment)) {
                            stopListening()
                            AgentLoopController.stop(appContext)
                            return
                        }
                        if (accumulatedSegments.isNotEmpty()) accumulatedSegments.append(' ')
                        accumulatedSegments.append(segment)
                        val full = accumulatedSegments.toString()
                        _partialText.value = full
                        activeLiveUpdateCallback?.invoke(full)
                        activePartialCallback?.invoke(full)
                        _statusHint.value = if (dictationMode) {
                            "Metin eklendi. Konuşmaya devam edebilir veya Gönder'e basabilirsiniz."
                        } else {
                            "Algılandı — hemen çalıştırılıyor..."
                        }

                        // Rabbit-fast 180 ms dispatch if finalized utterance already matches an instant local command or learned skill!
                        if (!dictationMode && !settings.continuousLongListening &&
                            (com.aslan.assistant.agent.FastCommandRouter.isInstantSelfContainedCommand(full) ||
                                com.aslan.assistant.agent.SkillMemoryEngine.matchSkill(full) != null)
                        ) {
                            val cb = activeResultCallback
                            mainScope.launch {
                                delay(180L)
                                if (sessionActive && activeResultCallback === cb && buildFullTranscript() == full && cb != null) {
                                    stopListening()
                                    AppLogger.info("Speech", "Anında eşleşme ile komut gönderildi (180 ms): $full")
                                    cb(full)
                                }
                            }
                            return
                        }
                    }

                    // Seamlessly keep listening until the short post-speech window expires or user submits!
                    scheduleNextCycle(hostContext, appContext, settings, preferOffline, onResult, delayMs = 90L)
                }

                override fun onError(error: Int) {
                    if (activeRecognizer !== recognizer || !sessionActive) return
                    cleanupRecognizer()
                    if (!sessionActive) return
                    _rmsLevel.value = 0f

                    // Normal Android short-pause errors: DO NOT STOP! Keep listening inside the 6s silence window!
                    val isBenignSilenceError = error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    if (isBenignSilenceError) {
                        scheduleNextCycle(hostContext, appContext, settings, preferOffline, onResult, delayMs = 120L)
                        return
                    }

                    val isMissingPack = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                        error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                        (usedOnDeviceApiError(useOnDeviceApi, error))

                    if (preferOffline && isMissingPack) {
                        _needsOfflinePackDownload.value = true
                        if (settings.allowOnlineRecognizerFallback) {
                            AppLogger.warn("Speech", "Çevrimdışı dil paketi yok ($error); kullanıcı izniyle çevrimiçi tanıyıcıya geçiliyor.")
                            scheduleNextCycle(hostContext, appContext, settings, preferOffline = false, onResult = onResult, delayMs = 150L)
                            return
                        }
                        stopListening()
                        _statusHint.value = "Çevrimdışı ${settings.languageTag} paketi eksik. Aşağıdan çevrimiçi izin verin veya paketi indirin."
                        ErrorNotifier.reportError(
                            tag = "Speech",
                            userMessage = "Çevrimdışı '${settings.languageTag}' ses paketi hazır değil (kod: $error). Aşağıdan 'Çevrimiçi Dinle'ye dokunun veya dil paketini indirin."
                        )
                        return
                    }

                    if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                        scheduleNextCycle(hostContext, appContext, settings, preferOffline, onResult, delayMs = 350L)
                        return
                    }

                    stopListening()
                    val message = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Ses kaydı hatası oluştu (mikrofon başka uygulama tarafından kullanılıyor olabilir)."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mikrofon izni eksik."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            "Ağ hatası oluştu. Çevrimdışı dil paketi indirerek internetsiz kullanabilirsiniz."
                        else -> "Konuşma tanıma hatası (kod: $error)."
                    }
                    _statusHint.value = message
                    ErrorNotifier.reportError("Speech", message)
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, settings.languageTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, settings.languageTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, if (dictationMode) 1400L else 800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, if (dictationMode) 900L else 550L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1_200L)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
            }

            try {
                recognizer.startListening(intent)
            } catch (err: Throwable) {
                stopListening()
                _statusHint.value = "Dinleme başlatılamadı."
                ErrorNotifier.reportError("Speech", "Dinleme başlatılamadı.", err)
            }
        }
    }

    private fun usedOnDeviceApiError(useOnDeviceApi: Boolean, error: Int): Boolean {
        return useOnDeviceApi && (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_CLIENT)
    }

    private fun scheduleNextCycle(
        hostContext: Context,
        appContext: Context,
        settings: SpeechSettings,
        preferOffline: Boolean,
        onResult: (String) -> Unit,
        delayMs: Long
    ) {
        restartJob?.cancel()
        restartJob = mainScope.launch {
            delay(delayMs)
            if (sessionActive) {
                launchRecognizerCycle(hostContext, appContext, settings, preferOffline, onResult)
            }
        }
    }

    private fun startCloudAudioRecognition(
        context: Context,
        settings: SpeechSettings,
        mode: SttEngineMode,
        onResult: (String) -> Unit
    ) {
        val providerType = when (mode) {
            SttEngineMode.OVH_WHISPER -> ProviderType.OVH
            SttEngineMode.GEMINI_API -> ProviderType.GEMINI
            SttEngineMode.GROQ_WHISPER -> ProviderType.GROQ
            SttEngineMode.OPENAI_WHISPER -> ProviderType.OPENAI
            SttEngineMode.GOOGLE_SPEECH, SttEngineMode.DEVICE_OFFLINE -> return
        }
        val key = providerType.keySlot?.let { SecureKeyStore.getKey(it) }
        if (providerType.requiresApiKey && key.isNullOrBlank()) {
            sessionActive = false
            _statusHint.value = "${providerType.shortLabel} API anahtarı eksik."
            ErrorNotifier.reportError(
                tag = "CloudSTT",
                userMessage = "${providerType.shortLabel} ses tanıma için API anahtarı kayıtlı değil. Ayarlar > Yapay Zekâ bölümünden anahtar girin veya çevrimdışı moda geçin."
            )
            return
        }

        val recorder = GeminiAudioRecorder()
        geminiRecorder = recorder
        _isListening.value = true
        val silenceSec = (settings.completeSilenceMs / 1000L).toInt().coerceIn(3, 20)
        _remainingSilenceSec.value = silenceSec
        _statusHint.value = "${providerType.shortLabel} ses kaydı ($silenceSec sn sessizlik bekleme — bitince Hemen Gönder'e basın)..."
        ServiceStateHolder.updateRunState(
            AssistantRunState.LISTENING,
            "${providerType.shortLabel} ses kaydı...",
            context
        )

        geminiRecordJob = mainScope.launch {
            try {
                val wavBytes = recorder.recordWav(
                    maxDurationSeconds = settings.geminiMaxRecordSeconds,
                    silenceAutoStopMs = settings.completeSilenceMs
                )
                _statusHint.value = "${providerType.shortLabel} metne çeviriyor..."
                ServiceStateHolder.updateRunState(
                    AssistantRunState.RUNNING,
                    "Ses ${providerType.shortLabel} ile metne çevriliyor...",
                    context
                )
                val llmCfg = SettingsStore.llmSettings.value
                val transcript = try { when (mode) {
                    SttEngineMode.OVH_WHISPER -> com.aslan.assistant.llm.transcribeOvh(wavBytes, settings.languageTag, llmCfg.ovhWhisperModel)
                    SttEngineMode.GEMINI_API -> {
                        GeminiProvider(
                            model = llmCfg.geminiAudioModel,
                            apiKeyProvider = { SecureKeyStore.getKey(SecureKeyStore.SLOT_GEMINI) }
                        ).transcribeAudioWav(wavBytes, llmCfg.geminiAudioModel, settings.languageTag)
                    }
                    SttEngineMode.GROQ_WHISPER -> {
                        OpenAiCompatibleProvider(
                            providerName = "Groq",
                            baseUrl = ProviderType.GROQ.defaultBaseUrl,
                            model = llmCfg.whisperAudioModel,
                            apiKeyProvider = { SecureKeyStore.getKey(SecureKeyStore.SLOT_GROQ) },
                            apiKeyRequired = true
                        ).transcribeWhisperWav(wavBytes, llmCfg.whisperAudioModel, settings.languageTag)
                    }
                    SttEngineMode.OPENAI_WHISPER -> {
                        OpenAiCompatibleProvider(
                            providerName = "OpenAI",
                            baseUrl = ProviderType.OPENAI.defaultBaseUrl,
                            model = llmCfg.whisperAudioModel,
                            apiKeyProvider = { SecureKeyStore.getKey(SecureKeyStore.SLOT_OPENAI) },
                            apiKeyRequired = true
                        ).transcribeWhisperWav(wavBytes, llmCfg.whisperAudioModel, settings.languageTag)
                    }
                    SttEngineMode.GOOGLE_SPEECH, SttEngineMode.DEVICE_OFFLINE -> ""
                } } finally { wavBytes.fill(0) }
                _isListening.value = false
                sessionActive = false
                _partialText.value = transcript
                _statusHint.value = "Komut alındı: $transcript"
                AppLogger.info("CloudSTT", "Tanınan komut (${providerType.shortLabel}): $transcript")
                onResult(transcript)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                _isDictating.value = false
                if (err is com.aslan.assistant.llm.LlmHttpException && err.statusCode == 429 &&
                    com.aslan.assistant.agent.AslanLiveController.state.value.active) {
                    com.aslan.assistant.agent.AslanLiveController.toggleMute(context)
                }
                _isListening.value = false
                sessionActive = false
                _statusHint.value = "Ses tanıma başarısız."
                ErrorNotifier.reportError(
                    tag = "CloudSTT",
                    userMessage = "${providerType.shortLabel} ses tanıma başarısız: ${err.message ?: err::class.java.simpleName}",
                    throwable = err
                )
            } finally {
                if (geminiRecorder === recorder) geminiRecorder = null
            }
        }
    }

    private fun handleRecognizedCommand(context: Context, transcript: String) {
        if (SettingsStore.triggerSettings.value.voiceStopEnabled && TriggerStopWords.isStopCommand(transcript)) {
            AppLogger.info("Speech", "Sesli durdurma komutu algılandı: $transcript")
            AgentLoopController.stop(context)
            return
        }
        com.aslan.assistant.agent.ChatSessionController.submitFromAssistant(context, transcript)
    }

    private fun cleanupRecognizer() {
        val previous = activeRecognizer ?: return
        activeRecognizer = null
        runCatching { previous.cancel() }
        runCatching { previous.destroy() }
    }
}
