package com.bluegrain.garageaid

/** The parent of each task reached through the shared toolbar. */
internal fun workspaceParent(page: String, workshop: Boolean): String? = when (page) {
    "home" -> null
    "metrics", "saved-scans", "obd-connection" -> "diagnostics"
    "activity-metrics" -> "metrics"
    "obd-bluetooth" -> if (workshop) "adapters" else "obd-connection"
    "sessions" -> "library"
    "dialog" -> "sessions"
    "video-status" -> "capture"
    "settings-activities" -> "appearance"
    "voice-check", "helper-name", "tts", "playback" -> "voice-settings"
    "recognition", "server" -> "advanced"
    "camera-recovery" -> "settings-help"
    "storage-downloads", "storage-cache" -> "storage"
    "app-view", "appearance", "permissions", "voice-settings", "advanced",
    "settings-help", "about", "devices", "connections", "storage", "limits" -> "configuration"
    else -> "home"
}
