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
@Composable internal fun WorkshopAdapters(
    prefs: GarageAidPreferences, dismiss: () -> Unit,
    open: () -> Unit,
) {
    var query by rememberSaveable(prefs.accountKey) { mutableStateOf("") }
    var filtering by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    var adding by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var removing by remember(prefs.accountKey) { mutableStateOf<ObdAdapterRegistration?>(null) }
    var registryRevision by remember(prefs.accountKey) { mutableIntStateOf(0) }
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
        UiLocation("$registryPath/register", "Register adapter", "Choose a connection type for a new Workshop adapter.")
        Column(Modifier.fillMaxSize()) {
            PageBar("Add adapter", ::cancelRegistration)
            Column(Modifier.weight(1f).widthIn(max = RecordListWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
                .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AdapterConnectionChoices(!busy) { transport -> select { prefs.registerWorkshopAdapter(transport) } }
                if (busy) DongleNote("Stop the active vehicle recording before registering an adapter.")
                if (error.isNotBlank()) DongleNote(error, error = true)
            }
        }
    } else {
        val loaded = remember(prefs.accountKey, registryRevision) { runCatching { prefs.workshopAdapters } }
        val selectedId = prefs.selectedWorkshopAdapter
        removing?.let { adapter ->
            DeleteRecordDialog("Delete ${adapter.name}?",
                "This removes the saved connection settings. Android pairing and saved vehicle readings are kept.",
                { removing = null }) {
                removing = null
                error = ""
                runCatching { prefs.removeWorkshopAdapter(adapter.id) }
                    .onSuccess { registryRevision++; if (prefs.workshopAdapters.isEmpty()) query = "" }
                    .onFailure { error = it.message ?: "Could not delete the adapter. Try again." }
            }
        }
        if (filtering) RecordSearchDialog("Filter adapters", "Name, connection type or address", query, { filtering = false }) {
            query = it; filtering = false
        }
        Column(Modifier.fillMaxSize()) {
            val hasAdapters = loaded.getOrNull()?.isNotEmpty() == true
            PageBar(UiCatalog.ADAPTERS, dismiss, toolbarAction = {
                if (hasAdapters) GarageAidIconButton(R.drawable.ui_plus, "Add adapter", {
                    adding = true; error = ""
                }, enabled = !busy && loaded.isSuccess,
                    modifier = Modifier.uiNavigates().uiHelp("Choose the connection type for a new adapter.", name = "Add adapter"))
            })
            if (hasAdapters) RecordListFilter("Filter adapters", query.isNotBlank()) { filtering = true }
            Column(Modifier.weight(1f).widthIn(max = RecordListWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
                .uiName("Scroll page").verticalScroll(rememberScrollState()).padding(RecordListPadding), verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
                if (loaded.isFailure) DongleNote("Adapter registrations could not be opened. Reopen Adapters to retry.", error = true)
                if (error.isNotBlank()) DongleNote(error, error = true)
                if (loaded.isSuccess && loaded.getOrThrow().isEmpty()) {
                    DongleAction("Add adapter", !busy) { adding = true; error = "" }
                }
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
                    val visible = loaded.getOrDefault(emptyList()).filter {
                        "${it.name} ${it.settings.connectionSummary()}".contains(query, ignoreCase = true)
                    }
                    if (hasAdapters && visible.isEmpty() && query.isNotBlank()) Text("No adapters match this filter.")
                    visible.sortedByDescending { it.id == selectedId }.forEach { adapter ->
                        val active = adapter.id == selectedId
                        RecordCard(active) {
                            RecordSummary(adapter.name, adapter.settings.connectionSummary(), if (active) "Selected" else "",
                                icon = adapterTransportIcon(adapter.settings.transport),
                                modifier = Modifier.uiNavigates()
                                    .uiHelp("Open ${adapter.name}.", if (active) "active-adapter" else adapter.id, name = adapter.name)
                                    .selectable(selected = active, enabled = !busy, role = Role.RadioButton) {
                                        if (active) open() else select { prefs.selectWorkshopAdapter(adapter.id) }
                                    }.semantics { stateDescription = if (active) "Selected adapter" else "Saved adapter" })
                            GarageAidIconButton(R.drawable.ui_trash, "Delete ${adapter.name}", { removing = adapter },
                                enabled = !busy, modifier = Modifier.uiHelp("Review deletion of this adapter.",
                                    localConsent = true, name = "Delete ${adapter.name}"))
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
    val deviceName = adapter.takeIf { bluetooth && it.isNotBlank() && it != address }
    return listOfNotNull(DongleTransport.from(transport).title, deviceName, connectionIdentity().takeIf(String::isNotBlank))
        .joinToString(" · ")
}
