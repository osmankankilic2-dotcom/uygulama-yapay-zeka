package com.aslan.assistant.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.aslan.assistant.data.AppLogger
import java.util.Locale

data class LaunchableApp(
    val label: String,
    val packageName: String,
    val activityName: String
)

object AppMatchEngine {
    private val aliasMap: Map<String, List<String>> = mapOf(
        "ayarlar" to listOf("settings", "ayarlar", "com.android.settings"),
        "settings" to listOf("settings", "ayarlar", "com.android.settings"),
        "kamera" to listOf("camera", "kamera"),
        "galeri" to listOf("gallery", "galeri", "photos", "fotograflar"),
        "fotograflar" to listOf("photos", "fotograflar", "gallery", "galeri"),
        "saat" to listOf("clock", "saat", "deskclock"),
        "mesajlar" to listOf("messages", "mesajlar", "messaging", "sms"),
        "telefon" to listOf("phone", "telefon", "dialer", "arama"),
        "kisiler" to listOf("contacts", "kisiler", "rehber"),
        "rehber" to listOf("contacts", "kisiler", "rehber"),
        "hesap makinesi" to listOf("calculator", "hesap makinesi"),
        "takvim" to listOf("calendar", "takvim"),
        "dosyalar" to listOf("files", "dosyalar", "file manager", "dosya yoneticisi"),
        "haritalar" to listOf("maps", "haritalar"),
        "notlar" to listOf("notes", "notlar", "keep"),
        "tarayici" to listOf("chrome", "browser", "tarayici", "firefox", "samsung internet"),
        "magaza" to listOf("play store", "google play", "magaza")
    )

    fun normalize(input: String): String {
        val lowered = input.trim().lowercase(Locale.forLanguageTag("tr-TR"))
        val sb = StringBuilder(lowered.length)
        for (ch in lowered) {
            when (ch) {
                'ı', 'İ', 'i' -> sb.append('i')
                'ş' -> sb.append('s')
                'ğ' -> sb.append('g')
                'ü' -> sb.append('u')
                'ö' -> sb.append('o')
                'ç' -> sb.append('c')
                else -> if (ch.isLetterOrDigit() || ch == '.' || ch == ' ') sb.append(ch)
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    fun findBestMatch(query: String, candidates: List<LaunchableApp>): LaunchableApp? {
        val normQuery = normalize(query)
        if (normQuery.isBlank() || candidates.isEmpty()) return null

        val searchTerms = LinkedHashSet<String>().apply {
            add(normQuery)
            aliasMap[normQuery]?.forEach { add(normalize(it)) }
        }

        // 1. Exact package match
        for (term in searchTerms) {
            candidates.firstOrNull { normalize(it.packageName) == term }?.let { return it }
        }
        // 2. Exact label match
        for (term in searchTerms) {
            candidates.firstOrNull { normalize(it.label) == term }?.let { return it }
        }
        // 3. Label starts with query
        for (term in searchTerms) {
            candidates.firstOrNull { normalize(it.label).startsWith(term) }?.let { return it }
        }
        // 4. Label contains query
        for (term in searchTerms) {
            candidates.firstOrNull { normalize(it.label).contains(term) }?.let { return it }
        }
        // 5. Package name segment contains query
        for (term in searchTerms) {
            if (term.length >= 3) {
                candidates.firstOrNull { normalize(it.packageName).contains(term) }?.let { return it }
            }
        }
        return null
    }
}

object AppLauncher {
    data class LaunchResult(
        val success: Boolean,
        val message: String,
        val launchedPackage: String? = null
    )

    fun listLaunchableApps(context: Context): List<LaunchableApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return resolved.mapNotNull { info ->
            val activityInfo = info.activityInfo ?: return@mapNotNull null
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            if (label.isBlank()) return@mapNotNull null
            LaunchableApp(
                label = label,
                packageName = activityInfo.packageName,
                activityName = activityInfo.name
            )
        }.distinctBy { it.packageName }
    }

    fun foreground(): String? = runCatching {
        AslanAccessibilityService.getInstance()?.rootInActiveWindow?.packageName?.toString()
    }.getOrNull()

    private suspend fun verifyLaunch(label: String, pkg: String): LaunchResult {
        if (AslanAccessibilityService.getInstance() != null) {
            repeat(16) {
                kotlinx.coroutines.delay(100)
                if (foreground() == pkg) return LaunchResult(true, "$label ön planda.", pkg)
            }
        }
        return LaunchResult(false, "$label için açma isteği gönderildi ama uygulamanın ön plana geldiği doğrulanamadı.", pkg)
    }

    suspend fun launchByNameOrPackage(context: Context, appQuery: String): LaunchResult {
        val trimmed = appQuery.trim()
        if (trimmed.isBlank()) {
            return LaunchResult(false, "Açılacak uygulama adı boş.")
        }

        val norm = AppMatchEngine.normalize(trimmed)
        val apps = runCatching { listLaunchableApps(context) }.getOrDefault(emptyList())
        val match = AppMatchEngine.findBestMatch(trimmed, apps)

        if (match != null) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(match.packageName)
                ?: Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setClassName(match.packageName, match.activityName)
                }
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            val launched = runCatching {
                context.startActivity(launchIntent)
                true
            }.getOrElse { err ->
                AppLogger.error("AppLauncher", "${match.label} başlatılamadı", err)
                false
            }
            return if (launched) {
                verifyLaunch(match.label, match.packageName)
            } else {
                LaunchResult(false, "${match.label} uygulaması başlatılamadı.")
            }
        }

        // Fallback for Settings even on OEM ROMs where Settings launcher activity is hidden
        if (norm == "ayarlar" || norm == "settings" || norm == "com.android.settings") {
            val ok = runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            }.getOrDefault(false)
            if (ok) {
                return verifyLaunch("Ayarlar", "com.android.settings")
            }
        }

        return LaunchResult(
            success = false,
            message = "'$trimmed' adlı uygulama bulunamadı."
        )
    }
}
