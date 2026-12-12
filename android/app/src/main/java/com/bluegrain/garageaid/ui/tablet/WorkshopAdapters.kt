package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

/** Workshop selection restores settings without starting a permission request or vehicle operation. */
@AvailableIn(UiAvailability.WORKSHOP_ONLY)
@Composable internal fun WorkshopAdapters(prefs: GarageAidPreferences, dismiss: () -> Unit, open: () -> Unit) {
    var adding by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    var name by rememberSaveable(prefs.accountKey) { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val recording by ObdMonitoringService.active.collectAsState()
    val starting by ObdMonitoringService.starting.collectAsState()
    val operation = recording ?: starting
    val busy = operation != null
    if (!UiAvailability.WORKSHOP_ONLY.allows(prefs.appView)) return
    val registryPath = "/diagnostics/adapter/registered"
    UiLocation(registryPath, UiCatalog.ADAPTERS, "Register, select and configure Workshop adapters.")
    val context = LocalContext.current
    fun select(action: () -> Unit) {
        runCatching { action(); open() }.onFailure { error = it.message ?: "Could not open this adapter. Try again." }
    }
    fun cancelRegistration() { adding = false; error = "" }
    androidx.activity.compose.BackHandler(adding, ::cancelRegistration)
    WorkspaceUpHandler(if (adding) ::cancelRegistration else null)
    if (adding) {
        UiLocation("$registryPath/register", "Register adapter", "Name a workshop adapter, then configure its connection.")
        DongleScaffold("Register adapter", ::cancelRegistration, contentTopPadding = 24.dp, footer = {
            DongleAction("Register adapter", name.isNotBlank() && !busy, icon = R.drawable.ui_check) {
                select { prefs.registerWorkshopAdapter(name) }
            }
        }) {
            Text("Use a name that identifies the adapter in your workshop.")
            OutlinedTextField(name, { name = it.take(80); error = "" }, label = { Text("Adapter name") },
                supportingText = { Text("For example, Lift 2 Bluetooth") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            if (busy) DongleNote("Stop the active vehicle recording before registering an adapter.")
            if (error.isNotBlank()) DongleNote(error, error = true)
        }
    } else DongleScaffold(UiCatalog.ADAPTERS, dismiss, contentTopPadding = 24.dp, footer = {
        DongleAction("Register adapter", !busy, icon = R.drawable.ui_plus) {
            adding = true; name = ""; error = ""
        }
    }) {
        val loaded = runCatching { prefs.workshopAdapters }
        val selected = loaded.getOrNull()?.firstOrNull { it.id == prefs.selectedWorkshopAdapter }
        val others = loaded.getOrDefault(emptyList()).filterNot { it.id == selected?.id }
        if (loaded.isFailure) DongleNote("Adapter registrations could not be opened. Reopen Adapters to retry.", error = true)
        if (loaded.getOrNull()?.isEmpty() == true) Text("Register an adapter to use it again in Workshop.")
        if (error.isNotBlank()) DongleNote(error, error = true)
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (selected != null) {
                AdapterIdentity(selected.name, selected.settings.connectionSummary(), selected.settings.transport,
                    modifier = Modifier
                        .uiNavigates().uiHelp("Open the adapter in use: ${selected.name}", "active-adapter", name = selected.name)
                        .selectable(selected = true, enabled = !busy, role = Role.RadioButton, onClick = open)
                        .semantics { stateDescription = "In use" }, inUse = true)
            }
            if (others.isNotEmpty()) {
                SectionTitle(if (selected != null) "Other adapters" else "Registered adapters")
                others.forEach { adapter ->
                    SettingRowContent(adapterTransportIcon(adapter.settings.transport), adapter.name, adapter.settings.connectionSummary(),
                        Modifier.uiNavigates().uiHelp("Select and open ${adapter.name}", adapter.id, name = adapter.name)
                            .selectable(selected = false, enabled = !busy, role = Role.RadioButton) {
                                select { prefs.selectWorkshopAdapter(adapter.id) }
                            }) {
                        GarageAidIcon(R.drawable.ui_arrow, modifier = Modifier.size(18.dp))
                    }
                    HorizontalDivider()
                }
            }
        }
        if (operation != null) {
            Text("Stop the active vehicle recording before switching or registering an adapter.")
            TaskAction({ ObdMonitoringService.stop(context, operation) },
                label = "Stop vehicle recording", primary = false)
        }
    }
}

internal fun adapterTransportIcon(transport: String): Int = when (transport) {
    "classic", "ble" -> R.drawable.ui_bluetooth
    "tcp" -> R.drawable.ui_wifi
    "usb" -> R.drawable.ui_devices
    else -> R.drawable.ui_obd
}

internal fun DongleDraft.connectionIdentity(): String = when (transport) {
    "tcp" -> if (host.isNotBlank()) "$host:$port" else ""
    "usb" -> if (adapter.isNotBlank()) "$adapter · $baud baud" else ""
    else -> address
}

private fun DongleDraft.connectionSummary(): String {
    val identity = connectionIdentity()
    return if (identity.isBlank()) "Choose connection type" else "${DongleTransport.from(transport).title} · $identity"
}

@Composable internal fun AdapterIdentity(
    name: String, detail: String, transport: String, modifier: Modifier = Modifier, inUse: Boolean = false
) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.padding(16.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            GarageAidIcon(adapterTransportIcon(transport))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (inUse) RegisteredAdapterBadge()
                Text(name, style = MaterialTheme.typography.titleMedium)
                if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall)
            }
            if (inUse) GarageAidIcon(R.drawable.ui_arrow, modifier = Modifier.size(18.dp))
        }
    }
}

@AvailableIn(UiAvailability.WORKSHOP_ONLY)
@Composable private fun RegisteredAdapterBadge() {
    Text("In use", style = MaterialTheme.typography.labelMedium)
}
