package com.aslan.assistant.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppLauncherMatchingTest {
    private val sampleApps = listOf(
        LaunchableApp("Settings", "com.android.settings", "com.android.settings.Settings"),
        LaunchableApp("WhatsApp", "com.whatsapp", "com.whatsapp.Main"),
        LaunchableApp("Fotoğraflar", "com.google.android.apps.photos", "com.google.android.apps.photos.Home"),
        LaunchableApp("Chrome", "com.android.chrome", "com.google.android.apps.chrome.Main")
    )

    @Test
    fun matchesTurkishAliasToEnglishSystemApp() {
        val found = AppMatchEngine.findBestMatch("Ayarlar", sampleApps)
        assertEquals("com.android.settings", found?.packageName)
    }

    @Test
    fun matchesDiacriticInsensitiveLabel() {
        val found = AppMatchEngine.findBestMatch("fotograflar", sampleApps)
        assertEquals("com.google.android.apps.photos", found?.packageName)
    }

    @Test
    fun matchesExactPackageName() {
        val found = AppMatchEngine.findBestMatch("com.whatsapp", sampleApps)
        assertEquals("WhatsApp", found?.label)
    }

    @Test
    fun returnsNullForUnknownApp() {
        assertNull(AppMatchEngine.findBestMatch("BilinmeyenUygulamaXYZ", sampleApps))
    }
}
