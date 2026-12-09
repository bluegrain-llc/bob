package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ConversationConcurrencyTest {
    @Test fun cancelledFinalizationSavesMediaWithoutCompletingTheNewTurn() = runBlocking {
        withTimeout(5000) {
            val saving = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            var saved = false; var state = "finalizing"
            val old = launch(start = CoroutineStart.UNDISPATCHED) {
                finishRecordingSafely({ saving.complete(Unit); release.await(); saved = true }) { state = "idle" }
            }
            try {
                saving.await(); old.cancel(); state = "thinking"
                release.complete(Unit); old.join()
                assertTrue(saved); assertEquals("thinking", state)
            } finally { release.complete(Unit); old.cancelAndJoin() }
        }
    }
    @Test fun latestExplanationWaitsForPreviousCleanupAndDoesNotLoseTheCancellationChain() = runBlocking {
        withTimeout(5000) {
            val playback = SpeechPlayback()
            val entered = CompletableDeferred<Unit>(); val cleaning = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>(); val latest = CompletableDeferred<Unit>()
            val calls = mutableListOf<String>()
            val first = launch(start = CoroutineStart.UNDISPATCHED) { playback.replace {
                try { calls.add("first"); entered.complete(Unit); awaitCancellation() }
                finally { withContext(NonCancellable) { cleaning.complete(Unit); release.await(); calls.add("cleaned") } }
            } }
            var second: Job? = null; var third: Job? = null
            try {
                entered.await()
                second = launch(start = CoroutineStart.UNDISPATCHED) { playback.replace { calls.add("second") } }
                cleaning.await()
                third = launch(start = CoroutineStart.UNDISPATCHED) { playback.replace { calls.add("third"); latest.complete(Unit) } }
                yield(); assertFalse(latest.isCompleted)
                release.complete(Unit); latest.await()
                listOfNotNull(first, second, third).joinAll()
                assertEquals(listOf("first", "cleaned", "third"), calls)
            } finally {
                release.complete(Unit); playback.cancel()
                listOfNotNull(first, second, third).forEach { it.cancelAndJoin() }
            }
        }
    }
    @Test fun lateHistoryCannotRecreateDeletedOrDeselectedDialogs() = runBlocking {
        withTimeout(5000) {
            val reply = CompletableDeferred<org.json.JSONArray>()
            val rows = mutableListOf<String>()
            var selected = true; var exists = true
            val loading = launch(start = CoroutineStart.UNDISPATCHED) {
                mergeDialogHistory({ reply.await() }, { selected && exists }) { rows.add(it.getString("text")) }
            }
            try {
                selected = false; exists = false
                reply.complete(org.json.JSONArray("[{\"text\":\"deleted content\"}]")); loading.join()
                assertTrue(rows.isEmpty())
                selected = true
                mergeDialogHistory({ org.json.JSONArray("[{\"text\":\"deleted content\"}]") }, { selected && exists }) { rows.add(it.getString("text")) }
                assertTrue(rows.isEmpty())
                exists = true
                mergeDialogHistory({ org.json.JSONArray("[{\"text\":\"current content\"}]") }, { selected && exists }) { rows.add(it.getString("text")) }
                assertEquals(listOf("current content"), rows)
            } finally { reply.complete(org.json.JSONArray()); loading.cancelAndJoin() }
        }
    }
    @Test fun pendingSpeechDeliveredAfterSelectionIsRejectedEvenWhileStillAwake() = runBlocking {
        val engine = VoiceEngine(object : android.content.ContextWrapper(null) {}, this, {}, {}, {})
        try {
            engine.setAwake(true)
            val delivered = VoiceClip(byteArrayOf(), Result.success("finish this dialog"), generation = 1)
            assertTrue(engine.accepts(delivered))
            engine.invalidatePending()
            assertFalse(engine.accepts(delivered))
            assertTrue(engine.accepts(delivered.copy(generation = 2)))
        } finally { engine.close() }
    }
    @Test fun normalFinalizationPublishesCompletion() = runBlocking {
        var state = "finalizing"
        finishRecordingSafely({ state = "saved" }) { assertEquals("saved", state); state = "idle" }
        assertEquals("idle", state)
    }
}
