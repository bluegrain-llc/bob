package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Shared by the compact status icon and the dedicated package screen. */
@Stable internal class CarKnowledgeUiState {
    var saved by mutableStateOf<JSONObject?>(null)
    var status by mutableStateOf("")
    var error by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var downloading by mutableStateOf(false)
    var updateStatus by mutableStateOf<JSONObject?>(null)
    var loaded by mutableStateOf(false)
    var readFailed by mutableStateOf(false)
    var job: Job? = null

    suspend fun refresh(store: CarKnowledgeStore, car: ObdVehicle) {
        val summary = withContext(Dispatchers.IO) { store.summary(car) }
        val update = withContext(Dispatchers.IO) { store.updateStatus(car) }
        if (readFailed) { error = false; status = "" }
        saved = summary; updateStatus = update; readFailed = false; loaded = true
    }
}

@Composable internal fun CarKnowledgeStatusIcon(car: ObdVehicle, state: CarKnowledgeUiState, enabled: Boolean, onClick: () -> Unit) {
    val failedUpdate = state.updateStatus?.let { !it.isNull("error") } == true
    val description = when {
        state.busy -> "Downloading"
        !state.loaded -> "Checking saved knowledge"
        state.readFailed -> "Knowledge unavailable"
        state.error || failedUpdate -> if (state.saved != null) "Downloaded; update failed" else "Download failed"
        state.saved != null -> "Downloaded"
        else -> "Not downloaded"
    }
    val drawable = when {
        state.busy || !state.loaded -> R.drawable.ui_knowledge_pending
        state.readFailed || state.error || failedUpdate -> R.drawable.ui_knowledge_error
        state.saved != null -> R.drawable.ui_knowledge_ready
        else -> R.drawable.ui_knowledge_download
    }
    IconButton(onClick, enabled = enabled, modifier = Modifier.size(48.dp).uiNavigates().semantics { stateDescription = description }) {
        Icon(androidx.compose.ui.res.painterResource(drawable), "Car knowledge for ${car.name}", tint = when {
            state.readFailed || state.error || failedUpdate -> MaterialTheme.colorScheme.error
            state.saved != null || state.busy -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        })
    }
}

/** One package in the user's vocabulary; source components appear only in issue details. */
@Composable internal fun CarKnowledgePanel(prefs: GarageAidPreferences, car: ObdVehicle, state: CarKnowledgeUiState, scope: CoroutineScope) {
    UiLocation("${UiFilesystem.basePath()}/knowledge", "Car knowledge", "Inspect source-labeled knowledge and coverage for the selected car.")
    val context = LocalContext.current.applicationContext
    val account = prefs.accountKey
    val store = remember(account) { CarKnowledgeStore(context, account) }
    val reports = remember(account) { CarKnowledgeReports(context, account) }
    var menu by remember(account, car.id) { mutableStateOf(false) }
    var details by rememberSaveable(account, car.id) { mutableStateOf(false) }
    var confirmRemoval by rememberSaveable(account, car.id) { mutableStateOf(false) }
    var issues by rememberSaveable(account, car.id) { mutableStateOf(false) }
    val active by ObdMonitoringService.active.collectAsState()
    fun run(download: Boolean = false, task: suspend () -> Unit) {
        if (state.busy) return
        state.busy = true; state.error = false; state.status = ""; state.downloading = download
        state.job = scope.launch {
            try { check(prefs.accountKey == account); task(); state.refresh(store, car) }
            catch (e: Exception) { currentCoroutineContext().ensureActive(); state.error = true; state.status = e.userMessage("Car knowledge could not be updated. Saved knowledge and readings are retained. Try again when connected.") }
            finally { state.busy = false; state.downloading = false }
        }
    }
    if (confirmRemoval) AlertDialog(
        onDismissRequest = { confirmRemoval = false },
        title = { Text("Remove knowledge for ${car.name}?") },
        text = { Text("Remove this car's download and automatic update subscription. Your car, readings and issue drafts stay saved. Later diagnostic use can download knowledge again.") },
        confirmButton = { TaskAction(enabled = !state.busy && active == null, onClick = {
            confirmRemoval = false
            run {
                check(ObdMonitoringService.active.value == null) { "Stop monitoring before removing knowledge." }
                val cleared = withContext(Dispatchers.IO) { store.remove(car) }
                state.status = if (cleared) "Download removed. Saved readings and car details are kept."
                    else "Download removed. Some offline files could not be cleared."
            }
        }, label = "Remove download", primary = false) },
        dismissButton = { TaskAction(onClick = { confirmRemoval = false }, label = "Cancel", primary = false) },
    )
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(car.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Box {
                GarageAidIconButton(R.drawable.ui_more, "Knowledge actions for ${car.name}", { menu = true }, state.loaded && !state.busy)
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (details) "Hide package details" else "Package details") }, onClick = { details = !details; menu = false })
                    DropdownMenuItem(text = { Text(if (issues) "Close package issues" else "Report a package issue") }, onClick = { issues = !issues; menu = false })
                    if (state.saved != null) DropdownMenuItem(text = { Text("Remove downloaded knowledge") }, enabled = active == null,
                        onClick = { menu = false; confirmRemoval = true })
                }
            }
        }
        Text("${car.year}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(when { state.downloading -> "Downloading…"; !state.loaded -> "Checking saved knowledge…"; state.readFailed -> "Knowledge unavailable"; state.saved == null -> "Not downloaded · Download for offline definitions"; else -> "Downloaded · Updates automatically when online" },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!state.loaded || state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.status.isNotBlank()) Text(state.status, style = MaterialTheme.typography.bodyMedium, color = if (state.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        TaskAction(onClick = { run(download = true) {
            CarKnowledgeDownloads.load(context, prefs, car, update = true)
            state.status = "Download complete."
        } }, enabled = state.loaded && !state.busy, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = if (state.saved == null) "Download car knowledge" else "Check for knowledge updates" }, label = if (state.saved == null) "Download" else "Check updates", primary = true)
        if (state.downloading) TaskAction(onClick = {
            state.job?.cancel(); state.status = "Download cancelled. Saved knowledge and readings are retained."; state.error = false
        }, modifier = Modifier.heightIn(min = 48.dp), label = "Cancel download", primary = false)
        if (state.saved != null && active != null) Text("Stop monitoring before removing knowledge.", style = MaterialTheme.typography.bodySmall)
        if (details) {
            if (state.saved != null) Text("Package ${state.saved!!.getString("sha256").take(12)}", style = MaterialTheme.typography.bodySmall)
            Text("Diagnostic definitions and related OBD information for ${car.name}. A download does not establish vehicle compatibility.", style = MaterialTheme.typography.bodySmall)
            state.updateStatus?.let { update ->
                if (update.isNull("error")) Text("Last checked: ${runCatching { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(Instant.parse(update.getString("checked_at"))) }.getOrDefault("Time unavailable")}", style = MaterialTheme.typography.bodySmall)
            }
        }
        state.updateStatus?.takeUnless { it.isNull("error") }?.let { update -> Text("Last download/update: ${update.getString("error")}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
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
        TaskAction(onClick = { run {
            val draft = withContext(Dispatchers.IO) { reports.draft(car, runCatching { store.installed(car) }.getOrNull(), summary, details, "manual",
                packageDigest = store.summary(car)?.getString("sha256")) }
            draftId = draft.getString("id"); status = "Draft saved on this phone. Review it before submitting."
        } }, enabled = !busy && summary.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp), label = "Save issue draft", primary = false)
    }
    drafts.take(visibleDrafts).forEach { draft ->
        SettingRow(R.drawable.ui_chat, draft.getString("summary"), "Review this saved issue draft", { draftId = draft.getString("id"); showPayload = false }, !busy)
    }
    if (drafts.size > visibleDrafts) TaskAction(onClick = { visibleDrafts += 20 }, modifier = Modifier.heightIn(min = 48.dp), label = "Show older issue drafts", primary = false)
    drafts.firstOrNull { it.getString("id") == draftId }?.let { draft ->
        Text(draft.getString("summary"), style = MaterialTheme.typography.titleMedium)
        Text(draft.getString("details"))
        Text("${draft.getString("dataset")} · ${draft.getInt("year")} · ${if (draft.isNull("package_sha256")) "No downloaded package" else "Package " + draft.getString("package_sha256").take(12)}", style = MaterialTheme.typography.bodySmall)
        TaskAction(onClick = { showPayload = !showPayload }, modifier = Modifier.heightIn(min = 48.dp), label = if (showPayload) "Hide private payload" else "Inspect private payload", primary = false)
        if (showPayload) Text(draft.toString(2), style = MaterialTheme.typography.bodySmall)
        if (submitted) Text("Received by GarageAid. The draft remains saved.")
        TaskAction(onClick = { run {
            val client = BackendClient(prefs)
            try { withTimeout(20_000) { withContext(Dispatchers.IO) { reports.submit(draftId) { exact ->
                check(prefs.accountKey == account)
                JSONObject(client.json("/v1/knowledge/reports", exact))
            } } }; status = "Package issue received by GarageAid." }
            finally { client.close() }
        } }, enabled = !busy && !submitted, modifier = Modifier.heightIn(min = 48.dp), label = "Submit private package issue", primary = true)
        TaskAction(onClick = { draftId = ""; summary = ""; details = ""; showPayload = false }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp), label = "Create another issue", primary = false)
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
}
