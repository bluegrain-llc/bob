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
    linkResult: (ObdAdapterRegistration) -> AdapterLinkCheck?, open: () -> Unit,
) {
    var query by rememberSaveable(prefs.accountKey) { mutableStateOf("") }
    var filtering by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    var adding by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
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
        val loaded = runCatching { prefs.workshopAdapters }
        val selectedId = prefs.selectedWorkshopAdapter
        val revision = readinessRevision()
        val wifi = remember(revision) { AdapterWifi.observe(context) }
        val restricted = remember(revision) { bluetoothRestricted(context) }
        val usb = remember(revision) { runCatching { ObdUsb.inventory(context).any { it.profile != null } }.getOrNull() }
        if (filtering) RecordSearchDialog("Filter adapters", "Name, connection type or address", query, { filtering = false }) {
            query = it; filtering = false
        }
        Column(Modifier.fillMaxSize()) {
            PageBar(UiCatalog.ADAPTERS, dismiss, toolbarAction = {
                GarageAidIconButton(R.drawable.ui_plus, "Register adapter", {
                    adding = true; error = ""
                }, enabled = !busy && loaded.isSuccess,
                    modifier = Modifier.uiNavigates().uiHelp("Choose the connection type for a new adapter.", name = "Register adapter"))
            })
            RecordListFilter("Filter adapters", query.isNotBlank()) { filtering = true }
            Column(Modifier.weight(1f).widthIn(max = RecordListWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
                .uiName("Scroll page").verticalScroll(rememberScrollState()).padding(RecordListPadding), verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
                if (loaded.isFailure) DongleNote("Adapter registrations could not be opened. Reopen Adapters to retry.", error = true)
                if (error.isNotBlank()) DongleNote(error, error = true)
                if (loaded.isSuccess && loaded.getOrThrow().isEmpty()) Text("No registered adapters")
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
                    val visible = loaded.getOrDefault(emptyList()).filter {
                        "${it.name} ${it.settings.connectionSummary()}".contains(query, ignoreCase = true)
                    }
                    if (visible.isEmpty() && query.isNotBlank()) Text("No adapters match this filter.")
                    visible.sortedByDescending { it.id == selectedId }.forEach { adapter ->
                        val active = adapter.id == selectedId
                        val settings = adapter.settings
                        val phone = remember(revision, settings.address) { TaskReadiness.bluetooth(context, settings.address) }
                        val link = linkResult(adapter)
                        val issue = adapterIssue(settings, phone, restricted, wifi, active && prefs.obdPairingPending.isNotBlank(),
                            usb, usbSelected = false, usbAllowed = false, link = link)
                        val summary = issue?.title ?: when {
                            link == AdapterLinkCheck.REACHED -> "Adapter reached"
                            active -> "In use"
                            else -> ""
                        }
                        RecordCard(active, Modifier.uiNavigates().uiHelp(listOf("Open ${adapter.name}.", summary).filter(String::isNotBlank).joinToString(" "),
                            if (active) "active-adapter" else adapter.id, name = adapter.name)
                            .selectable(selected = active, enabled = !busy, role = Role.RadioButton) {
                                if (active) open() else select { prefs.selectWorkshopAdapter(adapter.id) }
                            }.semantics { stateDescription = if (active) "In use" else "Not in use" }) {
                            RecordSummary(adapter.name, adapter.settings.connectionSummary(), summary,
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
    val deviceName = adapter.takeIf { bluetooth && it.isNotBlank() && it != address }
    return listOfNotNull(DongleTransport.from(transport).title, deviceName, connectionIdentity().takeIf(String::isNotBlank))
        .joinToString(" · ")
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
