package com.aslan.assistant.speech

import kotlinx.serialization.Serializable

@Serializable
enum class SttEngineMode(val displayLabel: String, val isCloudQuota: Boolean) {
    GOOGLE_SPEECH("Google konuşma tanıma (internet kullanabilir)", false),
    DEVICE_OFFLINE("Cihaz İçi Çevrimdışı (Ücretsiz / Kota Harcamaz)", isCloudQuota = false),
    GEMINI_API("Google Gemini Ses API (Bulut — Kota Harcar)", isCloudQuota = true),
    OVH_WHISPER("OVHcloud Whisper (anahtarsız, ses internete gönderilir)", true),
    GROQ_WHISPER("Groq Whisper Ses API (Ultra Hızlı — Kota Harcar)", isCloudQuota = true),
    OPENAI_WHISPER("OpenAI Whisper / Transcribe API (Bulut — Kota Harcar)", isCloudQuota = true)
}

@Serializable
enum class StepNarrationMode(val displayLabel: String) {
    OFF("Kapalı"),
    BRIEF("Kısa"),
    DETAILED("Ayrıntılı")
}

@Serializable
data class SpeechSettings(
    val sttEngineMode: SttEngineMode = SttEngineMode.DEVICE_OFFLINE,
    val languageTag: String = "tr-TR",
    val allowOnlineRecognizerFallback: Boolean = false,
    val ttsEnginePackage: String = "",
    val ttsVoiceName: String = "",
    val ttsSpeechRate: Float = 1.0f,
    val ttsPitch: Float = 1.0f,
    val stepNarrationMode: StepNarrationMode = StepNarrationMode.BRIEF,
    val geminiMaxRecordSeconds: Int = 30,
    val completeSilenceMs: Long = 6_000L,
    val continuousLongListening: Boolean = false
)

data class TtsEngineItem(
    val packageName: String,
    val label: String
)

data class TtsVoiceItem(
    val name: String,
    val localeTag: String
)

data class OfflineSpeechCheckResult(
    val onDeviceApiSupported: Boolean,
    val recognitionServicePresent: Boolean,
    val supportedLanguages: List<String>,
    val requestedLanguageLikelyAvailable: Boolean?,
    val summary: String
)
