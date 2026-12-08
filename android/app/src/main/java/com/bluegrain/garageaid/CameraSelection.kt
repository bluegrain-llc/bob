package com.bluegrain.garageaid

/** Explicit choices win until first use; used cameras expire exactly two minutes later. */
internal object CameraSelection {
    const val RETAIN_MS = 120_000L
    fun resolve(configured: String, active: String, lastUse: Long, pending: Boolean, now: Long): String =
        if (active.isNotBlank() && (pending || lastUse > 0 && now >= lastUse && now - lastUse < RETAIN_MS)) active else configured
}
