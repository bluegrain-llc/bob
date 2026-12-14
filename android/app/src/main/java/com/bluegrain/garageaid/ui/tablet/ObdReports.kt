package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable internal fun ObdReports(prefs: GarageAidPreferences, capture: JSONObject?, investigation: JSONObject? = null,
    onCheckConnection: (() -> Unit)? = null, connection: ObdConnectionState? = null, dismiss: () -> Unit) {
    val context = LocalContext.current
    val account = prefs.accountKey
    val store = remember(account) { ObdReportStore(context.applicationContext, account) }
    val trials = remember(account) { if (BuildConfig.OBD_TRIALS_ENABLED) ObdTrialStore(context.applicationContext, account) else null }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var reports by remember(account) { mutableStateOf(emptyList<JSONObject>()) }
    var page by rememberSaveable(account) { mutableIntStateOf(0) }
    var serverHistory by remember(account) { mutableStateOf<ObdReportPreview?>(null) }
    var selectedId by rememberSaveable(account) { mutableStateOf("") }
    var selected by remember(account) { mutableStateOf<JSONObject?>(null) }
    var receipt by remember(account) { mutableStateOf<JSONObject?>(null) }
    var savedOutcome by remember(account) { mutableStateOf<JSONObject?>(null) }
    var caseStatus by remember(account) { mutableStateOf<JSONObject?>(null) }
    var downloaded by remember(account) { mutableStateOf<ObdTrial?>(null) }
    var trialResult by remember(account) { mutableStateOf<JSONObject?>(null) }
    var trialRunning by remember { mutableStateOf(false) }
    var trialActive by remember(account) { mutableStateOf(false) }
    var origin by rememberSaveable(account) { mutableStateOf("unknown") }
    var symptom by rememberSaveable(account) { mutableStateOf(when {
        investigation?.has("request") == true -> "Missing or suspect metric"
        investigation != null -> "Adapter connection failed"
        else -> ""
    }) }
    var expected by rememberSaveable(account) { mutableStateOf("") }
    var observed by rememberSaveable(account) { mutableStateOf("") }
    var engine by rememberSaveable(account) { mutableStateOf("") }
    var transmission by rememberSaveable(account) { mutableStateOf("") }
    var controller by rememberSaveable(account) { mutableStateOf("") }
    var outcomeResult by rememberSaveable(account) { mutableStateOf("inconclusive") }
    var outcomeNote by rememberSaveable(account) { mutableStateOf("") }
    var status by remember { mutableStateOf("Save a draft, inspect exactly what it contains, then submit only if you agree.") }
    var busy by remember { mutableStateOf(false) }
    var fullRaw by remember { mutableStateOf(false) }
    var export by remember(account) { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val adapter = connection?.let { obdConnectionInvestigation(prefs, it).getString("adapter_sha256") }
        ?: if (trials != null) obdConfiguredAdapterDigest(prefs) else null
    suspend fun reloadTrial(id: String) {
        val local = trials ?: return
        val definition = selected?.optJSONObject("investigation")?.has("request") == true
        val loaded = withContext(Dispatchers.IO) {
            Triple(adapter?.let { runCatching { local.cached(id, prefs.deviceId, it) }.getOrNull() },
                local.result(id), adapter?.let { local.active(prefs.deviceId, it, definition) })
        }
        downloaded = loaded.first
        trialResult = loaded.second
        trialActive = loaded.third?.caseId == id
    }
    suspend fun reload() {
        reports = withContext(Dispatchers.IO) { store.reports(page) }
        selected = reports.firstOrNull { it.getString("id") == selectedId }
        receipt = if (selected == null) null else withContext(Dispatchers.IO) { store.receipt(selectedId) }
        savedOutcome = if (selected == null) null else withContext(Dispatchers.IO) { store.pendingOutcome(selectedId) }
        caseStatus = if (selected == null) null else withContext(Dispatchers.IO) { store.investigation(selectedId) }
        downloaded = null; trialResult = null; trialActive = false
        if (selected?.optJSONObject("investigation") != null) reloadTrial(selectedId)
    }
    LaunchedEffect(store, selectedId, page) {
        try { reload() } catch (_: Exception) { currentCoroutineContext().ensureActive(); status = "Could not open local report records. No report was sent." }
    }
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE && trialRunning) job?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun close() { job?.cancel(); dismiss() }
    fun runTask(task: suspend () -> Unit) {
        busy = true
        job = scope.launch {
            try { check(prefs.accountKey == account) { "Account changed" }; task() }
            catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                runCatching { reload() }; currentCoroutineContext().ensureActive()
                status = e.userMessage("The request failed. The exact report and any pending outcome remain saved locally. Retry explicitly.")
            }
            finally { busy = false }
        }
    }
    suspend fun <T> network(task: suspend (BackendClient) -> T): T {
        check(prefs.accountKey == account) { "Account changed" }
        val client = BackendClient(prefs)
        try { return withTimeout(20_000) { task(client) } } finally { client.close() }
    }
    suspend fun refreshCase(id: String) {
        val detail = network { JSONObject(it.json("/v1/diagnostics/reports/$id/investigation")) }
        withContext(Dispatchers.IO) {
            store.saveInvestigation(id, detail)
            trials?.reconcile(id, detail)
        }
        caseStatus = detail
        reloadTrial(id)
    }
    AlertDialog(onDismissRequest = ::close, title = { Text(when {
        investigation?.has("request") == true -> "Investigate this metric"
        investigation != null -> "Investigate connection"
        else -> "OBD problem reports"
    }) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("A private report sends the exact saved adapter replies/setup attempts, protocol and ECU claims, optional car reference/model/year, adapter description, your notes and app/source/reader fingerprints to your GarageAid account. Replies can contain VINs or other identifiers. No report is posted publicly. No adapter command or upload starts until you explicitly choose it.")
            if ((capture != null || investigation != null) && selected == null) {
                if (investigation != null) {
                    Text("GarageAid replays saved evidence privately. For adapter repairs, AI can draft a fix from command names and reply categories.")
                    Text(investigation.getString("adapter"))
                    investigation.optString("request").takeIf(String::isNotBlank)?.let { request ->
                        Text(listOfNotNull(ObdPlan.metrics.find { it.request == request }?.name ?: request,
                            investigation.optString("ecu").takeIf(String::isNotBlank)?.let { "ECU $it" }).joinToString(" · "))
                    }
                    if (capture == null) Text("There are no saved adapter replies for this case. You can send the adapter details.")
                    if (onCheckConnection != null) {
                        Text("A vehicle test opens a new connection and requests ECU support. Received replies stay on this phone until you send a private report.")
                        TaskAction(enabled = !busy, onClick = onCheckConnection, label = "Open vehicle test", navigates = true, primary = false)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("unknown" to "Unknown", "live_user_connection" to "Live", "simulator" to "Simulator").forEach { (value, label) ->
                        FilterChip(selected = origin == value, onClick = { origin = value }, label = { Text(label) }, enabled = !busy)
                    }
                }
                OutlinedTextField(symptom, { if (it.toByteArray().size <= 2048) symptom = it }, label = { Text("Problem / failure context (required)") }, enabled = !busy)
                OutlinedTextField(expected, { if (it.toByteArray().size <= 1024) expected = it }, label = { Text("Expected behavior") }, enabled = !busy)
                OutlinedTextField(observed, { if (it.toByteArray().size <= 2048) observed = it }, label = { Text("What you observed (your claim)") }, enabled = !busy)
                OutlinedTextField(engine, { if (it.toByteArray().size <= 128) engine = it }, label = { Text("Engine, if known") }, enabled = !busy)
                OutlinedTextField(transmission, { if (it.toByteArray().size <= 128) transmission = it }, label = { Text("Transmission, if known") }, enabled = !busy)
                OutlinedTextField(controller, { if (it.toByteArray().size <= 128) controller = it }, label = { Text("Controller, if known") }, enabled = !busy)
                EditorAction(enabled = !busy && symptom.isNotBlank(), onClick = {
                    val operation = if (capture == null || capture.optJSONObject("acquisition")?.isNull("ecu") == true) "discovery" else "core_readings"
                    val claims = JSONObject().put("evidence_origin", origin).put("operation", operation)
                        .put("symptom", symptom).put("expected", expected).put("observed_behavior", observed).put("engine", engine).put("transmission", transmission).put("controller", controller)
                    runTask {
                        val report = withContext(Dispatchers.IO) { store.create(capture, claims, investigation = investigation) }
                        page = 0; selectedId = report.getString("id"); selected = report; reload()
                        status = "Draft saved locally. Review the complete private payload below before submitting."
                    }
                }, label = "Save draft and review", style = EditorActionStyle.Primary)
            }
            if (reports.isNotEmpty()) {
                Text("Saved local reports · page ${page + 1}. Failed requests keep the same draft and retry ID.")
                reports.forEach { report ->
                    TaskAction(enabled = !busy, onClick = { selectedId = report.getString("id"); selected = report; receipt = null; savedOutcome = null; fullRaw = false; export = null; serverHistory = null }, label = "${report.getString("created_at")} · ${report.getJSONObject("claims").getString("symptom").take(60)}", primary = false)
                }
            }
            Row {
                if (page > 0) TaskAction(enabled = !busy, onClick = { page--; selectedId = ""; selected = null; export = null; serverHistory = null }, label = "Newer reports", primary = false)
                if (reports.size == 20) TaskAction(enabled = !busy, onClick = { page++; selectedId = ""; selected = null; export = null; serverHistory = null }, label = "Older reports", primary = false)
            }
            selected?.let { report ->
                val id = report.getString("id")
                val raw = report.optJSONObject("capture")
                val target = report.optJSONObject("investigation")
                if (target?.has("setup") == true) {
                    Text(target.getString("adapter"))
                    Text("Open Set up this adapter from the selected adapter to review this case or test its fix.")
                    DongleDisclosure("View setup evidence") { Text(report.toString(2)) }
                    return@let
                }
                val claim = report.getJSONObject("claims")
                Text("Review private report · $id")
                Text(raw?.optString("adapter") ?: target?.getString("adapter").orEmpty())
                raw?.optJSONObject("vehicle")?.takeUnless { it.optString("reference") == "unassigned" }?.let { Text(obdCaptureVehicleLabel(it)) }
                Text(claim.getString("symptom"))
                if (raw == null) Text("This report contains adapter details without vehicle replies.")
                TaskAction(enabled = !busy, onClick = { fullRaw = !fullRaw }, label = if (fullRaw) "Hide full private payload" else "Inspect full private payload", primary = false)
                if (fullRaw) Text(report.toString(2), style = MaterialTheme.typography.bodySmall)
                Text(if (receipt == null) "Not confirmed submitted. If a previous response was lost, retry uses this same immutable ID." else "Server receipt: ${receipt!!.getString("id")}. The local report remains saved.")
                EditorAction(enabled = !busy, onClick = { runTask {
                    withContext(Dispatchers.IO) { store.submit(report) { exact -> network { client ->
                        raw?.let { registerObdCaptureVehicle(client, it) }
                        check(prefs.accountKey == account) { "Account changed" }
                        JSONObject(client.json("/v1/diagnostics/reports", exact))
                    } } }
                    check(prefs.accountKey == account) { "Account changed" }; reload()
                    status = "Private report submitted to your GarageAid account. Nothing was shared publicly."
                    if (target != null) refreshCase(id)
                } }, label = if (receipt == null) "I agree — submit private report" else "Retry same private report",
                    style = EditorActionStyle.Primary)
                if (receipt != null) {
                    if (target != null) {
                        caseStatus?.takeIf { it.optString("id") == id }?.optJSONObject("finding")?.let { finding ->
                            Text(when (finding.optString("status")) {
                                "access_needed" -> "Adapter access needed"
                                "no_adapter_exchange" -> "No adapter exchange was saved"
                                "no_verified_support_reply" -> "No complete ECU support reply"
                                "support_reply_observed" -> "ECU support reply observed"
                                "not_requested" -> "Metric not requested in this window"
                                "unsupported" -> "Metric absent from the ECU support reply"
                                "no_reply" -> "No reply from the intended ECU"
                                "negative_reply" -> "ECU declined the request"
                                "invalid_reply" -> "Invalid reply"
                                "decoder_failure" -> "Decoder could not interpret the reply"
                                "decoder_unavailable" -> "Decoder unavailable"
                                "source_null" -> "Reply encodes a missing value"
                                "outside_source_encoding_range" -> "Reply is outside the defined range"
                                else -> "Value observed in this session"
                            }, style = MaterialTheme.typography.titleMedium)
                            Text(finding.getString("next_action"))
                        }
                        when (caseStatus?.takeIf { it.optString("id") == id }?.optJSONObject("repair")?.optString("status")) {
                            "awaiting_review" -> Text("A candidate reproduced an improvement and is awaiting review.")
                            "more_evidence_needed" -> Text("Replay could not reproduce an improvement. Run another vehicle test if the failure recurs.")
                        }
                        TaskAction(enabled = !busy, onClick = { runTask { refreshCase(id) } }, label = "Check investigation status", primary = false)
                        if (trials != null && adapter != null) {
                            val case = caseStatus?.takeIf { it.optString("id") == id }
                            val trial = downloaded?.takeIf { it.caseId == id }
                            val outcome = trialResult?.takeIf { it.optString("envelope_sha256") == trial?.envelopeDigest }
                            if (case?.optBoolean("trial_available") == true && trial == null) {
                                Text("Download the private fix while the phone has internet. You can test it after joining the adapter’s Wi-Fi network.")
                                OutlinedButton(enabled = !busy && target.optString("adapter_sha256") == adapter, onClick = { runTask {
                                    val bytes = network { it.knowledgeBytes("/v1/diagnostics/reports/$id/trial?installation_id=${prefs.deviceId}", com.bluegrain.obdscript.Trust.PACKAGE_LIMIT) }
                                    withContext(Dispatchers.IO) { trials.download(case, prefs.deviceId, bytes) }
                                    reloadTrial(id)
                                } }, modifier = Modifier.uiHelp("Download a private trial", localConsent = true)) { Text("Download fix for offline testing") }
                            }
                            if (trial != null && !trialActive) {
                                Text(if (trial.definition == null) "The comparison requests ECU support with both packages. Keep the app open and the adapter and ignition on."
                                    else "The comparison requests this metric from the selected ECU once and applies both definitions to the same reply.")
                                Button(enabled = !busy && (connection?.ready ?: true), onClick = { runTask {
                                    val fingerprint = connection?.fingerprint
                                    val installation = prefs.deviceId
                                    val authorize = {
                                        check(connection?.fingerprint == fingerprint && prefs.accountKey == account &&
                                            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                                            (connection != null || obdConfiguredAdapterDigest(prefs) == adapter) &&
                                            trials.cached(id, installation, adapter)?.envelopeDigest == trial.envelopeDigest) {
                                            "The selected adapter or trial changed. Start a new comparison."
                                        }
                                    }
                                    trialRunning = true
                                    try {
                                        trialResult = withContext(Dispatchers.IO) {
                                            if (trial.definition != null) {
                                                val connector = obdTrialConnector(context, prefs, authorize = authorize)
                                                trials.compareDefinition(trial, connector, authorize)
                                            } else trials.compare(trial) { script ->
                                                withContext(Dispatchers.Main.immediate) {
                                                    authorize()
                                                    connection?.connector(script, authorize) ?: obdTrialConnector(context, prefs, script, authorize)
                                                }
                                            }
                                        }
                                    } finally {
                                        trialRunning = false
                                        withContext(NonCancellable) { reloadTrial(id) }
                                    }
                                } }, modifier = Modifier.uiHelp("Start the foreground vehicle comparison", localConsent = true)) { Text("Test fix") }
                            }
                            if (!trialActive && outcome?.optString("status") == "Worked" && trial != null)
                                Button(enabled = !busy, onClick = { runTask {
                                    withContext(Dispatchers.IO) { trials.enable(trial, prefs.deviceId, adapter) }
                                    reloadTrial(id)
                                } }, modifier = Modifier.uiHelp("Enable the exact tested fix", localConsent = true)) { Text("Use this fix on this adapter") }
                            if (trialActive) OutlinedButton(enabled = !busy, onClick = { runTask {
                                withContext(Dispatchers.IO) { trials.revert(adapter, target.has("request")) }
                                reloadTrial(id)
                            } }) { Text("Revert") }
                            if (trialRunning) OutlinedButton(onClick = { job?.cancel() }) { Text("Stop test") }
                        }
                        trialResult?.let { outcome ->
                            Text(outcome.getString("status"), style = MaterialTheme.typography.titleMedium)
                            Text(outcome.getString("detail"))
                            if (savedOutcome == null) OutlinedButton(enabled = !busy, onClick = { runTask {
                                val note = "Trial ${outcome.getString("envelope_sha256")} · ${outcome.getString("attempt")} · ${outcome.getString("detail")}".take(160)
                                withContext(Dispatchers.IO) { store.submitOutcome(id, outcome.getString("status").lowercase(), note) { exact ->
                                    network { JSONObject(it.json("/v1/diagnostics/reports/$id/outcomes", exact)) }
                                } }
                                status = "Comparison added to this private investigation."
                            } }, modifier = Modifier.uiHelp("Send the displayed result and trial fingerprint to this private case", localConsent = true)) {
                                Text("Send comparison result")
                            }
                        }
                    }
                    if (raw != null) ObdObservationReview(prefs, account, receipt!!.getString("capture_id"), raw.getJSONArray("events").length(), store, id)
                    TaskAction(enabled = !busy, onClick = { runTask {
                        val detail = network { JSONObject(it.json("/v1/diagnostics/reports/$id")) }
                        check(detail.getJSONObject("report").getString("id") == id)
                        serverHistory = ObdReportPreview(id, JSONObject().put("outcomes", detail.getJSONArray("outcomes")).put("applicability", detail.getJSONObject("applicability")).toString(2))
                        status = "Owner-scoped recorded outcomes and their exact applicability scope."
                    } }, label = "View recorded outcomes and scope", primary = false)
                    serverHistory?.forReport(id)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Text("Record a later outcome for this exact capture only. These are unverified user claims; success does not establish all-engine/model compatibility. Outcomes append history and never rewrite raw evidence.")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("worked", "failed").forEach { value -> FilterChip(outcomeResult == value, { outcomeResult = value }, label = { Text(value) }, enabled = !busy && savedOutcome == null) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("inconclusive", "correction").forEach { value -> FilterChip(outcomeResult == value, { outcomeResult = value }, label = { Text(value) }, enabled = !busy && savedOutcome == null) }
                    }
                    OutlinedTextField(outcomeNote, { if (it.toByteArray().size <= 512) outcomeNote = it }, label = { Text("Outcome/correction note (private)") }, enabled = !busy && savedOutcome == null)
                    if (savedOutcome != null) Text("Pending exact outcome: $savedOutcome. Retry will send this saved content.")
                    EditorAction(enabled = !busy, onClick = { runTask {
                        withContext(Dispatchers.IO) { store.submitOutcome(id, outcomeResult, outcomeNote) { exact ->
                            network { JSONObject(it.json("/v1/diagnostics/reports/$id/outcomes", exact)) }
                        } }
                        check(prefs.accountKey == account) { "Account changed" }; reload(); outcomeNote = ""
                        status = "Outcome appended to this report's scoped applicability evidence. No broader compatibility was inferred."
                    } }, label = if (savedOutcome == null) "Save and submit this outcome" else "Retry saved outcome",
                        style = EditorActionStyle.Primary)
                    TaskAction(enabled = !busy, onClick = { runTask {
                        export = network { JSONObject(it.json("/v1/diagnostics/reports/$id/export")).toString(2) }
                        status = "Preview only: the export excludes raw replies, all free text, identifiers, timestamps and model/adapter labels. Share only after reviewing it."
                    } }, label = "Prepare redacted shared export", primary = false)
                }
            }
            export?.let { redacted ->
                Text("Shared export preview\n$redacted", style = MaterialTheme.typography.bodySmall)
                TaskAction(enabled = !busy, onClick = {
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, redacted), "Share redacted OBD report"))
                }, label = "Share this redacted export…", primary = false)
            }
            if (selected != null && (capture != null || investigation != null)) TaskAction(enabled = !busy, onClick = { selectedId = ""; selected = null; receipt = null; savedOutcome = null; export = null; serverHistory = null }, label = "Create another report", primary = false)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(status, style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { EditorAction(onClick = ::close, label = if (busy) "Cancel and close" else "Close") })
}
