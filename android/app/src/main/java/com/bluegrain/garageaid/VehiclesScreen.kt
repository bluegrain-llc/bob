package com.bluegrain.garageaid

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** Car profiles are independent of adapter configuration and acquisition. */
@Composable internal fun VehiclesScreen(prefs: GarageAidPreferences, onBack: () -> Unit, onSelected: () -> Unit, foreground: Boolean = true) {
    val context = LocalContext.current.applicationContext
    val account = prefs.accountKey
    val store = remember(account) { VehicleStore(context, account) }
    val workshop = remember(account) { WorkshopStore(context, account) }
    val workshopRevision by WorkshopStore.changes.collectAsState()
    var clientId by remember(account) { mutableStateOf(VinEntryStore(context, account).load().optString("client_id")) }
    val workshopRead = remember(workshopRevision) { runCatching { workshop.load() } }
    val workshopDoc = workshopRead.getOrDefault(WorkshopDocument())
    val drafts = remember(account) { VinEntryStore(context, account) }
    val draft = remember(account) { drafts.load() }
    val scope = rememberCoroutineScope()
    var cars by remember(account) { mutableStateOf(emptyList<ObdVehicle>()) }
    var selectedId by remember(account) { mutableStateOf(prefs.workingVehicleId) }
    var editorId by remember(account) { mutableStateOf(draft.optString("id").takeIf(String::isNotBlank)) }
    var make by remember(account) { mutableStateOf(draft.optString("make")) }
    var model by remember(account) { mutableStateOf(draft.optString("model")) }
    var year by remember(account) { mutableStateOf(draft.optString("year")) }
    var vin by remember(account) { mutableStateOf(draft.optString("vin")) }
    var notes by remember(account) { mutableStateOf(draft.optString("notes")) }
    var attempted by rememberSaveable(account) { mutableStateOf(false) }
    var knowledgeId by rememberSaveable(account) { mutableStateOf<String?>(null) }
    var filesId by rememberSaveable(account) { mutableStateOf<String?>(null) }
    val knowledgeStore = remember(account) { CarKnowledgeStore(context, account) }
    val knowledgeStates = remember(account) { mutableMapOf<String, CarKnowledgeUiState>() }
    fun knowledgeState(car: ObdVehicle) = knowledgeStates.getOrPut("${car.id}:${car.dataset}:${car.year}") { CarKnowledgeUiState() }
    DisposableEffect(account) { onDispose { knowledgeStates.values.forEach { it.job?.cancel() } } }
    LaunchedEffect(account, cars, foreground) {
        if (foreground) while (true) {
            for (car in cars) {
                val state = knowledgeState(car)
                try { state.refresh(knowledgeStore, car) }
                catch (_: Exception) { currentCoroutineContext().ensureActive(); state.loaded = true; state.readFailed = true; state.error = true; state.status = "Saved knowledge could not be opened. Retry the download or update the app." }
            }
            delay(2_000)
        }
    }
    var carsMenu by remember { mutableStateOf(false) }
    var confirmSync by rememberSaveable(account) { mutableStateOf(false) }
    var loaded by remember(account) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(workshopRead) { if(workshopRead.isFailure) { error = true; status = "Workshop links could not be opened. Your saved data is kept; reopen Cars to retry." } }
    var candidate by remember(account) { mutableStateOf(draft.optString("candidate").takeIf(String::isNotEmpty)) }
    var candidateSource by remember(account) { mutableStateOf(draft.optString("candidate_source")) }
    var scanning by remember(account) { mutableStateOf(false) }
    var photoOnly by rememberSaveable(account) { mutableStateOf(false) }
    var startScanner by remember(account) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val editorScroll = rememberScrollState()
    var draftRevision by remember(account) { mutableLongStateOf(drafts.revision) }
    fun persist() {
        if (editorId != null) {
            val next = JSONObject().put("id", editorId).put("make", make).put("model", model).put("year", year)
                .put("vin", vin).put("notes", notes).put("candidate", candidate.orEmpty()).put("candidate_source", candidateSource).put("client_id", clientId)
            if (drafts.saveIfCurrent(next, draftRevision)) draftRevision = drafts.revision
            else { error = true; status = "The car draft changed. Reopen Cars to review the saved draft before editing again." }
        }
    }
    LaunchedEffect(editorId) { if (editorId != null) editorScroll.scrollTo(0) }
    LaunchedEffect(store) {
        try { cars = withContext(Dispatchers.IO) { store.vehicles() }; loaded = true }
        catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Could not open saved cars. Close Cars and try again.") }
    }
    fun edit(car: ObdVehicle?) {
        if (editorId != null && editorId != car?.id) { error = true; status = "Finish or cancel the current car draft first."; return }
        clientId = car?.let { workshopDoc.carClients[it.id] } ?: workshopDoc.draft("new_car_client").optString("client")
        editorId = car?.id ?: UUID.randomUUID().toString()
        make = car?.make.orEmpty(); model = car?.model.orEmpty(); year = car?.year?.toString().orEmpty()
        candidate = null; scanning = false
        vin = car?.vin.orEmpty(); notes = car?.notes.orEmpty(); attempted = false; status = ""; persist()
    }
    fun select(id: String) {
        try { check(prefs.accountKey == account); prefs.workingVehicleId = id; selectedId = id; onSelected() }
        catch (e: Exception) { error = true; status = e.userMessage("Could not select the car. Try again.") }
    }
    fun save() {
        if (busy) return
        attempted = true
        val car = try { ObdVehicle.profile(requireNotNull(editorId), make.trim(), model.trim(), year.toIntOrNull() ?: 0, vin.trim(), notes.trim()) }
        catch (_: IllegalArgumentException) {
            error = true; status = "Check Make, Model, Year and VIN, then save again."
            scope.launch { editorScroll.scrollTo(0) }
            return
        }
        busy = true
        scope.launch {
            try {
                check(prefs.accountKey == account)
                val updated = withContext(Dispatchers.IO) { synchronized(VinEntryStore.lock) {
                    check(drafts.revision == draftRevision) { "The car draft changed. Reopen Cars to review it before saving." }
                    val current = store.vehicles()
                    (current.filterNot { it.id == car.id } + car).also {
                        store.saveVehicles(it)
                        workshop.update { old -> old.copy(carClients = if(clientId.isBlank()) old.carClients - car.id else old.carClients + (car.id to clientId)).withDraft("new_car_client", null) }
                        drafts.clear()
                    }
                } }
                check(prefs.accountKey == account)
                cars = updated; draftRevision = drafts.revision; editorId = null; error = false; status = "Car saved on this phone."
                CarFilesDocumentsProvider.notify(context, prefs, car.id)
            } catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Could not save the car. Your entries are kept; try again.") }
            finally { busy = false }
        }
    }
    val invitationVersion by VinEntryStore.invitations.collectAsState()
    LaunchedEffect(foreground, loaded, invitationVersion, busy) {
        if (foreground && loaded && !busy) drafts.takeInvitation()?.let { invitation ->
            filesId = null
            when {
                invitation.startsWith("editor:") -> {
                    val next = drafts.load(); editorId = next.optString("id").takeIf(String::isNotBlank)
                    make = next.optString("make"); model = next.optString("model"); year = next.optString("year"); vin = next.optString("vin"); notes = next.optString("notes"); clientId = next.optString("client_id"); candidate = next.optString("candidate").takeIf(String::isNotBlank); candidateSource = next.optString("candidate_source"); draftRevision = drafts.revision; scanning = false
                }
                invitation.startsWith("saved:") -> { editorId = null; draftRevision = drafts.revision; scanning = false; cars = store.vehicles() }
                else -> { if(editorId == null) edit(cars.firstOrNull { it.id == selectedId }); photoOnly = false; startScanner = false; scanning = true }
            }
        }
    }

    fun sync() {
        busy = true
        scope.launch {
            val client = BackendClient(prefs)
            try {
                suspend fun metadata(path: String, body: JSONObject? = null) = withTimeout(5_000) { client.json(path, body) }
                val pending = withContext(Dispatchers.IO) { store.pendingSyncIds() }
                val merged = synchronizeCarProfiles(cars, pending) { path, body ->
                    check(prefs.accountKey == account)
                    metadata(path, body)
                }
                check(prefs.accountKey == account)
                withContext(Dispatchers.IO) { store.saveSynchronizedVehicles(merged) }
                cars = merged; error = false; status = "Cars synchronized with your account."
                context.contentResolver.notifyChange(android.provider.DocumentsContract.buildRootsUri(CarFilesDocumentsProvider.AUTHORITY), null)
            } catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Could not sync cars. Saved cars and edits remain on this phone; try again when connected.") }
            finally { client.close(); busy = false }
        }
    }
    fun back() { if (!busy) when { editorId != null -> onBack(); knowledgeId != null -> knowledgeId = null; else -> onBack() } }
    // Retain the editor and any save in progress, but dispose acquisition while another screen covers Cars.
    if (!foreground) return
    if(editorId != null && !scanning && candidate == null) UiLocation("${UiFilesystem.basePath()}/editor", "Add or edit the current car profile; drafts survive navigation and saving validates the fields.")
    val filesCar = cars.firstOrNull { it.id == filesId }
    if (filesCar != null && !scanning) {
        CarFilesScreen(prefs, filesCar) { filesId = null }
        return
    }
    if (scanning) {
        VinScannerScreen(prefs, { text, source -> candidate = text; candidateSource = source; scanning = false; persist() }, { scanning = false }, { scanning = false }, startScanner, { startScanner = false }, photoOnly)
        return
    }
    candidate?.let { text ->
        VinReview(text, candidateSource, vin, { candidate = it; persist() }, { vin = text; candidate = null; persist() }, { candidate = null; persist(); startScanner = true; scanning = true }, { candidate = null; persist() })
        return
    }
    androidx.activity.compose.BackHandler { back() }
    if (confirmSync) AlertDialog(
        onDismissRequest = { confirmSync = false },
        title = { Text("Sync cars?") },
        text = { Text("Send saved car details, VINs and notes to your GarageAid account and retrieve its cars. Local edits are kept if sync fails.") },
        confirmButton = { TextButton(onClick = { confirmSync = false; sync() }) { Text("Sync cars") } },
        dismissButton = { TextButton(onClick = { confirmSync = false }) { Text("Cancel") } },
    )
    val knowledgeCar = cars.firstOrNull { it.id == knowledgeId }
    Column(Modifier.fillMaxSize()) {
        PageBar(if (editorId != null) if (cars.any { it.id == editorId }) "Edit car" else "Add car" else if (knowledgeCar != null) "Car knowledge" else "Cars", ::back) {
            if (editorId == null && knowledgeCar == null) {
                TextButton(onClick = { edit(null) }, enabled = loaded && !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    GarageAidIcon(R.drawable.ui_plus); Spacer(Modifier.width(4.dp)); Text("Add car")
                }
                Box {
                    GarageAidIconButton(R.drawable.ui_more, "Car actions", { carsMenu = true }, loaded && !busy)
                    DropdownMenu(expanded = carsMenu, onDismissRequest = { carsMenu = false }) {
                        DropdownMenuItem(text = { Text("Sync cars") }, onClick = { carsMenu = false; confirmSync = true },
                            enabled = prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank())
                    }
                }
            }
        }
        Column(Modifier.weight(1f).widthIn(max = 688.dp).fillMaxWidth().align(Alignment.CenterHorizontally).verticalScroll(if (editorId != null) editorScroll else scroll).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!loaded || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (status.isNotBlank()) Text(status, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (knowledgeCar != null && editorId == null) {
                CarKnowledgePanel(prefs, knowledgeCar, knowledgeState(knowledgeCar), scope)
            } else if (editorId != null) {
                if(prefs.appView == AppView.WORKSHOP) WorkshopChoice("Client (optional)", clientId, listOf("" to "No client assigned") + workshopDoc.clients.map { it.id to it.name }) { clientId = it; persist() }
                Text("Make, model and year are required.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(make, { make = it.take(64); persist() }, label = { Text("Make") }, singleLine = true, enabled = !busy, isError = attempted && make.isBlank(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Make" })
                val modelField: @Composable (Modifier) -> Unit = { modifier ->
                    OutlinedTextField(model, { model = it.take(64); persist() }, label = { Text("Model") }, singleLine = true, enabled = !busy, isError = attempted && model.isBlank(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = modifier.semantics { contentDescription = "Model" })
                }
                val yearField: @Composable (Modifier) -> Unit = { modifier ->
                    OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4); persist() }, label = { Text("Year") }, supportingText = if (attempted && year.toIntOrNull() !in 1886..2099) ({ Text("1886–2099") }) else null, singleLine = true, enabled = !busy, isError = attempted && year.toIntOrNull() !in 1886..2099, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next), modifier = modifier.semantics { contentDescription = "Year" })
                }
                val fontScale = LocalDensity.current.fontScale
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth >= 340.dp && fontScale <= 1.2f) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        modelField(Modifier.weight(1f)); yearField(Modifier.width(104.dp))
                    } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        modelField(Modifier.fillMaxWidth()); yearField(Modifier.fillMaxWidth())
                    }
                }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(vin, { vin = it.uppercase(Locale.ROOT).filterNot(Char::isWhitespace).take(17); persist() }, label = { Text("VIN (optional)") }, supportingText = { Text("17 letters and digits; I, O and Q are not used.") }, singleLine = true, enabled = !busy, isError = attempted && vin.isNotEmpty() && !Regex("[A-HJ-NPR-Z0-9]{17}").matches(vin), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "VIN" })
                VinEntryTools(!busy, photo = { photoOnly = true; startScanner = false; scanning = true }) { photoOnly = false; startScanner = true; scanning = true }
                Text("A VIN does not verify the car.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(notes, { if (it.toByteArray().size <= 4000) { notes = it; persist() } }, label = { Text("Notes (optional)") }, minLines = 2, enabled = !busy, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Notes" })
            } else {
                if (loaded && cars.isEmpty()) EmptyState("No cars saved", "Add a car, or continue without one.")
                cars.sortedByDescending { it.id == selectedId }.forEach { car ->
                    key(car.id) {
                        CarWidget(car, selectedId == car.id, !busy,
                            { select(if (selectedId == car.id) "" else car.id); scope.launch { scroll.scrollTo(0) } },
                            { edit(car) }) {
                            GarageAidIconButton(R.drawable.ui_attach, "Files for ${car.name}", { filesId = car.id }, !busy)
                            CarKnowledgeStatusIcon(car, knowledgeState(car), !busy) { knowledgeId = car.id; scope.launch { scroll.scrollTo(0) } }
                        }
                    }
                }
            }
        }
        if (editorId != null) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.widthIn(max = 688.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { drafts.clear(); draftRevision = drafts.revision; editorId = null; status = "" }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                Button(onClick = ::save, enabled = loaded && !busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Save car") }
            }
        }
    }
}

/** The car itself is the selection toggle; management controls never select it. */
@Composable private fun CarWidget(car: ObdVehicle, selected: Boolean, enabled: Boolean,
    onSelect: () -> Unit, onEdit: () -> Unit, knowledge: @Composable () -> Unit) {
    val title = "${car.make} ${car.model}"
    val fontScale = LocalDensity.current.fontScale
    OutlinedCard(shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp,
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).heightIn(min = 56.dp)
                .toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onSelect() })
                .semantics { contentDescription = "Select $title"; stateDescription = if (selected) "Selected. Tap to clear selection" else "Not selected" }
                .padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.Center) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = if (fontScale <= 1.2f) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (selected) GarageAidIcon(R.drawable.ui_check, modifier = Modifier.size(14.dp))
                    Text("${car.year}${if (car.vin.isNotBlank()) " · ${car.vin}" else ""}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            GarageAidIconButton(R.drawable.ui_edit, "Edit $title", onEdit, enabled)
            knowledge()
        }
    }
}
