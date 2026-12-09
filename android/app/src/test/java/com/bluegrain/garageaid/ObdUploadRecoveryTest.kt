package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObdUploadRecoveryTest {
    @Test fun cancellationAfterSavingIntentStillPublishesStatusForRecovery() = runBlocking {
        withTimeout(2000) {
            val written=CompletableDeferred<Unit>()
            val durable=java.util.concurrent.atomic.AtomicReference<JSONObject?>()
            val displayed=java.util.concurrent.atomic.AtomicReference<JSONObject?>()
            val job=launch(Dispatchers.Default) {
                try {
                    withContext(Dispatchers.IO) {
                        durable.set(JSONObject().put("id","original-id").put("status","unknown"))
                        written.complete(Unit)
                        awaitCancellation()
                    }
                } finally { reconcileObdUploadState({ durable.get() }, { displayed.set(it) }) }
            }
            try { written.await(); job.cancelAndJoin() } finally { job.cancel() }
            assertEquals("original-id",displayed.get()!!.getString("id"))
            assertEquals("unknown",displayed.get()!!.getString("status"))
        }
    }
}
