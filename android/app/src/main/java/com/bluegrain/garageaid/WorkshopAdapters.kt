package com.bluegrain.garageaid

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Workshop registrations share the ordinary connection flow; selecting starts no hardware action. */
@Composable internal fun WorkshopAdapters(prefs: GarageAidPreferences, dismiss: () -> Unit, open: () -> Unit) {
    var adding by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    var name by rememberSaveable(prefs.accountKey) { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val recording by ObdMonitoringService.active.collectAsState()
    val starting by ObdMonitoringService.starting.collectAsState()
    val active = recording ?: starting
    fun select(action: () -> Unit) {
        runCatching { action(); open() }.onFailure { error = it.message ?: "Could not open this adapter. Try again." }
    }
    androidx.activity.compose.BackHandler(adding) { adding = false }
    WorkspaceUpHandler(if (adding) ({ adding = false }) else null)
    if (adding) {
        UiLocation("${UiFilesystem.basePath()}/register", "Name a workshop adapter, then configure its connection. No hardware operation starts.")
        PreferenceEditor("Register adapter", { adding = false }, {
            TaskAction({ select { prefs.registerWorkshopAdapter(name) } }, label = "Register adapter", icon = R.drawable.ui_check, primary = true,
                enabled = name.trim().isNotEmpty() && active == null)
        }) {
            OutlinedTextField(name, { name = it.take(80) }, label = { Text("Adapter name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (active != null) Text("Stop the active vehicle recording before adding an adapter.")
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        }
    } else WorkspacePage("Adapters", dismiss) {
        TaskAction({ adding = true; name = ""; error = "" }, label = "Register adapter", icon = R.drawable.ui_plus, primary = true, enabled = active == null)
        if (active != null) Text("Stop the active vehicle recording before switching adapters.")
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        val loaded = runCatching { prefs.workshopAdapters }
        if (loaded.isFailure) Text("Adapter registrations could not be opened. Reopen Adapters to retry.", color = MaterialTheme.colorScheme.error)
        val registrations = loaded.getOrDefault(emptyList())
        if (loaded.isSuccess && registrations.isEmpty()) Text("No adapters registered.")
        registrations.forEach { adapter ->
            val d = adapter.settings
            DeviceChoice(adapter.name, listOf(DongleTransport.from(d.transport).title, when (d.transport) {
                "tcp" -> if (d.host.isBlank()) "" else "${d.host}:${d.port}"
                "usb" -> if (d.adapter.isBlank()) "" else "${d.adapter} · ${d.baud} baud"
                else -> d.address
            }).filter(String::isNotBlank).joinToString(" · "), adapter.id == prefs.selectedWorkshopAdapter,
                enabled = active == null) { select { prefs.selectWorkshopAdapter(adapter.id) } }
        }
    }
}
