package com.bluegrain.garageaid

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

internal val LocalTaskWorkspace = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable internal fun RecoveryPage(dismiss: () -> Unit, maxWidth: androidx.compose.ui.unit.Dp = 640.dp, content: @Composable () -> Unit) {
    if (LocalTaskWorkspace.current) {
        androidx.activity.compose.BackHandler { dismiss() }
        Surface(Modifier.fillMaxSize()) { content() }
        return
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = dismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = true, decorFitsSystemWindows = false)) {
        // Compose 1.7 measures against display dimensions when its default-width
        // policy is disabled. Keep window measurement, then expand the window itself.
        val view = LocalView.current
        DisposableEffect(view) {
            val listener = object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(attached: android.view.View) {
                    // The provider is attached after the first composition.
                    val window = generateSequence(attached) { it.parent as? android.view.View }
                        .filterIsInstance<androidx.compose.ui.window.DialogWindowProvider>().firstOrNull()?.window
                    window?.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                }
                override fun onViewDetachedFromWindow(detached: android.view.View) = Unit
            }
            view.addOnAttachStateChangeListener(listener)
            if (view.isAttachedToWindow) listener.onViewAttachedToWindow(view)
            onDispose { view.removeOnAttachStateChangeListener(listener) }
        }
        val backDispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        androidx.activity.compose.BackHandler { dismiss() }
        Surface(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            Column(Modifier.fillMaxSize()) {
            WorkspaceTopBar(onBack = { backDispatcher?.onBackPressed() ?: dismiss() })
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
                Box(Modifier.widthIn(max = maxWidth).fillMaxHeight()) { content() }
            }
            }
        }
    }
}

/** Recheck foreground/system-return state without authorizing a dependent operation. */
@Composable internal fun readinessRevision(): Int {
    var revision by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        while (isActive) { revision++; delay(1500) }
    } }
    return revision
}

@Composable internal fun RecoveryCard(title: String, detail: String, action: String? = null, enabled: Boolean = true, onAction: () -> Unit = {}, content: @Composable ColumnScope.() -> Unit = {}) {
    OutlinedCard(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
            if (action != null) Button(onClick = onAction, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(action) }
        }
    }
}

internal fun openRecoverySettings(context: android.content.Context, action: String): Boolean = runCatching {
    val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) intent.data = Uri.parse("package:${context.packageName}")
    context.startActivity(intent)
}.isSuccess

@Composable internal fun BluetoothAccessCard(prefs: GarageAidPreferences, continueSetup: () -> Unit) {
    val context = LocalContext.current
    val revision = readinessRevision()
    var changed by remember { mutableIntStateOf(0) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf("") }
    val address = prefs.obdBluetoothAddress
    val snapshot = remember(revision, changed, address) { TaskReadiness.bluetooth(context, address) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        denied = it.values.any { value -> !value }; changed++
    }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        changed++; status = "Returned from Android. No scan or pairing started."
    }
    val title = when (snapshot.power) {
        BluetoothPower.UNSUPPORTED -> "Bluetooth unavailable on this phone"
        BluetoothPower.PERMISSION_REQUIRED -> "Allow Bluetooth access"
        BluetoothPower.OFF -> "Bluetooth is off"
        BluetoothPower.TURNING_ON -> "Bluetooth is turning on…"
        BluetoothPower.UNKNOWN -> "Bluetooth status is unavailable"
        BluetoothPower.ON -> "Bluetooth is on"
    }
    val label = when (snapshot.power) {
        BluetoothPower.PERMISSION_REQUIRED -> if (denied) "Open app permissions" else "Allow Nearby devices"
        BluetoothPower.OFF -> "Enable Bluetooth"
        BluetoothPower.TURNING_ON -> "Waiting for Android…"
        BluetoothPower.UNKNOWN -> "Open Bluetooth settings"
        BluetoothPower.UNSUPPORTED -> "Choose connection type"
        BluetoothPower.ON -> "Continue dongle setup"
    }
    RecoveryCard(title, when (snapshot.power) {
        BluetoothPower.PERMISSION_REQUIRED -> "Allow access for the dongle you choose. Permission does not scan, pair, read or upload."
        BluetoothPower.UNSUPPORTED -> "Review supported Wi-Fi and USB options instead."
        BluetoothPower.ON -> "Choose and pair your adapter separately. Vehicle communication has not been tested."
        else -> "Your adapter selection and conversation are kept. Returning from Android never starts another action."
    }, label, snapshot.power != BluetoothPower.TURNING_ON, onAction = {
        val fresh = TaskReadiness.bluetooth(context, prefs.obdBluetoothAddress)
        if (fresh.power != snapshot.power) { changed++; return@RecoveryCard }
        when (fresh.power) {
            BluetoothPower.PERMISSION_REQUIRED -> if (denied) {
                if (!openRecoverySettings(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)) status = "Open Android Settings → GarageAid → Permissions → Nearby devices."
            } else permission.launch(ObdBluetoothPolicy.permissions(android.os.Build.VERSION.SDK_INT, false))
            BluetoothPower.OFF -> runCatching { enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }.onFailure {
                if (!openRecoverySettings(context, Settings.ACTION_BLUETOOTH_SETTINGS)) status = "Open Android Bluetooth settings, then return here."
            }
            BluetoothPower.UNKNOWN -> if (!openRecoverySettings(context, Settings.ACTION_BLUETOOTH_SETTINGS)) status = "Open Android Bluetooth settings, then return here."
            BluetoothPower.ON, BluetoothPower.UNSUPPORTED -> continueSetup()
            else -> Unit
        }
    }) { if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall) }
}

@Composable internal fun ConnectionHealth(prefs: GarageAidPreferences, adapterStatus: String = "Adapter communication not checked") {
    val context = LocalContext.current
    val revision = readinessRevision()
    var ai by rememberSaveable { mutableStateOf("Not checked") }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val network = remember(revision) { runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val caps = manager.getNetworkCapabilities(manager.activeNetwork)
        when {
            caps == null -> "No active network"
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> "Internet reported by Android"
            else -> "Network selected · Internet not verified"
        }
    }.getOrDefault("Network state unavailable") }
    Text("$adapterStatus\n$network\nAI service: $ai", style = MaterialTheme.typography.bodyMedium)
    Text("Local capture, saved media and supported readings remain available without AI. Vosk recognizes local commands; it cannot answer AI questions offline.", style = MaterialTheme.typography.bodySmall)
    TextButton(enabled = !checking, onClick = {
        checking = true
        scope.launch {
            val client = BackendClient(prefs)
            try {
                val reply = JSONObject(withTimeout(5000) { client.json("/v1/voice") })
                ai = if (reply.optJSONObject("gemini_live")?.optBoolean("available") == true) "Gemini configured · Account availability is checked on use" else "Gemini unavailable · Local commands remain useful"
            } catch (_: Exception) { currentCoroutineContext().ensureActive(); ai = "Unreachable · No saved action was retried" }
            finally { client.close(); checking = false }
        }
    }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (checking) "Checking AI connection…" else "Check AI connection") }
    TextButton(onClick = { openRecoverySettings(context, Settings.ACTION_WIFI_SETTINGS) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Review Wi-Fi connection") }
    Text("Changing Wi-Fi may interrupt your dongle. GarageAid does not change networks or enable mobile data automatically.", style = MaterialTheme.typography.bodySmall)
}

@Composable internal fun StorageRecovery(prefs: GarageAidPreferences, media: () -> Unit, start: () -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current
    val revision = readinessRevision()
    val space = remember(revision) { TaskReadiness.storage(context, prefs) }
    Column(Modifier.fillMaxSize()) {
        PageBar("Recording space", dismiss)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            RecoveryCard(if (space.ready) "Ready for a new recording" else "Make room before recording", "Working space includes temporary audio, raw video and the final file. Recording has not started.") {
                Text("Available: ${space.available?.let { "${it / RecordingSpace.MIB} MiB" } ?: "Unknown"}\nEstimated headroom needed: ${space.required / RecordingSpace.MIB} MiB")
                Text("Recording limits: ${prefs.recordingSeconds} seconds · ${prefs.recordingMiB} MiB saved-file limit", style = MaterialTheme.typography.bodySmall)
            }
            if (space.ready) OutlinedButton(onClick = media, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Review saved media") }
            else Button(onClick = media, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Review saved media") }
            Text("Nothing is selected for deletion. Deletion identifies the file and requires confirmation. Cleanup never starts a recording automatically.")
            if (space.ready) Button(onClick = { if (TaskReadiness.storage(context, prefs).ready) start() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Start recording") }
            if (space.ready) TextButton(onClick = { prefs.reviewRecoveries(RecoveryTask.STORAGE, GarageAidRuntime.state.value.selectedDialog); dismiss() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Return to conversation") }
        }
    }
}
