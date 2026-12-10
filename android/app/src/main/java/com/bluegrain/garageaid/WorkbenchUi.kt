package com.bluegrain.garageaid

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
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.util.UUID

@Composable internal fun AppViewChooser(current: AppView?, choose: (AppView) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("How will you use GarageAid?", style = MaterialTheme.typography.headlineSmall)
        Text("Choose the view that fits your day. Switch in Settings → App view at any time. Your saved data stays with you.")
        AppView.entries.forEach { view ->
            OutlinedButton({ choose(view) }, Modifier.fillMaxWidth().heightIn(min = 96.dp), contentPadding = PaddingValues(20.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(view.label, style = MaterialTheme.typography.titleLarge)
                    Text(if (view == AppView.PERSONAL) "Your cars, diagnostics and maintenance history." else "Clients, their cars, jobs and detailed worklogs.", style = MaterialTheme.typography.bodyMedium)
                }
                if (current == view) GarageAidIcon(R.drawable.ui_check)
            }
        }
        Text("Both views work with touch controls and local commands. AI assistance is an account capability, separate from the app view.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable internal fun WorkbenchScreen(prefs: GarageAidPreferences, root: String, navigate: (String) -> Unit, onTaskChanged: (String) -> Unit = {}) {
    val context = LocalContext.current.applicationContext
    val account = prefs.accountKey
    val store = remember(account) { WorkshopStore(context, account) }
    val change by WorkshopStore.changes.collectAsState()
    var doc by remember(account) { mutableStateOf(WorkshopDocument()) }
    var cars by remember(account) { mutableStateOf(emptyList<ObdVehicle>()) }
    var error by remember(account) { mutableStateOf("") }
    var route by rememberSaveable(account, root) { mutableStateOf("") }
    var selected by rememberSaveable(account, root) { mutableStateOf("") }
    var search by rememberSaveable(account, root) { mutableStateOf("") }
    var filter by rememberSaveable(account, root) { mutableStateOf("All") }
    DisposableEffect(account, root, route) { onTaskChanged(route); onDispose { onTaskChanged("") } }
    val workshop = prefs.appView == AppView.WORKSHOP
    fun reload() { try { doc = store.load(); cars = VehicleStore(context, account).vehicles(); error = "" } catch (_: Exception) { error = "Could not open saved work. Your data is kept. Try again." } }
    LaunchedEffect(account, change) { reload() }
    fun back() { route = ""; search = "" }
    androidx.activity.compose.BackHandler(route.isNotEmpty()) { back() }
    fun openJob(id: String) { selected = id; route = "job" }
    fun save(changeDocument: (WorkshopDocument) -> WorkshopDocument) { try { check(prefs.accountKey == account); doc = store.update(changeDocument); error = ""; route = "" } catch (_: Exception) { error = "Could not save. Check the fields and try again. Your draft is kept." } }
    val client = doc.clients.firstOrNull { it.id == selected }
    val job = doc.jobs.firstOrNull { it.id == selected }
    fun carLabel(id: String) = cars.firstOrNull { it.id == id }?.let { "${it.year} ${it.name}" } ?: "No car assigned"
    fun clientLabel(id: String) = doc.clients.firstOrNull { it.id == id }?.name ?: "No client assigned"
    @Composable fun JobRow(j: WorkshopJob) = WorkbenchRow(j.title, "${j.status} · ${carLabel(j.carId)}${if (workshop) " · ${clientLabel(j.clientId)}" else ""}") { openJob(j.id) }
    Column(Modifier.fillMaxSize()) {
        if (route.isNotEmpty()) PageBar(when(route) { "client" -> "Client"; "client-form" -> "Client details"; "job" -> if(workshop) "Job" else "Maintenance record"; "job-form" -> if(workshop) "Job details" else "Maintenance record"; else -> "Work entry" }, ::back)
        Column(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth().align(Alignment.CenterHorizontally).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (error.isNotBlank()) { Text(error, color = MaterialTheme.colorScheme.error); TextButton(::reload) { Text("Try again") } }
            when (route) {
                "client-form" -> WorkshopForm(store, "client:${selected.ifBlank { "new" }}", client?.json() ?: JSONObject(), listOf("name" to "Name", "phone" to "Phone (optional)", "email" to "Email (optional)", "notes" to "Notes (optional)"), emptyMap(), "Save client") { draft ->
                    val id = selected.ifBlank { UUID.randomUUID().toString() }
                    val c = try { WorkshopClient(id, draft.optString("name").trim(), draft.optString("phone").trim(), draft.optString("email").trim(), draft.optString("notes").trim()) } catch (_: Exception) { error = "Enter a name. Check the contact fields and notes."; return@WorkshopForm }
                    save { old -> old.copy(clients = old.clients.filterNot { it.id == id } + c).withDraft("client:${selected.ifBlank { "new" }}", null) }
                    if (error.isEmpty()) { selected = id; route = "client" }
                }
                "client" -> if (client != null) {
                    Text(client.name, style = MaterialTheme.typography.headlineSmall)
                    Text(client.phone.ifBlank { "Phone not provided" }); Text(client.email.ifBlank { "Email not provided" }); if(client.notes.isNotBlank()) Text(client.notes)
                    OutlinedButton({ route = "client-form" }) { Text("Edit client") }
                    Button({ store.saveDraft("job:new", JSONObject().put("client_id", client.id).put("status", "Open")); selected = ""; route = "job-form" }) { Text("New job") }
                    Text("Cars", style = MaterialTheme.typography.titleMedium)
                    val linkedCars = cars.filter { doc.carClients[it.id] == client.id }
                    if(linkedCars.isEmpty()) Text("No linked cars. Add a car or assign a saved car to this client.")
                    linkedCars.forEach { c -> WorkbenchRow(c.name, c.year.toString()) { prefs.workingVehicleId = c.id; navigate("vehicles") } }
                    OutlinedButton({ store.saveDraft("new_car_client", JSONObject().put("client", client.id)); navigate("vehicles") }) { Text("Add or link a car") }
                    Text("Work history", style = MaterialTheme.typography.titleMedium)
                    val clientJobs = doc.jobs.filter { it.clientId == client.id }
                    if(clientJobs.isEmpty()) Text("No work recorded. Create a job to start this client’s work history.")
                    clientJobs.forEach { JobRow(it) }
                }
                "job-form" -> WorkshopForm(store, "job:${selected.ifBlank { "new" }}", job?.json() ?: JSONObject().put("status", "Open"), listOf("title" to "Title / concern", "notes" to "Notes (optional)"), buildMap {
                    if (workshop) put("client_id", "Client (optional)" to (listOf("" to "No client assigned") + doc.clients.map { it.id to it.name }))
                    put("car_id", "Car (optional)" to (listOf("" to "No car assigned") + cars.map { it.id to "${it.year} ${it.name}" }))
                    put("status", "Status" to WorkshopJob.statuses.map { it to it })
                }, if(workshop) "Save job" else "Save record") { draft ->
                    val id = selected.ifBlank { UUID.randomUUID().toString() }
                    try {
                        val next = WorkshopJob(id, draft.optString("title").trim(), draft.optString("client_id"), draft.optString("car_id"), draft.optString("status", "Open"), draft.optString("notes"))
                        save { old -> old.copy(jobs = old.jobs.filterNot { it.id == id } + next.copy(entries = old.jobs.firstOrNull { it.id == id }?.entries.orEmpty())).withDraft("job:${selected.ifBlank { "new" }}", null) }
                        if(error.isEmpty()) { selected = id; route = "job" }
                    } catch (_: Exception) { error = "Enter a title and check the selected client, car and status. Your draft is kept." }
                }
                "job" -> if (job != null) {
                    Text(job.title, style = MaterialTheme.typography.headlineSmall)
                    Text("${job.status} · ${carLabel(job.carId)}"); if(workshop) Text(clientLabel(job.clientId))
                    if(job.notes.isNotBlank()) Text(job.notes)
                    OutlinedButton({ route = "job-form" }) { Text("Edit details") }
                    Button({ route = "entry" }) { Text("Add work entry") }
                    WorkbenchRow("Diagnostics", "Read and review separately from the job") { navigate("diagnostics") }
                    WorkbenchRow("Capture media", "Photos and narrated video") { navigate("capture") }
                    Text("Work entries", style = MaterialTheme.typography.titleMedium)
                    if(job.entries.isEmpty()) Text("No work recorded yet.")
                    job.entries.forEach { entry ->
                        HorizontalDivider(); Text("${entry.type}${if(entry.hours.isNotBlank()) " · ${entry.hours} h" else ""}", style = MaterialTheme.typography.titleSmall)
                        Text(entry.text); Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(entry.created)), style = MaterialTheme.typography.bodySmall)
                    }
                    WorkshopJob.statuses.filterNot { it == job.status }.forEach { status -> OutlinedButton({ save { old -> old.copy(jobs = old.jobs.map { if(it.id == job.id) it.copy(status = status) else it }) }; route = "job" }) { Text(if(status == "Completed") "Mark completed" else status) } }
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
                        Text("Clients", style = MaterialTheme.typography.headlineSmall); Text("People, their cars and the work you’ve done.")
                        Button({ selected = ""; route = "client-form" }) { Text("Add client") }
                        OutlinedTextField(search, { search = it }, label = { Text("Search clients") }, modifier = Modifier.fillMaxWidth())
                        val matches = doc.clients.filter { it.name.contains(search, true) }
                        if(matches.isEmpty()) Text("No clients found. Add a client or try another name.")
                        matches.forEach { c -> WorkbenchRow(c.name, "${doc.carClients.values.count { it == c.id }} cars · ${c.phone.ifBlank { "No phone saved" }}") { selected = c.id; route = "client" } }
                    }
                    "worklog" -> {
                        Text(if(workshop) "Worklog" else "Maintenance history", style = MaterialTheme.typography.headlineSmall)
                        Button({ selected = ""; route = "job-form" }) { Text(if(workshop) "New job" else "New record") }
                        WorkshopChoice("Status", filter, (listOf("All") + WorkshopJob.statuses).map { it to it }) { filter = it }
                        val matching = doc.jobs.filter { filter == "All" || it.status == filter }
                        if(matching.isEmpty()) Text("No matching work. Create a record or choose another status.")
                        matching.forEach { JobRow(it) }
                    }
                    "tools" -> {
                        Text("Tools", style = MaterialTheme.typography.headlineSmall)
                        WorkbenchRow("Diagnostics", "Adapter setup, reads and retained evidence") { navigate("diagnostics") }
                        WorkbenchRow("Live metrics", "Measurements, graphs and saved history") { navigate("obd-metrics") }
                        WorkbenchRow("Capture media", "One shared camera for photos and video") { navigate("capture") }
                        WorkbenchRow("Library", "Saved files and conversations") { navigate("library") }
                        WorkbenchRow("Devices", "Cameras and OBD adapters") { navigate("devices") }
                        WorkbenchRow("Settings", "${prefs.appView?.label} view · Change preferences") { navigate("configuration") }
                    }
                    else -> {
                        Text(if(workshop) "Your workshop." else "Ready for the next job.", style = MaterialTheme.typography.headlineSmall)
                        Text(if(workshop) "Pick up a job, check a car or record the work." else "Your tools, cars and saved work, all in one place.")
                        if(workshop) {
                            Button({ selected = ""; route = "job-form" }) { Text("New job") }
                            doc.jobs.filter { it.status != "Completed" }.take(8).forEach { JobRow(it) }
                            WorkbenchRow("Clients", "Contact information and their cars") { navigate("clients") }
                        }
                        WorkbenchRow("Cars", cars.firstOrNull { it.id == prefs.workingVehicleId }?.name ?: "Choose a car, or work without one") { navigate("vehicles") }
                        WorkbenchRow("Diagnostics", "Connect an adapter, read and review") { navigate("diagnostics") }
                        WorkbenchRow("Capture media", "Photos and narrated video") { navigate("capture") }
                        WorkbenchRow(if(workshop) "Worklog" else "Maintenance history", "Record findings, completed work and parts") { navigate("worklog") }
                        WorkbenchRow("Library", "Saved scans, files and conversations") { navigate("library") }
                        if(cars.isEmpty()) Text("No cars saved yet. Diagnostics works without a car.")
                    }
                }
            }
        }
    }
}

@Composable internal fun WorkbenchRow(title: String, detail: String, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp), shape = androidx.compose.ui.graphics.RectangleShape) {
        Row(Modifier.padding(vertical = 12.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GarageAidIcon(R.drawable.ui_arrow)
        }
    }
    HorizontalDivider()
}
@Composable internal fun WorkshopChoice(label: String, selected: String, choices: List<Pair<String, String>>, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Box { OutlinedButton({ expanded = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(choices.firstOrNull { it.first == selected }?.second ?: "Choose…") }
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
    Button({ submit(JSONObject(document)) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(label) }
    Text("Your unfinished draft is kept if you leave or switch app views.", style = MaterialTheme.typography.bodySmall)
}
