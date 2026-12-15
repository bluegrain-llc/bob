package com.bluegrain.garageaid.ui.tablet

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R
import kotlinx.coroutines.*
import java.util.UUID

private enum class VehicleStep(val title: String, val number: Int, val label: String) {
    TEST("Test vehicle connection", 2, "Check the vehicle"),
    IDENTIFY("Identify the car", 3, "Identify the car"),
    TYPE("Type VIN", 3, "Identify the car"),
    SCAN("Scan VIN", 3, "Identify the car"),
    CONFIRM("Confirm VIN", 3, "Identify the car"),
    CARS("Choose a saved car", 3, "Identify the car"),
    ADD("Add this car", 3, "Identify the car"),
    REVIEW("Supported readings", 4, "Review the results"),
}

@Composable
internal fun ObdVehicleSetup(
    prefs: GarageAidPreferences, connection: ObdConnectionState, adapterLabel: String,
    openConnection: () -> Unit, openSnapshots: () -> Unit, close: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val account = prefs.accountKey
    val adapterScope = prefs.obdScope
    val viewRevision = prefs.appViewRevision
    val carsStore = remember(account) { VehicleStore(context, account) }
    val capabilities = remember(account) { ObdSetupCapabilities(context, account) }
    var step by remember { mutableStateOf(VehicleStep.TEST) }
    var result by remember { mutableStateOf<ObdSetupDiscovery?>(null) }
    var testedTarget by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var saving by remember { mutableStateOf(false) }
    val recording by ObdMonitoringService.active.collectAsState()
    val starting by ObdMonitoringService.starting.collectAsState()
    val recordingBusy = recording != null || starting != null
    var error by remember { mutableStateOf("") }
    var noReply by remember { mutableStateOf(false) }
    var vin by remember { mutableStateOf("") }
    var vinSource by remember { mutableStateOf("") }
    var confirmedWarning by remember(vin) { mutableStateOf(false) }
    var cars by remember { mutableStateOf<List<ObdVehicle>?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf<ObdVehicle?>(null) }
    var make by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }
    val recordId = remember(vin) { UUID.randomUUID().toString() }

    fun current() = prefs.accountKey == account && prefs.obdScope == adapterScope &&
        prefs.appViewRevision == viewRevision && connection.ready && connection.fingerprint == testedTarget
    fun test() {
        if (job != null || ObdMonitoringService.sourceBusy) return
        connection.refresh()
        if (!connection.ready) return
        val requested = connection.fingerprint
        result = null
        chosen = null
        cars = null
        selectedId = null
        error = ""
        noReply = false
        testedTarget = requested
        job = scope.launch {
            try {
                val discovery = ObdReader.discoverForSetup(connection.connector())
                check(current()) { "The adapter changed. Test the vehicle again." }
                if (discovery.support.isEmpty()) noReply = true
                else {
                    result = discovery
                    vin = discovery.vin.orEmpty()
                    vinSource = if (vin.isEmpty()) "" else "Read from the vehicle"
                    step = if (vin.isEmpty()) VehicleStep.IDENTIFY else VehicleStep.CONFIRM
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                error = e.obdMessage("Could not test the vehicle. Check its power and adapter connection, then try again.")
            } finally { job = null }
        }
    }
    LaunchedEffect(connection.fingerprint, connection.ready) {
        if (testedTarget != null && !current()) {
            job?.cancel()
            testedTarget = null
            result = null
            chosen = null
            step = VehicleStep.TEST
            error = "The adapter connection changed. Test the vehicle again."
        }
    }
    fun back() {
        if (saving) return
        if (job != null) { job?.cancel(); return }
        error = ""
        step = when (step) {
            VehicleStep.TEST -> { close(); return }
            VehicleStep.IDENTIFY -> VehicleStep.TEST
            VehicleStep.REVIEW, VehicleStep.CARS, VehicleStep.TYPE, VehicleStep.SCAN, VehicleStep.CONFIRM -> VehicleStep.IDENTIFY
            VehicleStep.ADD -> VehicleStep.CONFIRM
        }
    }
    fun loadCars() {
        cars = null
        selectedId = null
        error = ""
        step = VehicleStep.CARS
    }
    LaunchedEffect(step) {
        if (step == VehicleStep.CARS) {
            try { cars = withContext(Dispatchers.IO) { carsStore.vehicles() } }
            catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                error = "Could not open saved cars. Go back and try again."
            }
        }
    }
    fun confirmVin() {
        if (!VinText.valid(vin) || saving || !current()) return
        saving = true
        error = ""
        scope.launch {
            try {
                val matches = withContext(Dispatchers.IO) { carsStore.vehicles().filter { it.vin == vin } }
                if (!current()) return@launch
                when (matches.size) {
                    0 -> step = VehicleStep.ADD
                    1 -> { chosen = matches.single(); step = VehicleStep.REVIEW }
                    else -> { loadCars(); error = "More than one saved car has this VIN. Choose the car that is connected." }
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                error = "Could not match the VIN to saved cars. Try again."
            } finally { saving = false }
        }
    }
    fun addCar() {
        if (saving || !current()) return
        val candidate = runCatching { ObdVehicle.profile(recordId, make, model, year.toIntOrNull() ?: 0, vin, "") }
            .getOrElse { error = "Check the make, model and year."; return }
        saving = true
        scope.launch {
            try {
                val car = withContext(Dispatchers.IO) { carsStore.addFromSetup(candidate) }
                if (!current()) return@launch
                CarFilesDocumentsProvider.notify(context, prefs, car.id)
                chosen = car
                step = VehicleStep.REVIEW
                error = ""
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                error = e.userMessage("Could not add this car. Try again.")
            } finally { saving = false }
        }
    }
    fun done() {
        val discovery = result ?: return
        if (saving || !current()) return
        val car = chosen
        if (car == null) {
            close()
            return
        }
        val target = connection.retryIdentity
        saving = true
        error = ""
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(carsStore.vehicles().any { it == car }) { "The saved car changed. Choose the car again." }
                    capabilities.save(car, target, discovery)
                }
                if (!current()) return@launch
                prefs.workingVehicleId = car.id
                close()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                error = e.userMessage("Could not save supported readings. Try again.")
            } finally { saving = false }
        }
    }
    UiLocation("${LocalUiBasePath.current}/vehicle-setup/${step.name.lowercase()}", step.title,
        "Adapter vehicle setup. Start a vehicle test only from the local test control.")
    WorkspaceUpHandler(::back)
    if (step == VehicleStep.SCAN) {
        VinScannerScreen(prefs, { value, source ->
            vin = value
            vinSource = source
            step = VehicleStep.CONFIRM
        }, ::back)
        return
    }
    val warning = VinText.warning(vin)
    RecoveryPage(::back, onUp = ::back) {
        DongleScaffold(step.title, ::back, progress = step.number / 4f, scrollKey = step, contentTopPadding = 22.dp, footer = {
            when (step) {
                VehicleStep.TEST -> when {
                    job != null -> TaskAction({ job?.cancel() }, label = "Cancel test", primary = false)
                    !connection.ready -> DongleAction("Connection settings", onClick = openConnection)
                    else -> DongleAction(if (noReply || error.isNotEmpty()) "Try again" else "Test vehicle connection",
                        !recordingBusy, localConsent = true, onClick = ::test)
                }
                VehicleStep.TYPE -> DongleAction("Continue", VinText.valid(vin)) {
                    vinSource = "Entered by you"
                    step = VehicleStep.CONFIRM
                }
                VehicleStep.CONFIRM -> DongleAction("Use this VIN", !saving && VinText.valid(vin) &&
                    (warning == null || confirmedWarning), onClick = ::confirmVin)
                VehicleStep.CARS -> DongleAction("Use this car", selectedId != null) {
                    chosen = cars?.firstOrNull { it.id == selectedId }
                    if (chosen != null) step = VehicleStep.REVIEW
                }
                VehicleStep.ADD -> DongleAction("Add car", !saving && make.isNotBlank() && model.isNotBlank() &&
                    year.toIntOrNull() in 1886..2099, localConsent = true, onClick = ::addCar)
                VehicleStep.REVIEW -> DongleAction("Done", !saving, onClick = ::done)
                else -> Unit
            }
        }) {
            Text("${step.number} of 4 · ${step.label}", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (error.isNotBlank()) DongleNote(error, error = true)
            when (step) {
                VehicleStep.TEST -> when {
                    job != null -> {
                        SetupHeading("Looking for vehicle replies", "Keep the adapter connected while GarageAid checks the VIN and supported readings.")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    noReply -> SetupHeading("Your car didn’t reply", "Check adapter power and the vehicle’s ignition instructions, then try again.")
                    else -> {
                        SetupHeading("Check what the car shares", "Park safely and follow your vehicle’s ignition instructions.")
                        ConnectionDiagram(connection.draft.transport == "usb")
                        if (adapterLabel.isNotBlank()) Text(adapterLabel, style = MaterialTheme.typography.titleMedium)
                        if (recordingBusy) DongleNote("Stop the vehicle recording before running a test.", error = true)
                        DongleDisclosure("What the test does") {
                            Text("Checks for a VIN and the live readings advertised by the vehicle’s responding controllers.")
                        }
                        DongleDisclosure("Diagnostic snapshots") {
                            SettingRow(R.drawable.ui_obd, "Read or open a saved snapshot", "", openSnapshots)
                        }
                    }
                }
                VehicleStep.IDENTIFY -> {
                    SetupHeading("Which car is connected?", if (result?.vin == null)
                        "The car replied without a usable VIN. Identify it to keep the readings with the right car." else "")
                    SettingRow(R.drawable.ui_photo, "Scan VIN", "Use this device’s camera", { step = VehicleStep.SCAN })
                    HorizontalDivider()
                    SettingRow(R.drawable.ui_edit, "Type VIN", "Enter the 17 characters", { vin = ""; step = VehicleStep.TYPE })
                    HorizontalDivider()
                    SettingRow(R.drawable.ui_car, "Choose a saved car", "", ::loadCars)
                }
                VehicleStep.TYPE -> {
                    SetupHeading("Enter the VIN", "Look at the base of the windshield or the driver’s door frame.")
                    OutlinedTextField(vin, { vin = VinText.normalize(it) }, label = { Text("VIN") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), supportingText = { Text("17 letters and digits. I, O and Q are excluded.") },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
                }
                VehicleStep.CONFIRM -> {
                    SetupHeading(if (vinSource == "Read from the vehicle") "Confirm the reported VIN" else "Check every character",
                        "Compare it with the VIN on your car.")
                    Text(vin, style = MaterialTheme.typography.titleLarge)
                    if (warning != null && VinText.valid(vin)) {
                        Text(warning, color = MaterialTheme.colorScheme.error)
                        Row {
                            Checkbox(confirmedWarning, { confirmedWarning = it }, enabled = !saving)
                            Text("I checked the VIN against the original marking", modifier = Modifier.padding(top = 12.dp))
                        }
                    }
                    TextButton(onClick = ::back, enabled = !saving) { Text("Identify the car another way") }
                }
                VehicleStep.CARS -> {
                    if (cars == null && error.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (cars?.isEmpty() == true) {
                        Text("There are no saved cars. Scan or type its VIN to add one.")
                        TextButton(onClick = ::back) { Text("Identify the car another way") }
                    }
                    cars.orEmpty().forEach { car ->
                        DeviceChoice("${car.year} ${car.name}", car.vin.takeIf(String::isNotEmpty)?.let {
                            "VIN ending ${it.takeLast(6)}"
                        }.orEmpty(), selectedId == car.id) { selectedId = car.id }
                    }
                }
                VehicleStep.ADD -> {
                    SetupHeading("Add this car", "Enter the make, model and year for the confirmed VIN.")
                    Text(vin, style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(make, { make = it.take(64) }, label = { Text("Make") }, singleLine = true, enabled = !saving)
                    OutlinedTextField(model, { model = it.take(64) }, label = { Text("Model") }, singleLine = true, enabled = !saving)
                    OutlinedTextField(year, { year = it.filter { c -> c in '0'..'9' }.take(4) }, label = { Text("Year") },
                        singleLine = true, enabled = !saving, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                VehicleStep.REVIEW -> {
                    chosen?.let { SetupHeading("${it.year} ${it.name}", adapterLabel) }
                    if (chosen == null) Text("These results won’t be saved to a car.", style = MaterialTheme.typography.bodyMedium)
                    result?.let { discovery ->
                        if (discovery.incompleteSupport) DongleNote("Some support replies were incomplete. This list shows the readings confirmed so far.")
                        val metrics = discovery.support.keys.flatMap(discovery::readings).distinct()
                        if (metrics.isEmpty()) Text("The vehicle replied, but did not advertise a live reading GarageAid recognizes.")
                        else metrics.take(3).forEach { metric ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                GarageAidIcon(R.drawable.ui_check, tint = MaterialTheme.colorScheme.primary)
                                Text(metric.name, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        DongleDisclosure("Readings by controller") {
                            discovery.support.keys.forEach { ecu ->
                                Text("ECU ${ecu.address} · Protocol ${ecu.protocol}", style = MaterialTheme.typography.titleSmall)
                                val advertised = discovery.readings(ecu)
                                if (advertised.isEmpty()) Text("No recognized live readings confirmed.")
                                else advertised.forEach { Text(it.name) }
                            }
                        }
                    }
                }
                VehicleStep.SCAN -> Unit
            }
            if (step == VehicleStep.IDENTIFY || step == VehicleStep.TYPE || step == VehicleStep.CONFIRM) {
                TextButton(onClick = {
                    if (!saving && current()) {
                        chosen = null
                        error = ""
                        step = VehicleStep.REVIEW
                    }
                }, enabled = !saving, modifier = Modifier.heightIn(min = 48.dp)
                    .uiHelp("Review supported readings without linking them to a saved car.", name = "Skip VIN")) {
                    Text("Skip VIN")
                }
            }
        }
    }
}
