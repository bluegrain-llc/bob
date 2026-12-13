package com.bluegrain.garageaid

/** Page addresses, not a second copy of the widgets. Widgets come from native semantics. */
internal data class UiPage(val path: String, val name: String, val description: String,
    val route: String = "", val setting: String = "", val availability: UiAvailability = UiAvailability.EVERY_VIEW, val phoneOnly: Boolean = false)

internal object UiCatalog {
    const val HOME = "GarageAid"
    const val METRICS = "Metrics"
    const val ADAPTER = "Adapter"
    const val ADAPTERS = "Adapters"
    const val VOICE_ASSISTANCE = "Voice assistance"
    const val CONNECTION_STATUS = "Connection status"

    val pages = listOf(
        UiPage("/chat", "Chat", "Read the current chat, ask a question, or open the Garage.", "chat"),
        UiPage("/home", HOME, "Garage. Resume work and open cars, diagnostics, capture and saved work.", "home"),
        UiPage("/cars", "Cars", "Choose a car, add or edit its profile, review VIN, files and knowledge.", "vehicles"),
        UiPage("/diagnostics", "Diagnostics", "Read, monitor and review vehicle evidence. Opening starts no vehicle read.", "diagnostics"),
        UiPage("/diagnostics/metrics", METRICS, "Select measurements, inspect live graphs and retained history, and manage recording.", "metrics"),
        UiPage("/diagnostics/saved-readings", "Saved readings", "Inspect retained signals, faults, freeze frames and readiness without a fresh read.", "saved-scans"),
        UiPage("/diagnostics/adapter", ADAPTER, "Adapter connection settings and vehicle test. Pairing, connection tests and reads stay separate.", "obd-connection"),
        UiPage("/diagnostics/adapter/registered", ADAPTERS, "Register, select and configure Workshop adapters.", "adapters", availability = UiAvailability.WORKSHOP_ONLY),
        UiPage("/diagnostics/adapter/bluetooth", "Bluetooth connection", "Review and control the phone's connection to an OBD adapter.", "obd-bluetooth", phoneOnly = true),
        UiPage("/capture", "Capture media", "Open a local photo or video viewfinder with one shared camera. Capture and recording require explicit touch; files stay on this phone.", "capture"),
        UiPage("/library", "Library", "Open files and conversations.", "library"),
        UiPage("/library/conversations", "Conversations", "Find and open saved conversations without sending a question.", "sessions"),
        UiPage("/library/conversation", "Conversation", "Read the selected conversation and continue by voice or text.", "dialog"),
        UiPage("/clients", "Clients", "Contact information, linked cars and work history.", "clients", availability = UiAvailability.WORKSHOP_ONLY),
        UiPage("/worklog", "Worklog", "Create jobs and record work, parts and time.", "worklog", availability = UiAvailability.WORKSHOP_ONLY),
        UiPage("/devices", "Camera", "Choose one shared default camera for photos and video and inspect access.", "devices"),
        UiPage("/settings", "Settings", "App view, helper, speech, shared camera, recording, recovery and connection status.", "configuration"),
        UiPage("/settings/app-view", "App view", "Switch Personal or Workshop while keeping records and unfinished drafts.", "app-view"),
        UiPage("/settings/appearance", "Appearance", "Follow the device theme or choose light or dark; open Android text size settings.", "appearance"),
        UiPage("/settings/appearance/activity-status", "Activity status bar", "Set how long stopped activities stay visible on this phone.", "settings-activities", phoneOnly = true),
        UiPage("/settings/permissions", "Permissions", "Inspect microphone, camera and device access. Permission requests require local consent.", "permissions"),
        UiPage("/settings/voice-helper", "Voice & helper", "Review helper name, automatic voice assistance and local recovery.", "voice-settings"),
        UiPage("/settings/advanced", "Advanced", "Configure recognition for local voice input.", "advanced"),
        UiPage("/settings/help", "Help", "Open recovery or explicitly enter the separate onboarding guide.", "settings-help"),
        UiPage("/settings/about", "About GarageAid", "Read the app version and Android compatibility.", "about"),
        UiPage("/settings/playback", "Local playback", "Configure Android speech voice and local answer speed.", setting = "playback"),
        UiPage("/settings/helper-name", "Helper name", "Change the name used in the wake phrase.", setting = "helper-name"),
        UiPage("/settings/speech-recognition", "Speech recognition", "Configure recognition for local voice input.", setting = "recognition"),
        UiPage("/settings/voice", VOICE_ASSISTANCE, "Review automatic Gemini voice and local fallback. Local playback is separate.", setting = "tts"),
        UiPage("/settings/check-voice", "Check voice", "Inspect microphone permission, audio input, speech volume and local fallback.", "voice-check"),
        UiPage("/settings/video-limits", "Recording limits", "Set the maximum recording duration and file size, and review estimated working space.", setting = "limits"),
        UiPage("/settings/recover-camera", "Recover camera", "Recover camera access and inspect supported sources without selecting a different default.", "camera-recovery"),
        UiPage("/settings/app-storage", "App storage", "Review app usage, phone free space, saved media, offline downloads, and cache.", "storage"),
        UiPage("/settings/app-storage/downloads", "Offline downloads", "Review downloaded car knowledge for this account.", "storage-downloads"),
        UiPage("/settings/app-storage/cache", "Cache", "Review temporary files. Clearing cache requires local confirmation.", "storage-cache"),
        UiPage("/settings/connections", CONNECTION_STATUS, "Review network and AI service availability.", "connections"),
        UiPage("/shared", "Shared controls", "Definitions of native controls reused across pages. Open the relevant ordinary page to resolve a widget."),
        UiPage("/setup", "Setup guide", "Illustrated, resumable first-run guide. Local permission and setup consent remain required."),
    )
    fun available(view: AppView?, phone: Boolean = false) = pages.filter { it.availability.allows(view) && (phone || !it.phoneOnly) }
    fun forRoute(route: String, setting: String? = null): UiPage? = if (setting != null)
        pages.firstOrNull { it.setting == setting && it.setting.isNotEmpty() }
        else pages.firstOrNull { it.route == (if (route == "activity-metrics") "metrics" else route) && it.route.isNotEmpty() }
    fun navigationNames(page: UiPage): List<String> = listOf(page.name) + when (page.path) {
        "/home" -> listOf("Home", "Garage")
        "/cars" -> listOf("Vehicles", "Car list")
        "/settings" -> listOf("Configuration")
        "/devices" -> listOf("Camera settings")
        "/library/conversation" -> listOf("Current conversation")
        else -> emptyList()
    }

    fun validPath(path: String) = path.startsWith('/') && path.length <= 512 &&
        !path.contains("//") && path.split('/').none { it == "." || it == ".." } &&
        path.none { it.isISOControl() || it == '\\' }
    fun matches(name: String, description: String, query: String, by: String): Boolean {
        val text = when (by) { "name" -> name; "description" -> description; else -> "$name $description" }
        return query.trim().split(Regex("\\s+")).all { text.contains(it, ignoreCase = true) }
    }
}
