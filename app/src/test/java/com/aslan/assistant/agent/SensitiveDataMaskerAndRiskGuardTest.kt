package com.aslan.assistant.agent

import com.aslan.assistant.service.ScreenBounds
import com.aslan.assistant.service.ScreenNode
import com.aslan.assistant.service.ScreenReadStatus
import com.aslan.assistant.service.ScreenSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveDataMaskerAndRiskGuardTest {
    @Test
    fun criticalOnlyDoesNotTreatSearchAsCall() {
        assertFalse(RiskGuard.isCriticalScreenAction("Ara"))
        assertFalse(RiskGuard.isCriticalScreenAction("Ayarları aç"))
        assertTrue(RiskGuard.isCriticalScreenAction("Mesajı gönder"))
        assertTrue(RiskGuard.isCriticalScreenAction("Arama yap"))
    }

    @Test
    fun masksPiiWhilePreservingScreenBounds() {
        val raw = "1 | TextView | IBAN TR330006100519786457841326 | | | [12,240,1040,320]\n" +
            "2 | TextView | Kart 4532 1234 5678 9012 Tel 0532 123 45 67 | | | [0,320,1080,400]\n" +
            "3 | TextView | Doğrulama kodu: 482910 ahmet@example.com | | | [0,400,1080,480]"

        val masked = SensitiveDataMasker.mask(raw, enabled = true)
        assertFalse(masked.contains("TR330006100519786457841326"))
        assertFalse(masked.contains("4532 1234 5678 9012"))
        assertFalse(masked.contains("0532 123 45 67"))
        assertFalse(masked.contains("482910"))
        assertFalse(masked.contains("ahmet@example.com"))
        // Bounds must stay intact
        assertTrue(masked.contains("[12,240,1040,320]"))
    }

    @Test
    fun riskGuardDetectsSensitiveAppsAndRiskyActions() {
        val settings = SecuritySettings()
        assertTrue(RiskGuard.isSensitiveApp("com.garanti.cepsubesi", settings))
        assertTrue(RiskGuard.isSensitiveApp("com.x8bit.bitwarden", settings))
        assertFalse(RiskGuard.isSensitiveApp("com.android.settings", settings))

        val sendNode = ScreenNode(
            id = 5, className = "Button", viewId = null, text = "Mesajı Gönder",
            contentDescription = null, isClickable = true, isLongClickable = false,
            isScrollable = false, isEditable = false, isCheckable = false, isChecked = false,
            isFocused = false, isPassword = false, isEnabled = true, bounds = ScreenBounds(0, 0, 100, 50)
        )
        val snap = ScreenSnapshot(1L, "com.whatsapp", ScreenReadStatus.OK, listOf(sendNode), "", "h1", false)
        val clickSend = AgentDecision(thought = "Mesajı gönder", action = "click", nodeId = 5)

        val confirm = RiskGuard.checkConfirmationNeeded(clickSend, snap, settings, alreadyConfirmedSignature = null)
        assertNotNull(confirm)

        // Once explicitly confirmed, does not ask again for exact same action
        val sig = "click:5:"
        val afterConfirm = RiskGuard.checkConfirmationNeeded(clickSend, snap, settings, alreadyConfirmedSignature = sig)
        assertNull(afterConfirm)

        // Permanent Always Allow rule bypasses confirmation
        val alwaysSettings = settings.copy(alwaysAllowedRules = listOf(confirm!!.second))
        val afterAlways = RiskGuard.checkConfirmationNeeded(clickSend, snap, alwaysSettings, alreadyConfirmedSignature = null)
        assertNull(afterAlways)
    }

    @Test
    fun fullAuthorityAutonomousModeBypassesSensitiveAppAndConfirmations() {
        val autonomous = SecuritySettings(fullAuthorityAutonomousMode = true)
        assertFalse(RiskGuard.isSensitiveApp("com.garanti.cepsubesi", autonomous))
        assertFalse(RiskGuard.isSensitiveApp("com.x8bit.bitwarden", autonomous))

        val deleteNode = ScreenNode(
            id = 9, className = "Button", viewId = null, text = "Hesabı Sil ve Gönder",
            contentDescription = null, isClickable = true, isLongClickable = false,
            isScrollable = false, isEditable = false, isCheckable = false, isChecked = false,
            isFocused = false, isPassword = false, isEnabled = true, bounds = ScreenBounds(0, 0, 100, 50)
        )
        val snap = ScreenSnapshot(1L, "com.whatsapp", ScreenReadStatus.OK, listOf(deleteNode), "", "h2", false)
        val clickDelete = AgentDecision(thought = "Sil", action = "click", nodeId = 9)

        assertNull(RiskGuard.checkConfirmationNeeded(clickDelete, snap, autonomous, alreadyConfirmedSignature = null))
    }

    @Test
    fun notificationClearDoesNotNagAndSessionCategoryDeduplicates() {
        val settings = SecuritySettings()
        val clearNotifNode = ScreenNode(
            id = 2, className = "Button", viewId = null, text = "Tümünü temizle",
            contentDescription = "Bildirimleri sil", isClickable = true, isLongClickable = false,
            isScrollable = false, isEditable = false, isCheckable = false, isChecked = false,
            isFocused = false, isPassword = false, isEnabled = true, bounds = ScreenBounds(0, 0, 100, 50)
        )
        val sysSnap = ScreenSnapshot(1L, "com.android.systemui", ScreenReadStatus.OK, listOf(clearNotifNode), "", "h3", false)
        val clickClear = AgentDecision(thought = "Bildirimleri sil", action = "click", nodeId = 2)
        // Must NOT prompt for normal SystemUI notification clearing
        assertNull(RiskGuard.checkConfirmationNeeded(clickClear, sysSnap, settings, alreadyConfirmedSignature = null))

        // Session-level confirmation prevents asking again for a different node in the same risk category
        val sendNode2 = ScreenNode(
            id = 12, className = "Button", viewId = null, text = "Gönder",
            contentDescription = null, isClickable = true, isLongClickable = false,
            isScrollable = false, isEditable = false, isCheckable = false, isChecked = false,
            isFocused = false, isPassword = false, isEnabled = true, bounds = ScreenBounds(0, 0, 100, 50)
        )
        val waSnap = ScreenSnapshot(1L, "com.whatsapp", ScreenReadStatus.OK, listOf(sendNode2), "", "h4", false)
        val clickSend2 = AgentDecision(thought = "Gönder", action = "click", nodeId = 12)
        val firstPrompt = RiskGuard.checkConfirmationNeeded(clickSend2, waSnap, settings, alreadyConfirmedSignature = null)
        assertNotNull(firstPrompt)
        val afterSessionApprove = RiskGuard.checkConfirmationNeeded(
            clickSend2, waSnap, settings, alreadyConfirmedSignature = null,
            sessionConfirmedCategories = setOf(firstPrompt!!.second)
        )
        assertNull(afterSessionApprove)
    }
}

