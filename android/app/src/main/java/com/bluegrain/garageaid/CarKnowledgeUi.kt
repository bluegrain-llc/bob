package com.bluegrain.garageaid

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    var loaded by remember(account, car.id) { mutableStateOf(false) }
    var readFailed by remember(account, car.id) { mutableStateOf(false) }
    var menu by remember(account, car.id) { mutableStateOf(false) }
    var details by rememberSaveable(account, car.id) { mutableStateOf(false) }
    var confirmRemoval by rememberSaveable(account, car.id) { mutableStateOf(false) }
    var issues by rememberSaveable(account, car.id) { mutableStateOf(false) }
    val active by ObdMonitoringService.active.collectAsState()
    LaunchedEffect(account, car.id) {
        while (true) {
            try { saved = withContext(Dispatchers.IO) { store.summary(car) }; updateStatus = withContext(Dispatchers.IO) { store.updateStatus(car) }; readFailed = false }
            catch (_: Exception) { currentCoroutineContext().ensureActive(); readFailed = true; error = true; status = "Saved knowledge could not be opened. Keep your data and update the app or retry the download." }
            loaded = true
            delay(2_000)
        }
    }
    fun run(task: suspend () -> Unit) {
        if (busy) return
        busy = true; error = false
        scope.launch {
            try { check(prefs.accountKey == account); task(); saved = withContext(Dispatchers.IO) { store.summary(car) }; updateStatus = withContext(Dispatchers.IO) { store.updateStatus(car) } }
            catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Car knowledge could not be updated. Saved knowledge and readings are retained. Try again when connected.") }
            finally { busy = false }
        }
    }
    if (confirmRemoval) AlertDialog(
        onDismissRequest = { confirmRemoval = false },
        title = { Text("Remove knowledge for ${car.name}?") },
        text = { Text("Remove this car's download and automatic update subscription. Your car, readings and issue drafts stay saved. Later diagnostic use can download knowledge again.") },
        confirmButton = { TextButton(enabled = !busy && active == null, onClick = {
            confirmRemoval = false
            run {
                check(ObdMonitoringService.active.value == null) { "Stop monitoring before removing knowledge." }
                withContext(Dispatchers.IO) { store.remove(car) }
                status = "Download removed. Saved readings and car details are kept."
            }
        }) { Text("Remove download") } },
        dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("Cancel") } },
    )
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Car knowledge", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Box {
                GarageAidIconButton(R.drawable.ui_more, "Knowledge actions for ${car.name}", { menu = true }, loaded && !busy)
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (details) "Hide package details" else "Package details") }, onClick = { details = !details; menu = false })
                    DropdownMenuItem(text = { Text(if (issues) "Close package issues" else "Report a package issue") }, onClick = { issues = !issues; menu = false })
                    if (saved != null) DropdownMenuItem(text = { Text("Remove downloaded knowledge") }, enabled = active == null,
                        onClick = { menu = false; confirmRemoval = true })
                }
            }
        }
        Text(when { !loaded -> "Checking saved knowledge…"; readFailed -> "Knowledge unavailable"; saved == null -> "Not downloaded · Download for offline definitions"; else -> "Downloaded · Updates automatically when online" },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!loaded || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodyMedium, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        OutlinedButton(onClick = { run {
            CarKnowledgeDownloads.load(context, prefs, car, update = true)
            status = "Download complete."
        } }, enabled = loaded && !busy, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = if (saved == null) "Download car knowledge" else "Check for knowledge updates" }) {
            Text(if (saved == null) "Download" else "Check updates")
        }
        if (saved != null && active != null) Text("Stop monitoring before removing knowledge.", style = MaterialTheme.typography.bodySmall)
        if (details) {
            if (saved != null) Text("Package ${saved!!.getString("sha256").take(12)}", style = MaterialTheme.typography.bodySmall)
            Text("Diagnostic definitions and related OBD information for ${car.name}. A download does not establish vehicle compatibility.", style = MaterialTheme.typography.bodySmall)
            updateStatus?.let { update ->
                if (update.isNull("error")) Text("Last checked: ${runCatching { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(Instant.parse(update.getString("checked_at"))) }.getOrDefault("Time unavailable")}", style = MaterialTheme.typography.bodySmall)
            }
        }
        updateStatus?.takeUnless { it.isNull("error") }?.let { update -> Text("Last download/update: ${update.getString("error")}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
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
