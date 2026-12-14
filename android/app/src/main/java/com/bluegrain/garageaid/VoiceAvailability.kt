package com.bluegrain.garageaid

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** An outage changes the next input path, never the preference or an accepted turn. */
internal class VoiceAvailability(private val timeoutMs: Long = 2500) {
    private var retryAt = Long.MIN_VALUE
    fun canProbe(now: Long): Boolean = now >= retryAt
    suspend fun check(preferred: Boolean, now: Long, probe: suspend () -> Boolean): Boolean {
        if (!preferred || !canProbe(now)) return false
        return try { withTimeoutOrNull(timeoutMs) { probe() } == true }
        catch (_: Exception) { currentCoroutineContext().ensureActive(); false }
    }
    fun failed(now: Long) { retryAt = now + 30_000 }
}
