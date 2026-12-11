package com.bluegrain.garageaid

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Task navigation is independent of conversations and assistant availability. */
@Composable internal fun DiagnosticsWorkspace(prefs: GarageAidPreferences, saved: Boolean, navigate: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var car by remember(prefs.accountKey) { mutableStateOf<ObdVehicle?>(null) }
    var status by remember(prefs.accountKey) { mutableStateOf("") }
    var loaded by remember(prefs.accountKey) { mutableStateOf(false) }
    LaunchedEffect(prefs.accountKey) {
        try { car = withContext(Dispatchers.IO) { VehicleStore(context, prefs.accountKey).workingVehicle(prefs) } }
        catch (_: Exception) { status = "Saved car context could not be opened. You can still work without a car." }
        finally { loaded = true }
    }
    if(saved) {
        ObdEvidenceWorkspace(prefs, car, { navigate("vehicles") }, onBack)
        return
    }
    WorkspacePage("Diagnostics", onBack) {
        if(status.isNotBlank()) Text(status, color = MaterialTheme.colorScheme.error)
        ObdCarRecommendation(car) { navigate("vehicles") }
        TaskAction({ navigate("obd-metrics") }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = loaded, label = "Read and monitor", primary = true)
        WorkbenchRow("Saved readings", "Signals, fault evidence, readiness and comparisons") { navigate("saved-scans") }
        WorkbenchRow("Adapter and vehicle setup", "Connect a dongle, test the connection and save a snapshot") { navigate("obd-connection") }
    }
}
