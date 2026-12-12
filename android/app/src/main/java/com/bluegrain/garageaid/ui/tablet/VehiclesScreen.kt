package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
    val workshopOnly = UiAvailability.WORKSHOP_ONLY.allows(prefs.appView)
    val workshop = remember(account, workshopOnly) { if (workshopOnly) WorkshopStore(context, account) else null }
    val workshopRevision by WorkshopStore.changes.collectAsState()
    val workshopRead = remember(workshopRevision, workshop) { runCatching { workshop?.load() ?: WorkshopDocument() } }
    val workshopDoc = workshopRead.getOrDefault(WorkshopDocument())
    val drafts = remember(account) { VinEntryStore(context, prefs) }
    val draft = remember(account) { drafts.load() }
    var clientId by remember(account) { mutableStateOf(draft.optString("client_id").takeIf { workshopOnly }.orEmpty()) }
    val scope = rememberCoroutineScope()
    var cars by remember(account) { mutableStateOf(emptyList<ObdVehicle>()) }
    var selectedId by remember(account) { mutableStateOf(prefs.workingVehicleId) }
    var editorId by remember(account) { mutableStateOf(draft.optString("id").takeIf(String::isNotBlank)) }
    var draftParked by rememberSaveable(account) { mutableStateOf(false) }
    var editorFromRoster by rememberSaveable(account) { mutableStateOf(false) }
    var make by remember(account) { mutableStateOf(draft.optString("make")) }
    var model by remember(account) { mutableStateOf(draft.optString("model")) }
    var year by remember(account) { mutableStateOf(draft.optString("year")) }
    var vin by remember(account) { mutableStateOf(draft.optString("vin")) }
    var notes by remember(account) { mutableStateOf(draft.optString("notes")) }
    var attempted by rememberSaveable(account) { mutableStateOf(false) }
    var query by rememberSaveable(account) { mutableStateOf("") }
    var filtering by rememberSaveable(account) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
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
    var loaded by remember(account) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(workshopRead) { if(workshopRead.isFailure) { error = true; status = "Workshop links could not be opened. Your saved data is kept; reopen Cars to retry." } }
    var candidate by remember(account) { mutableStateOf(draft.optString("candidate").takeIf(String::isNotEmpty)) }
    var candidateSource by remember(account) { mutableStateOf(draft.optString("candidate_source")) }
    var scanning by remember(account) { mutableStateOf(false) }
    var photoOnly by rememberSaveable(account) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val editorScroll = rememberScrollState()
    var draftRevision by remember(account) { mutableLongStateOf(drafts.revision) }
    fun persist() {
        if (editorId != null) {
            val next = JSONObject().put("id", editorId).put("make", make).put("model", model).put("year", year)
                .put("vin", vin).put("notes", notes).put("candidate", candidate.orEmpty()).put("candidate_source", candidateSource).apply { if (workshopOnly) put("client_id", clientId) }
            if (drafts.saveIfCurrent(next, draftRevision)) draftRevision = drafts.revision
            else { error = true; status = "The car draft changed. Reopen Cars to review the saved draft before editing again." }
        }
    }
    LaunchedEffect(editorId) { if (editorId != null) editorScroll.scrollTo(0) }
    LaunchedEffect(store) {
        try { cars = withContext(Dispatchers.IO) { store.vehicles() }; loaded = true }
        catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Could not open saved cars. Close Cars and try again.") }
    }
    fun resumeDraft() { draftParked = false; editorFromRoster = true }
    fun edit(car: ObdVehicle?) {
        if (editorId != null) {
            if (editorId == car?.id) resumeDraft()
            else { error = true; status = "Finish or cancel the current car draft first." }
            return
        }
        clientId = if (car != null) workshopDoc.carClients[car.id].orEmpty()
        else workshopDoc.draft("new_car_client").optString("client")
        editorId = car?.id ?: UUID.randomUUID().toString()
        resumeDraft()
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
                        workshop?.update { old ->
                            val client = clientId.takeIf { id -> old.clients.any { it.id == id } }
                            old.copy(carClients = if (client == null) old.carClients - car.id else old.carClients + (car.id to client))
                                .withDraft("new_car_client", null)
                        }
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
                invitation == "new-client-car" && workshopOnly -> {
                    edit(null)
                    if (!error) editorFromRoster = false
                }
                invitation.startsWith("editor:") -> {
                    draftParked = false; editorFromRoster = false
                    val next = drafts.load(); editorId = next.optString("id").takeIf(String::isNotBlank)
                    make = next.optString("make"); model = next.optString("model"); year = next.optString("year"); vin = next.optString("vin"); notes = next.optString("notes"); clientId = next.optString("client_id"); candidate = next.optString("candidate").takeIf(String::isNotBlank); candidateSource = next.optString("candidate_source"); draftRevision = drafts.revision; scanning = false
                }
                invitation.startsWith("saved:") -> { editorId = null; draftRevision = drafts.revision; scanning = false; cars = store.vehicles() }
            }
        }
    }

    val editing = editorId != null && !draftParked
    fun up() {
        if (!busy) {
            if (editing) {
                if (cars.none { it.id == editorId } && listOf(make, model, year, vin, notes, clientId, candidate.orEmpty()).all(String::isBlank)) {
                    if (drafts.revision == draftRevision) {
                        drafts.clear()
                        draftRevision = drafts.revision
                    }
                    editorId = null
                } else draftParked = true
            }
            else knowledgeId = null
        }
    }
    fun back() {
        if (!busy) {
            if ((editing && editorFromRoster) || (!editing && knowledgeId != null)) up()
            else onBack()
        }
    }
    // Retain the editor and any save in progress, but dispose acquisition while another screen covers Cars.
    if (!foreground) return
    val editorTitle = if (cars.any { it.id == editorId }) "Edit car" else "Add car"
    val filesCar = cars.firstOrNull { it.id == filesId }
    if (filesCar != null && !scanning) {
        CarFilesScreen(prefs, filesCar) { filesId = null }
        return
    }
    if (scanning) {
        VinScannerScreen(prefs, { text, source -> candidate = text; candidateSource = source; scanning = false; persist() }, { scanning = false }, photoOnly)
        return
    }
    candidate?.let { text ->
        VinReview(text, candidateSource, vin, { candidate = it; persist() }, { vin = text; candidate = null; persist() }, { candidate = null; persist(); scanning = true }, { candidate = null; persist() })
        return
    }
    androidx.activity.compose.BackHandler { back() }
    val knowledgeCar = cars.firstOrNull { it.id == knowledgeId }
    val editingCar = cars.firstOrNull { it.id == editorId }
    val roster = !editing && knowledgeCar == null
    if (filtering && roster) RecordSearchDialog("Filter cars", "Make, model, year or VIN", query, { filtering = false }) {
        query = it; filtering = false; scope.launch { scroll.scrollTo(0) }
    }
    if (confirmDelete && editing && editingCar != null) DeleteRecordDialog(
        "Delete ${editingCar.name}?",
        "This removes the car profile from this phone. Saved readings and jobs are kept. Move any files out of the car’s folder before deleting it.",
        { confirmDelete = false },
    ) {
        confirmDelete = false
        busy = true
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    synchronized(VinEntryStore.lock) {
                        check(prefs.accountKey == account && drafts.revision == draftRevision)
                        check(CarFileStore(context, account, editingCar.id).all().isEmpty()) {
                            "Move or remove the items in Car files before deleting this car."
                        }
                        if (prefs.workingVehicleId == editingCar.id) prefs.workingVehicleId = ""
                        store.remove(editingCar.id).also { drafts.clear() }
                    }
                }
                cars = updated; selectedId = prefs.workingVehicleId
                draftRevision = drafts.revision; editorId = null; error = false; status = ""
                CarFilesDocumentsProvider.notify(context, prefs, editingCar.id)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                error = true; status = e.userMessage("Could not delete the car. Try again.")
            } finally { busy = false }
        }
    }
    Column(Modifier.fillMaxSize()) {
        val title = when {
            editing -> editorTitle
            knowledgeCar != null -> "Car knowledge"
            else -> "Cars"
        }
        if (editing) UiLocation("${UiFilesystem.basePath()}/editor", title, "Edit the car profile. Saving validates the fields.")
        PageBar(title, ::back, onUp = if (editing || knowledgeId != null || busy) ::up else null)
        RecordListFilter("Filter cars", query.isNotBlank(), if (roster) ({ filtering = true }) else null)
        Column(Modifier.weight(1f).widthIn(max = RecordListWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
            .uiName("Scroll page").verticalScroll(if (editing) editorScroll else scroll).padding(RecordListPadding), verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
            if (!loaded || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (status.isNotBlank()) Text(status, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (knowledgeCar != null && !editing) {
                CarKnowledgePanel(prefs, knowledgeCar, knowledgeState(knowledgeCar), scope)
            } else if (editing) {
                if (UiAvailability.WORKSHOP_ONLY.allows(prefs.appView)) {
                    WorkshopChoice("Client (optional)", clientId, listOf("" to "No client assigned") + workshopDoc.clients.map { it.id to it.name }) { clientId = it; persist() }
                }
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
                OutlinedTextField(vin, { vin = it.uppercase(Locale.ROOT).filterNot(Char::isWhitespace).take(17); persist() }, label = { Text("VIN (optional)") }, supportingText = { Text("17 letters and digits; I, O and Q are not used.") }, singleLine = true, enabled = !busy, isError = attempted && vin.isNotEmpty() && !Regex("[A-HJ-NPR-Z0-9]{17}").matches(vin), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    trailingIcon = { Row {
                        GarageAidIconButton(R.drawable.ui_photo, "Scan VIN with camera", { photoOnly = false; scanning = true }, !busy, modifier = Modifier.uiVinScan())
                        GarageAidIconButton(R.drawable.ui_media, "Read VIN from image", { photoOnly = true; scanning = true }, !busy, Modifier.uiNavigates())
                    } }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "VIN" })
                Text("A VIN does not verify the car.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(notes, { if (it.toByteArray().size <= 4000) { notes = it; persist() } }, label = { Text("Notes (optional)") }, minLines = 2, enabled = !busy, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Notes" })
            } else {
                AddRecordCard(if (editorId != null) "Resume car draft" else "Add car", loaded && !busy) {
                    if (editorId != null) resumeDraft() else edit(null)
                }
                val visible = cars.filter { "${it.name} ${it.year} ${it.vin}".contains(query, ignoreCase = true) }
                if (loaded && visible.isEmpty() && query.isNotBlank()) Text("No cars match this filter.")
                visible.sortedByDescending { it.id == selectedId }.forEach { car ->
                    key(car.id) {
                        CarWidget(car, selectedId == car.id, !busy,
                            { select(if (selectedId == car.id) "" else car.id); scope.launch { scroll.scrollTo(0) } },
                            { edit(car) }) {
                            GarageAidIconButton(R.drawable.ui_attach, "Files for ${car.name}", { filesId = car.id }, !busy, Modifier.uiNavigates())
                            CarKnowledgeStatusIcon(car, knowledgeState(car), !busy) { knowledgeId = car.id; scope.launch { scroll.scrollTo(0) } }
                        }
                    }
                }
            }
        }
        if (editing) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.widthIn(max = 688.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TaskAction(onClick = { drafts.clear(); draftRevision = drafts.revision; editorId = null; status = "" }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp), label = "Cancel", primary = false)
                TaskAction(onClick = ::save, enabled = loaded && !busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp), label = "Save car", primary = true)
                if (editingCar != null) TaskAction({ confirmDelete = true }, enabled = !busy,
                    modifier = Modifier.uiHelp("Review what deleting the car removes.", localConsent = true), label = "Delete car")
            }
        }
    }
}

/** The car itself is the selection toggle; management controls never select it. */
@Composable private fun CarWidget(car: ObdVehicle, selected: Boolean, enabled: Boolean,
    onSelect: () -> Unit, onEdit: () -> Unit, knowledge: @Composable () -> Unit) {
    val title = car.name
    val detail = listOfNotNull(car.year.toString(), car.vin.takeIf(String::isNotBlank)).joinToString(" · ")
    RecordCard(selected) {
        RecordSummary(title, detail, extra = if (selected) "Selected" else "",
            modifier = Modifier.toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onSelect() })
                .semantics { contentDescription = "Select $title"; stateDescription = if (selected) "Selected. Tap to clear selection" else "Not selected" })
        GarageAidIconButton(R.drawable.ui_edit, "Edit $title", onEdit, enabled, Modifier.uiNavigates())
        knowledge()
    }
}
