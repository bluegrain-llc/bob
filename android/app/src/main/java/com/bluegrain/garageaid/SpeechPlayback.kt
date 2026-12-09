package com.bluegrain.garageaid

import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** New explanations cancel the previous speaker and wait for its audio cleanup. */
internal class SpeechPlayback {
    private val lock = Any()
    private var current: Job? = null
    suspend fun replace(play: suspend () -> Unit): Unit = coroutineScope {
        val owner = currentCoroutineContext()[Job]!!
        val previous = synchronized(lock) {
            current.also { current = owner; it?.cancel() }
        }
        try {
            // Retain the cleanup chain even if this waiting request is superseded too.
            withContext(NonCancellable) { previous?.join() }
            currentCoroutineContext().ensureActive()
            play()
        } finally { synchronized(lock) { if (current === owner) current = null } }
    }
    fun cancel() = synchronized(lock) { current?.cancel(); Unit }
}
