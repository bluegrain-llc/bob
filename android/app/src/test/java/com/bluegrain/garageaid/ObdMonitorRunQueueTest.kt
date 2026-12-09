package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ObdMonitorRunQueueTest {
    @Test fun replacementWaitsUntilCancelledWorkFinishesItsCleanup() = runBlocking {
        withTimeout(3000) {
            val queue=ObdMonitorRunQueue<String>()
            val started=CompletableDeferred<Unit>()
            val cleaning=CompletableDeferred<Unit>()
            val finishCleanup=CompletableDeferred<Unit>()
            val old=launch {
                try { started.complete(Unit); awaitCancellation() }
                finally { withContext(NonCancellable) { cleaning.complete(Unit); finishCleanup.await() } }
            }
            try {
                queue.install(old); started.await(); old.cancel(); cleaning.await()
                assertFalse(old.isActive); assertFalse(old.isCompleted)
                assertTrue(queue.defer("replacement"))
                assertSame(old,queue.work)
                try { queue.complete(old); fail("Unfinished cleanup cannot release ownership") }
                catch(_: IllegalStateException) { }
                finishCleanup.complete(Unit); old.join()
                assertEquals("replacement",queue.complete(old))
                val replacement=Job()
                queue.install(replacement)
                try { queue.complete(old); fail("Old cleanup cannot release the replacement") }
                catch(_: IllegalStateException) { }
                assertSame(replacement,queue.work)
                replacement.complete(); assertNull(queue.complete(replacement))
            } finally { finishCleanup.complete(Unit); old.cancelAndJoin() }
        }
    }
}
