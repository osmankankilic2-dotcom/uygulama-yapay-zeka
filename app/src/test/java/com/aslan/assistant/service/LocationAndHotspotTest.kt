package com.aslan.assistant.service

import com.aslan.assistant.agent.FastCommandRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationAndHotspotTest {
    @Test
    fun haversineDistanceMatchesKnownIstanbulPoints() {
        // Taksim Square to Istiklal nearby (~550 m)
        val dShort = LocationAndRulesEngine.haversineDistanceMeters(41.0369, 28.9850, 41.0325, 28.9785)
        assertTrue("Expected ~730m, got $dShort", dShort in 600.0..850.0)

        // Identical coordinates -> 0 m
        val dZero = LocationAndRulesEngine.haversineDistanceMeters(41.0, 29.0, 41.0, 29.0)
        assertEquals(0.0, dZero, 0.01)
    }

    @Test
    fun geofenceEnterAndExitRespectStateTransitionsAndCooldown() {
        val enterRule = LocationRule(
            id = 501,
            placeId = "p1",
            placeName = "İş",
            triggerEvent = LocationTriggerEvent.ENTER,
            actionType = RoutineActionType.SILENT_MODE,
            enabled = true,
            lastInsideState = false,
            lastTriggeredAtMs = 0L
        )
        // Crosses from outside -> inside => fires!
        val (fireEnter, nowInside) = LocationAndRulesEngine.shouldFireRule(enterRule, 80.0, 150, nowMs = 500_000L)
        assertTrue(fireEnter)
        assertTrue(nowInside)

        // Already inside => does NOT re-fire!
        val alreadyInside = enterRule.copy(lastInsideState = true, lastTriggeredAtMs = 500_000L)
        val (fireAgain, _) = LocationAndRulesEngine.shouldFireRule(alreadyInside, 50.0, 150, nowMs = 900_000L)
        assertFalse(fireAgain)

        // EXIT rule crosses inside -> outside => fires!
        val exitRule = enterRule.copy(
            triggerEvent = LocationTriggerEvent.EXIT,
            lastInsideState = true,
            lastTriggeredAtMs = 0L
        )
        val (fireExit, insideAfterExit) = LocationAndRulesEngine.shouldFireRule(exitRule, 260.0, 150, nowMs = 500_000L)
        assertTrue(fireExit)
        assertFalse(insideAfterExit)

        // Within 3-minute cooldown => suppressed
        val coolingRule = enterRule.copy(lastInsideState = false, lastTriggeredAtMs = 450_000L)
        val (fireDuringCooldown, _) = LocationAndRulesEngine.shouldFireRule(coolingRule, 40.0, 150, nowMs = 500_000L)
        assertFalse(fireDuringCooldown)
    }

    @Test
    fun hotspotMbDeltaAndLimitThresholdsEvaluateCorrectly() {
        val base = 100L * 1024L * 1024L
        val plus420 = base + 420L * 1024L * 1024L
        val used = HotspotAndDataLimitMonitor.computeDeltaMb(plus420, base)
        assertEquals(420.0, used, 0.01)

        // 420 / 500 = 84% -> WARN_80
        assertEquals(
            DataLimitEval.WARN_80,
            HotspotAndDataLimitMonitor.evaluateLimit(420.0, 500, warnAt80Percent = true, alreadyWarned80 = false, alreadyLimitReached = false)
        )
        // Already warned at 80% -> OK until 100%
        assertEquals(
            DataLimitEval.OK,
            HotspotAndDataLimitMonitor.evaluateLimit(450.0, 500, warnAt80Percent = true, alreadyWarned80 = true, alreadyLimitReached = false)
        )
        // Reached 500 MB -> LIMIT_REACHED
        assertEquals(
            DataLimitEval.LIMIT_REACHED,
            HotspotAndDataLimitMonitor.evaluateLimit(505.0, 500, warnAt80Percent = true, alreadyWarned80 = true, alreadyLimitReached = false)
        )
    }

    @Test
    fun fastCommandRouterNormalizesTurkishWhatsAppNumbersAndDetectsLockScreenActions() {
        assertEquals("905321234567", FastCommandRouter.normalizePhoneForWhatsApp("0532 123 45 67"))
        assertEquals("905321234567", FastCommandRouter.normalizePhoneForWhatsApp("532-123-4567"))
        assertEquals("905321234567", FastCommandRouter.normalizePhoneForWhatsApp("+90 532 123 45 67"))

        assertEquals(RoutineActionType.SILENT_MODE, FastCommandRouter.detectRoutineActionType("telefonu sessize al"))
        assertEquals(RoutineActionType.VIBRATE_MODE, FastCommandRouter.detectRoutineActionType("titreşime al"))
        assertEquals(RoutineActionType.NORMAL_RING_MODE, FastCommandRouter.detectRoutineActionType("sesi normale al"))
        assertEquals(RoutineActionType.NOTIFY_AND_SPEAK, FastCommandRouter.detectRoutineActionType("ilaç içmeyi hatırlat"))
    }
}
