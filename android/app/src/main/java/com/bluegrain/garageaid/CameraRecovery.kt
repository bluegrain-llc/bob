package com.bluegrain.garageaid

import android.Manifest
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import org.json.JSONArray

@Composable internal fun CameraRecovery(prefs: GarageAidPreferences, state: GarageAidState, dismiss: () -> Unit) {
    val context = LocalContext.current
    val revision = readinessRevision()
    var inventory by remember { mutableStateOf(JSONArray()) }
    var message by rememberSaveable { mutableStateOf("") }
    var denied by rememberSaveable { mutableStateOf(false) }
    var chosen by rememberSaveable { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { denied = !it }
    LaunchedEffect(revision) {
        try { inventory = CameraInventory.list(context, prefs) }
        catch (_: Exception) { currentCoroutineContext().ensureActive(); message = "Could not check cameras. Reconnect your camera and try again." }
    }
    val rows = (0 until inventory.length()).map { inventory.getJSONObject(it) }.filter { it.optString("id") != "screen" }
    val locked = state.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)
    Column(Modifier.fillMaxSize()) {
        PageBar("Shared camera", dismiss)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("One shared camera for photos and video. Selecting a view does not take a photo or start recording.")
            Text("Selected: ${rows.firstOrNull { it.optString("id") == prefs.source }?.optString("name") ?: prefs.source}", style = MaterialTheme.typography.titleMedium)
            if (locked) Text("Camera changes and inspection are unavailable while recording or saving. The recording keeps its current camera.")
            rows.forEach { row ->
                val id = row.getString("id")
                OutlinedButton(enabled = !locked && row.optBoolean("connected"), onClick = { chosen = id }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(row.getString("name"))
                        Text("${if (row.optBoolean("connected")) "Connected" else "Disconnected"} · ${if (row.optBoolean("permission_required")) "Access needed" else "Access allowed"} · ${if (row.optBoolean("video")) "Photos & video" else "Photos only"}", style = MaterialTheme.typography.bodySmall)
                    }
                    RadioButton(selected = chosen == id, onClick = null)
                }
            }
            if (rows.any { it.optBoolean("permission_required") }) {
                Button(enabled = !locked, onClick = {
                    if (denied) openRecoverySettings(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS) else permission.launch(Manifest.permission.CAMERA)
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (denied) "Open camera permissions" else "Allow camera access") }
                if (chosen.startsWith("usb:")) TextButton(enabled = !locked, onClick = {
                    runCatching { UsbCameraSource.requestPermission(context, chosen) }.onFailure { message = "Reconnect your chosen USB camera and grant access again." }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Allow selected USB camera") }
            }
            Button(enabled = !locked && chosen.isNotBlank() && rows.any { it.optString("id") == chosen && it.optBoolean("available") }, onClick = {
                // Validate again: the target may have detached while the picker was open.
                if (GarageAidRuntime.state.value.activity in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING, InteractionActivity.THINKING)) return@Button
                val row = rows.singleOrNull { it.optString("id") == chosen && it.optBoolean("connected") && it.optBoolean("available") }
                if (row != null) {
                    prefs.selectCamera(chosen)
                    prefs.reviewRecoveries(RecoveryTask.CAMERA, state.selectedDialog)
                    GarageAidRuntime.state.update { it.copy(photoSource = chosen, videoSource = chosen.takeIf(::supportsVideo).orEmpty(), recovery = null) }
                    message = "${row.getString("name")} selected. Return and request your capture when ready."
                }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Use selected camera") }
            if (message.isNotBlank()) Text(message)
            Text("The active selection is kept until first successful use, then for 120 seconds after its last successful use. Opening this screen does not reset the timer.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
