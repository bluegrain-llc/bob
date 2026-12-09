package com.bluegrain.garageaid

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** New explanations cancel the previous speaker and wait for its audio cleanup. */
internal class SpeechPlayback {
    private class Superseded : CancellationException("A newer explanation replaced this speech")
    private val lock = Any()
    private var current: Job? = null
    suspend fun replace(play: suspend () -> Unit) {
        try { coroutineScope {
            val owner = currentCoroutineContext()[Job]!!
            val previous = synchronized(lock) {
                current.also { current = owner; it?.cancel(Superseded()) }
            }
            try {
                // Retain the cleanup chain even if this waiting request is superseded too.
                withContext(NonCancellable) { previous?.join() }
                currentCoroutineContext().ensureActive()
                play()
            } finally { synchronized(lock) { if (current === owner) current = null } }
        } } catch (_: Superseded) {
            // Intentional replacement is successful; cancellation of the caller still propagates.
            currentCoroutineContext().ensureActive()
        }
    }
    fun cancel() = synchronized(lock) { current?.cancel(); Unit }
}
