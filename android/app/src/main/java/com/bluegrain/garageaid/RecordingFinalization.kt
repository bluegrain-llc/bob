package com.bluegrain.garageaid

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Finish saving accepted media, but let cancellation prevent stale UI completion. */
internal suspend fun finishRecordingSafely(save: suspend () -> Unit, completed: () -> Unit) {
    withContext(NonCancellable) { save() }
    currentCoroutineContext().ensureActive()
    completed()
}
