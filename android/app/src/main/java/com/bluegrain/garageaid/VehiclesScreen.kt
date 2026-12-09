package com.bluegrain.garageaid

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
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
    val drafts = remember(account) { VinEntryStore(context, account) }
    val draft = remember(account) { drafts.load() }
    val scope = rememberCoroutineScope()
    var cars by remember(account) { mutableStateOf(emptyList<ObdVehicle>()) }
    var selectedId by remember(account) { mutableStateOf(prefs.workingVehicleId) }
    var editorId by rememberSaveable(account) { mutableStateOf(draft.optString("id").takeIf(String::isNotBlank)) }
    var make by rememberSaveable(account) { mutableStateOf(draft.optString("make")) }
    var model by rememberSaveable(account) { mutableStateOf(draft.optString("model")) }
    var year by rememberSaveable(account) { mutableStateOf(draft.optString("year")) }
    var vin by rememberSaveable(account) { mutableStateOf(draft.optString("vin")) }
    var notes by rememberSaveable(account) { mutableStateOf(draft.optString("notes")) }
    var attempted by rememberSaveable(account) { mutableStateOf(false) }
    var knowledgeId by rememberSaveable(account) { mutableStateOf<String?>(null) }
    var loaded by remember(account) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var dictating by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var candidate by rememberSaveable(account) { mutableStateOf(draft.optString("candidate").takeIf(String::isNotEmpty)) }
    var candidateSource by rememberSaveable(account) { mutableStateOf(draft.optString("candidate_source")) }
    var scanning by remember(account) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    LaunchedEffect(editorId, make, model, year, vin, notes, candidate, candidateSource) {
        if (editorId != null) drafts.save(JSONObject().put("id", editorId).put("make", make).put("model", model).put("year", year)
            .put("vin", vin).put("notes", notes).put("candidate", candidate.orEmpty()).put("candidate_source", candidateSource))
        else drafts.clear()
    }
    LaunchedEffect(editorId, knowledgeId) { scroll.scrollTo(0) }
    LaunchedEffect(store) {
        try { cars = withContext(Dispatchers.IO) { store.vehicles() }; loaded = true }
        catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Could not open saved cars. Close Cars and try again.") }
    }
    fun edit(car: ObdVehicle?) {
        editorId = car?.id ?: UUID.randomUUID().toString()
        make = car?.make.orEmpty(); model = car?.model.orEmpty(); year = car?.year?.toString().orEmpty()
        candidate = null; scanning = false
        vin = car?.vin.orEmpty(); notes = car?.notes.orEmpty(); attempted = false; status = ""
    }
    fun select(id: String) {
        try { check(prefs.accountKey == account); prefs.workingVehicleId = id; selectedId = id; onSelected() }
        catch (e: Exception) { error = true; status = e.userMessage("Could not select the car. Try again.") }
    }
    fun save() {
        if (busy || dictating) return
        attempted = true
        val car = try { ObdVehicle.profile(requireNotNull(editorId), make.trim(), model.trim(), year.toIntOrNull() ?: 0, vin.trim(), notes.trim()) }
        catch (_: IllegalArgumentException) { error = true; status = "Check Make, Model, Year and VIN, then save again."; return }
        busy = true
        scope.launch {
            try {
                check(prefs.accountKey == account)
                val updated = if (cars.any { it.id == car.id }) cars.map { if (it.id == car.id) car else it } else cars + car
                withContext(Dispatchers.IO) { store.saveVehicles(updated) }
                check(prefs.accountKey == account)
                cars = updated; editorId = null; error = false; status = "Car saved on this phone. Existing OBD sessions keep their original details."
            } catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Could not save the car. Your entries are kept; try again.") }
            finally { busy = false }
        }
    }
    val invitationVersion by VinEntryStore.invitations.collectAsState()
    LaunchedEffect(foreground, loaded, invitationVersion, busy, dictating) {
        if (foreground && loaded && !busy && !dictating && drafts.takeInvitation() != null) {
            if (editorId == null) edit(cars.firstOrNull { it.id == selectedId })
            scanning = true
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
            } catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = e.userMessage("Could not sync cars. Saved cars and edits remain on this phone; try again when connected.") }
            finally { client.close(); busy = false }
        }
    }
    fun back() { if (!busy) when { editorId != null -> { editorId = null; status = "" }; knowledgeId != null -> knowledgeId = null; else -> onBack() } }
    // Retain the editor and any save in progress, but dispose acquisition while another screen covers Cars.
    if (!foreground) return
    if (scanning) {
        VinScannerScreen(prefs, { text, source -> candidate = text; candidateSource = source; scanning = false }, { scanning = false }, { scanning = false })
        return
    }
    candidate?.let { text ->
        VinReview(text, candidateSource, vin, { candidate = it }, { vin = text; candidate = null }, { candidate = null; scanning = true }, { candidate = null })
        return
    }
    androidx.activity.compose.BackHandler { back() }
    Column(Modifier.fillMaxSize()) {
        PageBar(if (editorId != null) if (cars.any { it.id == editorId }) "Edit car" else "Add car" else if (knowledgeId != null) "Car knowledge" else "Cars", ::back)
        Column(Modifier.weight(1f).verticalScroll(scroll).widthIn(max = 688.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!loaded || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (status.isNotBlank()) Text(status, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
            val carKnowledge = cars.firstOrNull { it.id == knowledgeId }
            if (editorId != null) {
                Text("The details that travel with your work", style = MaterialTheme.typography.headlineSmall)
                Text("Make, model and year describe the car. VIN and notes are optional. Entering a VIN does not decode or verify the car.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(make, { make = it.take(64) }, label = { Text("Make") }, singleLine = true, enabled = !busy, isError = attempted && make.isBlank(), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Make" })
                OutlinedTextField(model, { model = it.take(64) }, label = { Text("Model") }, singleLine = true, enabled = !busy, isError = attempted && model.isBlank(), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Model" })
                OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4) }, label = { Text("Year") }, supportingText = { Text("1886–2099") }, singleLine = true, enabled = !busy, isError = attempted && year.toIntOrNull() !in 1886..2099, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Year" })
                OutlinedTextField(vin, { vin = it.uppercase(Locale.ROOT).filterNot(Char::isWhitespace).take(17) }, label = { Text("VIN (optional)") }, supportingText = { Text("17 letters and digits; I, O and Q are not used.") }, singleLine = true, enabled = !busy, isError = attempted && vin.isNotEmpty() && !Regex("[A-HJ-NPR-Z0-9]{17}").matches(vin), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "VIN" })
                VinEntryTools(prefs, !busy, { dictating = it }, { text, source -> candidate = text; candidateSource = source }, { scanning = true })
                OutlinedTextField(notes, { if (it.toByteArray().size <= 4000) notes = it }, label = { Text("Notes (optional)") }, minLines = 3, enabled = !busy, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Notes" })
                Button(onClick = ::save, enabled = loaded && !busy && !dictating, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Save car") }
                TextButton(onClick = ::back, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
            } else if (carKnowledge != null) {
                Text("${carKnowledge.make} ${carKnowledge.model} · ${carKnowledge.year}", style = MaterialTheme.typography.titleMedium)
                CarKnowledgePanel(prefs, carKnowledge)
            } else {
                Text("Choose a car for your work", style = MaterialTheme.typography.headlineSmall)
                Text("Recommended for keeping new OBD readings organized. You can work without a car. Changing this choice never changes saved or active sessions.", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { edit(null) }, enabled = loaded && !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { GarageAidIcon(R.drawable.ui_plus); Spacer(Modifier.width(8.dp)); Text("Add car") }
                DeviceChoice("No car", "New readings will be unassigned", selectedId.isBlank(), loaded && !busy) { select("") }
                if (loaded && cars.isEmpty()) Text("No cars saved yet. Add one now, or continue with No car.", style = MaterialTheme.typography.bodyMedium)
                cars.forEach { car ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { DeviceChoice("${car.make} ${car.model}", "${car.year} · ${car.vin.ifBlank { "VIN not entered" }}", selectedId == car.id, !busy) { select(car.id) } }
                            GarageAidIconButton(R.drawable.ui_edit, "Edit ${car.make} ${car.model}", { edit(car) }, !busy)
                        }
                        if (car.notes.isNotBlank()) Text(car.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { knowledgeId = car.id }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Car knowledge") }
                    }
                }
                HorizontalDivider()
                Text("Cars are private to this account on your phone. Sync sends their details, VIN and notes to your account.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = ::sync, enabled = loaded && !busy && prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) { Text("Sync cars") }
            }
        }
    }
}
