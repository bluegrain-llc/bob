package com.bluegrain.garageaid

import androidx.compose.material3.*
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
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
        val workshop = prefs.appView == AppView.WORKSHOP
        val adapterName = if (workshop) runCatching {
            prefs.workshopAdapters.firstOrNull { it.id == prefs.selectedWorkshopAdapter }?.name
        }.getOrNull() else DongleDraft.from(prefs.obdSetupDraft).adapter
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
            SettingRow(R.drawable.ui_obd, if (workshop) UiCatalog.ADAPTERS else UiCatalog.ADAPTER,
                adapterName?.takeIf(String::isNotBlank)
                    ?: if (workshop) "Register and switch adapters" else "Connection settings and vehicle test",
                { navigate("obd-connection") }, modifier = Modifier.padding(horizontal = 12.dp))
        }
        SettingRow(R.drawable.ui_metrics_graph, UiCatalog.METRICS, "Live signals, graphs and recording", { navigate("obd-metrics") }, enabled = loaded)
        HorizontalDivider()
        SettingRow(R.drawable.ui_history, "Saved readings", "", { navigate("saved-scans") })
    }
}
