package com.bluegrain.garageaid.ui.tablet

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R
import org.json.JSONObject

@Composable
internal fun GuidedAdapterSetup(
    prefs: GarageAidPreferences,
    connection: ObdConnectionState,
    selected: JSONObject,
    close: () -> Unit,
    openMetrics: () -> Unit,
    accessControl: @Composable () -> Unit = {},
) {
    UiLocation("${LocalUiBasePath.current}/setup", "Set up this adapter", "Check this adapter and follow its repair progress.")
    val controller = rememberObdSetupController(prefs, connection, selected)
    // Track durable updates and the current operation independently.
    val revision by controller.update.collectAsState()
    val progress by controller.progress.collectAsState()
    val view = remember(controller, revision, progress, connection.issue, connection.phone, connection.draft, connection.busy) {
        controller.presentation(connection, progress)
    }
    val transport = selected.getString("transport")
    val label = selected.optString("adapter_label").ifBlank { connection.draft.adapter }
        .ifBlank { DongleTransport.from(transport).title }
    val monitoring by ObdMonitoringService.active.collectAsState()
    val starting by ObdMonitoringService.starting.collectAsState()
    val recording = monitoring != null || starting != null
    val free = connection.busy.isBlank() && !controller.busy && !recording
    val action = view.action
    var resetting by rememberSaveable(selected.getString("adapter_sha256")) { mutableStateOf(false) }
    var resetError by remember(controller) { mutableStateOf("") }
    if (resetting) ResetAdapterSetupDialog(onDismiss = { resetting = false }) {
        resetting = false
        resetError = ""
        runCatching { controller.reset(connection) }
            .onFailure { resetError = it.message ?: "Could not reset adapter setup. Try again." }
    }
    val savedCheck: @Composable () -> Unit = {
        if (controller.run != null) {
            DongleDisclosure("Check details") {
                view.rows.forEach { row -> ChecklistRow(row) }
            }
            EditorAction({ resetting = true }, enabled = free,
                label = "Reset adapter setup", text = "Reset adapter setup", style = EditorActionStyle.Destructive)
        }
        if (resetError.isNotBlank()) DongleNote(resetError, true)
    }
    val actions: @Composable () -> Unit = {
        when {
            action == SetupAction.STOP -> TextButton(onClick = controller::stop, Modifier.heightIn(min = 48.dp)) { Text("Stop") }
            recording -> DongleAction("Open Metrics") { openMetrics() }
            action != null -> DongleAction(action.label, free, localConsent = action != SetupAction.METRICS) {
                when (action) {
                    SetupAction.METRICS -> openMetrics()
                    SetupAction.SAVE -> controller.retrySaving()
                    else -> controller.check(resume = action == SetupAction.RESUME)
                }
            }
        }
    }
    RecoveryPage(close, onUp = close) {
        Column(Modifier.fillMaxSize()) {
            PageBar("Set up this adapter", close)
            Row(Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SetupIdentity(label, transport)
                    savedCheck()
                    SetupDisclosure()
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SetupDetail(view, controller)
                            if (view.current == 0 && controller.blocked != null) accessControl()
                            if (recording) Text("Stop the active vehicle recording in Metrics before checking the adapter.")
                            if (view.consent && !recording) SetupConsent()
                            actions()
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun SetupIdentity(label: String, transport: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        GarageAidIcon(adapterTransportIcon(transport), modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        Column {
            Text(label, style = MaterialTheme.typography.titleMedium)
            val type = DongleTransport.from(transport).title
            if (!label.equals(type, ignoreCase = true)) {
                Text(type, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ChecklistRow(row: SetupRow) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceContainerLowest,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GarageAidIcon(row.icon, modifier = Modifier.size(24.dp), tint = colors.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    Text(row.title, style = MaterialTheme.typography.titleSmall)
                    Text(row.status, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun SetupDetail(view: SetupView, controller: ObdSetupController) {
    Text(view.title, Modifier.semantics {
        heading()
        liveRegion = LiveRegionMode.Polite
    }, style = MaterialTheme.typography.titleLarge)
    if (view.detail.isNotBlank() && view.detail != view.title) Text(view.detail, style = MaterialTheme.typography.bodyMedium)
    if (controller.error.isNotBlank()) DongleNote(controller.error, true)
    if (controller.busy && !controller.internetError) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun SetupConsent() {
    Text("GarageAid runs a read-only vehicle check. If a repair is possible, it sends adapter diagnostics to your private GarageAid account, then tests the fix before applying it.",
        style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun SetupDisclosure() {
    DongleDisclosure("What gets sent") {
        Text("GarageAid sends an adapter identifier, connection type, app and bridge versions, and bounded setup commands and replies. For Bluetooth LE, it can include service and characteristic details. A passing repair includes the compared setup replies and the verified live sample.")
        Text("The adapter’s Bluetooth address or network address, VIN, location, conversations, and saved vehicle readings stay on this phone during setup.")
    }
}

@Composable
internal fun rememberObdSetupController(prefs: GarageAidPreferences, connection: ObdConnectionState,
    selected: JSONObject): ObdSetupController {
    val context = LocalContext.current.applicationContext
    val coroutineScope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val fingerprint = connection.fingerprint
    val controller = remember(context, fingerprint, selected) {
        ObdSetupController(context, prefs, ObdAdapterSetup(context, prefs, connection, selected), coroutineScope)
    }
    DisposableEffect(lifecycle, controller) {
        val registration = controller.observe(lifecycle, connection::refresh)
        onDispose { registration.close() }
    }
    return controller
}

@Composable
internal fun ResetAdapterSetupDialog(onDismiss: () -> Unit, onReset: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reset adapter setup?") },
        text = { Text("Clear the last check and remove any applied connection fix. Your saved profile, Android pairing and vehicle readings are kept.") },
        confirmButton = {
            TextButton(onClick = onReset, colors = ButtonDefaults.textButtonColors(
                contentColor = MaterialTheme.colorScheme.error)) { Text("Reset setup") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
