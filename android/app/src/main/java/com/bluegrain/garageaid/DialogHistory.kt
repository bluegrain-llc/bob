package com.bluegrain.garageaid

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** A late server snapshot cannot recreate deleted or deselected dialog contents. */
internal suspend fun mergeDialogHistory(fetch: suspend () -> JSONArray, current: () -> Boolean, merge: (JSONObject) -> Unit) {
    val rows = fetch()
    currentCoroutineContext().ensureActive()
    if (!current()) return
    // Selection/deletion and these writes share the service Main dispatcher, with no suspension here.
    repeat(rows.length()) { merge(rows.getJSONObject(it)) }
}
