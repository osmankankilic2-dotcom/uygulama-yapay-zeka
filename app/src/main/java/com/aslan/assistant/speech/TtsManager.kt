package com.aslan.assistant.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import java.util.Locale

object TtsManager {
    private val lock = Any()
    private var appContext: Context? = null
    private var tts: TextToSpeech? = null
    private var isReady: Boolean = false
    private var activeEnginePkg: String = ""
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private class Pending(val text: String, val done: (() -> Unit)?)
    private val pendingQueue = ArrayDeque<Pending>()
    private val callbacks = mutableMapOf<String, () -> Unit>()
    private var generation = 0
    private var sequence = 0L

    private fun finish(id: String?) {
        main.post {
            val callback = synchronized(lock) { callbacks.remove(id) }
            callback?.invoke()
        }
    }

    private val progress = object : android.speech.tts.UtteranceProgressListener() {
        override fun onStart(id: String?) = Unit
        override fun onDone(id: String?) = finish(id)
        override fun onStop(id: String?, interrupted: Boolean) = finish(id)
        @Deprecated("Deprecated in Java")
        override fun onError(id: String?) = finish(id)
    }

    private fun checkCompletion(id: String) {
        main.postDelayed({
            synchronized(lock) {
                if (callbacks.containsKey(id)) {
                    if (tts?.isSpeaking == true) checkCompletion(id) else finish(id)
                }
            }
        }, 3000L)
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        val desiredEngine = SettingsStore.speechSettings.value.ttsEnginePackage
        reinitialize(desiredEngine)
    }

    fun applySettings(settings: SpeechSettings) {
        val desiredEngine = settings.ttsEnginePackage.trim()
        synchronized(lock) {
            if (tts == null || desiredEngine != activeEnginePkg) {
                reinitializeLocked(desiredEngine)
                return
            }
            applyVoiceAndParamsLocked(tts, settings)
        }
    }

    fun speak(text: String, flush: Boolean = true) {
        speakWithCallback(text, flush, onDone = null)
    }

    fun speakWithCallback(text: String, flush: Boolean = true, onDone: (() -> Unit)?) {
        if (text.isBlank()) {
            onDone?.invoke()
            return
        }
        synchronized(lock) {
            if (flush) {
                pendingQueue.clear()
                callbacks.clear()
            }
            if (!isReady || tts == null) {
                if (tts == null) reinitializeLocked(activeEnginePkg)
                val pending = Pending(text, onDone)
                pendingQueue.addLast(pending)
                main.postDelayed({
                    if (synchronized(lock) { pendingQueue.remove(pending) }) onDone?.invoke()
                }, 8000L)
                return
            }
            val chunks = text.chunked(TextToSpeech.getMaxSpeechInputLength() - 1)
            val id = "aslan_${++sequence}"
            if (onDone != null) callbacks[id] = onDone
            for ((index, part) in chunks.withIndex()) {
                val mode = if (flush && index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val token = if (index == chunks.lastIndex) id else "${id}_$index"
                if (runCatching { tts?.speak(part, mode, null, token) }.getOrNull() != TextToSpeech.SUCCESS) {
                    AppLogger.warn("TTS", "Ses motoru yanıtı okuyamadı.")
                    finish(id)
                    return
                }
            }
            if (onDone != null) checkCompletion(id)
        }
    }

    fun stopSpeaking() {
        synchronized(lock) {
            pendingQueue.clear()
            callbacks.clear()
            try {
                tts?.stop()
            } catch (_: Throwable) {
            }
        }
    }

    fun listAvailableEngines(): List<TtsEngineItem> {
        synchronized(lock) {
            val engine = tts ?: return emptyList()
            return try {
                engine.engines.map { info ->
                    TtsEngineItem(packageName = info.name, label = info.label ?: info.name)
                }.sortedBy { it.label.lowercase() }
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }

    fun listAvailableVoices(languageFilter: String? = null): List<TtsVoiceItem> {
        synchronized(lock) {
            val engine = tts ?: return emptyList()
            return try {
                val voices = engine.voices.orEmpty()
                val langPrefix = languageFilter?.substringBefore('-')?.lowercase()
                voices
                    .filter { v ->
                        langPrefix.isNullOrBlank() || v.locale.language.equals(langPrefix, ignoreCase = true)
                    }
                    .map { v -> TtsVoiceItem(name = v.name, localeTag = v.locale.toLanguageTag()) }
                    .sortedBy { it.name.lowercase() }
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }

    private fun reinitialize(enginePackage: String) {
        synchronized(lock) {
            reinitializeLocked(enginePackage)
        }
    }

    private fun reinitializeLocked(enginePackage: String) {
        val ctx = appContext ?: return
        try {
            tts?.shutdown()
        } catch (_: Throwable) {
        }
        tts = null
        isReady = false
        activeEnginePkg = enginePackage

        val current = ++generation
        val listener = TextToSpeech.OnInitListener { status ->
            synchronized(lock) {
                if (current != generation) return@synchronized
                if (status == TextToSpeech.SUCCESS) {
                    tts?.setOnUtteranceProgressListener(progress)
                    applyVoiceAndParamsLocked(tts, SettingsStore.speechSettings.value)
                    isReady = true
                    while (pendingQueue.isNotEmpty()) {
                        val item = pendingQueue.removeFirst()
                        speakWithCallback(item.text, false, item.done)
                    }
                } else {
                    isReady = false
                    tts?.shutdown()
                    tts = null
                    if (enginePackage.isNotBlank()) {
                        AppLogger.warn("TTS", "Seçili motor açılamadı. Cihazın varsayılan sesi deneniyor.")
                        reinitializeLocked("")
                        return@synchronized
                    }
                    while (pendingQueue.isNotEmpty()) {
                        pendingQueue.removeFirst().done?.let { done -> main.post { done() } }
                    }
                    AppLogger.warn("TTS", "TTS motoru başlatılamadı (kod=$status, motor=$enginePackage).")
                }
            }
        }

        try {
            tts = if (enginePackage.isNotBlank()) {
                TextToSpeech(ctx, listener, enginePackage)
            } else {
                TextToSpeech(ctx, listener)
            }
        } catch (err: Throwable) {
            AppLogger.error("TTS", "TTS oluşturulamadı", err)
        }
    }

    private fun applyVoiceAndParamsLocked(engine: TextToSpeech?, settings: SpeechSettings) {
        if (engine == null) return
        val locale = Locale.forLanguageTag(settings.languageTag.ifBlank { "tr-TR" })
        val res = engine.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            AppLogger.warn("TTS", "${settings.languageTag} TTS verisi eksik, sistem varsayılanı kullanılıyor.")
            engine.setLanguage(Locale.getDefault())
        }
        if (settings.ttsVoiceName.isNotBlank()) {
            try {
                val match = engine.voices?.firstOrNull { it.name == settings.ttsVoiceName }
                if (match != null) engine.voice = match
            } catch (_: Throwable) {
            }
        }
        engine.setSpeechRate(settings.ttsSpeechRate.coerceIn(0.5f, 2.0f))
        engine.setPitch(settings.ttsPitch.coerceIn(0.5f, 1.8f))
    }
}
