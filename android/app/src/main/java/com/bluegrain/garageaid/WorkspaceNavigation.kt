package com.bluegrain.garageaid

/** The parent of each task reached through the shared toolbar. */
internal fun workspaceParent(page: String): String? = when (page) {
    "chat" -> null
    "home" -> "chat"
    "metrics", "saved-scans", "obd-connection" -> "diagnostics"
    "activity-metrics" -> "metrics"
    "obd-bluetooth" -> "obd-connection"
    "sessions" -> "library"
    "dialog" -> "sessions"
    "video-status" -> "capture"
    "settings-activities" -> "appearance"
    "voice-check", "helper-name", "tts", "playback" -> "voice-settings"
    "recognition" -> "advanced"
    "camera-recovery" -> "settings-help"
    "storage-downloads", "storage-cache" -> "storage"
    "app-view", "appearance", "permissions", "voice-settings", "advanced",
    "settings-help", "about", "devices", "connections", "storage", "limits" -> "configuration"
    else -> "home"
}
