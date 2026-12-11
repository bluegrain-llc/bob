package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID

/** Server-authenticated reviews are explicit user actions; retries preserve their exact IDs. */
@Composable internal fun ObdObservationReview(prefs: GarageAidPreferences, account: String, captureId: String, eventCount: Int, store: ObdReportStore, reportId: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var event by remember(account, captureId) { mutableIntStateOf(0) }
    var offset by remember(account, captureId) { mutableIntStateOf(0) }
    var ecu by remember(account, captureId) { mutableStateOf("") }
    var origin by remember(account, captureId) { mutableStateOf("unknown") }
    var outcome by remember(account, captureId) { mutableStateOf("unreported") }
    var note by remember(account, captureId) { mutableStateOf("") }
    var review by remember(account, captureId) { mutableStateOf<JSONObject?>(null) }
    var pending by remember(account, captureId, reportId) { mutableStateOf<JSONObject?>(null) }
    var pendingReady by remember(account, captureId, reportId) { mutableStateOf(false) }
    var pendingUnreadable by remember(account, captureId, reportId) { mutableStateOf(false) }
    var outcomeUnreadable by remember(account, captureId) { mutableStateOf(false) }
    var history by remember(account, captureId) { mutableStateOf<JSONObject?>(null) }
    var export by remember(account, captureId) { mutableStateOf<String?>(null) }
    var status by remember(account, captureId) { mutableStateOf("") }
    var outcomeRevision by remember(account, captureId) { mutableStateOf("") }
    var outcomePending by remember(account, captureId) { mutableStateOf<JSONObject?>(null) }
    var laterOutcome by remember(account, captureId) { mutableStateOf("inconclusive") }
    var laterNote by remember(account, captureId) { mutableStateOf("") }
    var laterOrigin by remember(account, captureId) { mutableStateOf("unknown") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(account, reportId) {
        val restored = withContext(Dispatchers.IO) { store.restoreObservation(reportId) }
        pending = restored.request; pendingUnreadable = restored.unreadable; pendingReady = true
    }
    suspend fun request(path: String, body: JSONObject? = null): JSONObject {
        check(prefs.accountKey == account) { "Account changed" }
        val client = BackendClient(prefs)
        return try { withTimeout(20_000) { JSONObject(if (body == null) client.json(path) else client.json(path, body)) }.also { check(prefs.accountKey == account) { "Account changed" } } } finally { client.close() }
    }
    fun run(task: suspend () -> Unit) {
        busy = true
        scope.launch {
            try { task() } catch (e: Exception) { currentCoroutineContext().ensureActive(); status = e.userMessage("Review/save failed. Retry the exact pending save, or discard it and review again. Earlier records remain saved.") }
            finally { busy = false }
        }
    }
    Text("Reviewed analysis history")
    if (pendingUnreadable) {
        Text("The local pending analysis cannot be read. It is retained and no save was replayed. You can still inspect server history. Dismiss this unreadable retry only after checking whether the revision was already saved.")
        TaskAction(enabled = !busy, onClick = { run { withContext(Dispatchers.IO) { store.dismissObservation(reportId) }; pendingUnreadable = false; pending = null; review = null; status = "Unreadable pending retry dismissed explicitly. Review again before saving." } }, label = "Dismiss unreadable analysis retry", primary = false)
    }
    Text("Choose an event and reported ECU, inspect the complete private analysis, then confirm save. Candidates and source-supported values remain separate from your outcome claims. Saving never verifies installed identity or physical compatibility. New analyses and corrections append revisions; raw replies stay unchanged.")
    if (eventCount > 0) {
        Row {
            TaskAction(enabled = !busy && pendingReady && !pendingUnreadable && pending == null && event > 0, onClick = { event--; offset = 0; review = null }, label = "Previous event", primary = false)
            Text("Event ${event + 1} / $eventCount")
            TaskAction(enabled = !busy && pendingReady && !pendingUnreadable && pending == null && event + 1 < eventCount, onClick = { event++; offset = 0; review = null }, label = "Next event", primary = false)
        }
        OutlinedTextField(ecu, { if (it.length <= 16) { ecu = it.uppercase(); review = null } }, enabled = !busy && pendingReady && !pendingUnreadable && pending == null, label = { Text("Reported ECU (blank retains no selected value)") })
        TaskAction(enabled = !busy && pendingReady && !pendingUnreadable && pending == null, onClick = { run {
            val selection = JSONObject().put("capture_id", captureId).put("event_index", event).put("message_offset", offset).put("selected_ecu", ecu.ifBlank { null } ?: JSONObject.NULL)
            review = request("/v1/diagnostics/observations/review", selection)
            status = "Review this exact page, source and decoder provenance before saving."
        } }, label = "Analyze / reanalyze this saved event", primary = false)
        review?.let { preview ->
            Text(preview.getJSONObject("review").toString(2), style = MaterialTheme.typography.bodySmall)
            val next = preview.getJSONObject("review").getJSONObject("analysis").optInt("next_message_offset", -1)
            if (next >= 0) TaskAction(enabled = !busy && pendingReady && !pendingUnreadable && pending == null, onClick = { offset = next; review = null }, label = "Review next reply page", primary = false)
            if (offset > 0) TaskAction(enabled = !busy && pendingReady && !pendingUnreadable && pending == null, onClick = { offset = 0; review = null }, label = "Return to first reply page", primary = false)
            Text("Your evidence origin and outcome are private, unverified claims. No trusted outcome will be created.")
            listOf("unknown", "simulator", "live_user_connection").forEach { value ->
                FilterChip(origin == value, { origin = value }, label = { Text(value) }, enabled = !busy && pendingReady && !pendingUnreadable && pending == null)
            }
            listOf("unreported", "worked", "failed", "inconclusive", "correction").forEach { value ->
                FilterChip(outcome == value, { outcome = value }, label = { Text(value) }, enabled = !busy && pendingReady && !pendingUnreadable && pending == null)
            }
            OutlinedTextField(note, { if (it.toByteArray().size <= 2048) note = it }, label = { Text("Outcome / correction note") }, enabled = !busy && pendingReady && !pendingUnreadable && pending == null)
            TaskAction(enabled = !busy && pendingReady && !pendingUnreadable && pending == null, onClick = { run {
                val exact = JSONObject().put("schema_version", 1).put("id", UUID.randomUUID().toString()).put("parent_revision_id", preview.opt("parent_revision_id") ?: JSONObject.NULL)
                    .put("selection", preview.getJSONObject("review").getJSONObject("selection")).put("review_sha256", preview.getString("review_sha256")).put("consent", true)
                    .put("user_claims", JSONObject().put("evidence_origin", origin).put("outcome", outcome).put("note", note))
                withContext(Dispatchers.IO) { store.saveObservation(reportId, exact) }; pending = exact
                check(request("/v1/diagnostics/observations", exact).getString("id") == exact.getString("id"))
                withContext(Dispatchers.IO) { store.observationSent(reportId, exact) }; pending = null; review = null
                status = "Reviewed revision saved privately. Reanalyze to append another analysis or later outcome/correction."
            } }, label = "I agree — save this reviewed revision privately", primary = true)
        }
    }
    pending?.let { exact ->
        Text("Pending exact save (retained locally): $exact", style = MaterialTheme.typography.bodySmall)
        TaskAction(enabled = !busy, onClick = { run {
            check(request("/v1/diagnostics/observations", exact).getString("id") == exact.getString("id"))
            withContext(Dispatchers.IO) { store.observationSent(reportId, exact) }; pending = null; review = null; status = "Saved exact pending revision."
        } }, label = "Retry exact save", primary = false)
        TaskAction(enabled = !busy, onClick = { run { withContext(Dispatchers.IO) { store.dismissObservation(reportId) }; pending = null; review = null; status = "Pending retry dismissed. Refresh history to check if it was already saved, then review again." } }, label = "Dismiss pending retry and review again", primary = false)
    }
    TaskAction(enabled = !busy, onClick = { run { history = request("/v1/diagnostics/captures/$captureId/observations"); status = "Private revision history for this exact capture." } }, label = "Look up saved revisions", primary = false)
    history?.optJSONArray("results")?.let { rows ->
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            TaskAction(enabled = !busy, onClick = { run { val nextId = row.getString("id"); val nextExport = request("/v1/diagnostics/observations/$nextId/export").toString(2)
                val restored = withContext(Dispatchers.IO) { store.restoreObservation(nextId) }
                outcomeRevision = nextId; outcomePending = restored.request; outcomeUnreadable = restored.unreadable; export = nextExport; status = "Private export includes raw replies, identifiers, claims and source evidence. Review before sharing." } }, label = "Inspect / export revision ${row.getInt("revision")} · ${row.getJSONObject("user_claims").getString("outcome")}", primary = false)
        }
    }
    if (outcomeRevision.isNotBlank()) {
        Text("Append a later outcome / correction to revision $outcomeRevision. This preserves the original analysis and works even if current decoder sources are unavailable. Your report remains unverified.")
        if (outcomeUnreadable) {
            Text("The pending outcome cannot be read. It remains saved locally; no outcome was replayed. Inspect the export before dismissing this unreadable retry.")
            TaskAction(enabled = !busy, onClick = { run { withContext(Dispatchers.IO) { store.dismissObservation(outcomeRevision) }; outcomeUnreadable = false; outcomePending = null } }, label = "Dismiss unreadable outcome retry", primary = false)
        }
        listOf("unknown", "simulator", "live_user_connection").forEach { value -> FilterChip(laterOrigin == value, { laterOrigin = value }, label = { Text(value) }, enabled = !busy && !outcomeUnreadable && outcomePending == null) }
        listOf("worked", "failed", "inconclusive", "correction").forEach { value -> FilterChip(laterOutcome == value, { laterOutcome = value }, label = { Text(value) }, enabled = !busy && !outcomeUnreadable && outcomePending == null) }
        OutlinedTextField(laterNote, { if (it.toByteArray().size <= 2048) laterNote = it }, label = { Text("Later outcome / correction note") }, enabled = !busy && !outcomeUnreadable && outcomePending == null)
        outcomePending?.let { Text("Exact pending outcome: $it", style = MaterialTheme.typography.bodySmall) }
        TaskAction(enabled = !busy && !outcomeUnreadable, onClick = { run {
            val exact = outcomePending ?: JSONObject().put("id", UUID.randomUUID().toString()).put("consent", true).put("user_claims", JSONObject().put("evidence_origin", laterOrigin).put("outcome", laterOutcome).put("note", laterNote)).also {
                withContext(Dispatchers.IO) { store.saveObservation(outcomeRevision, it) }; outcomePending = it
            }
            val response = request("/v1/diagnostics/observations/$outcomeRevision/outcomes", exact)
            check(response.getString("id") == exact.getString("id") && response.getString("revision_id") == outcomeRevision)
            withContext(Dispatchers.IO) { store.observationSent(outcomeRevision, exact) }; outcomePending = null
            export = request("/v1/diagnostics/observations/$outcomeRevision/export").toString(2)
            status = "Outcome appended to this exact revision and evidence."
        } }, label = if (outcomePending == null) "I agree — append this private outcome" else "Retry exact pending outcome", primary = true)
        if (outcomePending != null) TaskAction(enabled = !busy, onClick = { run { withContext(Dispatchers.IO) { store.dismissObservation(outcomeRevision) }; outcomePending = null; status = "Pending retry dismissed. Inspect history before recording a new outcome." } }, label = "Dismiss outcome retry", primary = false)
    }
    export?.let { text ->
        Text(text, style = MaterialTheme.typography.bodySmall)
        TaskAction(enabled = !busy, onClick = { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_TEXT, text), "Share private OBD evidence")) }, label = "Share this private export…", primary = false)
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (status.isNotBlank()) Text(status)
}
