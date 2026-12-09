package com.bluegrain.garageaid

import androidx.compose.foundation.horizontalScroll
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

internal enum class ObdLens(val label: String) {
    OVERVIEW("Overview"), FAULTS("Fault evidence"), SIGNALS("Signals"), READINESS("Readiness"),
    COMPARE("Repair comparison"), COSTS("Running costs"), COVERAGE("Coverage")
}

/** A profile supplies optional context for the next session, never adapter access. */
@Composable internal fun ObdCarRecommendation(vehicle: ObdVehicle?, openVehicles: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (vehicle == null) "Keep readings with the right car" else "Car for the next session", style = MaterialTheme.typography.titleMedium)
        Text(vehicle?.let { "${it.name} · ${it.year}. A new session keeps a snapshot of these details." }
            ?: "Choosing a car is recommended so you can find this work later. You can read and monitor without one.", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = openVehicles, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (vehicle == null) "Choose a car (recommended)" else "Change car for next session")
        }
        Text("Choosing or editing a car never changes an existing session.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable internal fun ObdEvidenceWorkspace(prefs: GarageAidPreferences, vehicle: ObdVehicle?, openVehicles: () -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current
    val account = prefs.accountKey
    val store = remember(account) { ObdTelemetry(context, account) }
    val scope = rememberCoroutineScope()
    val active by ObdMonitoringService.active.collectAsState()
    DisposableEffect(store) { onDispose { store.close() } }
    var view by remember(vehicle?.id) { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    LaunchedEffect(vehicle?.id, active) {
        while (true) {
            val sessions = store.sessions(all = true).let { rows -> (0 until rows.length()).map(rows::getJSONObject) }
            val focused = if (active == null && vehicle != null) store.focusedVehicleView(vehicle) else null
            val session = active?.let(store::session) ?: focused?.let { store.session(it.getString("session_id")) } ?: sessions.firstOrNull {
                if (vehicle == null) it.isNull("vehicle") else it.optJSONObject("vehicle")?.optString("id") == vehicle.id
            }
            view = session?.let { saved ->
                val id = saved.getString("id")
                focused ?: store.views(saved.getString("dialog")).filter { it.getString("session_id") == id }.maxByOrNull { ObdTelemetry.focusOrder(it) }
                    ?: store.view(saved.getString("dialog"), id, "summary", emptyList()).put("lens", ObdLens.OVERVIEW.name).also(store::focus)
            }
            delay(1_000)
        }
    }
    fun acquire(once: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                check(prefs.accountKey == account) { "Account changed. Reopen OBD to continue." }
                val dialog = withContext(Dispatchers.IO) {
                    LocalLibrary(context, prefs).use { library ->
                        prefs.selectedDialog?.let { library.index.session(it) }?.takeIf { !it.closed && !it.configuration }?.id
                            ?: library.newSession("${vehicle?.name ?: "Unassigned"} · OBD evidence").id
                    }
                }
                val result = ObdTelemetryActions.execute(context, prefs, dialog, if (once) "obd.read" else "obd.monitor",
                    JSONObject().put("session_id", "").put("requests", org.json.JSONArray()).put("format", "summary").also { if (!once) it.put("operation", "start") })
                view = result.getJSONObject("view")
                if (!GarageAidRuntime.state.value.running) {
                    prefs.selectedDialog = dialog
                    LocalLibrary(context,prefs).use { library ->
                        GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(selectedDialog = dialog, sessions = library.index.sessions(), history = library.index.messages(dialog))
                    }
                }
                val savedCar = store.vehicle(view!!.getString("session_id"))
                status = "Readings are saved ${savedCar?.let { "for ${it.name}" } ?: "without a car"}. Leave this page freely; use Stop to end monitoring."
            } catch (e: Exception) { currentCoroutineContext().ensureActive(); status = e.obdMessage("Could not start readings. Review adapter access and try again.") }
            finally { busy = false }
        }
    }
    RecoveryPage(dismiss) {
        Column(Modifier.fillMaxSize()) {
            PageBar("OBD evidence", onBack = dismiss, subtitle = "Saved readings and ECU evidence")
            if(active!=null) TextButton(onClick={ObdMonitoringService.stop(context)},modifier=Modifier.heightIn(min=48.dp)) { Text("Stop monitoring") }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp).widthIn(max = 840.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodyMedium)
                if (active == null) ObdCarRecommendation(vehicle, openVehicles)
                else {
                    val original = store.vehicle(active!!)
                    Text("Monitoring ${original?.let { "${it.name} · ${it.year}" } ?: "without a car"}. Stop before starting a new session. The selected car applies to your next session.", style = MaterialTheme.typography.bodyMedium)
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { acquire(true) }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Read once") }
                    OutlinedButton(onClick = { acquire(false) }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (active == null) "Monitor readings" else "Continue monitoring") }
                }
                Text("Standard readings from responding ECUs. Knowing the car does not verify every module or signal.", style = MaterialTheme.typography.bodySmall)
                key(view?.optString("id")) { ObdDataContent(store, view, compact = false, knownVehicle = vehicle) }
            }
        }
    }
}

@Composable internal fun ObdEvidenceSummary(lens: ObdLens, mechanic: Boolean, store: ObdTelemetry, view: JSONObject?, vehicle: ObdVehicle?, rows: List<JSONObject>, mismatch: Boolean) {
    val context = LocalContext.current
    val prefs = remember { GarageAidPreferences(context) }
    val captures = remember(prefs.accountKey) { ObdCaptureStore(context, prefs.accountKey) }
    var capture by remember(vehicle?.id) { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(vehicle?.id) {
        // Unassigned captures may be from different cars; never infer a shared identity.
        capture = vehicle?.let { withContext(Dispatchers.IO) { captures.latest(it) } }
    }
    when (lens) {
        ObdLens.OVERVIEW -> {
            Text("What did the car report?", style = MaterialTheme.typography.headlineSmall)
            Text(if (rows.isEmpty()) "No continuous readings saved yet. Read once or start monitoring to collect supported signals." else "${rows.count { it.has("reading") }} readings in this window. These describe reported measurements, not a vehicle health verdict.")
            if (capture != null) Text("A separate snapshot is saved for this car. Fault and readiness evidence use that snapshot; they are not refreshed by continuous monitoring.", style = MaterialTheme.typography.bodySmall)
            else Text("No fault or readiness snapshot is saved for this car. Use Test vehicle connection, then review and save the read plan.", style = MaterialTheme.typography.bodySmall)
        }
        ObdLens.SIGNALS -> {
            Text("Follow the signals", style = MaterialTheme.typography.headlineSmall)
            Text(if (mechanic) "Keep each request, responding ECU and time window separate. Gaps remain gaps." else "Explore measurements over time, or switch to Table for exact values.")
        }
        ObdLens.FAULTS, ObdLens.READINESS -> {
            Text(if (lens == ObdLens.FAULTS) "A code needs context" else "Completion is its own state", style = MaterialTheme.typography.headlineSmall)
            Text(if (lens == ObdLens.FAULTS) "Stored, pending and permanent codes are different evidence. A code does not identify a failed part. Freeze frames are historical." else "Unsupported, incomplete and unknown remain separate. Monitor completion does not establish inspection eligibility.")
            if (capture == null) Text("No saved snapshot for this car. Return to the vehicle test to acquire fault, readiness and freeze-frame replies. Continuous signals do not include these requests.")
            else ObdCapturedEvidence(prefs, captures, capture!!, lens == ObdLens.READINESS, mechanic) { selection ->
                view?.let { store.captureSelection(it.getString("id"),lens,selection) }
            }
        }
        ObdLens.COMPARE -> {
            Text("What changed after the work?", style = MaterialTheme.typography.headlineSmall)
            Text("Compare this car’s visits using the same signal, ECU, protocol and decoder. RPM and temperature still need to match before interpreting a difference.")
            val visits = vehicle?.let { store.sessionsFor(it) }.orEmpty().filter { it.getString("id") != view?.optString("session_id") }
            var before by remember(view?.optString("session_id"),view?.optString("comparison_session")) { mutableStateOf(view?.optString("comparison_session")?.takeIf { id -> visits.any { it.getString("id") == id } }) }
            if (visits.isEmpty()) Text("No second visit saved for this car. Readings from another car are never used as a substitute.")
            else {
                Text("Earlier visits", style = MaterialTheme.typography.titleMedium)
                visits.take(10).forEach { visit ->
                    val id = visit.getString("id")
                    FilterChip(before == id, { before = id; view?.put("comparison_session", id); view?.let(store::focus) }, label = { Text("${id.take(8)} · ${visit.getString("state")}") })
                }
                if (before == null) Text("Choose an earlier visit to place its evidence beside this window.")
                before?.let { id ->
                    val previous = store.samples(id).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                    val pairs = ObdEvidenceComparison.pairs(previous, rows)
                    if (mismatch || store.checks(id, 0, Long.MAX_VALUE).let { a -> (0 until a.length()).any { a.getJSONObject(it).optString("status") == "decoder_mismatch" } } || pairs.isEmpty()) Text("No compatible measurements to compare. Check source, ECU, protocol and available values.")
                    else pairs.forEach { (a, b) ->
                        val label = ObdPlan.metrics.firstOrNull { it.request == b.optString("request") }?.name ?: b.optString("request")
                        Text(label, style = MaterialTheme.typography.titleMedium)
                        Text("${a.getJSONObject("reading").opt("value")} → ${b.getJSONObject("reading").opt("value")} ${b.getJSONObject("reading").optString("unit")}")
                        Text("${a.optString("observed_at")} → ${b.optString("observed_at")} · ECU ${b.optString("ecu")}", style = MaterialTheme.typography.bodySmall)
                    }
                    Text("Operating conditions have not been matched. These are observations; no repair improvement is established.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        ObdLens.COSTS -> {
            Text("What does the journey cost?", style = MaterialTheme.typography.headlineSmall)
            Text("No supported running-cost calculation is available from this session.")
            Text("A defensible estimate needs a measured fuel or energy rate, distance over the same interval, compatible units and a price you supply. The current reader does not collect all these inputs. Missing data is never shown as zero cost.")
        }
        ObdLens.COVERAGE -> {
            Text("What can this setup show?", style = MaterialTheme.typography.headlineSmall)
            Text("${vehicle?.name ?: "No car selected"} · A saved car profile supplies context. Availability comes from the responding ECU, acquisition path and reviewed decoder.")
            Text("Standard live measurements", style = MaterialTheme.typography.titleMedium)
            ObdPlan.metrics.forEach { metric ->
                val matching = rows.filter { it.optString("request") == metric.request }
                val evidence = matching.lastOrNull()
                Text("${metric.name} · ${evidence?.let { if (it.has("reading")) "Reply retained" else it.optString("status").replace('_', ' ') } ?: "Not read in this window"}", style = MaterialTheme.typography.bodyMedium)
                if (mechanic && evidence != null) Text("${metric.request} · ECU ${evidence.optString("ecu")} · ${evidence.optString("observed_at")}", style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
            Text("Faults, readiness and freeze frames", style = MaterialTheme.typography.titleMedium)
            Text("Separate finite snapshot and source-backed server analysis. Each reply remains bounded to its ECU.")
            Text("Manufacturer-specific systems", style = MaterialTheme.typography.titleMedium)
            Text("No validated native read path is established here for ABS, SRS, body systems, DPF/SCR, transmission or traction-battery health. Prepared source definitions alone do not unlock readings for this car.")
        }
    }
}

internal object ObdEvidenceComparison {
    fun pairs(before: List<JSONObject>, after: List<JSONObject>): List<Pair<JSONObject, JSONObject>> {
        fun key(row: JSONObject): String? {
            val reading = row.optJSONObject("reading") ?: return null
            if (reading.optString("status") != "decoded" || reading.isNull("value") || !row.has("decoder_version") || row.optString("ecu").isBlank() || !row.has("protocol")) return null
            return listOf("request", "ecu", "protocol", "decoder_version").joinToString(":") { row.optString(it) } + ":" + reading.optString("unit")
        }
        val previous = before.mapNotNull { row -> key(row)?.let { it to row } }.toMap()
        return after.mapNotNull { row -> key(row)?.let { it to row } }.toMap().mapNotNull { (key, row) -> previous[key]?.let { it to row } }
    }
}

@Composable private fun ObdCapturedEvidence(prefs: GarageAidPreferences, store: ObdCaptureStore, capture: JSONObject, readiness: Boolean, mechanic: Boolean, focus: (JSONObject) -> Unit) {
    val account = prefs.accountKey
    val scope = rememberCoroutineScope()
    var uploaded by remember(capture.toString()) { mutableStateOf<JSONObject?>(null) }
    var analysis by rememberSaveable(capture.toString(), readiness) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    LaunchedEffect(capture.toString()) { uploaded = withContext(Dispatchers.IO) { store.uploadState(capture) } }
    val events = capture.getJSONArray("events")
    val eligible = (0 until events.length()).filter { index ->
        val request = events.getJSONObject(index).getString("request")
        if (readiness) request == "0101" else request in setOf("03", "07", "0A") || request.startsWith("02")
    }
    Text("Snapshot · ${capture.optJSONObject("acquisition")?.optString("ecu") ?: "ECU unrecorded"}", style = MaterialTheme.typography.titleMedium)
    if (eligible.isEmpty()) Text("This saved capture contains no ${if(readiness) "readiness" else "fault or freeze-frame"} requests. No-data does not mean no faults or completed monitors.")
    if (uploaded?.optString("status") != "complete") Text("Interpretation requires this exact capture to be uploaded. Return to Saved capture and review Send capture to GarageAid. Nothing is uploaded by opening this view.")
    eligible.forEach { index ->
        val event = events.getJSONObject(index)
        val request = event.getString("request")
        val title = mapOf("0101" to "Monitor status", "03" to "Stored codes", "07" to "Pending codes", "0A" to "Permanent codes", "020200" to "Freeze-frame cause", "020500" to "Freeze-frame coolant", "020C00" to "Freeze-frame RPM", "020D00" to "Freeze-frame speed")[request] ?: request
        Text("$title · ${event.getString("observed_at")}", style = MaterialTheme.typography.labelLarge)
        if (mechanic) Text("Request $request · Protocol ${event.optInt("protocol")} · ${event.optString("text").take(180)}", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled = !busy && uploaded?.optString("status") == "complete", onClick = {
            busy = true; analysis = null
            scope.launch {
                val client = BackendClient(prefs)
                var selectedReference: JSONObject? = null
                try {
                    check(prefs.accountKey == account)
                    val captureId = uploaded!!.getJSONObject("receipt").getString("capture_id")
                    val selectedEcu = capture.optJSONObject("acquisition")?.optString("ecu")?.takeIf { it.isNotBlank() && it != "null" }
                    val selection = JSONObject().put("capture_id",captureId).put("event_index",index).put("message_offset",0).put("selected_ecu", selectedEcu ?: JSONObject.NULL)
                    selectedReference = selection
                    focus(selection.put("status","analysis_requested"))
                    val result = withTimeout(20_000) { JSONObject(client.json("/v1/diagnostics/observations/review", JSONObject().put("capture_id", captureId).put("event_index", index).put("message_offset", 0).put("selected_ecu", selectedEcu ?: JSONObject.NULL))) }
                    check(prefs.accountKey == account)
                    val decoded = result.getJSONObject("review").getJSONObject("analysis")
                    focus(selection.put("status","analyzed_saved_reply").put("analysis",ObdAiEvidence.captureAnalysis(decoded)))
                    analysis = decoded.toString()
                    status = "Analysis of the saved reply. No observation revision was saved and no vehicle command was sent."
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (prefs.accountKey == account) selectedReference?.let { focus(it.put("status","analysis_unavailable")) }
                    status = e.userMessage("Analysis is unavailable. Check connectivity and reviewed source availability. The original snapshot is retained.")
                }
                finally { client.close(); busy = false }
            }
        }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Interpret $title") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
    analysis?.let { text ->
        val decoded = JSONObject(text)
        Text("Saved reply analysis", style = MaterialTheme.typography.titleMedium)
        Text("${decoded.optString("request")} · ${decoded.optString("observed_at")}", style = MaterialTheme.typography.bodySmall)
        val results = decoded.optJSONArray("results") ?: org.json.JSONArray()
        if (results.length() == 0) Text("No interpretable ECU reply on this page. ${decoded.optString("status").replace('_', ' ')}")
        for (index in 0 until results.length()) {
            val row = results.getJSONObject(index)
            val interpretation = row.optJSONObject("interpretation")
            Text("ECU ${row.optJSONObject("reply")?.optString("ecu")} · ${row.optString("status").replace('_', ' ')}", style = MaterialTheme.typography.titleSmall)
            if (decoded.optString("request").startsWith("02") && interpretation != null) {
                Text("Historical freeze frame · event time is not established", style = MaterialTheme.typography.bodySmall)
                if (row.optString("status") == "decoded_source_candidate" && !row.isNull("selected_value") && row.optBoolean("source_integrity_verified")) {
                    Text("${row.opt("selected_value")} ${interpretation.optString("unit")}", style = MaterialTheme.typography.titleLarge)
                } else Text("No selected frame measurement · ${row.optString("status").replace('_', ' ')}")
                Text("Frame storage: ${row.optString("frame_storage_status", interpretation.optString("frame_storage_status", "not_established")).replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
            } else if (interpretation == null || interpretation.optString("status") != "positive_response" || !row.optBoolean("same_address_stream_complete")) {
                Text("No complete interpreted observation. Incomplete or negative replies are not zero-fault evidence.")
            } else if (readiness) {
                if (row.optJSONObject("support")?.optString("status") != "advertised_in_earlier_same_address_reply") Text("Readiness support is not established by an earlier reply from this ECU.")
                else {
                    Text("Warning lamp commanded ${if(interpretation.optBoolean("MIL_commanded_on")) "on" else "off"} · ${interpretation.optInt("reported_emissions_DTC_count")} reported emissions codes")
                    val monitors = interpretation.optJSONArray("monitors") ?: org.json.JSONArray()
                    for (m in 0 until monitors.length()) { val monitor = monitors.getJSONObject(m); if(!monitor.isNull("name")) Text("${monitor.getString("name").replace('_', ' ')} · ${monitor.getString("status").replace('_', ' ')}") }
                }
            } else {
                val codes = interpretation.optJSONArray("codes")
                if (codes != null) {
                    Text("${interpretation.optString("fault_category")} · ${codes.length()} codes in this reply")
                    for (c in 0 until codes.length()) Text(codes.opt(c).toString(), style = MaterialTheme.typography.titleMedium)
                } else Text("Historical frame evidence: ${interpretation.optString("frame_storage_status").replace('_', ' ')} · ${interpretation.optString("quantity_interpretation").replace('_', ' ')}")
                Text("This is one retained reply; it is not a complete vehicle fault inventory.", style = MaterialTheme.typography.bodySmall)
            }
            if (mechanic) Text(row.toString(2), style = MaterialTheme.typography.bodySmall)
        }
        if (decoded.optInt("next_message_offset", -1) >= 0) Text("Additional replies exist beyond this page. Use reviewed analysis history for all reply pages.")
    }
}
