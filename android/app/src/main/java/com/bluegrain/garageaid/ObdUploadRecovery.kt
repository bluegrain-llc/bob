package com.bluegrain.garageaid

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal suspend fun reconcileObdUploadState(read: () -> JSONObject?, publish: (JSONObject?) -> Unit) {
    withContext(NonCancellable) {
        val saved = withContext(Dispatchers.IO) { read() }
        publish(saved)
    }
}
