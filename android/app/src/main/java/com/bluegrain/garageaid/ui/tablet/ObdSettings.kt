package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

@Composable internal fun ObdSettings(prefs: GarageAidPreferences, dismiss: () -> Unit, openVehicles: () -> Unit,
    registryRequested: Boolean = false,
    consumeRegistryRequest: () -> Unit = {},
    openMetrics: () -> Unit, setupRunRequested: String? = null, consumeSetupRequest: () -> Unit = {}) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val account = prefs.accountKey
    var vehicle by remember(account) { mutableStateOf<ObdVehicle?>(null) }
    var selectionLoaded by remember(account) { mutableStateOf(false) }
    LaunchedEffect(account) {
        try { vehicle = withContext(Dispatchers.IO) { VehicleStore(context, account).workingVehicle(prefs) } }
        catch (e: Exception) { currentCoroutineContext().ensureActive(); GarageAidRuntime.status("Saved cars could not be loaded. OBD remains available without a car.") }
        finally { selectionLoaded = true }
    }
    var adapterRevision by remember(account) { mutableIntStateOf(0) }
    val viewRevision = prefs.appViewRevision
    val workshop = UiAvailability.WORKSHOP_ONLY.allows(prefs.appView)
    var adapterOpen by rememberSaveable(account, workshop) { mutableStateOf(!workshop) }
    LaunchedEffect(setupRunRequested) {
        if (setupRunRequested != null) adapterOpen = true
    }
    LaunchedEffect(registryRequested) {
        if (registryRequested) {
            if (workshop) adapterOpen = false
            consumeRegistryRequest()
        }
    }
    LaunchedEffect(account, viewRevision, ObdGuide.invitationRevision) {
        if (workshop && ObdGuide.requested(prefs) && prefs.selectedWorkshopAdapter.isNotBlank()) adapterOpen = true
    }
    if (workshop) remember(account) { prefs.migrateWorkshopAdapter(); true }
    val pages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val linkResults = remember(account, viewRevision) { mutableStateMapOf<String, Pair<String, AdapterLinkCheck>>() }
    if (workshop && !adapterOpen) {
        pages.SaveableStateProvider("adapters:$account") {
            WorkshopAdapters(prefs, dismiss, linkResult = { row ->
                linkResults[row.id]?.takeIf { it.first == row.settings.target }?.second
            }) { adapterRevision++; adapterOpen = true }
        }
        return
    }
    val adapterScope = prefs.obdScope
    val registrationId = prefs.selectedWorkshopAdapter.takeIf { workshop }.orEmpty()
    val connection = remember(adapterScope, adapterRevision, viewRevision) {
        ObdConnectionState(context, prefs, scope, linkResults[registrationId])
    }
    if (registrationId.isNotBlank()) LaunchedEffect(connection, registrationId) {
        snapshotFlow { connection.draft.target to connection.linkCheck }.collect { (target, result) ->
            if (result == null) linkResults.remove(registrationId) else linkResults[registrationId] = target to result
        }
    }
    val tick = readinessRevision()
    var evidence by rememberSaveable(adapterScope) { mutableStateOf(false) }
    var vehicleSetup by rememberSaveable(adapterScope) { mutableStateOf(false) }
    var readings by rememberSaveable(adapterScope) { mutableStateOf(false) }
    LaunchedEffect(connection, ObdGuide.invitationRevision) {
        if (ObdGuide.requested(prefs)) { readings = false; evidence = false; vehicleSetup = false }
    }
    LaunchedEffect(setupRunRequested) {
        if (setupRunRequested != null) { readings = false; evidence = false; vehicleSetup = false }
    }
    LaunchedEffect(tick, connection) { connection.refresh() }
    DisposableEffect(connection) {
        val listener = ObdUsb.watch(context) { connection.refresh() }
        onDispose { listener.close(); connection.cancel() }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(connection, lifecycle, readings, evidence, vehicleSetup) {
        fun sync() {
            if (!readings && !evidence && !vehicleSetup && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) ObdGuide.attach(prefs, connection)
            else ObdGuide.detach(connection)
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ -> sync() }
        lifecycle.addObserver(observer); sync()
        onDispose { lifecycle.removeObserver(observer); ObdGuide.detach(connection); connection.dismissGuideProposal() }
    }
    if (evidence) {
        WorkspaceUpHandler { evidence = false }
        ObdEvidenceWorkspace(prefs, vehicle, openVehicles) { evidence = false }
        return
    }
    if (vehicleSetup) {
        val adapter = if (workshop) prefs.workshopAdapters.firstOrNull { it.id == registrationId }?.name.orEmpty()
            else connection.draft.adapter
        ObdVehicleSetup(prefs, connection, adapter,
            openConnection = { connection.navigate(connection.unfinishedPage()); vehicleSetup = false },
            openSnapshots = { if (selectionLoaded) { vehicleSetup = false; readings = true } },
            close = {
                val selected = prefs.workingVehicleId
                scope.launch {
                    try {
                        vehicle = withContext(Dispatchers.IO) { VehicleStore(context, account).vehicles().firstOrNull { it.id == selected } }
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        GarageAidRuntime.status("Saved cars could not be loaded. OBD remains available without a car.")
                    }
                }
                vehicleSetup = false
            })
        return
    }
    if (readings) pages.SaveableStateProvider("readings:$account") {
        ObdReadings(prefs, vehicle, connection, { evidence = true }, openVehicles, openConnection = {
            connection.navigate(connection.unfinishedPage())
            readings = false
        }, openMetrics = openMetrics) { readings = false }
    } else ObdDongleSetup(prefs, connection, { connection.cancel(); if (workshop) adapterOpen = false else dismiss() },
        { vehicleSetup = true }, workshop = workshop, openMetrics = openMetrics,
        setupRunRequested = setupRunRequested, consumeSetupRequest = consumeSetupRequest,
        onRegistrationRemoved = {
            connection.cancel(); linkResults.remove(registrationId); adapterOpen = false
        })
}

private enum class ReadingPage(val title: String) {
    PREPARE("Test vehicle connection"),
    RESULTS("Vehicle test results"), PLAN("Snapshot details"), CAPTURE("Saved capture"), HELP("Vehicle setup help")
}

@Composable private fun ObdReadings(prefs: GarageAidPreferences, vehicle: ObdVehicle?, connection: ObdConnectionState, openEvidence: () -> Unit, openVehicles: () -> Unit, openConnection: () -> Unit, openMetrics: () -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val account = prefs.accountKey
    val store = remember(account) { ObdCaptureStore(context, account) }
    var page by rememberSaveable(account) { mutableStateOf(ReadingPage.PREPARE) }
    var helpReturn by rememberSaveable(account) { mutableStateOf(ReadingPage.PREPARE) }
    UiLocation("${LocalUiBasePath.current}/readings/${page.name.lowercase()}", page.title, "Read plan: ${page.title}. Reading or sending requires its own explicit action.")
    var busy by remember { mutableStateOf(false) }
    // Live support is deliberately not restored across activity/process recreation.
    var discovered by remember { mutableStateOf<ObdDiscovery?>(null) }
    var ecu by remember { mutableStateOf<ObdEcu?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var reportsOpen by rememberSaveable { mutableStateOf(false) }
    var investigation by rememberSaveable(account) { mutableStateOf<String?>(null) }
    var testedCaptureId by rememberSaveable(account, connection.retryIdentity) { mutableStateOf<String?>(null) }
    var pending by remember(account) { mutableStateOf<JSONObject?>(null) }
    var retryContext by remember(account) { mutableStateOf<Pair<String, String?>?>(null) }
    var detailsExpanded by rememberSaveable(account, pending?.toString()) { mutableStateOf(false) }
    var uploadState by remember(account) { mutableStateOf<JSONObject?>(null) }
    var uploadLoaded by remember(account) { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val selected = vehicle
    val adapterReady = connection.ready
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
    LaunchedEffect(connection.fingerprint, adapterReady, vehicle?.id) { discovered = null; ecu = null }

    LaunchedEffect(store, vehicle?.id) {
        try {
            pending = withContext(Dispatchers.IO) { store.latest(vehicle) }
            loaded = true
        } catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.obdMessage("Could not open evidence for this vehicle. Reopen OBD to try again.") }
    }
    fun discover() {
        val car = selected
        if (!connection.ready || busy) return
        val target = connection.fingerprint
        busy = true; error = false; ecu = null; discovered = null
        testedCaptureId = null
        status = "Connecting to the adapter and checking ECU support…"
        job = scope.launch {
            try {
                val found = ObdReader.discover(connector(), onRetained = { read ->
                    val saved = withContext(Dispatchers.IO) { store.save(car, read) }
                    pending = saved
                    if (connection.fingerprint == target && prefs.accountKey == account) testedCaptureId = store.savedId(saved)
                    if (read.interrupted) status = "Discovery stopped. Raw setup attempts are saved on your phone."
                })
                check(connection.fingerprint == target && prefs.accountKey == account) { "The adapter changed. Run a new vehicle test." }
                discovered = found
                status = if (found.ecus.isEmpty()) "No complete ECU support replies. Check vehicle power and the adapter, then test again."
                    else ""
                page = ReadingPage.RESULTS
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive(); error = true
                status = e.obdMessage("Could not test the vehicle. Check its power and adapter connection, then try again.")
            } finally { busy = false }
        }
    }
    fun read(retry: Boolean) {
        val car = selected
        connection.refresh()
        val selectedEcu = (if (retry) pending?.let { obdRetryEcu(it, retryTarget, connection.retryIdentity, car) } else ecu) ?: return
        if (!connection.ready || busy || prefs.accountKey != account) return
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
            ReadingPage.PREPARE -> { dismiss(); return }
            ReadingPage.CAPTURE -> ReadingPage.PREPARE
            ReadingPage.RESULTS -> ReadingPage.PREPARE
            ReadingPage.PLAN -> ReadingPage.RESULTS
            ReadingPage.HELP -> helpReturn
        }
    }
    if (reportsOpen || investigation != null) {
        val closeReports = { reportsOpen = false; investigation = null }
        WorkspaceUpHandler(closeReports)
        val guidedTarget = remember(investigation) { investigation?.let(::JSONObject) }
        if (BuildConfig.OBD_TRIALS_ENABLED && guidedTarget != null) {
            GuidedAdapterSetup(prefs, connection, guidedTarget, closeReports, openMetrics) {
                DongleAction("Connection settings", onClick = { closeReports(); openConnection() })
            }
            return
        }
        val target = investigation?.let(::JSONObject)
        val captureId = target?.optString("local_capture_id")?.takeIf(String::isNotBlank)
        target?.remove("local_capture_id")
        var restored by remember(store, captureId) { mutableStateOf<Result<JSONObject>?>(null) }
        if (captureId != null) LaunchedEffect(store, captureId) {
            restored = withContext(Dispatchers.IO) { runCatching { store.loadSaved(captureId) } }
        }
        if (captureId != null && restored?.isSuccess != true) {
            DongleScaffold("Investigate connection", closeReports) {
                if (restored == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else DongleNote("The saved vehicle test could not be opened. Return to the vehicle test and run a new check.", true)
            }
            return
        }
        val evidence = if (target != null) restored?.getOrNull() else pending
        evidence?.optJSONObject("acquisition")?.optJSONArray("setup_events")?.optJSONObject(0)
            ?.optJSONObject("adapter_evidence")?.optString("package_sha256")?.takeIf(String::isNotBlank)
            ?.let { target?.put("package_sha256", it) }
        ObdReports(prefs, evidence, target, onCheckConnection = if (target != null) ({
            closeReports()
            if (connection.ready) page = ReadingPage.PREPARE else openConnection()
        }) else null, connection = connection, dismiss = closeReports)
        return
    }
    RecoveryPage(::back, onUp = ::back) {
        key(page) {
        DongleScaffold(page.title, ::back, help = if (page != ReadingPage.HELP) ({ helpReturn = page; page = ReadingPage.HELP }) else null,
            footer = {
                if (busy || syncing) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (busy) TaskAction(onClick = { job?.cancel(); status = "Stopped waiting. Received evidence is kept." }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), label = "Cancel waiting; keep evidence", primary = false)
                } else when (page) {
                    ReadingPage.PREPARE -> if (adapterReady) DongleAction("Test vehicle connection", loaded, onClick = ::discover)
                        else DongleAction("Connection settings", onClick = openConnection)
                    ReadingPage.RESULTS -> if (discovered != null && discovered!!.ecus.isNotEmpty()) DongleAction("Snapshot details", ecu != null) { status = ""; page = ReadingPage.PLAN }
                        else DongleAction("Return to vehicle test") { page = ReadingPage.PREPARE }
                    ReadingPage.PLAN -> if (ecu != null && adapterReady) DongleAction("Read and save on phone", loaded, icon = R.drawable.ui_play) { read(false) }
                        else DongleAction("Return to vehicle test") { page = ReadingPage.PREPARE }
                    ReadingPage.CAPTURE -> {
                        if (recovery?.interrupted == true) {
                            if (retryEcu != null && adapterReady) {
                                DongleAction("Retry snapshot", loaded) { read(true) }
                                TaskAction(onClick = { status = ""; page = ReadingPage.PREPARE }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), navigates = true, label = "Test vehicle connection again", primary = false)
                            }
                            else DongleAction(if (adapterReady) "Test vehicle connection again" else "Connection settings", loaded) {
                                if (adapterReady) { status = ""; page = ReadingPage.PREPARE } else openConnection()
                            }
                        }
                        TaskAction(onClick = { status = ""; page = ReadingPage.PREPARE }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), navigates = true, label = "Return to vehicle test", primary = false)
                    }
                    ReadingPage.HELP -> TaskAction(onClick = ::back, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), navigates = true, label = "Return to vehicle setup", primary = false)
                }
            }) {
            if (page == ReadingPage.CAPTURE) pending?.let {
                Text(obdCaptureVehicleLabel(it.getJSONObject("vehicle")), style = MaterialTheme.typography.titleMedium)
            }
            if (status.isNotBlank()) DongleNote(status, error)
            if (!busy && (page == ReadingPage.PREPARE && error || page == ReadingPage.RESULTS && discovered?.ecus?.isEmpty() == true)) {
                TextButton(onClick = {
                    investigation = obdConnectionInvestigation(prefs, connection)
                        .put("local_capture_id", testedCaptureId).toString()
                }, modifier = Modifier.uiNavigates().heightIn(min = 48.dp)) { Text(if (BuildConfig.OBD_TRIALS_ENABLED) "Set up this adapter" else "Investigate connection") }
            }
            when (page) {
                ReadingPage.PREPARE -> {
                    SettingRow(R.drawable.ui_car, "Car", vehicle?.let { "${it.name} · ${it.year}" } ?: "Optional", openVehicles, !busy)
                    ConnectionDiagram(connection.draft.transport == "usb")
                    Text("Park safely, power the adapter and follow the vehicle and adapter instructions for ignition.")
                    DongleDisclosure("What the test does") {
                        Text("Opens a fresh adapter connection and requests ECU support. Received setup replies, including interrupted attempts, are saved on this phone.")
                        Text("The test does not clear faults or upload data.")
                    }
                    DongleDisclosure("Saved evidence and reports") {
                        SettingRow(R.drawable.ui_obd, "Explore OBD evidence", "Overview, signals, faults, readiness and coverage", openEvidence, !busy)
                        if (BuildConfig.OBD_TRIALS_ENABLED && guidedAdapterReportExists(context, prefs, connection)) {
                            DongleAction("Resume adapter setup", !busy) {
                                investigation = obdConnectionInvestigation(prefs, connection).toString()
                            }
                        }
                        if (pending != null) SettingRow(R.drawable.ui_obd, "Latest saved capture", obdCaptureVehicleLabel(pending!!.getJSONObject("vehicle")), { page = ReadingPage.CAPTURE }, !busy)
                        SettingRow(R.drawable.ui_devices, "Problem reports", "Review existing reports", { reportsOpen = true }, loaded && !busy)
                    }
                }
                ReadingPage.RESULTS -> {
                    DongleHeading("Choose an ECU")
                    val result = discovered
                    if (result == null) DongleNote("This session’s vehicle test is no longer current. Run a new test; nothing restarts automatically.", true)
                    else {
                        Text("Reported protocol: ${result.protocol}", style = MaterialTheme.typography.titleMedium)
                        if (result.ecus.isEmpty()) DongleNote("No complete ECU support replies received. Check ignition, adapter power and connection.", true)
                        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            result.ecus.forEach { candidate ->
                                DeviceChoice("ECU ${candidate.address}", "Protocol ${candidate.protocol}", ecu == candidate, !busy) { ecu = candidate }
                            }
                        }
                        DongleDisclosure("About this result") {
                            Text("These addresses come from support replies. They do not identify an installed controller or verify vehicle fitment.")
                        }
                    }
                }
                ReadingPage.PLAN -> {
                    if (ecu == null) DongleNote("Select an ECU from a current vehicle test first.", error = true)
                    else {
                        Text(vehicle?.let { "${it.name} · ${it.year}" } ?: "Unassigned car", style = MaterialTheme.typography.titleMedium)
                        Text("ECU ${ecu!!.address} · Protocol ${ecu!!.protocol}", style = MaterialTheme.typography.bodyMedium)
                        Text("One read, saved on this phone. Missing or unfinished replies remain labeled in the capture.")
                        DongleDisclosure("What will be read") {
                            Text("Supported live signals, fault and readiness replies, freeze-frame data, vehicle identification and calibration.")
                            ObdPlan.metrics.forEach { Text(it.name, style = MaterialTheme.typography.bodyMedium) }
                        }
                        Text("The read does not clear faults or upload data.", style = MaterialTheme.typography.bodySmall)
                    }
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
                            TaskAction(onClick = { detailsExpanded = !detailsExpanded }, modifier = Modifier.heightIn(min = 48.dp), label = if (detailsExpanded) "Hide capture details" else "Show capture details", primary = false)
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
                        Text("Latest capture: ${obdCaptureVehicleLabel(pending!!.getJSONObject("vehicle"))} · ${pending!!.getJSONArray("events").length()} replies", style = MaterialTheme.typography.bodySmall)
                        if (!uploadLoaded) Text("Checking locally saved upload status…")
                        else if (uploadState?.optString("status") == "complete") Text("Upload confirmed. The local copy is retained. No second upload was sent.")
                        else TaskAction(enabled = loaded && uploadLoaded && !busy && !syncing && prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                            val capture = pending ?: return@TaskAction
                            val prior = uploadState
                            busy = true; error = false; status = if (prior != null) "Checking the existing upload…" else "Sending the saved capture…"
                            job = scope.launch {
                                try {
                                    status = when (val upload = sendSavedObdCapture(prefs, account, store, capture, prior)) {
                                        ObdCaptureUploadResult.Confirmed -> "Original upload confirmed. No second upload was sent."
                                        ObdCaptureUploadResult.Missing -> "The server has no accepted upload for this request. You can explicitly retry the saved capture; its original request ID is kept."
                                        ObdCaptureUploadResult.Unconfirmed -> "Upload outcome is not confirmed. The capture is saved locally; no upload was repeated."
                                        is ObdCaptureUploadResult.Sent -> "The capture is available to GarageAid for analysis. ID: ${upload.receipt.getString("capture_id")}. The local copy is retained."
                                    }
                                } catch (e: Exception) {
                                    currentCoroutineContext().ensureActive(); error = true; status = e.obdMessage("The result is not confirmed. Check upload status before another attempt. The local capture is safe.")
                                } finally {
                                    // IO may have saved an intent even when dispatcher return was cancelled.
                                    // Reconcile that durable record before another Send can become available.
                                    uploadLoaded = false
                                    try {
                                        reconcileObdUploadState({ store.uploadState(capture) }) { saved ->
                                            uploadState = saved; uploadLoaded = true
                                        }
                                    } catch (e: Exception) {
                                        error = true
                                        status = "Could not check saved upload status. Reopen OBD-II to recover the saved capture."
                                    } finally { busy = false }
                                }
                            }
                        }, label = when (uploadState?.optString("status")) { null -> "Send capture to GarageAid"; "not_found" -> "Retry saved capture upload"; else -> "Check upload status" }, primary = false)
                    }

                }
                ReadingPage.HELP -> {
                    DongleHeading("Help with vehicle setup", "A saved car is optional. Use the local steps to test ECU support, check the snapshot details and save evidence. AI explanations cannot start a read or upload.")
                    val saved = recovery.takeIf { helpReturn == ReadingPage.CAPTURE }
                    if (saved?.interrupted == true) {
                        DongleNote("${saved.title}. ${saved.explanation}", true)
                        Text(saved.recovery)
                    } else Text("Check vehicle power, test ECU support, select an ECU and check the snapshot details before reading. Pairing alone does not confirm vehicle communication.")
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
