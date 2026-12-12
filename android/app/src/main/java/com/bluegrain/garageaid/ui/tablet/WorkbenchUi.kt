package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.util.UUID

@Composable internal fun AppViewChooser(current: AppView?, onBack: (() -> Unit)? = null, choose: (AppView) -> Unit) {
    Column(Modifier.fillMaxSize()) {
    if(onBack != null) WorkspaceTopBar(onBack)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if(onBack != null) PageBar("App view", onBack)
        else Text("How will you use GarageAid?", style = MaterialTheme.typography.headlineSmall)
        Text("Switch later in Settings → App view. Your saved data stays with you.")
        AppView.entries.forEach { view ->
            PreferenceChoice(view.label, if(view == AppView.PERSONAL) "Your own cars and garage tools." else "Adapters, cars, clients and a worklog.", current == view) { choose(view) }
        }
    }
    }
}

@Composable internal fun WorkbenchHome(prefs: GarageAidPreferences, view: AppView?, navigate: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val account = prefs.accountKey
    var cars by remember(account) { mutableStateOf(emptyList<ObdVehicle>()) }
    var error by remember(account) { mutableStateOf(false) }
    fun reload() {
        runCatching { VehicleStore(context, account).vehicles() }
            .onSuccess { cars = it; error = false }
            .onFailure { error = true }
    }
    LaunchedEffect(account) { reload() }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (error) {
                Text("Could not open saved cars. Try again.", color = MaterialTheme.colorScheme.error)
                TaskAction(::reload, label = "Try again", primary = false)
            }
            if (UiAvailability.WORKSHOP_ONLY.allows(view)) {
                WorkbenchRow("Clients", "Contact information and their cars") { navigate("clients") }
            }
            WorkbenchRow("Cars", cars.firstOrNull { it.id == prefs.workingVehicleId }?.name ?: "Choose a car, or work without one") { navigate("vehicles") }
            WorkbenchRow("Diagnostics", "Connect an adapter, read and review") { navigate("diagnostics") }
            WorkbenchRow("Capture media", "Photos and video") { navigate("capture") }
            if (UiAvailability.WORKSHOP_ONLY.allows(view)) {
                WorkbenchRow("Worklog", "Record findings, completed work and parts") { navigate("worklog") }
            }
            WorkbenchRow("Library", "Saved files and conversations") { navigate("library") }
            WorkbenchRow("Settings", "App view, voice, camera and device access") { navigate("configuration") }
        }
    }
}

@AvailableIn(UiAvailability.WORKSHOP_ONLY)
@Composable internal fun WorkshopScreen(prefs: GarageAidPreferences, root: String, navigate: (String) -> Unit, onBack: () -> Unit, onTaskChanged: (String) -> Unit = {}) {
    if (!UiAvailability.WORKSHOP_ONLY.allows(prefs.appView)) return
    val context = LocalContext.current.applicationContext
    val account = prefs.accountKey
    val store = remember(account) { WorkshopStore(context, account) }
    val change by WorkshopStore.changes.collectAsState()
    var doc by remember(account) { mutableStateOf(WorkshopDocument()) }
    var cars by remember(account) { mutableStateOf(emptyList<ObdVehicle>()) }
    var error by remember(account) { mutableStateOf("") }
    var route by rememberSaveable(account, root) { mutableStateOf("") }
    var selected by rememberSaveable(account, root) { mutableStateOf("") }
    var jobFormFromList by rememberSaveable(account, root) { mutableStateOf(false) }
    var clientNameFilter by rememberSaveable(account, root) { mutableStateOf("") }
    var clientPhoneFilter by rememberSaveable(account, root) { mutableStateOf("") }
    var clientEmailFilter by rememberSaveable(account, root) { mutableStateOf("") }
    var showClientFilters by rememberSaveable(account, root) { mutableStateOf(false) }
    var filter by rememberSaveable(account, root) { mutableStateOf("All") }
    var showWorklogFilters by rememberSaveable(account, root) { mutableStateOf(false) }
    DisposableEffect(account, root, route) { onTaskChanged(route); onDispose { onTaskChanged("") } }
    val routeTitle = when (route) {
        "client" -> "Client"
        "client-cars" -> "Linked cars"
        "client-history" -> "Client work history"
        "job-status" -> "Job status"
        "client-form" -> "Client details"
        "job" -> "Job"
        "job-form" -> "Job details"
        else -> "Work entry"
    }
    if(route.isNotEmpty()) UiLocation("${UiFilesystem.basePath()}/$route", routeTitle, when(route) {
        "client-form" -> "Edit a client's contact information. Save validates and keeps it on this phone."
        "client" -> "Review the selected client contact information. Linked cars and work history have separate destinations."
        "client-cars" -> "Review cars linked to the selected client."
        "client-history" -> "Review recorded work for the selected client."
        "job-status" -> "Review and explicitly save the current job status."
        "job-form" -> "Edit a job's title, client, car, status and notes."
        "job" -> "Review a job, work entries and status."
        else -> "Enter work performed, entry type and optional time before saving locally."
    })
    fun reload() { try { doc = store.load(); cars = VehicleStore(context, account).vehicles(); error = "" } catch (_: Exception) { error = "Could not open saved work. Your data is kept. Try again." } }
    LaunchedEffect(account, change) { reload() }
    fun back() { route = when(route) {
        "client-cars", "client-history" -> "client"
        "client-form" -> if(doc.clients.any { it.id == selected }) "client" else ""
        "job-status", "entry", "job-form" -> if(doc.jobs.any { it.id == selected }) "job" else ""
        else -> ""
    } }
    fun backToPrevious() { if (route == "job-form" && jobFormFromList) route = "" else back() }
    fun openJob(id: String) { selected = id; route = "job" }
    fun save(changeDocument: (WorkshopDocument) -> WorkshopDocument) { try { check(prefs.accountKey == account); doc = store.update(changeDocument); error = ""; route = "" } catch (_: Exception) { error = "Could not save. Check the fields and try again. Your draft is kept." } }
    val client = doc.clients.firstOrNull { it.id == selected }
    val job = doc.jobs.firstOrNull { it.id == selected }
    fun carLabel(id: String) = cars.firstOrNull { it.id == id }?.let { "${it.year} ${it.name}" } ?: "No car assigned"
    fun clientLabel(id: String) = doc.clients.firstOrNull { it.id == id }?.name ?: "No client assigned"
    @Composable fun JobRow(j: WorkshopJob) = WorkbenchRow(j.title, "${j.status} · ${carLabel(j.carId)} · ${clientLabel(j.clientId)}") { openJob(j.id) }
    val activeClientFilters = listOf(clientNameFilter, clientPhoneFilter, clientEmailFilter).count { it.isNotBlank() }
    if (showClientFilters && root == "clients" && route.isEmpty()) ClientFiltersDialog(
        clientNameFilter, clientPhoneFilter, clientEmailFilter,
        onDismiss = { showClientFilters = false },
        onApply = { name, phone, email ->
            clientNameFilter = name.trim(); clientPhoneFilter = phone.trim(); clientEmailFilter = email.trim()
            showClientFilters = false
        },
    )
    val worklogList = root == "worklog" && route.isEmpty()
    if (showWorklogFilters && worklogList) WorklogFiltersDialog(filter,
        onDismiss = { showWorklogFilters = false },
        onApply = { filter = it; showWorklogFilters = false },
    )
    Column(Modifier.fillMaxSize()) {
        if (route.isNotEmpty()) PageBar(routeTitle, ::backToPrevious, onUp = ::back)
        else if(root == "clients") PageBar("Clients", onBack) {
            TaskAction({ showClientFilters = true }, Modifier.semantics {
                stateDescription = if (activeClientFilters == 0) "No filters applied" else "$activeClientFilters filters applied"
            }, label = "Filter clients", icon = R.drawable.ui_filter)
            Spacer(Modifier.width(8.dp))
            TaskAction({ selected = ""; route = "client-form" }, navigates = true, label = "Add client", primary = true)
        }
        else if(root == "worklog") PageBar("Worklog", onBack) {
            TaskAction({ showWorklogFilters = true }, Modifier.semantics {
                stateDescription = if(filter == "All") "No filters applied" else "Status: $filter"
            }, label = "Filter worklog", icon = R.drawable.ui_filter)
            Spacer(Modifier.width(8.dp))
            TaskAction({ selected = ""; route = "job-form" }, navigates = true, label = "New job", primary = true, icon = R.drawable.ui_plus)
        }
        Column(Modifier.weight(1f).widthIn(max = if(worklogList) 688.dp else 720.dp).fillMaxWidth().align(Alignment.CenterHorizontally).verticalScroll(rememberScrollState())
            .padding(horizontal = if(worklogList) 16.dp else 24.dp, vertical = if(worklogList) 8.dp else 24.dp), verticalArrangement = Arrangement.spacedBy(if(worklogList) 8.dp else 16.dp)) {
            if (error.isNotBlank()) { Text(error, color = MaterialTheme.colorScheme.error); TaskAction(::reload, label = "Try again", primary = false) }
            when (route) {
                "client-form" -> WorkshopForm(store, "client:${selected.ifBlank { "new" }}", client?.json() ?: JSONObject(), listOf("name" to "Name", "phone" to "Phone (optional)", "email" to "Email (optional)", "notes" to "Notes (optional)"), emptyMap(), "Save client") { draft ->
                    val id = selected.ifBlank { UUID.randomUUID().toString() }
                    val c = try { WorkshopClient(id, draft.optString("name").trim(), draft.optString("phone").trim(), draft.optString("email").trim(), draft.optString("notes").trim()) } catch (_: Exception) { error = "Enter a name. Check the contact fields and notes."; return@WorkshopForm }
                    save { old -> old.copy(clients = old.clients.filterNot { it.id == id } + c).withDraft("client:${selected.ifBlank { "new" }}", null) }
                    if (error.isEmpty()) { selected = id; route = "client" }
                }
                "client" -> if (client != null) {
                    Text(client.name, style = MaterialTheme.typography.headlineSmall)
                    if(client.phone.isNotBlank()) Text(client.phone)
                    if(client.email.isNotBlank()) Text(client.email)
                    if(client.notes.isNotBlank()) Text(client.notes)
                    TaskAction({ route = "client-form" }, navigates = true, label = "Edit client", primary = false)
                    SettingRow(R.drawable.ui_car, "Linked cars", "${cars.count { doc.carClients[it.id] == client.id }} cars", { route = "client-cars" })
                    SettingRow(R.drawable.ui_history, "Work history", "${doc.jobs.count { it.clientId == client.id }} jobs", { route = "client-history" })
                }
                "client-cars" -> if(client != null) {
                    Text(client.name, style = MaterialTheme.typography.titleMedium)
                    val linked = cars.filter { doc.carClients[it.id] == client.id }
                    if(linked.isEmpty()) Text("No cars linked to this client.")
                    linked.forEach { c -> WorkbenchRow(c.name, c.year.toString()) { prefs.workingVehicleId = c.id; navigate("vehicles") } }
                    TaskAction({ store.saveDraft("new_car_client", JSONObject().put("client", client.id)); navigate("vehicles") }, navigates = true, label = "Add or link a car", icon = R.drawable.ui_plus)
                }
                "client-history" -> if(client != null) {
                    Text(client.name, style = MaterialTheme.typography.titleMedium)
                    val jobs = doc.jobs.filter { it.clientId == client.id }
                    if(jobs.isEmpty()) Text("No work recorded for this client. Create jobs in Worklog.")
                    jobs.forEach { JobRow(it) }
                }
                "job-form" -> WorkshopForm(store, "job:${selected.ifBlank { "new" }}", job?.json() ?: JSONObject().put("status", "Open"), listOf("title" to "Title / concern", "notes" to "Notes (optional)"), buildMap {
                    put("client_id", "Client (optional)" to (listOf("" to "No client assigned") + doc.clients.map { it.id to it.name }))
                    put("car_id", "Car (optional)" to (listOf("" to "No car assigned") + cars.map { it.id to "${it.year} ${it.name}" }))
                    put("status", "Status" to WorkshopJob.statuses.map { it to it })
                }, "Save job") { draft ->
                    val id = selected.ifBlank { UUID.randomUUID().toString() }
                    try {
                        val next = WorkshopJob(id, draft.optString("title").trim(), draft.optString("client_id"), draft.optString("car_id"), draft.optString("status", "Open"), draft.optString("notes"))
                        save { old -> old.copy(jobs = old.jobs.filterNot { it.id == id } + next.copy(entries = old.jobs.firstOrNull { it.id == id }?.entries.orEmpty())).withDraft("job:${selected.ifBlank { "new" }}", null) }
                        if(error.isEmpty()) { selected = id; route = "job" }
                    } catch (_: Exception) { error = "Enter a title and check the selected client, car and status. Your draft is kept." }
                }
                "job" -> if (job != null) {
                    Text(job.title, style = MaterialTheme.typography.headlineSmall)
                    Text("${job.status} · ${carLabel(job.carId)}"); Text(clientLabel(job.clientId))
                    if(job.notes.isNotBlank()) Text(job.notes)
                    TaskAction({ jobFormFromList = false; route = "job-form" }, navigates = true, label = "Edit details", primary = false)
                    TaskAction({ route = "entry" }, navigates = true, label = "Add work entry", primary = true)
                    Text("Work entries", style = MaterialTheme.typography.titleMedium)
                    if(job.entries.isEmpty()) Text("No work recorded yet.")
                    job.entries.forEach { entry ->
                        HorizontalDivider(); Text("${entry.type}${if(entry.hours.isNotBlank()) " · ${entry.hours} h" else ""}", style = MaterialTheme.typography.titleSmall)
                        Text(entry.text); Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(entry.created)), style = MaterialTheme.typography.bodySmall)
                    }
                    SettingRow(R.drawable.ui_check, "Status", job.status, { route = "job-status" })
                }
                "job-status" -> if(job != null) {
                    var chosen by rememberSaveable(job.id) { mutableStateOf(job.status) }
                    WorkshopJob.statuses.forEach { status -> PreferenceChoice(status, "Update the current job status.", chosen == status) { chosen = status } }
                    TaskAction({ save { old -> old.copy(jobs = old.jobs.map { if(it.id == job.id) it.copy(status = chosen) else it }) }; if(error.isEmpty()) route = "job" }, navigates = true, label = "Save job status", primary = true)
                }
                "entry" -> if(job != null) WorkshopForm(store, "entry:${job.id}", JSONObject().put("type", "Inspection"), listOf("text" to "What happened?", "hours" to "Time spent, hours (optional)"), mapOf("type" to ("Entry type" to WorkEntry.types.map { it to it })), "Save entry") { draft ->
                    try {
                        val entry = WorkEntry(UUID.randomUUID().toString(), draft.optString("type", "Inspection"), draft.optString("text").trim(), draft.optString("hours").trim())
                        save { old -> old.copy(jobs = old.jobs.map { if(it.id == job.id) it.copy(entries = it.entries + entry) else it }).withDraft("entry:${job.id}", null) }
                        if(error.isEmpty()) route = "job"
                    } catch (_: Exception) { error = "Enter a work description and a valid optional time from 0 to 999 hours." }
                }
                else -> when(root) {
                    "clients" -> {
                        if (activeClientFilters > 0) Text("Filters applied: " + listOfNotNull(
                            clientNameFilter.takeIf { it.isNotBlank() }?.let { "Name: $it" },
                            clientPhoneFilter.takeIf { it.isNotBlank() }?.let { "Phone: $it" },
                            clientEmailFilter.takeIf { it.isNotBlank() }?.let { "Email: $it" },
                        ).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        val matches = doc.clients.filter {
                            it.name.contains(clientNameFilter, true) && it.phone.contains(clientPhoneFilter, true) && it.email.contains(clientEmailFilter, true)
                        }
                        if(matches.isEmpty()) Text(if (activeClientFilters > 0) "No clients match these filters. Change or clear the filters to see more clients." else "No clients yet. Add a client to get started.")
                        matches.forEach { c -> WorkbenchRow(c.name, "${doc.carClients.values.count { it == c.id }} cars · ${c.phone.ifBlank { "No phone saved" }}") { selected = c.id; route = "client" } }
                    }
                    "worklog" -> {
                        if(filter != "All") Text("Status: $filter", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val matching = doc.jobs.filter { filter == "All" || it.status == filter }
                        if(matching.isEmpty()) {
                            if(doc.jobs.isEmpty()) EmptyState("No jobs yet",
                                "Create a job to record work, findings and parts.")
                            else EmptyState("No jobs with this status", "Change the status filter or choose All to see more work.")
                        }
                        matching.forEach { j -> WorklogJobRow(j, "${carLabel(j.carId)} · ${clientLabel(j.clientId)}",
                            onOpen = { openJob(j.id) }, onEdit = { selected = j.id; jobFormFromList = true; route = "job-form" }) }
                    }

                }
            }
        }
    }
}

@Composable private fun WorklogFiltersDialog(status: String, onDismiss: () -> Unit, onApply: (String) -> Unit) {
    var draftStatus by rememberSaveable { mutableStateOf(status) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filter worklog") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            (listOf("All") + WorkshopJob.statuses).forEach { value ->
                PreferenceChoice(value, if(value == "All") "Show all saved work." else "Show work with this status.", draftStatus == value) { draftStatus = value }
            }
        } },
        confirmButton = { TaskAction({ onApply(draftStatus) }, label = "Apply filters", primary = true, icon = R.drawable.ui_check) },
        dismissButton = { TaskAction(onDismiss, label = "Cancel") },
    )
}

@Composable private fun WorklogJobRow(job: WorkshopJob, assignment: String, onOpen: () -> Unit, onEdit: () -> Unit) {
    OutlinedCard(shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).heightIn(min = 56.dp).uiLink(job.title, "Open this saved job or maintenance record and its work entries.").clickable(onClick = onOpen)
                .padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.Center) {
                Text(job.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(assignment, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${job.status} · ${job.entries.size} ${if(job.entries.size == 1) "entry" else "entries"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GarageAidIconButton(R.drawable.ui_edit, "Edit ${job.title}", onEdit, modifier = Modifier.uiNavigates())
        }
    }
}

@Composable private fun ClientFiltersDialog(name: String, phone: String, email: String, onDismiss: () -> Unit, onApply: (String, String, String) -> Unit) {
    var draftName by rememberSaveable { mutableStateOf(name) }
    var draftPhone by rememberSaveable { mutableStateOf(phone) }
    var draftEmail by rememberSaveable { mutableStateOf(email) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filter clients") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Match all filled fields. Leave a field empty to include any value.")
                OutlinedTextField(draftName, { draftName = it.take(160) }, label = { Text("Name contains") }, singleLine = true, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Name contains" })
                OutlinedTextField(draftPhone, { draftPhone = it.take(160) }, label = { Text("Phone contains") }, singleLine = true, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Phone contains" })
                OutlinedTextField(draftEmail, { draftEmail = it.take(160) }, label = { Text("Email contains") }, singleLine = true, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Email contains" })
                TaskAction({ onApply("", "", "") }, label = "Clear filters", icon = R.drawable.ui_close)
            }
        },
        confirmButton = { TaskAction({ onApply(draftName, draftPhone, draftEmail) }, label = "Apply filters", primary = true, icon = R.drawable.ui_check) },
        dismissButton = { TaskAction(onDismiss, label = "Cancel") },
    )
}

@Composable internal fun WorkbenchRow(title: String, detail: String, onClick: () -> Unit) {
    SettingRow(when {
        title == "Settings" -> R.drawable.ui_settings
        title.contains("car", true) -> R.drawable.ui_car
        title.contains("diagnos", true) -> R.drawable.ui_obd
        title.contains("capture", true) -> R.drawable.ui_photo
        title.contains("library", true) || title.contains("file", true) -> R.drawable.ui_media
        title.contains("conversation", true) -> R.drawable.ui_chat
        else -> R.drawable.ui_history
    }, title, detail, onClick)
    HorizontalDivider()
}
@AvailableIn(UiAvailability.WORKSHOP_ONLY)
@Composable internal fun WorkshopChoice(label: String, selected: String, choices: List<Pair<String, String>>, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Box { SettingRow(R.drawable.ui_settings, label, choices.firstOrNull { it.first == selected }?.second ?: "Choose…", { expanded = true })
            DropdownMenu(expanded, { expanded = false }) { choices.forEach { (id, text) -> DropdownMenuItem(text = { Text(text) }, onClick = { expanded = false; change(id) }) } }
        }
    }
}
@Composable private fun WorkshopForm(store: WorkshopStore, key: String, initial: JSONObject, fields: List<Pair<String, String>>, choices: Map<String, Pair<String, List<Pair<String, String>>>>, label: String, submit: (JSONObject) -> Unit) {
    var document by remember(key) { mutableStateOf(runCatching { store.load().drafts[key] }.getOrNull() ?: initial.toString()) }
    var message by remember(key) { mutableStateOf("") }
    val draft = JSONObject(document)
    fun change(name: String, value: String) { try { val next = JSONObject(document).put(name, value); store.saveDraft(key, next); document = next.toString(); message = "" } catch (_: Exception) { message = "Could not save this draft. Try again before leaving." } }
    if(message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
    fields.forEach { (name, title) -> OutlinedTextField(draft.optString(name), { change(name, it.take(if(name in setOf("notes", "text")) 4000 else 160)) }, label = { Text(title) }, minLines = if(name in setOf("notes", "text")) 3 else 1, singleLine = name !in setOf("notes", "text"), modifier = Modifier.fillMaxWidth().semantics { contentDescription = title }) }
    choices.forEach { (name, choice) -> WorkshopChoice(choice.first, draft.optString(name), choice.second) { change(name, it) } }
    TaskAction({ submit(JSONObject(document)) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), label = label, primary = true)
}
