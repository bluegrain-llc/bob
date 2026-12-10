package com.bluegrain.garageaid

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Task navigation is independent of conversations and assistant availability. */
@Composable internal fun DiagnosticsWorkspace(prefs: GarageAidPreferences, saved: Boolean, navigate: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    var evidence by rememberSaveable(prefs.accountKey, saved) { mutableStateOf(saved) }
    var car by remember(prefs.accountKey) { mutableStateOf<ObdVehicle?>(null) }
    var status by remember(prefs.accountKey) { mutableStateOf("") }
    var loaded by remember(prefs.accountKey) { mutableStateOf(false) }
    LaunchedEffect(prefs.accountKey) {
        try { car = withContext(Dispatchers.IO) { VehicleStore(context, prefs.accountKey).workingVehicle(prefs) } }
        catch (_: Exception) { status = "Saved car context could not be opened. You can still work without a car." }
        finally { loaded = true }
    }
    if(evidence) {
        ObdEvidenceWorkspace(prefs, car, { navigate("vehicles") }) { evidence = false }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Diagnostics", style = MaterialTheme.typography.headlineSmall)
        Text("Read, monitor and review vehicle evidence. Readings stay available when you leave this screen.")
        if(status.isNotBlank()) Text(status, color = MaterialTheme.colorScheme.error)
        ObdCarRecommendation(car) { navigate("vehicles") }
        Button({ navigate("obd-metrics") }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = loaded) { Text("Read and monitor") }
        WorkbenchRow("Live metrics", "Selected measurements, graphs, history and Record / Stop") { navigate("obd-metrics") }
        WorkbenchRow("Saved readings", "Signals, fault evidence, readiness and comparisons") { evidence = true }
        WorkbenchRow("Adapter and vehicle setup", "Connect a dongle, test the connection and save a snapshot") { navigate("obd-connection") }
        WorkbenchRow("Capture media", "Record the inspection alongside your diagnostic work") { navigate("capture") }
        Text("Touch tools work without AI. A selected car is optional and never changes the identity of earlier readings.", style = MaterialTheme.typography.bodySmall)
    }
}
