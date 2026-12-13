package com.bluegrain.garageaid.ui.phone

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun rememberPhoneActivities(account: String): List<ActivityStatus> {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var visible by remember(account) { mutableStateOf(emptyList<ActivityStatus>()) }
    LaunchedEffect(account, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            PhoneActivities.revision.collectLatest {
                while (true) {
                    val now = SystemClock.elapsedRealtime()
                    val minutes = PhoneActivities.minutes(context)
                    visible = PhoneActivities.snapshot(context, account).filter { it.visible(now, minutes) }
                    val next = visible.mapNotNull { it.expiresAt(minutes) }.minOrNull() ?: break
                    delay((next - now).coerceAtLeast(1L))
                }
            }
        }
    }
    return visible
}

private fun ActivityStatus.icon() = when (kind) {
    PhoneActivity.VIDEO -> R.drawable.ui_video
    PhoneActivity.OBD -> if (phase == ActivityPhase.RECORDING) R.drawable.ui_metrics_record else R.drawable.ui_obd
    PhoneActivity.BLUETOOTH -> when (phase) {
        ActivityPhase.DISCONNECTED, ActivityPhase.FAILED -> R.drawable.ui_bluetooth_off
        ActivityPhase.UNKNOWN -> R.drawable.ui_devices
        else -> R.drawable.ui_bluetooth
    }
}

@Composable
internal fun PhoneActivityBar(items: List<ActivityStatus>, open: (ActivityStatus) -> Unit) {
    if (items.isEmpty()) return
    var showAll by remember { mutableStateOf(false) }
    val more = items.size == 3 && androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f
    if (showAll) AlertDialog(
        onDismissRequest = { showAll = false },
        title = { Text("Activities") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (item in items) SettingRow(item.icon(), item.kind.label, item.phase.label, {
                    showAll = false
                    open(item)
                })
            }
        },
        confirmButton = { TextButton({ showAll = false }) { Text("Close") } },
    )
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (item in if (more) items.take(2) else items) {
                    key(item.kind) {
                        val color = when (item.phase) {
                            ActivityPhase.RECORDING -> MaterialTheme.colorScheme.error
                            ActivityPhase.CONNECTED -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        Column(
                            Modifier.weight(1f).heightIn(min = 48.dp)
                                .uiNavigates().clickable(role = Role.Button, onClick = { open(item) })
                                .semanticsFor(item)
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(androidx.compose.ui.res.painterResource(item.icon()), null, Modifier.size(24.dp), tint = color)
                            Text(item.kind.label, style = MaterialTheme.typography.labelMedium, color = color)
                            Text(item.phase.label, style = MaterialTheme.typography.labelSmall, color = color)
                        }
                    }
                }
                if (more) TextButton({ showAll = true }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("More") }
            }
        }
    }
}

private fun Modifier.semanticsFor(item: ActivityStatus) = semantics(mergeDescendants = true) {
    contentDescription = item.kind.label
    stateDescription = item.phase.label
    liveRegion = LiveRegionMode.Polite
}

@Composable
internal fun PhoneActivitySettings(back: () -> Unit) {
    UiLocation("/settings/appearance/activity-status", "Activity status bar", "Choose how long recently stopped activities remain visible on this phone.")
    val context = LocalContext.current
    val presets = listOf(1, 5, 10, 30, 60)
    val initial = remember { PhoneActivities.minutes(context) }
    var choice by rememberSaveable { mutableIntStateOf(initial.takeIf { it in presets } ?: 0) }
    var custom by rememberSaveable { mutableStateOf(initial.toString()) }
    val minutes = if (choice == 0) custom.toIntOrNull()?.takeIf { it in 1..PhoneActivities.MAX_MINUTES } else choice
    BackHandler(onBack = back)
    PreferenceEditor("Activity status bar", back, confirmButton = {
        EditorAction({ minutes?.let { PhoneActivities.setMinutes(context, it); back() } },
            enabled = minutes != null, label = "Save changes", text = "Save", style = EditorActionStyle.Primary)
    }, dismissButton = { EditorAction(back, label = "Cancel") }) {
        Text("Keep each stopped recording or disconnected Bluetooth status visible for this long.")
        presets.forEach { value ->
            PreferenceChoice("$value ${if (value == 1) "minute" else "minutes"}",
                if (value == PhoneActivities.DEFAULT_MINUTES) "Default" else "",
                choice == value) { choice = value }
        }
        PreferenceChoice("Custom", "1 to 60 minutes", choice == 0) { choice = 0 }
        if (choice == 0) OutlinedTextField(
            custom, { custom = it }, label = { Text("Minutes") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            isError = custom.isNotBlank() && minutes == null,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun PhoneBluetoothPage(prefs: GarageAidPreferences, back: () -> Unit, openAdapter: () -> Unit) {
    UiLocation("/diagnostics/adapter/bluetooth", "Bluetooth connection", "Manage the phone's connection to the selected Bluetooth OBD adapter.")
    val context = LocalContext.current
    val account = prefs.accountKey
    val revision by PhoneActivities.revision.collectAsState()
    val readiness = readinessRevision()
    val configuredAddress = prefs.obdBluetoothAddress.takeIf { prefs.obdTransport in setOf("classic", "ble") }.orEmpty()
    val statuses = remember(account, revision, readiness) { PhoneActivities.snapshot(context, account) }
    val bluetooth = statuses.firstOrNull { it.kind == PhoneActivity.BLUETOOTH }
    val target = PhoneObdLink.currentTarget(account)
    val address = target?.address ?: configuredAddress
    val phone = remember(readiness, revision, address) { TaskReadiness.bluetooth(context, address) }
    val connected = bluetooth?.phase == ActivityPhase.CONNECTED && phone.power == BluetoothPower.ON
    val needsAccess = phone.power in setOf(BluetoothPower.UNKNOWN, BluetoothPower.PERMISSION_REQUIRED, BluetoothPower.UNSUPPORTED)
    val connecting = bluetooth?.phase == ActivityPhase.CONNECTING
    val obd = statuses.firstOrNull { it.kind == PhoneActivity.OBD && it.id == target?.monitorSession && !it.phase.terminal }
    var confirm by remember(bluetooth?.id, obd?.id) { mutableStateOf(false) }
    WorkspacePage("Bluetooth connection", back) {
        Text(when {
            needsAccess -> "Connection unknown"
            connected -> "Connected"
            connecting -> "Connecting"
            bluetooth?.phase == ActivityPhase.FAILED -> "Connection failed"
            else -> "Disconnected"
        }, style = MaterialTheme.typography.titleMedium)
        if (BluetoothReadiness.validAddress(address)) {
            val name = remember(revision, readiness, address) {
                runCatching { ObdBluetooth.paired(context).firstOrNull { it.address == address }?.name }.getOrNull()
            }
            Text(name ?: address)
        } else {
            Text("Choose and save a Bluetooth adapter in OBD setup.")
            SettingRow(R.drawable.ui_obd, "OBD setup", "Choose an adapter", openAdapter)
        }
        if (bluetooth != null && !bluetooth.phase.terminal) {
            TaskAction({
                if (obd != null) confirm = true
                else PhoneObdLink.disconnect(account, bluetooth.id)
            }, label = if (connecting) "Cancel connection" else "Disconnect", primary = true)
        } else {
            TaskAction({ PhoneObdLink.connect(context, prefs) },
                enabled = phone.power == BluetoothPower.ON &&
                    BluetoothReadiness.validAddress(configuredAddress) &&
                    (prefs.obdTransport == "ble" || phone.paired),
                label = "Connect", primary = true)
        }
        BluetoothAccessRow()
    }
    if (confirm && obd != null) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Stop OBD data and disconnect?") },
        text = { Text("Readings already saved on this phone will be kept.") },
        confirmButton = {
            TextButton({
                confirm = false
                ObdMonitoringService.stop(context, obd.id)
            }) { Text("Stop and disconnect") }
        },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
    )
}
