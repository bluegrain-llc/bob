package com.bluegrain.garageaid

import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MediaShutdownTest {
    @Test(timeout = 5000) fun stopWaitsForPreviousCleanupAndSavesEvenWhenItsCallerIsCancelled() = runBlocking {
        val released = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val previous = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() }
            finally { withContext(NonCancellable) { entered.complete(Unit); released.await(); events += "previous released" } }
        }
        previous.cancel()
        val stopping = launch(start = CoroutineStart.UNDISPATCHED) {
            finishBeforeStopping(previous, { events += "saved" }) { events += "stopped" }
        }
        try {
            withTimeout(1000) { entered.await() }
            assertTrue(events.isEmpty())
            stopping.cancel()
            released.complete(Unit)
            withTimeout(1000) { stopping.join() }
            assertEquals(listOf("previous released", "saved", "stopped"), events)
        } finally { released.complete(Unit); previous.cancelAndJoin(); stopping.cancelAndJoin() }
    }

    @Test(timeout = 5000) fun failedSaveStillStopsExactlyOnceAndPreservesTheFailure() = runBlocking {
        var stopped = 0
        val error = IOException("disk full")
        val failure = runCatching { finishBeforeStopping(null, { throw error }) { stopped++ } }.exceptionOrNull()
        assertEquals(IOException::class.java, failure?.javaClass)
        assertEquals(error.message, failure?.message)
        assertEquals(1, stopped)
    }
}
