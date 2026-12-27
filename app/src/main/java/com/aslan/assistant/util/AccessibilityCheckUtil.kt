package com.aslan.assistant.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.aslan.assistant.data.ServiceStatus
import com.aslan.assistant.service.AslanAccessibilityService

object AccessibilityCheckUtil {
    fun isEnabledInSecureSettings(context: Context): Boolean {
        val enabled = Settings.Secure.getInt(
            context.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            0
        ) == 1
        if (!enabled) return false

        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val expectedComponent = ComponentName(context, AslanAccessibilityService::class.java)
        return enabledServices
            .split(':')
            .mapNotNull { ComponentName.unflattenFromString(it.trim()) }
            .any { it == expectedComponent }
    }

    fun inspectStatus(
        context: Context,
        isBound: Boolean,
        connectedAtMs: Long?,
        activePackage: String?,
        reasonOverride: String? = null
    ): ServiceStatus {
        val enabledInSystem = runCatching { isEnabledInSecureSettings(context) }.getOrDefault(false)
        val reason = when {
            reasonOverride != null -> reasonOverride
            isBound -> "Erişilebilirlik servisi bağlı ve aktif."
            enabledInSystem -> "Servis sistem ayarlarında açık görünüyor ancak şu an bağlı değil. Sistem servisi durdurmuş olabilir; Erişilebilirlik ayarlarından kapatıp yeniden açın."
            else -> "Erişilebilirlik servisi kapalı. 'Erişilebilirlik Ayarlarını Aç' düğmesine dokunup Aslan AI Asistan servisini açın."
        }
        return ServiceStatus(
            isConnected = isBound,
            isEnabledInSystem = enabledInSystem,
            reason = reason,
            connectedAtMs = connectedAtMs,
            activePackage = activePackage
        )
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure { err ->
            ErrorNotifier.reportError(
                tag = "Accessibility",
                userMessage = "Erişilebilirlik ayarları açılamadı. Lütfen cihaz Ayarları > Erişilebilirlik bölümüne elle gidin.",
                throwable = err
            )
        }
    }
}
