package com.aslan.assistant.speech

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

object OfflineLanguageChecker {
    suspend fun checkOfflineLanguageSupport(
        context: Context,
        languageTag: String = "tr-TR"
    ): OfflineSpeechCheckResult {
        val onDeviceApi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        } else {
            false
        }
        val recognizerPresent = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

        val languages = queryLanguageDetails(context)
        val normTarget = languageTag.lowercase()
        val langPrefix = normTarget.substringBefore('-')
        val found = if (languages.isEmpty()) {
            null
        } else {
            languages.any { it.lowercase() == normTarget || it.lowercase().startsWith("$langPrefix-") || it.lowercase() == langPrefix }
        }

        val summary = when {
            !onDeviceApi && !recognizerPresent ->
                "Cihazda konuşma tanıma servisi bulunamadı. Google Konuşma Servisleri (Speech Services by Google) yüklenmelidir."
            found == false ->
                "Çevrimdışı '$languageTag' dil paketi yüklü görünmüyor. Aşağıdaki düğmeyle çevrimdışı ses dil paketini indirin."
            onDeviceApi && found == true ->
                "Cihaz içi çevrimdışı konuşma tanıma hazır ($languageTag destekleniyor)."
            onDeviceApi ->
                "Cihaz içi tanıma servisi mevcut. İlk kullanımda '$languageTag' paketi eksikse sistem indirme ekranına yönlendirileceksiniz."
            else ->
                "Cihazda Android 12 altı çevrimdışı tercihli konuşma tanıma kullanılacak (EXTRA_PREFER_OFFLINE)."
        }

        return OfflineSpeechCheckResult(
            onDeviceApiSupported = onDeviceApi,
            recognitionServicePresent = recognizerPresent,
            supportedLanguages = languages.sorted(),
            requestedLanguageLikelyAvailable = found,
            summary = summary
        )
    }

    fun openOfflineSpeechPackSettings(context: Context) {
        val candidateIntents = listOf(
            // Direct Google Speech Services offline language management activity (varies by OEM/GMS)
            Intent().setClassName(
                "com.google.android.tts",
                "com.google.android.apps.speech.tts.googletts.settings.offline.OfflineLanguagesActivity"
            ),
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent(Settings.ACTION_LOCALE_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidateIntents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val opened = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (opened) return
        }
        ErrorNotifier.reportError(
            tag = "OfflineSpeech",
            userMessage = "Çevrimdışı dil paketi ayarları açılamadı. Ayarlar > Sistem > Diller ve giriş > Sesli giriş > Çevrimdışı konuşma tanıma yolunu izleyin."
        )
    }

    private suspend fun queryLanguageDetails(context: Context): List<String> {
        return withTimeoutOrNull(2_500L) {
            suspendCancellableCoroutine { cont ->
                val intent = RecognizerIntent.getVoiceDetailsIntent(context)
                    ?: Intent(RecognizerIntent.ACTION_GET_LANGUAGE_DETAILS)
                try {
                    context.sendOrderedBroadcast(
                        intent,
                        null,
                        object : BroadcastReceiver() {
                            override fun onReceive(ctx: Context?, respIntent: Intent?) {
                                val extras = getResultExtras(true)
                                val langs = extras?.getStringArrayList(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES)
                                    .orEmpty()
                                if (cont.isActive) cont.resume(langs)
                            }
                        },
                        null,
                        Activity.RESULT_OK,
                        null,
                        null
                    )
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(emptyList())
                }
            }
        }.orEmpty()
    }
}
