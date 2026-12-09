package com.bluegrain.garageaid

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** One package in the user's vocabulary; source components appear only in issue details. */
@Composable internal fun CarKnowledgePanel(prefs: GarageAidPreferences, car: ObdVehicle) {
    val context = LocalContext.current.applicationContext
    val account = prefs.accountKey
    val store = remember(account) { CarKnowledgeStore(context, account) }
    val reports = remember(account) { CarKnowledgeReports(context, account) }
    val scope = rememberCoroutineScope()
    var saved by remember(account, car.id) { mutableStateOf<JSONObject?>(null) }
    var status by remember(account, car.id) { mutableStateOf("") }
    var error by remember(account, car.id) { mutableStateOf(false) }
    var busy by remember(account, car.id) { mutableStateOf(false) }
    var updateStatus by remember(account, car.id) { mutableStateOf<JSONObject?>(null) }
    var issues by rememberSaveable(account, car.id) { mutableStateOf(false) }
    val active by ObdMonitoringService.active.collectAsState()
    LaunchedEffect(account, car.id) {
        while (true) {
            try { saved = withContext(Dispatchers.IO) { store.summary(car) }; updateStatus = withContext(Dispatchers.IO) { store.updateStatus(car) } }
            catch (_: Exception) { currentCoroutineContext().ensureActive(); error = true; status = "Saved knowledge could not be opened. Keep your data and update the app or retry the download." }
            delay(2_000)
        }
    }
    fun run(task: suspend () -> Unit) {
        busy = true; error = false
        scope.launch {
            try { check(prefs.accountKey == account); task(); saved = withContext(Dispatchers.IO) { store.summary(car) } }
            catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Car knowledge could not be updated. Saved knowledge and readings are retained. Try again when connected.") }
            finally { busy = false }
        }
    }
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        HorizontalDivider()
        Text("Car knowledge", style = MaterialTheme.typography.titleLarge)
        Text(if (saved == null) "Not downloaded for ${car.name}. Download once to keep diagnostic definitions and related OBD information available offline."
            else "Saved on this phone for ${car.name}. Updates are checked automatically when connected.")
        if (saved != null) Text("Package ${saved!!.getString("sha256").take(12)}", style = MaterialTheme.typography.bodySmall)
        updateStatus?.let { update ->
            if (!update.isNull("error")) Text("Last download/update: ${update.getString("error")}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            else Text("Last checked: ${runCatching { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(Instant.parse(update.getString("checked_at"))) }.getOrDefault("Time unavailable")}", style = MaterialTheme.typography.bodySmall)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodyMedium, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        OutlinedButton(onClick = { run {
            CarKnowledgeDownloads.load(context, prefs, car, update = true)
            status = "Download complete."
        } }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (saved == null) "Download car knowledge" else "Check for knowledge updates") }
        if (saved != null) {
            TextButton(onClick = { run {
                withContext(Dispatchers.IO) { store.remove(car) }
                status = "Downloaded knowledge removed for this car. Saved readings and cars are retained. Open OBD or use Download to get it again."
            } }, enabled = !busy && active == null, modifier = Modifier.heightIn(min = 48.dp)) { Text("Remove downloaded knowledge") }
            if (active != null) Text("Stop monitoring before removing knowledge.", style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { issues = !issues }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (issues) "Close package issues" else "Report a package issue") }
        if (issues) CarKnowledgeIssueEditor(prefs, car, store, reports)
    }
}

@Composable private fun CarKnowledgeIssueEditor(prefs: GarageAidPreferences, car: ObdVehicle, store: CarKnowledgeStore, reports: CarKnowledgeReports) {
    val account = prefs.accountKey
    val scope = rememberCoroutineScope()
    var summary by rememberSaveable(account, car.id) { mutableStateOf("") }
    var details by rememberSaveable(account, car.id) { mutableStateOf("") }
    var draftId by rememberSaveable(account, car.id) { mutableStateOf("") }
    var drafts by remember(account, car.id) { mutableStateOf(emptyList<JSONObject>()) }
    var submitted by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var showPayload by remember { mutableStateOf(false) }
    var visibleDrafts by remember(account, car.id) { mutableStateOf(20) }
    suspend fun reload() {
        drafts = withContext(Dispatchers.IO) { reports.list(car) }
        submitted = draftId.isNotBlank() && withContext(Dispatchers.IO) { reports.submitted(draftId) }
    }
    LaunchedEffect(account, car.id, draftId) { try { reload() } catch (_: Exception) { currentCoroutineContext().ensureActive(); status = "Could not open saved issue drafts. No issue was submitted." } }
    fun run(task: suspend () -> Unit) {
        busy = true
        scope.launch {
            try { check(prefs.accountKey == account); task(); reload() }
            catch (e: Exception) { currentCoroutineContext().ensureActive(); status = e.userMessage("The request failed. Your exact draft remains saved; retry when connected.") }
            finally { busy = false }
        }
    }
    Text("Package issue", style = MaterialTheme.typography.titleMedium)
    Text("A private issue sends your notes, model/year and exact knowledge version to GarageAid. It includes no saved adapter replies, photos or recordings. Review the draft before submitting.", style = MaterialTheme.typography.bodySmall)
    if (draftId.isBlank()) {
        OutlinedTextField(summary, { if (it.toByteArray().size <= 512) summary = it }, label = { Text("What is wrong?") }, enabled = !busy, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(details, { if (it.toByteArray().size <= 8192) details = it }, label = { Text("Expected and observed behavior") }, enabled = !busy, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = { run {
            val draft = withContext(Dispatchers.IO) { reports.draft(car, runCatching { store.installed(car) }.getOrNull(), summary, details, "manual",
                packageDigest = store.summary(car)?.getString("sha256")) }
            draftId = draft.getString("id"); status = "Draft saved on this phone. Review it before submitting."
        } }, enabled = !busy && summary.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) { Text("Save issue draft") }
    }
    drafts.take(visibleDrafts).forEach { draft ->
        TextButton(onClick = { draftId = draft.getString("id"); showPayload = false }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text(draft.getString("summary")) }
    }
    if (drafts.size > visibleDrafts) TextButton(onClick = { visibleDrafts += 20 }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Show older issue drafts") }
    drafts.firstOrNull { it.getString("id") == draftId }?.let { draft ->
        Text(draft.getString("summary"), style = MaterialTheme.typography.titleMedium)
        Text(draft.getString("details"))
        Text("${draft.getString("dataset")} · ${draft.getInt("year")} · ${if (draft.isNull("package_sha256")) "No downloaded package" else "Package " + draft.getString("package_sha256").take(12)}", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { showPayload = !showPayload }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (showPayload) "Hide private payload" else "Inspect private payload") }
        if (showPayload) Text(draft.toString(2), style = MaterialTheme.typography.bodySmall)
        if (submitted) Text("Received by GarageAid. The draft remains saved.")
        Button(onClick = { run {
            val client = BackendClient(prefs)
            try { withTimeout(20_000) { withContext(Dispatchers.IO) { reports.submit(draftId) { exact ->
                check(prefs.accountKey == account)
                JSONObject(client.json("/v1/knowledge/reports", exact))
            } } }; status = "Package issue received by GarageAid." }
            finally { client.close() }
        } }, enabled = !busy && !submitted, modifier = Modifier.heightIn(min = 48.dp)) { Text("Submit private package issue") }
        TextButton(onClick = { draftId = ""; summary = ""; details = ""; showPayload = false }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Create another issue") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
}
