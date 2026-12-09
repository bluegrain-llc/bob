package com.bluegrain.garageaid

import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Explicit Stop waits for local persistence before service destruction releases the library. */
internal suspend fun finishBeforeStopping(previous: Job?, save: suspend () -> Unit, stop: () -> Unit) {
    withContext(NonCancellable) {
        try { previous?.join(); save() }
        finally { stop() }
    }
}
