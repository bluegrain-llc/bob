package com.bluegrain.garageaid

/** Persist alternating first priority before either direction can consume the time budget. */
internal suspend fun syncObdDirections(
    uploadFirst: Boolean,
    checkpoint: (Boolean) -> Unit,
    download: suspend () -> Boolean,
    upload: suspend () -> Boolean,
): Boolean {
    checkpoint(!uploadFirst)
    val first = if (uploadFirst) upload() else download()
    val second = if (uploadFirst) download() else upload()
    return first && second
}

/** Rotate after each attempted session; its separate page cursor retains partial progress. */
internal suspend fun syncObdRound(
    ids: List<String>, nextId: String?, canContinue: () -> Boolean,
    checkpoint: (String) -> Unit,
    sync: suspend (String) -> Boolean,
): Boolean {
    if (ids.isEmpty()) return true
    val start = ids.indexOf(nextId).coerceAtLeast(0)
    for (offset in ids.indices) {
        if (!canContinue()) return false
        val index = (start + offset) % ids.size
        val complete = sync(ids[index])
        checkpoint(ids[(index + 1) % ids.size])
        if (!complete) return false
    }
    return true
}
