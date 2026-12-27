package com.aslan.assistant.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointFailoverTest {
    private val endpoints = listOf(
        EndpointConfig("p1", "Placeholder", "<BURAYA ADRES>", "m", priority = 1),
        EndpointConfig("e1", "Primary", "https://ep1.example/v1", "m1", priority = 2),
        EndpointConfig("e2", "Backup", "https://ep2.example/v1", "m2", priority = 3)
    )

    @Test
    fun skipsPlaceholdersRemembersWinnerAndTripsCircuitBreakerFor60s() {
        var now = 10_000L
        val manager = EndpointFailoverManager(
            cooldownMs = 60_000L,
            consecutiveFailuresToTrip = 2,
            clockMs = { now }
        )

        // Placeholders are filtered out; priority order e1 -> e2
        assertEquals(listOf("e1", "e2"), manager.orderedCandidates(endpoints).map { it.id })

        // Recording success on e2 promotes e2 to first position
        manager.recordSuccess("e2")
        assertEquals(listOf("e2", "e1"), manager.orderedCandidates(endpoints).map { it.id })

        // Two consecutive failures on e2 trip 60s circuit breaker
        assertFalse(manager.recordFailure("e2"))
        assertTrue(manager.recordFailure("e2"))
        assertTrue(manager.isInCooldown("e2"))
        assertEquals(listOf("e1"), manager.orderedCandidates(endpoints).map { it.id })

        // After 60 seconds, e2 recovers automatically
        now += 60_001L
        assertFalse(manager.isInCooldown("e2"))
        assertEquals(listOf("e1", "e2"), manager.orderedCandidates(endpoints).map { it.id })
    }
}
