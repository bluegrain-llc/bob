package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
    var linkedQuery by rememberSaveable(account, root) { mutableStateOf("") }
    var historyQuery by rememberSaveable(account, root) { mutableStateOf("") }
    var entryQuery by rememberSaveable(account, root) { mutableStateOf("") }
    var showRecordFilters by rememberSaveable(account, root, route, selected) { mutableStateOf(false) }
    var linkCarId by rememberSaveable(account, root) { mutableStateOf("") }
    var historyClient by rememberSaveable(account, root) { mutableStateOf("") }
    var entryId by rememberSaveable(account, root) { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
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
        "link-car" -> "Link a car"
        "client-history" -> "Client work history"
        "job-status" -> "Job status"
        "client-form" -> "Client details"
        "job" -> "Job"
        "job-form" -> "Job details"
        "entry-detail" -> "Work entry"
        else -> "Work entry"
    }
    if(route.isNotEmpty()) UiLocation("${UiFilesystem.basePath()}/$route", routeTitle, when(route) {
        "client-form" -> "Edit a client's contact information. Save validates and keeps it on this phone."
        "client" -> "Review the selected client contact information. Linked cars and work history have separate destinations."
        "client-cars" -> "Review cars linked to the selected client."
        "link-car" -> "Link an existing car or start a new car for this client."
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
        "link-car" -> "client-cars"
        "job" -> if (historyClient.isNotBlank()) { selected = historyClient; historyClient = ""; "client-history" } else ""
        "client-form" -> if(doc.clients.any { it.id == selected }) "client" else ""
        "job-status", "entry", "entry-detail", "job-form" -> if(doc.jobs.any { it.id == selected }) "job" else ""
        else -> ""
    } }
    fun backToPrevious() { if (route == "job-form" && jobFormFromList) route = "" else back() }
    fun openJob(id: String) { if (selected != id) entryQuery = ""; selected = id; route = "job" }
    fun save(changeDocument: (WorkshopDocument) -> WorkshopDocument) { try { check(prefs.accountKey == account); doc = store.update(changeDocument); error = ""; route = "" } catch (_: Exception) { error = "Could not save. Check the fields and try again. Your draft is kept." } }
    val client = doc.clients.firstOrNull { it.id == selected }
    val job = doc.jobs.firstOrNull { it.id == selected }
    fun carLabel(id: String) = cars.firstOrNull { it.id == id }?.let { "${it.year} ${it.name}" } ?: "No car assigned"
    fun clientLabel(id: String) = doc.clients.firstOrNull { it.id == id }?.name ?: "No client assigned"
    val entry = job?.entries?.firstOrNull { it.id == entryId }
    fun assignment(j: WorkshopJob) = listOfNotNull(
        carLabel(j.carId).takeIf { j.carId.isNotBlank() },
        clientLabel(j.clientId).takeIf { j.clientId.isNotBlank() },
    ).joinToString(" · ")
    val clientList = root == "clients" && route.isEmpty()
    val recordFilter = when (route) {
        "client-cars" -> "Filter linked cars"
        "client-history" -> "Filter client work history"
        "job" -> "Filter work entries"
        else -> null
    }
    val recordQuery = when (route) {
        "client-cars" -> linkedQuery
        "client-history" -> historyQuery
        else -> entryQuery
    }
    if (showRecordFilters && recordFilter != null) RecordSearchDialog(recordFilter, "Search", recordQuery, { showRecordFilters = false }) {
        when (route) {
            "client-cars" -> linkedQuery = it
            "client-history" -> historyQuery = it
            else -> entryQuery = it
        }
        showRecordFilters = false
    }
    val deletion = when (route) {
        "client" -> client?.let { "Delete ${it.name}?" to "This removes the client and unlinks their cars and jobs. The cars and jobs are kept." }
        "job" -> job?.let { "Delete ${it.title}?" to "This permanently removes the job and its work entries from this phone." }
        "entry-detail" -> entry?.let { "Delete work entry?" to "This permanently removes the selected entry from the job." }
        else -> null
    }
    if (deleting && deletion != null) DeleteRecordDialog(deletion.first, deletion.second, { deleting = false }) {
        deleting = false
        when (route) {
            "client" -> if (client != null) save { old ->
                old.copy(clients = old.clients.filterNot { it.id == client.id },
                    carClients = old.carClients.filterValues { it != client.id },
                    jobs = old.jobs.map { if (it.clientId == client.id) it.copy(clientId = "") else it })
                    .withDraft("client:${client.id}", null)
            }
            "job" -> if (job != null) {
                save { old -> old.copy(jobs = old.jobs.filterNot { it.id == job.id })
                    .withDraft("job:${job.id}", null).withDraft("entry:${job.id}", null) }
                if (error.isEmpty() && historyClient.isNotBlank()) {
                    selected = historyClient; historyClient = ""; route = "client-history"
                }
            }
            "entry-detail" -> if (job != null && entry != null) {
                save { old -> old.copy(jobs = old.jobs.map {
                    if (it.id == job.id) it.copy(entries = it.entries.filterNot { row -> row.id == entry.id }) else it
                }) }
                if (error.isEmpty()) route = "job"
            }
        }
    }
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
        val title = if (route.isNotEmpty()) routeTitle else if (clientList) "Clients" else "Worklog"
        PageBar(title, if (route.isNotEmpty()) ::backToPrevious else onBack, onUp = if (route.isNotEmpty()) ::back else null)
        RecordListFilter("Filter clients", activeClientFilters > 0, if (clientList) ({ showClientFilters = true }) else null)
        RecordListFilter("Filter worklog", filter != "All", if (worklogList) ({ showWorklogFilters = true }) else null)
        if (recordFilter != null) RecordListFilter(recordFilter, recordQuery.isNotBlank()) { showRecordFilters = true }
        when (route) {
            "client-form" -> WorkshopForm(store, "client:${selected.ifBlank { "new" }}", client?.json() ?: JSONObject(), listOf("name" to "Name", "phone" to "Phone (optional)", "email" to "Email (optional)", "notes" to "Notes (optional)"), emptyMap(), "Save client", ::backToPrevious, error, ::reload) { draft ->
                val id = selected.ifBlank { UUID.randomUUID().toString() }
                val c = try { WorkshopClient(id, draft.optString("name").trim(), draft.optString("phone").trim(), draft.optString("email").trim(), draft.optString("notes").trim()) } catch (_: Exception) { error = "Enter a name. Check the contact fields and notes."; return@WorkshopForm }
                save { old -> old.copy(clients = old.clients.filterNot { it.id == id } + c).withDraft("client:${selected.ifBlank { "new" }}", null) }
                if (error.isEmpty()) { selected = id; route = "client" }
            }
            "job-form" -> WorkshopForm(store, "job:${selected.ifBlank { "new" }}", job?.json() ?: JSONObject().put("status", "Open"), listOf("title" to "Title / concern", "notes" to "Notes (optional)"), buildMap {
                put("client_id", "Client (optional)" to (listOf("" to "No client assigned") + doc.clients.map { it.id to it.name }))
                put("car_id", "Car (optional)" to (listOf("" to "No car assigned") + cars.map { it.id to "${it.year} ${it.name}" }))
                put("status", "Status" to WorkshopJob.statuses.map { it to it })
            }, "Save job", ::backToPrevious, error, ::reload) { draft ->
                val id = selected.ifBlank { UUID.randomUUID().toString() }
                try {
                    val next = WorkshopJob(id, draft.optString("title").trim(), draft.optString("client_id"), draft.optString("car_id"), draft.optString("status", "Open"), draft.optString("notes"))
                    save { old ->
                        val updated = next.copy(
                            clientId = next.clientId.takeIf { linked -> old.clients.any { it.id == linked } }.orEmpty(),
                            entries = old.jobs.firstOrNull { it.id == id }?.entries.orEmpty(),
                        )
                        old.copy(jobs = old.jobs.filterNot { it.id == id } + updated).withDraft("job:${selected.ifBlank { "new" }}", null)
                    }
                    if(error.isEmpty()) { selected = id; route = "job" }
                } catch (_: Exception) { error = "Enter a title and check the selected client, car and status. Your draft is kept." }
            }
            "job-status" -> if (job != null) {
                var chosen by rememberSaveable(job.id) { mutableStateOf(job.status) }
                WorkshopEditor(error, ::reload, ::backToPrevious, actions = {
                    EditorAction({
                        save { old -> old.copy(jobs = old.jobs.map { if (it.id == job.id) it.copy(status = chosen) else it }) }
                        if (error.isEmpty()) route = "job"
                    }, label = "Save job status", text = "Save", modifier = Modifier.uiNavigates(),
                        style = EditorActionStyle.Primary)
                }) {
                    WorkshopJob.statuses.forEach { status ->
                        PreferenceChoice(status, "Update the current job status.", chosen == status) { chosen = status }
                    }
                }
            }
            "entry" -> if (job != null) WorkshopForm(store, "entry:${job.id}", JSONObject().put("type", "Inspection"), listOf("text" to "What happened?", "hours" to "Time spent, hours (optional)"), mapOf("type" to ("Entry type" to WorkEntry.types.map { it to it })), "Save entry", ::backToPrevious, error, ::reload) { draft ->
                try {
                    val entry = WorkEntry(UUID.randomUUID().toString(), draft.optString("type", "Inspection"), draft.optString("text").trim(), draft.optString("hours").trim())
                    save { old -> old.copy(jobs = old.jobs.map { if(it.id == job.id) it.copy(entries = it.entries + entry) else it }).withDraft("entry:${job.id}", null) }
                    if(error.isEmpty()) route = "job"
                } catch (_: Exception) { error = "Enter a work description and a valid optional time from 0 to 999 hours." }
            }
            "link-car" -> if (client != null) {
                val unlinked = cars.filter { it.id !in doc.carClients }
                WorkshopEditor(error, ::reload, ::backToPrevious, actions = {
                    if (unlinked.isNotEmpty()) {
                        EditorAction({
                            save { old ->
                                check(linkCarId !in old.carClients)
                                old.copy(carClients = old.carClients + (linkCarId to client.id))
                            }
                            if (error.isEmpty()) route = "client-cars"
                        }, enabled = unlinked.any { it.id == linkCarId }, label = "Link car",
                            style = EditorActionStyle.Primary)
                    }
                }) {
                    if (unlinked.isNotEmpty()) {
                        WorkshopChoice("Car", linkCarId,
                            listOf("" to "Choose a car") + unlinked.map { it.id to "${it.year} ${it.name}" }) { linkCarId = it }
                    }
                    TaskAction({
                        try {
                            store.saveDraft("new_car_client", JSONObject().put("client", client.id))
                            VinEntryStore(context, prefs).invite("new-client-car")
                            navigate("vehicles")
                        } catch (_: Exception) { error = "Could not open the car form. Try again." }
                    }, label = "Add a new car", navigates = true)
                }
            }
            else -> WorkshopBody(Modifier.weight(1f).align(Alignment.CenterHorizontally),
                error, ::reload, compact = clientList || worklogList || recordFilter != null) {
                when (route) {
                    "client" -> if (client != null) {
                        Text(client.name, style = MaterialTheme.typography.headlineSmall)
                        if(client.phone.isNotBlank()) Text(client.phone)
                        if(client.email.isNotBlank()) Text(client.email)
                        if(client.notes.isNotBlank()) Text(client.notes)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TaskAction({ route = "client-form" }, navigates = true, label = "Edit client")
                            EditorAction({ deleting = true }, label = "Delete client", text = "Delete",
                                modifier = Modifier.uiHelp("Review what deleting this client removes.", localConsent = true), style = EditorActionStyle.Destructive)
                        }
                        SettingRow(R.drawable.ui_car, "Linked cars", "${cars.count { doc.carClients[it.id] == client.id }} cars", { route = "client-cars" })
                        SettingRow(R.drawable.ui_history, "Work history", "${doc.jobs.count { it.clientId == client.id }} jobs", { route = "client-history" })
                    }
                    "client-cars" -> if(client != null) {
                        Text(client.name, style = MaterialTheme.typography.titleMedium)
                        AddRecordCard("Add or link a car") { linkCarId = ""; route = "link-car" }
                        val linked = cars.filter { doc.carClients[it.id] == client.id && "${it.name} ${it.year}".contains(recordQuery, true) }
                        if (linked.isEmpty() && recordQuery.isNotBlank()) Text("No linked cars match this filter.")
                        linked.forEach { c -> RecordLink(c.name, c.year.toString()) { prefs.workingVehicleId = c.id; navigate("vehicles") } }
                    }
                    "client-history" -> if(client != null) {
                        Text(client.name, style = MaterialTheme.typography.titleMedium)
                        val jobs = doc.jobs.filter { it.clientId == client.id && "${it.title} ${it.status} ${carLabel(it.carId)}".contains(recordQuery, true) }
                        if (jobs.isEmpty()) Text(if (recordQuery.isBlank()) "No work recorded for this client." else "No jobs match this filter.")
                        jobs.forEach { item ->
                            RecordLink(item.title, assignment(item), item.status) { historyClient = client.id; openJob(item.id) }
                        }
                    }
                    "job" -> if (job != null) {
                        Text(job.title, style = MaterialTheme.typography.headlineSmall)
                        assignment(job).takeIf(String::isNotBlank)?.let { Text(it) }
                        if (job.notes.isNotBlank()) Text(job.notes)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TaskAction({ jobFormFromList = false; route = "job-form" }, navigates = true, label = "Edit details")
                            EditorAction({ deleting = true }, label = "Delete job", text = "Delete",
                                modifier = Modifier.uiHelp("Review what deleting this job removes.", localConsent = true), style = EditorActionStyle.Destructive)
                        }
                        SettingRow(R.drawable.ui_check, "Status", job.status, { route = "job-status" })
                        Text("Work entries", style = MaterialTheme.typography.titleMedium)
                        AddRecordCard("Add work entry") { route = "entry" }
                        val entries = job.entries.filter { "${it.type} ${it.text}".contains(recordQuery, true) }
                        if (entries.isEmpty() && recordQuery.isNotBlank()) Text("No work entries match this filter.")
                        entries.forEach { item ->
                            RecordLink(item.text, item.type, workEntryDate(item)) { entryId = item.id; route = "entry-detail" }
                        }
                    }
                    "entry-detail" -> if (entry != null) {
                        Text(entry.type, style = MaterialTheme.typography.titleMedium)
                        Text(entry.text)
                        Text(workEntryDate(entry))
                        if (entry.hours.isNotBlank()) Text("${entry.hours} h")
                        EditorAction({ deleting = true }, label = "Delete work entry", text = "Delete",
                            modifier = Modifier.uiHelp("Review deleting this work entry.", localConsent = true), style = EditorActionStyle.Destructive)
                    }
                    else -> when (root) {
                        "clients" -> {
                            if (activeClientFilters > 0) Text("Filters applied: " + listOfNotNull(
                                clientNameFilter.takeIf { it.isNotBlank() }?.let { "Name: $it" },
                                clientPhoneFilter.takeIf { it.isNotBlank() }?.let { "Phone: $it" },
                                clientEmailFilter.takeIf { it.isNotBlank() }?.let { "Email: $it" },
                            ).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                            AddRecordCard("Add client") { selected = ""; route = "client-form" }
                            val matches = doc.clients.filter {
                                it.name.contains(clientNameFilter, true) && it.phone.contains(clientPhoneFilter, true) && it.email.contains(clientEmailFilter, true)
                            }
                            if (matches.isEmpty() && activeClientFilters > 0) Text("No clients match these filters.")
                            matches.forEach { c -> RecordLink(c.name, c.phone, c.email) { if (selected != c.id) { linkedQuery = ""; historyQuery = "" }; selected = c.id; route = "client" } }
                        }
                        "worklog" -> {
                            if(filter != "All") Text("Status: $filter", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            AddRecordCard("New job") { selected = ""; jobFormFromList = true; route = "job-form" }
                            val matching = doc.jobs.filter { filter == "All" || it.status == filter }
                            if (matching.isEmpty() && filter != "All") Text("No jobs with this status.")
                            matching.forEach { j -> WorklogJobRow(j, assignment(j),
                                onOpen = { openJob(j.id) }, onEdit = { selected = j.id; jobFormFromList = true; route = "job-form" }) }
                        }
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
        confirmButton = { EditorAction({ onApply(draftStatus) }, label = "Apply filters", text = "Apply", style = EditorActionStyle.Primary) },
        dismissButton = { EditorAction(onDismiss, label = "Cancel") },
    )
}

private fun workEntryDate(entry: WorkEntry): String =
    java.text.DateFormat.getDateTimeInstance().format(java.util.Date(entry.created))

@Composable private fun WorklogJobRow(job: WorkshopJob, assignment: String, onOpen: () -> Unit, onEdit: () -> Unit) {
    RecordCard {
        RecordSummary(job.title, assignment, "${job.status} · ${job.entries.size} ${if (job.entries.size == 1) "entry" else "entries"}",
            modifier = Modifier.uiLink(job.title, "Open this job and its work entries.").clickable(onClick = onOpen))
        GarageAidIconButton(R.drawable.ui_edit, "Edit ${job.title}", onEdit, modifier = Modifier.uiNavigates())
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
        confirmButton = { EditorAction({ onApply(draftName, draftPhone, draftEmail) }, label = "Apply filters", text = "Apply", style = EditorActionStyle.Primary) },
        dismissButton = { EditorAction(onDismiss, label = "Cancel") },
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
@AvailableIn(UiAvailability.WORKSHOP_ONLY)
@Composable
private fun WorkshopEditor(
    error: String, retry: () -> Unit, cancel: () -> Unit,
    actions: @Composable RowScope.() -> Unit, fields: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        WorkshopBody(Modifier.weight(1f).align(Alignment.CenterHorizontally), error, retry, content = fields)
        EditorFooter {
            EditorAction(cancel, label = "Cancel")
            actions()
        }
    }
}

@AvailableIn(UiAvailability.WORKSHOP_ONLY)
@Composable
private fun WorkshopBody(
    modifier: Modifier, error: String, retry: () -> Unit, compact: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.widthIn(max = RecordListWidth).fillMaxWidth().uiName("Scroll page")
        .verticalScroll(rememberScrollState()).padding(if (compact) RecordListPadding else PaddingValues(24.dp)),
        verticalArrangement = Arrangement.spacedBy(if (compact) RecordListSpacing else 16.dp)) {
        if (error.isNotBlank()) {
            Text(error, color = MaterialTheme.colorScheme.error)
            TaskAction(retry, label = "Try again")
        }
        content()
    }
}

@AvailableIn(UiAvailability.WORKSHOP_ONLY)
@Composable
private fun WorkshopForm(
    store: WorkshopStore, key: String, initial: JSONObject, fields: List<Pair<String, String>>,
    choices: Map<String, Pair<String, List<Pair<String, String>>>>, label: String,
    cancel: () -> Unit, error: String, retry: () -> Unit, submit: (JSONObject) -> Unit,
) {
    var document by remember(key) { mutableStateOf(runCatching { store.load().drafts[key] }.getOrNull() ?: initial.toString()) }
    var message by remember(key) { mutableStateOf("") }
    val draft = JSONObject(document)
    fun change(name: String, value: String) {
        try {
            val next = JSONObject(document).put(name, value)
            store.saveDraft(key, next)
            document = next.toString()
            message = ""
        } catch (_: Exception) {
            message = "Could not save this draft. Try again before leaving."
        }
    }
    WorkshopEditor(error, retry, cancel, actions = {
        EditorAction({ submit(JSONObject(document)) }, label = label, text = "Save", style = EditorActionStyle.Primary)
    }) {
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        fields.forEach { (name, title) ->
            val multiline = name == "notes" || name == "text"
            OutlinedTextField(draft.optString(name), { change(name, it.take(if (multiline) 4000 else 160)) },
                label = { Text(title) }, minLines = if (multiline) 3 else 1, singleLine = !multiline,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = title })
        }
        choices.forEach { (name, choice) ->
            WorkshopChoice(choice.first, draft.optString(name), choice.second) { change(name, it) }
        }
    }
}
