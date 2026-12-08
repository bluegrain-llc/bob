package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class VoiceAvailabilityTest {
    @Test fun outageDoesNotReplayAndRecoveryNeedsANewCheck() = runBlocking {
        val availability = VoiceAvailability()
        var calls = 0
        assertTrue(availability.check(true, 100) { calls++; true })
        availability.failed(100)
        assertFalse(availability.check(true, 30_099) { calls++; true })
        assertEquals(1, calls)
        assertTrue(availability.check(true, 30_100) { calls++; true })
        assertEquals(2, calls)
        assertFalse(availability.check(false, 40_000) { fail("Explicit local choice must skip Gemini"); true })
    }
    @Test fun missingConfigurationUnsupportedServiceQuotaAndTimeoutUseLocalPath() = runBlocking {
        val availability = VoiceAvailability(timeoutMs = 20)
        assertFalse(availability.check(true, 0) { false })
        for (error in listOf("unsupported service", "quota", "network")) {
            assertFalse(availability.check(true, 0) { throw IOException(error) })
        }
        assertFalse(availability.check(true, 0) { delay(1000); true })
        assertFalse(availability.check(true, 0) { withTimeout(1) { delay(1000); true } })
        assertTrue(availability.check(true, 0) { true })
    }
    @Test fun externalCancellationStopsRouting() = runBlocking {
        val availability = VoiceAvailability()
        val result = async { availability.check(true, 0) { awaitCancellation() } }
        yield(); result.cancelAndJoin()
        assertTrue(result.isCancelled)
    }
}
