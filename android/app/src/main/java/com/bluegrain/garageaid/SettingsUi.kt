package com.bluegrain.garageaid

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

internal data class PreferenceItem(val key: String, val icon: Int, val title: String, val summary: String, val keywords: String = "")
internal fun preferenceGroups(prefs: GarageAidPreferences) = listOf(
    "Your workspace" to listOf(
        PreferenceItem("app-view", R.drawable.ui_settings, "App view", prefs.appView?.label ?: "Choose a view", "personal workshop clients jobs"),
        PreferenceItem("appearance", R.drawable.ui_settings, "Appearance", when(prefs.appearance) { "dark" -> "Dark"; "light" -> "Light"; else -> "Use device theme" }, "theme light dark text")
    ),
    "Voice & capture" to listOf(
        PreferenceItem("voice-settings", R.drawable.ui_mic, "Voice & helper", "${prefs.helperName} · ${if(prefs.voiceProvider == VoiceProvider.GEMINI_LIVE) "Automatic AI with local fallback" else "Local commands"}", "gemini vosk name sound speech"),
        PreferenceItem("devices", R.drawable.ui_photo, "Camera", "One default for photos and video", "rear front usb source recover"),
        PreferenceItem("limits", R.drawable.ui_video, "Recording limits", "${prefs.recordingSeconds} seconds · ${prefs.recordingMiB} MB", "duration file size video")
    ),
    "Devices & access" to listOf(
        PreferenceItem("obd", R.drawable.ui_obd, "OBD adapter", "Connect Bluetooth, Wi-Fi or USB", "dongle pairing"),
        PreferenceItem("permissions", R.drawable.ui_devices, "Permissions", "Microphone, camera and device access", "allow deny android"),
        PreferenceItem("connections", R.drawable.ui_devices, "Connection status", "Server, AI and device checks", "network offline internet")
    ),
    "Storage & app" to listOf(
        PreferenceItem("storage", R.drawable.ui_media, "Storage & saved work", "Recording space and saved media", "files downloads library"),
        PreferenceItem("advanced", R.drawable.ui_settings, "Advanced", "Speech recognition and server access", "transcription provider token https"),
        PreferenceItem("settings-help", R.drawable.ui_chat, "Help & about", "Setup guide, recovery and app information", "version help guide")
    )
)

@Composable internal fun SettingsOverview(prefs: GarageAidPreferences, revision: Int, cameraLabel: String, onSetting: (String) -> Unit) {
    @Suppress("UNUSED_VARIABLE") val refresh = revision
    var query by rememberSaveable { mutableStateOf("") }
    val state by GarageAidRuntime.state.collectAsState()
    val groups = preferenceGroups(prefs).map { (title, items) -> title to items.filter { "${it.title} ${it.summary} ${it.keywords}".contains(query.trim(), true) } }.filter { it.second.isNotEmpty() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp)) {
        Text("Set up GarageAid for the way you work.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(query, { query = it }, label = { Text("Search settings") }, singleLine = true, modifier = Modifier.fillMaxWidth(), trailingIcon = { if(query.isNotEmpty()) TextButton({query = ""}) { Text("Clear") } })
        Spacer(Modifier.height(20.dp))
        Surface(onClick = { onSetting("voice-settings") }, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                GarageAidIcon(R.drawable.ui_mic)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if(state.voiceFallback) "Working with local commands" else if(prefs.voiceProvider == VoiceProvider.GEMINI_LIVE) "Automatic voice assistance" else "Local commands ready", style = MaterialTheme.typography.titleSmall)
                    Text(if(state.voiceFallback) "AI unavailable. Your work stays saved." else if(prefs.voiceProvider == VoiceProvider.GEMINI_LIVE) "Gemini with automatic Vosk fallback" else "Voice controls run on this phone", style = MaterialTheme.typography.bodySmall)
                }
                GarageAidIcon(R.drawable.ui_arrow)
            }
        }
        groups.forEach { (title, items) ->
            Spacer(Modifier.height(28.dp)); PreferenceSection(title)
            items.forEach { item -> SettingRow(item.icon, item.title, if(item.key == "devices") "$cameraLabel · Photos and video" else item.summary, { onSetting(item.key) }) }
        }
        if(groups.isEmpty()) {
            EmptyState("No settings found", "Try camera, voice or permissions.")
            TextButton({ query = "" }) { Text("Clear search") }
        }
        Spacer(Modifier.height(28.dp))
        Text("You can change these settings any time. Saved work stays with you.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
    }
    }
}

@Composable internal fun PreferenceSection(title: String) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp))
}

/** The same task surface as other workspaces, with ordinary scrollable content and inline actions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun PreferenceEditor(
    title: String, onBack: () -> Unit, confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit = {}, text: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        PageBar(title, onBack)
        Column(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth().align(Alignment.CenterHorizontally).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            text()
            HorizontalDivider(Modifier.padding(top = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { confirmButton(); dismissButton() }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable internal fun PreferenceChoice(title: String, detail: String, selected: Boolean, enabled: Boolean = true, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).selectable(selected, enabled, Role.RadioButton, choose).padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if(selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable internal fun SettingsWorkspacePage(prefs: GarageAidPreferences, onBack: () -> Unit, onSaved: () -> Unit) {
    var chosen by rememberSaveable { mutableStateOf(prefs.appView?.name ?: AppView.PERSONAL.name) }
    PreferenceEditor("App view", onBack, { Button({ prefs.appView = AppView.valueOf(chosen); onSaved() }) { Text("Save changes") } }, { TextButton(onBack) { Text("Cancel") } }) {
        Text("Choose the tools you see first. Both views keep your cars, saved work and conversations.")
        AppView.entries.forEach { view -> PreferenceChoice(view.label, if(view == AppView.PERSONAL) "Your cars, diagnostics and maintenance history." else "Clients, linked cars, jobs and a detailed worklog.", chosen == view.name) { chosen = view.name } }
        Text("Your app view and AI access are separate. Switching views does not move or delete data.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable internal fun SettingsAppearancePage(prefs: GarageAidPreferences, onBack: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    var chosen by rememberSaveable { mutableStateOf(prefs.appearance) }
    PreferenceEditor("Appearance", onBack, { Button({ prefs.appearance = chosen; onSaved() }) { Text("Save changes") } }, { TextButton(onBack) { Text("Cancel") } }) {
        Text("Keep controls easy to read, in the workshop or on the road.")
        PreferenceSection("Theme")
        listOf("system" to "Use device theme", "light" to "Light", "dark" to "Dark").forEach { (key, title) ->
            PreferenceChoice(title, when(key) { "light" -> "Bright surfaces with dark text."; "dark" -> "Dark surfaces with light text."; else -> "Follow your phone’s light or dark appearance." }, chosen == key) { chosen = key }
        }
        PreferenceSection("Text size")
        Text("GarageAid follows Android’s font size and display size, including accessibility settings.")
        OutlinedButton({ openRecoverySettings(context, Settings.ACTION_DISPLAY_SETTINGS) }) { Text("Text size in Android settings") }
    }
}

@Composable internal fun SettingsPermissionsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val revision = readinessRevision()
    var result by rememberSaveable { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants -> result = if(grants.values.all { it }) "Access allowed. Return to your task when ready." else "Access was not granted. Touch controls and saved work remain available. You can review access in Android settings." }
    val items = buildList {
        add(Triple("Microphone", "For wake detection, voice questions and narrated video.", listOf(Manifest.permission.RECORD_AUDIO)))
        add(Triple("Camera", "For photos, video and VIN scanning.", listOf(Manifest.permission.CAMERA)))
        add(Triple("Nearby devices", "For discovery and access to supported Bluetooth adapters.", ObdBluetoothPolicy.permissions(Build.VERSION.SDK_INT, true).toList()))
        if(Build.VERSION.SDK_INT >= 33) add(Triple("Notifications", "For ongoing activity and recording status.", listOf(Manifest.permission.POST_NOTIFICATIONS)))
    }
    WorkspacePage("Permissions", onBack) {
        Text("Access is requested when a task needs it. You can continue with touch controls when voice access is declined.")
        items.forEach { (title, detail, permissions) ->
            val allowed = remember(revision, result) { permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED } }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(if(allowed) "Allowed" else "Not allowed", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                OutlinedButton({ if(allowed) openRecoverySettings(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS) else launcher.launch(permissions.toTypedArray()) }) { Text(if(allowed) "Manage in Android settings" else "Allow $title") }
            }
            HorizontalDivider()
        }
        if(result.isNotBlank()) Text(result)
        Text("If Android no longer shows a permission prompt, review this app’s permissions directly. Returning preserves your progress.", style = MaterialTheme.typography.bodySmall)
        TextButton({ openRecoverySettings(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) { Text("Open Android app permissions") }
    }
}

@Composable internal fun SettingsLinksPage(page: String, prefs: GarageAidPreferences, onBack: () -> Unit, open: (String) -> Unit) {
    WorkspacePage(when(page) { "voice-settings" -> "Voice & helper"; "advanced" -> "Advanced"; else -> "Help & about" }, onBack) {
        when(page) {
            "voice-settings" -> {
                Text("Choose how your helper speaks and see what works when you are offline.")
                SettingRow(R.drawable.ui_mic, "Helper name", "${prefs.helperName} · “${prefs.helperName}, wake up”", { open("helper-name") })
                SettingRow(R.drawable.ui_chat, "Voice assistance", if(prefs.voiceProvider == VoiceProvider.GEMINI_LIVE) "Automatic · Gemini with local fallback" else "Local commands only", { open("tts") })
                Text("Gemini is preferred automatically. When unavailable, Vosk keeps local commands useful; it cannot answer AI questions offline. Accepted work is never replayed.", style = MaterialTheme.typography.bodySmall)
                PreferenceSection("Troubleshooting")
                SettingRow(R.drawable.ui_mic, "Check voice", "Microphone, speech volume and local fallback", { open("voice-check") })
                SettingRow(R.drawable.ui_settings, "Speech recognition", prefs.transcriptionEngine.label, { open("recognition") })
                TextButton({ open("local-voice") }) { Text("Enable local voice commands") }
            }
            "advanced" -> {
                Text("Additional controls for speech and managed installations. Most people can leave these as they are.")
                PreferenceSection("Speech")
                SettingRow(R.drawable.ui_mic, "Speech recognition", prefs.transcriptionEngine.label, { open("recognition") })
                PreferenceSection("Deployment")
                SettingRow(R.drawable.ui_settings, "Server access", "Preconfigured app connection", { open("server") })
                Text("Normal installs are ready without entering an address or AI key. Provider keys stay on the backend.", style = MaterialTheme.typography.bodySmall)
            }
            else -> {
                Text("A little guidance, whenever you need it.")
                SettingRow(R.drawable.ui_mic, "Check voice", "Recover microphone access and local commands", { open("voice-check") })
                SettingRow(R.drawable.ui_photo, "Recover camera", "Check access and available sources", { open("camera-recovery") })
                SettingRow(R.drawable.ui_chat, "Revisit setup guide", "Illustrated explanations and local controls", { open("voice-config") })
                PreferenceSection("About GarageAid")
                Text("GarageAid ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                Text("Android 11 and later. Your saved work remains available without AI.")
            }
        }
    }
}

@Composable internal fun SettingsAdaptivePane(prefs: GarageAidPreferences, page: String, editor: String?, open: (String) -> Unit, overview: () -> Unit, content: @Composable () -> Unit) {
    val settingsPage = editor != null || page in setOf("app-view", "appearance", "permissions", "voice-settings", "advanced", "settings-help", "devices", "connections", "storage", "voice-check", "camera-recovery", "obd-connection")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if(maxWidth >= 840.dp && settingsPage) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(216.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    TextButton(overview, modifier = Modifier.heightIn(min = 48.dp)) { Text("All settings") }
                    preferenceGroups(prefs).forEach { (title, items) ->
                        Spacer(Modifier.height(20.dp)); PreferenceSection(title)
                        items.forEach { item ->
                            val selected = item.key == (editor ?: page) || item.key == "obd" && page == "obd-connection"
                            Surface(onClick = { open(item.key) }, shape = MaterialTheme.shapes.medium, color = if(selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.heightIn(min = 48.dp).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    GarageAidIcon(item.icon, modifier = Modifier.size(20.dp)); Text(item.title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
                VerticalDivider()
                Box(Modifier.weight(1f)) { content() }
            }
        } else content()
    }
}
