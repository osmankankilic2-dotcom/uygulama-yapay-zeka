package com.aslan.assistant.trigger

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.aslan.assistant.util.ErrorNotifier

object DefaultAssistantHelper {
    data class AssistantRegistrationStatus(
        val isDefaultAssistant: Boolean,
        val currentAssistantComponent: String?,
        val description: String
    )

    fun checkStatus(context: Context): AssistantRegistrationStatus {
        val ownPkg = context.packageName
        val assistantSetting = runCatching {
            Settings.Secure.getString(context.contentResolver, "assistant")
        }.getOrNull()
        val voiceServiceSetting = runCatching {
            Settings.Secure.getString(context.contentResolver, "voice_interaction_service")
        }.getOrNull()

        val active = assistantSetting?.takeIf { it.isNotBlank() }
            ?: voiceServiceSetting?.takeIf { it.isNotBlank() }

        val isDefault = active?.startsWith("$ownPkg/") == true || active == ownPkg
        val desc = if (isDefault) {
            "Aslan AI Asistan varsayılan dijital asistan olarak seçili. Güç tuşuna uzun basınca açılabilir."
        } else {
            val currentLabel = active?.substringBefore('/') ?: "Seçili değil / Sistem varsayılanı"
            "Varsayılan dijital asistan şu an başka bir uygulama ($currentLabel). Güç tuşuna uzun basınca Aslan'ı açmak için aşağıdan varsayılan asistanı değiştirin."
        }
        return AssistantRegistrationStatus(isDefault, active, desc)
    }

    fun openDefaultAssistantSettings(context: Context) {
        val intents = listOf(
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val opened = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (opened) return
        }
        ErrorNotifier.reportError(
            tag = "DefaultAssistant",
            userMessage = "Varsayılan dijital asistan ayarları açılamadı. Ayarlar > Uygulamalar > Varsayılan uygulamalar > Dijital asistan yolunu izleyin."
        )
    }
}
