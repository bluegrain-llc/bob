package com.bluegrain.garageaid

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.UUID

@Composable internal fun ObdSettings(prefs: GarageAidPreferences, dismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val account = prefs.accountKey
    val connection = remember(account) { ObdConnectionState(context, prefs, scope) }
    val tick = readinessRevision()
    var readings by rememberSaveable(account) { mutableStateOf(false) }
    val pages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    LaunchedEffect(connection, ObdGuide.invitationRevision) {
        if (ObdGuide.requested(account)) readings = false
    }
    LaunchedEffect(tick, connection) { connection.refresh() }
    DisposableEffect(connection) {
        val listener = ObdUsb.watch(context) { connection.refresh() }
        onDispose { listener.close(); connection.cancel() }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(connection, lifecycle, readings) {
        fun sync() {
            if (!readings && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) ObdGuide.attach(account, connection)
            else ObdGuide.detach(connection)
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ -> sync() }
        lifecycle.addObserver(observer); sync()
        onDispose { lifecycle.removeObserver(observer); ObdGuide.detach(connection); connection.dismissGuideProposal() }
    }
    if (readings) pages.SaveableStateProvider("readings:$account") {
        ObdReadings(prefs, connection) { readings = false }
    } else ObdDongleSetup(prefs, connection, { connection.cancel(); dismiss() }, { readings = true })
}

private enum class ReadingPage(val title: String) {
    VEHICLE("Choose a vehicle"), ADD("Add a vehicle"), PREPARE("Test vehicle connection"),
    RESULTS("Vehicle test results"), PLAN("Review read plan"), CAPTURE("Saved capture"), HELP("Vehicle setup help")
}

@Composable private fun ObdReadings(prefs: GarageAidPreferences, connection: ObdConnectionState, dismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val account = prefs.accountKey
    val store = remember(account) { ObdCaptureStore(context, account) }
    var page by rememberSaveable(account) { mutableStateOf(ReadingPage.VEHICLE) }
    var helpReturn by rememberSaveable(account) { mutableStateOf(ReadingPage.VEHICLE) }
    var dataset by rememberSaveable(account) { mutableStateOf(prefs.obdDataset) }
    var year by rememberSaveable(account) { mutableStateOf(prefs.obdYear.toString()) }
    var name by rememberSaveable(account) { mutableStateOf("") }
    var selectedId by rememberSaveable(account) { mutableStateOf("") }
    var cars by remember(account) { mutableStateOf(emptyList<ObdVehicle>()) }
    var models by remember(account) { mutableStateOf(emptyList<String>()) }
    var modelMenu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // Live support is deliberately not restored across activity/process recreation.
    var discovered by remember { mutableStateOf<ObdDiscovery?>(null) }
    var ecu by remember { mutableStateOf<ObdEcu?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var reportsOpen by rememberSaveable { mutableStateOf(false) }
    var pending by remember(account) { mutableStateOf<JSONObject?>(null) }
    var retryContext by remember(account) { mutableStateOf<Pair<String, String?>?>(null) }
    var detailsExpanded by rememberSaveable(account, pending?.toString()) { mutableStateOf(false) }
    var uploadState by remember(account) { mutableStateOf<JSONObject?>(null) }
    var uploadLoaded by remember(account) { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var syncStatus by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val selected = cars.firstOrNull { it.id == selectedId }
    val adapterReady = connection.ready && connection.savedCurrent
    val recovery = pending?.let { ObdCaptureRecovery(it) }
    val retryTarget = retryContext?.takeIf { it.first == pending?.toString() }?.second
    val retryEcu = pending?.let { obdRetryEcu(it, retryTarget, connection.retryIdentity, selected) }
    fun connector(): ObdConnector = connection.connector()
    LaunchedEffect(pending) {
        retryContext = null
        uploadLoaded = false
        retryContext = pending?.let { capture -> withContext(Dispatchers.IO) { capture.toString() to store.retryTarget(capture) } }
        uploadState = pending?.let { withContext(Dispatchers.IO) { store.uploadState(it) } }
        uploadLoaded = true
    }
    LaunchedEffect(connection.fingerprint, adapterReady, selectedId) { discovered = null; ecu = null }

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
            if (selectedId.isEmpty()) selectedId = cars.firstOrNull()?.id.orEmpty()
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
            val saved = withContext(Dispatchers.IO) { store.vehicles() to store.load() }
            cars = saved.first; pending = saved.second
            if (selectedId.isEmpty()) selectedId = cars.firstOrNull()?.id.orEmpty()
            loaded = true
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive(); error = true
            status = "Could not open local records. Close OBD-II and try again."
        }
    }
    fun saveCar() {
        val car = try { ObdVehicle(UUID.randomUUID().toString(), name.trim(), dataset.trim(), year.toIntOrNull() ?: 0) } catch (_: Exception) {
            error = true; status = "Enter a name, a hyphenated model identifier using Latin letters, and a year from 2000 to 2099."; return
        }
        busy = true
        job = scope.launch {
            try {
                check(prefs.accountKey == account)
                val updated = listOf(car) + cars
                withContext(Dispatchers.IO) { store.saveVehicles(updated) }
                cars = updated; selectedId = car.id; name = ""
                prefs.obdDataset = car.dataset; prefs.obdYear = car.year
                error = false; status = "Vehicle saved on your phone. Synchronization or upload registers it with GarageAid."
                page = ReadingPage.VEHICLE
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive(); error = true; status = e.obdMessage("Could not save the vehicle. Try again.")
            } finally { busy = false }
        }
    }
    fun discover() {
        val car = selected ?: return
        if (!connection.ready || busy) return
        val target = connection.fingerprint
        busy = true; error = false; ecu = null; discovered = null
        status = "Connecting to the adapter and checking ECU support…"
        job = scope.launch {
            try {
                val found = ObdReader.discover(connector(), onRetained = { read ->
                    pending = withContext(Dispatchers.IO) { store.save(car, read) }
                    if (read.interrupted) status = "Discovery stopped. Raw setup attempts are saved on your phone."
                })
                check(connection.fingerprint == target && prefs.accountKey == account) { "The adapter changed. Run a new vehicle test." }
                discovered = found
                status = if (found.ecus.isEmpty()) "No complete ECU support replies. Check vehicle power and the adapter, then test again."
                    else "ECU support replies received. Select the ECU to read."
                page = ReadingPage.RESULTS
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive(); error = true
                status = e.obdMessage("Could not test the vehicle. Check its power and adapter connection, then try again.")
            } finally { busy = false }
        }
    }
    fun read(retry: Boolean) {
        val car = selected ?: return
        connection.refresh()
        val selectedEcu = (if (retry) pending?.let { obdRetryEcu(it, retryTarget, connection.retryIdentity, car) } else ecu) ?: return
        if (!connection.ready || !connection.savedCurrent || busy || prefs.accountKey != account) return
        val target = connection.fingerprint
        val retryIdentity = connection.retryIdentity
        busy = true; error = false; status = "Connecting to the adapter…"
        job = scope.launch {
            try {
                ObdReader.snapshot(connector(), selectedEcu,
                    progress = { message -> scope.launch { status = message } },
                    onRetained = { partial ->
                        val saved = withContext(Dispatchers.IO) { store.save(car, partial, retryIdentity) }
                        if (prefs.accountKey == account) {
                            pending = saved
                            page = ReadingPage.CAPTURE
                        }
                    })
                check(connection.fingerprint == target && prefs.accountKey == account) { "The adapter changed. Run a new vehicle test." }
                error = false
                status = ""
                page = ReadingPage.CAPTURE
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive(); error = true
                status = e.obdMessage("Could not read the adapter. Check its profile, permissions, connection and power.")
            } finally { busy = false }
        }
    }
    fun back() {
        if (busy) { job?.cancel(); status = "Stopped waiting. Received evidence is kept; no operation was repeated."; return }
        status = ""; error = false
        page = when (page) {
            ReadingPage.VEHICLE -> { dismiss(); return }
            ReadingPage.ADD, ReadingPage.PREPARE, ReadingPage.CAPTURE -> ReadingPage.VEHICLE
            ReadingPage.RESULTS -> ReadingPage.PREPARE
            ReadingPage.PLAN -> ReadingPage.RESULTS
            ReadingPage.HELP -> helpReturn
        }
    }
    if (reportsOpen) { ObdReports(prefs, pending, cars) { reportsOpen = false }; return }
    RecoveryPage(::back) {
        key(page) {
        DongleScaffold(page.title, ::back, help = if (page != ReadingPage.HELP) ({ helpReturn = page; page = ReadingPage.HELP }) else null,
            footer = {
                if (busy || syncing) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (busy) OutlinedButton(onClick = { job?.cancel(); status = "Stopped waiting. Received evidence is kept." }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancel waiting; keep evidence") }
                } else when (page) {
                    ReadingPage.VEHICLE -> DongleAction("Continue with this vehicle", loaded && selected != null) { status = ""; page = ReadingPage.PREPARE }
                    ReadingPage.ADD -> DongleAction("Save vehicle on phone", loaded, ::saveCar)
                    ReadingPage.PREPARE -> if (adapterReady) DongleAction("Test vehicle connection", loaded && selected != null, ::discover)
                        else DongleAction("Review adapter connection", onClick = dismiss)
                    ReadingPage.RESULTS -> if (discovered != null && discovered!!.ecus.isNotEmpty()) DongleAction("Review read plan", ecu != null) { status = ""; page = ReadingPage.PLAN }
                        else DongleAction("Return to vehicle test") { page = ReadingPage.PREPARE }
                    ReadingPage.PLAN -> if (ecu != null && adapterReady) DongleAction("Read and save on phone", loaded) { read(false) }
                        else DongleAction("Return to vehicle test") { page = ReadingPage.PREPARE }
                    ReadingPage.CAPTURE -> {
                        if (recovery?.interrupted == true) {
                            if (retryEcu != null && adapterReady) {
                                DongleAction("Retry snapshot", loaded) { read(true) }
                                TextButton(onClick = { status = ""; page = ReadingPage.PREPARE }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Test vehicle connection again") }
                            }
                            else DongleAction(if (adapterReady) "Test vehicle connection again" else "Review adapter connection", loaded) {
                                if (adapterReady) { status = ""; page = ReadingPage.PREPARE } else dismiss()
                            }
                        }
                        OutlinedButton(onClick = { status = ""; page = ReadingPage.VEHICLE }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Return to vehicles") }
                    }
                    ReadingPage.HELP -> OutlinedButton(onClick = ::back, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Return to vehicle setup") }
                }
            }) {
            if (status.isNotBlank()) DongleNote(status, error)
            when (page) {
                ReadingPage.VEHICLE -> {
                    DongleHeading("Which vehicle are you working on?", "Choose a saved vehicle or add one. Nothing is read from the adapter on this page.")
                    if (!loaded && !error) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (loaded && cars.isEmpty()) DongleNote("No saved vehicles yet. Add a name, model and year to label your captures.")
                    cars.forEach { car -> DeviceChoice(car.name, "${car.dataset} · ${car.year}", selectedId == car.id, !busy && !syncing) { selectedId = car.id } }
                    OutlinedButton(onClick = { status = ""; page = ReadingPage.ADD }, enabled = loaded && !busy && !syncing, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Add a vehicle") }
                    if (pending != null) SettingRow(R.drawable.ui_obd, "Latest saved capture", "Open local evidence and upload status", { page = ReadingPage.CAPTURE })
                    SettingRow(R.drawable.ui_devices, "Problem reports", "Review existing reports", { reportsOpen = true }, loaded && !busy && !syncing)
                    HorizontalDivider()
                    Text("Sync registers locally saved vehicles with GarageAid and downloads your vehicle list and model catalog. It needs internet access.", style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = loaded && !busy && !syncing && prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank(), onClick = { scope.launch { refresh() } }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Sync vehicles and model catalog") }
                    if (syncStatus.isNotBlank()) Text(syncStatus, style = MaterialTheme.typography.bodySmall)
                }
                ReadingPage.ADD -> {
                    DongleHeading("Label this vehicle", "These details organize saved captures. They do not verify compatibility or vehicle identity.")
                    OutlinedTextField(name, { name = it.take(64) }, label = { Text("Vehicle name") }, placeholder = { Text("Customer name or order number") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(dataset, { dataset = it.take(128) }, label = { Text("Make and model") }, supportingText = { Text("Catalog identifier, for example Toyota-Camry") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (models.isNotEmpty()) Box {
                        TextButton(onClick = { modelMenu = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose from catalog") }
                        DropdownMenu(modelMenu, { modelMenu = false }) { models.forEach { model -> DropdownMenuItem(text = { Text(model) }, onClick = { dataset = model; modelMenu = false }) } }
                    }
                    OutlinedTextField(year, { year = it.take(4) }, label = { Text("Model year (2000–2099)") }, enabled = !busy, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                    Text("Saved locally in this account. You can synchronize later.", style = MaterialTheme.typography.bodySmall)
                }
                ReadingPage.PREPARE -> {
                    DongleHeading("Check the vehicle before reading", "This test opens a fresh adapter connection and requests ECU support. Pairing or saved settings alone do not confirm vehicle communication.")
                    selected?.let { DongleNote("${it.name} · ${it.dataset} · ${it.year}") }
                    Text("1. Park safely and keep the vehicle stationary.")
                    Text("2. Plug the adapter firmly into the vehicle’s OBD port and check its power light.")
                    Text("3. Switch the ignition on as the adapter and vehicle instructions require. The engine usually does not need to run for this test.")
                    DongleNote(if (adapterReady) "Adapter setup is ready for a test. Vehicle communication has not been verified." else "Adapter access needs attention. Your vehicle and captures are kept.", !adapterReady)
                    Text("Raw setup attempts are retained locally, including interrupted attempts. No capture is uploaded by this test.", style = MaterialTheme.typography.bodySmall)
                }
                ReadingPage.RESULTS -> {
                    DongleHeading("Choose an ECU", "ECU means the vehicle’s electronic control unit. These addresses come from support replies; they do not verify model fitment.")
                    val result = discovered
                    if (result == null) DongleNote("This session’s vehicle test is no longer current. Run a new test; nothing restarts automatically.", true)
                    else {
                        Text("Reported protocol: ${result.protocol}", style = MaterialTheme.typography.titleMedium)
                        if (result.ecus.isEmpty()) DongleNote("No complete ECU support replies received. Check ignition, adapter power and connection.", true)
                        result.ecus.forEach { candidate -> DeviceChoice("ECU ${candidate.address}", "Protocol ${candidate.protocol}", ecu == candidate, !busy) { ecu = candidate } }
                    }
                }
                ReadingPage.PLAN -> {
                    DongleHeading("A bounded diagnostic snapshot", "Read the supported parameters below once and save the replies on your phone. Unsupported or unfinished requests remain labeled in the capture.")
                    ecu?.let { DongleNote("ECU ${it.address} · protocol ${it.protocol}") }
                    Text("Fault-code status, stored/pending codes, vehicle identification and calibration, supported freeze-frame data, and the parameters below:", style = MaterialTheme.typography.bodyMedium)
                    ObdPlan.metrics.forEach { Text(it.name, style = MaterialTheme.typography.bodyMedium) }
                    Text("This action does not clear fault codes or upload data. Sending the saved capture requires another action.", style = MaterialTheme.typography.bodySmall)
                }
                ReadingPage.CAPTURE -> {
                    if (pending == null) DongleNote("No local capture is available.")
                    if (pending != null) {
                        recovery?.let { saved ->
                            DongleHeading(saved.title, saved.explanation)
                            if (saved.interrupted) {
                                DongleNote(saved.recovery, true)
                                if (retryEcu != null && adapterReady) Text("Retry uses the same vehicle and previously selected ECU. It opens a fresh connection and checks protocol and ECU support again.", style = MaterialTheme.typography.bodySmall)
                                else Text("Test again to select a current ECU. Adapter changes or missing retry context require a new test.", style = MaterialTheme.typography.bodySmall)
                            }
                            Text(saved.parameterSummary, style = MaterialTheme.typography.titleMedium)
                            Text(saved.protocolSummary, style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { detailsExpanded = !detailsExpanded }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(if (detailsExpanded) "Hide capture details" else "Show capture details")
                            }
                            if (detailsExpanded) {
                                saved.failure.takeIf { it.isNotBlank() }?.let { Text("Reader: $it", style = MaterialTheme.typography.bodySmall) }
                                Text("Setup command attempts retained: ${saved.setup.length()}", style = MaterialTheme.typography.titleSmall)
                                for (index in 0 until saved.setup.length()) {
                                    val attempt = saved.setup.getJSONObject(index)
                                    Text("${attempt.optString("command")} · ${if (attempt.optBoolean("complete")) "complete reply" else "unfinished reply"}", style = MaterialTheme.typography.titleSmall)
                                    Text(attempt.optString("text").trim().replace('\r', '\n').ifBlank { "No response received" }, style = MaterialTheme.typography.bodySmall)
                                }
                                val rows = saved.acquisition.optJSONArray("results")
                                for (index in 0 until (rows?.length() ?: 0)) {
                                    val row = rows!!.getJSONObject(index)
                                    val label = ObdPlan.metrics.firstOrNull { it.request == row.optString("request") }?.name ?: row.optString("request")
                                    Text("$label: ${row.optString("status").replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        Text(pending!!.getJSONObject("vehicle").let { v ->
                            val carName = cars.firstOrNull { it.reference == v.getString("reference") }?.name
                            "Latest capture: ${carName ?: v.getString("reference")} · ${v.getString("dataset")} · ${v.getInt("year")} · ${pending!!.getJSONArray("events").length()} replies"
                        }, style = MaterialTheme.typography.bodySmall)
                        if (!uploadLoaded) Text("Checking locally saved upload status…")
                        else if (uploadState?.optString("status") == "complete") Text("Upload confirmed. The local copy is retained. No second upload was sent.")
                        else OutlinedButton(enabled = loaded && uploadLoaded && !busy && !syncing && prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                            val capture = pending ?: return@OutlinedButton
                            val prior = uploadState
                            busy = true; error = false; status = if (prior != null) "Checking the existing upload…" else "Sending the saved capture…"
                            job = scope.launch {
                                val client = BackendClient(prefs)
                                try {
                                    check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
                                    if (prior != null && prior.optString("status") != "not_found") {
                                        val checked = JSONObject(withTimeout(5000) { client.json("/v1/diagnostics/capture-uploads/${prior.getString("id")}") })
                                        if (checked.optString("status") == "complete") {
                                            withContext(Dispatchers.IO) { store.uploadAccepted(capture, prior, checked.getJSONObject("receipt")) }
                                            uploadState = withContext(Dispatchers.IO) { store.uploadState(capture) }
                                            status = "Original upload confirmed. No second upload was sent."
                                        } else if (checked.optString("status") == "not_found") {
                                            withContext(Dispatchers.IO) { store.uploadMissing(capture, prior) }
                                            uploadState = withContext(Dispatchers.IO) { store.uploadState(capture) }
                                            status = "The server has no accepted upload for this request. You can explicitly retry the saved capture; its original request ID is kept."
                                        } else status = "Upload outcome is not confirmed. The capture is saved locally; no upload was repeated."
                                        return@launch
                                    }
                                    val reference = capture.getJSONObject("vehicle").getString("reference")
                                    if (reference.startsWith("vehicle:")) {
                                        val car = cars.firstOrNull { it.reference == reference } ?: throw IllegalStateException("The capture car was not found. Refresh the list.")
                                        client.json("/v1/diagnostics/vehicles", car.json())
                                    }
                                    check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
                                    val operation = withContext(Dispatchers.IO) { if (prior != null) store.resumeUpload(capture, prior) else store.beginUpload(capture) }
                                    uploadState = operation
                                    val receipt = JSONObject(client.json("/v1/diagnostics/captures?upload_id=${operation.getString("id")}", capture))
                                    withContext(Dispatchers.IO) { store.uploadAccepted(capture, operation, receipt) }
                                    uploadState = withContext(Dispatchers.IO) { store.uploadState(capture) }
                                    status = "The capture is available to GarageAid for analysis. ID: ${receipt.getString("capture_id")}. The local copy is retained."
                                } catch (e: Exception) {
                                    currentCoroutineContext().ensureActive(); error = true; status = e.obdMessage("The result is not confirmed. Check upload status before another attempt. The local capture is safe.")
                                } finally { client.close(); busy = false }
                            }
                        }) { Text(when (uploadState?.optString("status")) { null -> "Send capture to GarageAid"; "not_found" -> "Retry saved capture upload"; else -> "Check upload status" }) }
                    }

                }
                ReadingPage.HELP -> {
                    DongleHeading("Help with vehicle setup", "Use the local steps to select a vehicle, test ECU support, review the read plan and save evidence. AI explanations cannot start a read or upload.")
                    val saved = recovery.takeIf { helpReturn == ReadingPage.CAPTURE }
                    if (saved?.interrupted == true) {
                        DongleNote("${saved.title}. ${saved.explanation}", true)
                        Text(saved.recovery)
                    } else Text("Check vehicle power, test ECU support, select an ECU and review the read plan before reading. Pairing alone does not confirm vehicle communication.")
                    ObdSetupHelp(prefs, saved?.recovery) {
                        connection.snapshot().put("operation_status", status.ifBlank { saved?.title.orEmpty() })
                            .put("vehicle_page", helpReturn.name).also { state -> saved?.let { state.put("saved_capture", it.helpSnapshot()) } }
                    }
                }
            }
        }
        }
    }
}

internal fun Exception.obdMessage(fallback: String): String =
    if (this is ObdTransportException) message ?: fallback else userMessage(fallback)
