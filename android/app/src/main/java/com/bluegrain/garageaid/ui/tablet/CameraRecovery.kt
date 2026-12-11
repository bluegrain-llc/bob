package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*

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
        PageBar("Recover camera", dismiss)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("One shared camera for photos and video. Selecting a view does not take a photo or start recording.")
            Text("Selected: ${rows.firstOrNull { it.optString("id") == prefs.source }?.optString("name") ?: prefs.source}", style = MaterialTheme.typography.titleMedium)
            if (locked) Text("Camera changes and inspection are unavailable while recording or saving. The recording keeps its current camera.")
            CameraAccessRow(prefs.source, !locked)
            rows.forEach { row ->
                Text(row.getString("name"), style = MaterialTheme.typography.bodyLarge)
                Text("${if(row.optBoolean("connected")) "Connected" else "Disconnected"} · ${if(row.optBoolean("permission_required")) "Access needed" else "Access configured"} · ${if(row.optBoolean("video")) "Photos and video" else "Photos only"}", style = MaterialTheme.typography.bodySmall)
            }
            Text("Change the default camera in Configuration → Camera. Recovery does not select another source or start a capture.")
            if (message.isNotBlank()) Text(message)
            Text("The active selection is kept until first successful use, then for 120 seconds after its last successful use. Opening this screen does not reset the timer.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
