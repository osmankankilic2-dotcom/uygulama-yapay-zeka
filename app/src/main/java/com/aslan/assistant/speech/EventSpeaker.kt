package com.aslan.assistant.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.aslan.assistant.trigger.EventVoice
import java.util.Locale

// Serialize announcements without changing the live conversation's engine or voice.
object EventSpeaker {
    private val main = Handler(Looper.getMainLooper())
    private data class Item(val voice: EventVoice, val text: String, val done: () -> Unit)
    private val queue = ArrayDeque<Item>()
    private var active: Item? = null
    private var engine: TextToSpeech? = null

    fun say(context: Context, voice: EventVoice, text: String, urgent: Boolean = false, done: () -> Unit = {}) {
        val app = context.applicationContext
        main.post {
            if (text.isBlank()) { done(); return@post }
            val item = Item(voice, text.take(400), done)
            if (queue.size >= 8) queue.removeFirst().done()
            if (urgent) queue.addFirst(item) else queue.addLast(item)
            next(app)
        }
    }

    private fun next(app: Context) {
        if (active != null || queue.isEmpty()) return
        val item = queue.removeFirst()
        active = item
        var fallback = false
        fun finish() {
            if (active !== item) return
            active = null
            main.removeCallbacksAndMessages(item)
            engine?.shutdown()
            engine = null
            item.done()
            next(app)
        }
        fun useDefault() {
            if (active !== item || fallback) return
            fallback = true
            engine?.shutdown()
            engine = null
            TtsManager.speakWithCallback(item.text, flush = false) { main.post { finish() } }
        }
        main.postAtTime({ finish() }, item, android.os.SystemClock.uptimeMillis() + 30000)
        if (item.voice.engine.isBlank()) { useDefault(); return }
        val listener = TextToSpeech.OnInitListener { status ->
            main.post {
                val tts = engine
                if (active !== item || fallback) return@post
                if (status != TextToSpeech.SUCCESS || tts == null) { useDefault(); return@post }
                runCatching {
                    tts.language = Locale.forLanguageTag("tr-TR")
                    tts.voices?.find { it.name == item.voice.voice }?.let { tts.voice = it }
                    tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) { main.post { finish() } }
                        override fun onError(id: String?) { main.post { useDefault() } }
                    })
                    check(tts.speak(item.text, TextToSpeech.QUEUE_ADD, null, "event") == TextToSpeech.SUCCESS)
                }.onFailure { useDefault() }
            }
        }
        runCatching { engine = TextToSpeech(app, listener, item.voice.engine) }.onFailure { useDefault() }
    }
}
