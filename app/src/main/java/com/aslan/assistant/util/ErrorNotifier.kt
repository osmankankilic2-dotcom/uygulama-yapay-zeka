package com.aslan.assistant.util

import android.content.Context
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.speech.TtsManager

object ErrorNotifier {
    fun init(context: Context) {
        TtsManager.init(context)
    }

    fun reportError(
        tag: String,
        userMessage: String,
        throwable: Throwable? = null,
        speak: Boolean = true
    ) {
        AppLogger.error(tag, userMessage, throwable)
        ServiceStateHolder.setVisibleError(userMessage)
        if (speak) {
            TtsManager.speak("Hata: $userMessage", flush = true)
        }
    }

    fun speakInfo(message: String) {
        TtsManager.speak(message, flush = true)
    }
}
