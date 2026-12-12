package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*

import android.content.Context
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
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

@Composable internal fun ObdReports(prefs: GarageAidPreferences, capture: JSONObject?, dismiss: () -> Unit) {
    val context = LocalContext.current
    val account = prefs.accountKey
    val store = remember(account) { ObdReportStore(context.applicationContext, account) }
    val scope = rememberCoroutineScope()
    var reports by remember(account) { mutableStateOf(emptyList<JSONObject>()) }
    var page by rememberSaveable(account) { mutableIntStateOf(0) }
    var serverHistory by remember(account) { mutableStateOf<ObdReportPreview?>(null) }
    var selectedId by rememberSaveable(account) { mutableStateOf("") }
    var selected by remember(account) { mutableStateOf<JSONObject?>(null) }
    var receipt by remember(account) { mutableStateOf<JSONObject?>(null) }
    var savedOutcome by remember(account) { mutableStateOf<JSONObject?>(null) }
    var origin by rememberSaveable(account) { mutableStateOf("unknown") }
    var symptom by rememberSaveable(account) { mutableStateOf("") }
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
    suspend fun reload() {
        reports = withContext(Dispatchers.IO) { store.reports(page) }
        selected = reports.firstOrNull { it.getString("id") == selectedId }
        receipt = if (selected == null) null else withContext(Dispatchers.IO) { store.receipt(selectedId) }
        savedOutcome = if (selected == null) null else withContext(Dispatchers.IO) { store.pendingOutcome(selectedId) }
    }
    LaunchedEffect(store, selectedId, page) {
        try { reload() } catch (_: Exception) { currentCoroutineContext().ensureActive(); status = "Could not open local report records. No report was sent." }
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
    AlertDialog(onDismissRequest = ::close, title = { Text("OBD problem reports") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("A private report sends the exact saved adapter replies/setup attempts, protocol and ECU claims, optional car reference/model/year, adapter description, your notes and app/source/reader fingerprints to your GarageAid account. Replies can contain VINs or other identifiers. No report is posted publicly. No adapter command or upload starts until you explicitly choose it.")
            if (capture != null && selected == null) {
                Text("New report from the latest saved capture. Entries below are your claims; raw replies remain unverified evidence.")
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
                TaskAction(enabled = !busy && symptom.isNotBlank(), onClick = {
                    val claims = JSONObject().put("evidence_origin", origin).put("operation", if (capture.optJSONObject("acquisition")?.isNull("ecu") == true) "discovery" else "core_readings")
                        .put("symptom", symptom).put("expected", expected).put("observed_behavior", observed).put("engine", engine).put("transmission", transmission).put("controller", controller)
                    runTask {
                        val report = withContext(Dispatchers.IO) { store.create(capture, claims) }
                        page = 0; selectedId = report.getString("id"); selected = report; reload()
                        status = "Draft saved locally. Review the complete private payload below before submitting."
                    }
                }, label = "Save draft and review", primary = true)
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
                val raw = report.getJSONObject("capture")
                val claim = report.getJSONObject("claims")
                Text("Review private report · $id")
                Text("Car claim: ${raw.getJSONObject("vehicle").let { if (it.optString("reference") == "unassigned") "No car selected" else it.toString() }}\nAdapter claim: ${raw.getString("adapter")}\nYour claims: $claim\nReader/source at capture: ${raw.optJSONObject("provenance") ?: "Unrecorded for this older capture"}\nReporter version now: ${report.getJSONObject("reporter_version")}")
                Text("Raw replies: ${raw.getJSONArray("events").length()}; setup attempts: ${raw.optJSONObject("acquisition")?.optJSONArray("setup_events")?.length() ?: 0}. Interrupted/no-data evidence is valid for reporting. A new report does not establish a successful or healthy vehicle.")
                TaskAction(enabled = !busy, onClick = { fullRaw = !fullRaw }, label = if (fullRaw) "Hide full private payload" else "Inspect full private payload", primary = false)
                if (fullRaw) Text(report.toString(2), style = MaterialTheme.typography.bodySmall)
                Text(if (receipt == null) "Not confirmed submitted. If a previous response was lost, retry uses this same immutable ID." else "Server receipt: ${receipt!!.getString("id")}. The local report remains saved.")
                TaskAction(enabled = !busy, onClick = { runTask {
                    withContext(Dispatchers.IO) { store.submit(report) { exact -> network { client ->
                        registerObdCaptureVehicle(client, raw)
                        check(prefs.accountKey == account) { "Account changed" }
                        JSONObject(client.json("/v1/diagnostics/reports", exact))
                    } } }
                    check(prefs.accountKey == account) { "Account changed" }; reload()
                    status = "Private report submitted to your GarageAid account. Nothing was shared publicly."
                } }, label = if (receipt == null) "I agree — submit private report" else "Retry same private report", primary = true)
                if (receipt != null) {
                    ObdObservationReview(prefs, account, receipt!!.getString("capture_id"), raw.getJSONArray("events").length(), store, id)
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
                    TaskAction(enabled = !busy, onClick = { runTask {
                        withContext(Dispatchers.IO) { store.submitOutcome(id, outcomeResult, outcomeNote) { exact ->
                            network { JSONObject(it.json("/v1/diagnostics/reports/$id/outcomes", exact)) }
                        } }
                        check(prefs.accountKey == account) { "Account changed" }; reload(); outcomeNote = ""
                        status = "Outcome appended to this report's scoped applicability evidence. No broader compatibility was inferred."
                    } }, label = if (savedOutcome == null) "Save and submit this outcome" else "Retry saved outcome", primary = false)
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
            if (selected != null && capture != null) TaskAction(enabled = !busy, onClick = { selectedId = ""; selected = null; receipt = null; savedOutcome = null; export = null; serverHistory = null }, label = "Create another report from latest capture", primary = false)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(status, style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TaskAction(onClick = ::close, label = if (busy) "Cancel and close" else "Close", primary = false) })
}
