package com.bluegrain.garageaid

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID

/** The working vehicle is established here, before entering any OBD screen. */
@Composable internal fun VehiclesScreen(prefs: GarageAidPreferences, openObd: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val account = prefs.accountKey
    val store = remember(account) { ObdCaptureStore(context, account) }
    var cars by remember(account) { mutableStateOf(emptyList<ObdVehicle>()) }
    var selectedId by remember(account) { mutableStateOf(prefs.workingVehicleId) }
    var adding by rememberSaveable(account) { mutableStateOf(false) }
    var name by rememberSaveable(account) { mutableStateOf("") }
    var dataset by rememberSaveable(account) { mutableStateOf(prefs.obdDataset) }
    var year by rememberSaveable(account) { mutableStateOf(prefs.obdYear.toString()) }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var modelMenu by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var syncStatus by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    val active by ObdMonitoringService.active.collectAsState()
    suspend fun refresh() {
        syncing = true
        val client = BackendClient(prefs)
        suspend fun metadata(path: String, body: JSONObject? = null) = withTimeout(5_000) { client.json(path, body) }
        try {
            check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
            val rows = JSONObject(metadata("/v1/diagnostics/vehicles")).getJSONArray("vehicles")
            val remote = (0 until rows.length()).map { ObdVehicle.from(rows.getJSONObject(it)) }
            check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
            cars.filter { local -> remote.none { it.id == local.id } }.forEach { car ->
                check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
                metadata("/v1/diagnostics/vehicles", car.json())
            }
            val merged = (remote + cars).distinctBy { it.id }
            withContext(Dispatchers.IO) { store.saveVehicles(merged) }
            cars = merged

            val catalog = JSONObject(metadata("/v1/diagnostics/models")).getJSONArray("models")
            check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
            models = (0 until catalog.length()).map { catalog.getJSONObject(it).getString("dataset") }
            syncStatus = "Vehicle list and model catalog synchronized."
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            syncStatus = e.obdMessage("Could not synchronize. Check internet access and try again. Saved vehicles remain available offline.")
        } finally { client.close(); syncing = false }
    }
    LaunchedEffect(store) {
        try {
            cars = withContext(Dispatchers.IO) { store.vehicles() }
            loaded = true
        } catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.obdMessage("Could not open saved vehicles. Reopen Vehicles to try again.") }
    }
    fun saveCar() {
        val car = try { ObdVehicle(UUID.randomUUID().toString(), name.trim(), dataset.trim(), year.toIntOrNull() ?: 0) } catch (_: Exception) {
            error = true; status = "Enter a name, a hyphenated model identifier using Latin letters, and a year from 2000 to 2099."; return
        }
        busy = true
        scope.launch {
            try {
                check(prefs.accountKey == account)
                val updated = listOf(car) + cars
                withContext(Dispatchers.IO) { store.saveVehicles(updated) }
                cars = updated; selectedId = car.id; prefs.workingVehicleId = car.id; name = ""
                prefs.obdDataset = car.dataset; prefs.obdYear = car.year
                error = false; status = "Vehicle saved on your phone. Synchronization or upload registers it with GarageAid."
                adding = false
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive(); error = true; status = e.obdMessage("Could not save the vehicle. Try again.")
            } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxSize()) {
        PageBar("Vehicles", subtitle = "Choose the vehicle for your work before opening OBD")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (status.isNotBlank()) DongleNote(status, error)
            if (!loaded || busy || syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (adding) {

                    DongleHeading("Label this vehicle", "These details organize saved captures. They do not verify compatibility or vehicle identity.")
                    OutlinedTextField(name, { name = it.take(64) }, label = { Text("Vehicle name") }, placeholder = { Text("Customer name or order number") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(dataset, { dataset = it.take(128) }, label = { Text("Make and model") }, supportingText = { Text("Catalog identifier, for example Toyota-Camry") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (models.isNotEmpty()) Box {
                        TextButton(onClick = { modelMenu = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose from catalog") }
                        DropdownMenu(modelMenu, { modelMenu = false }) { models.forEach { model -> DropdownMenuItem(text = { Text(model) }, onClick = { dataset = model; modelMenu = false }) } }
                    }
                    OutlinedTextField(year, { year = it.take(4) }, label = { Text("Model year (2000–2099)") }, enabled = !busy, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                    Text("Saved locally in this account. You can synchronize later.", style = MaterialTheme.typography.bodySmall)

                Button(onClick = ::saveCar, enabled = loaded && !busy && !syncing, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Save vehicle on phone") }
                TextButton(onClick = { adding = false }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel adding vehicle") }
            } else {
                Text("Which vehicle are you working on?", style = MaterialTheme.typography.headlineSmall)
                if (loaded && cars.isEmpty()) Text("Add a vehicle to keep readings and saved evidence together.")
                if (active != null) DongleNote("Monitoring is active. Stop it before changing your working vehicle.")
                cars.forEach { car -> DeviceChoice(car.name, "${car.dataset} · ${car.year}", selectedId == car.id, active == null && !busy && !syncing) {
                    prefs.workingVehicleId = car.id; selectedId = car.id
                } }
                OutlinedButton(onClick = { adding = true; status = "" }, enabled = loaded && !busy && !syncing && active == null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Add a vehicle") }
                Button(onClick = openObd, enabled = loaded && cars.any { it.id == selectedId } && !busy && !syncing, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Open OBD for this vehicle") }
                cars.firstOrNull { it.id == selectedId }?.let { car -> key(account, car.id) { CarKnowledgePanel(prefs, car) } }
                HorizontalDivider()
                Text("Vehicles are saved in this account on your phone. Sync registers local vehicles with GarageAid and downloads your vehicle list and model catalog.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { scope.launch { refresh() } }, enabled = loaded && !busy && !syncing && prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) { Text("Sync vehicles and model catalog") }
                if (syncStatus.isNotBlank()) Text(syncStatus, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
