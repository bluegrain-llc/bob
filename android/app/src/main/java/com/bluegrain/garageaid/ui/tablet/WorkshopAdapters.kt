package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    var query by rememberSaveable(prefs.accountKey) { mutableStateOf("") }
    var filtering by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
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
        runCatching { action(); adding = false; open() }.onFailure { error = it.message ?: "Could not open this adapter. Try again." }
    }
    fun cancelRegistration() { adding = false; error = "" }
    androidx.activity.compose.BackHandler(adding, ::cancelRegistration)
    WorkspaceUpHandler(if (adding) ::cancelRegistration else null)
    if (adding) {
        UiLocation("$registryPath/register", "Register adapter", "Name a workshop adapter, then configure its connection.")
        Column(Modifier.fillMaxSize()) {
            PageBar("Register adapter", ::cancelRegistration)
            Column(Modifier.weight(1f).widthIn(max = RecordListWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
                .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Use a name that identifies the adapter in your workshop.")
                OutlinedTextField(name, { name = it.take(80); error = "" }, label = { Text("Adapter name") },
                    supportingText = { Text("For example, Lift 2 Bluetooth") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                if (busy) DongleNote("Stop the active vehicle recording before registering an adapter.")
                if (error.isNotBlank()) DongleNote(error, error = true)
            }
            EditorFooter {
                EditorAction(::cancelRegistration, label = "Cancel")
                EditorAction({ select { prefs.registerWorkshopAdapter(name) } }, label = "Register adapter",
                    text = "Register", enabled = name.isNotBlank() && !busy, style = EditorActionStyle.Primary)
            }
        }
    } else {
        if (filtering) RecordSearchDialog("Filter adapters", "Name, connection type or address", query, { filtering = false }) {
            query = it; filtering = false
        }
        Column(Modifier.fillMaxSize()) {
            PageBar(UiCatalog.ADAPTERS, dismiss)
            RecordListFilter("Filter adapters", query.isNotBlank()) { filtering = true }
            Column(Modifier.weight(1f).widthIn(max = RecordListWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
                .uiName("Scroll page").verticalScroll(rememberScrollState()).padding(RecordListPadding), verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
                val loaded = runCatching { prefs.workshopAdapters }
                val selectedId = prefs.selectedWorkshopAdapter
                if (loaded.isFailure) DongleNote("Adapter registrations could not be opened. Reopen Adapters to retry.", error = true)
                if (error.isNotBlank()) DongleNote(error, error = true)
                AddRecordCard("Register adapter", !busy && loaded.isSuccess) { adding = true; name = ""; error = "" }
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
                    val visible = loaded.getOrDefault(emptyList()).filter {
                        "${it.name} ${it.settings.connectionSummary()}".contains(query, ignoreCase = true)
                    }
                    if (visible.isEmpty() && query.isNotBlank()) Text("No adapters match this filter.")
                    visible.sortedByDescending { it.id == selectedId }.forEach { adapter ->
                        val active = adapter.id == selectedId
                        RecordCard(active, Modifier.uiNavigates().uiHelp("Open ${adapter.name}.",
                            if (active) "active-adapter" else adapter.id, name = adapter.name)
                            .selectable(selected = active, enabled = !busy, role = Role.RadioButton) {
                                if (active) open() else select { prefs.selectWorkshopAdapter(adapter.id) }
                            }.semantics { stateDescription = if (active) "In use" else "Not in use" }) {
                            RecordSummary(adapter.name, adapter.settings.connectionSummary(), if (active) "In use" else "",
                                icon = adapterTransportIcon(adapter.settings.transport))
                        }
                    }
                }
                if (operation != null) {
                    Text("Stop the active vehicle recording before switching or registering an adapter.")
                    TaskAction({ ObdMonitoringService.stop(context, operation) }, label = "Stop vehicle recording")
                }
            }
        }
    }
}

internal fun adapterTransportIcon(transport: String): Int = when (transport) {
    "classic", "ble" -> R.drawable.ui_bluetooth
    "tcp", "udp" -> R.drawable.ui_wifi
    "usb" -> R.drawable.ui_devices
    else -> R.drawable.ui_obd
}

internal fun DongleDraft.connectionIdentity(): String = when (transport) {
    "tcp", "udp" -> if (host.isNotBlank()) "$host:$port" else ""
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
