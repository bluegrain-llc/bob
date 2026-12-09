package com.bluegrain.garageaid

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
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
    var expandedId by rememberSaveable(account) { mutableStateOf<String?>(null) }
    var carsMenu by remember { mutableStateOf(false) }
    var confirmSync by rememberSaveable(account) { mutableStateOf(false) }
    var loaded by remember(account) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var dictating by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var candidate by rememberSaveable(account) { mutableStateOf(draft.optString("candidate").takeIf(String::isNotEmpty)) }
    var candidateSource by rememberSaveable(account) { mutableStateOf(draft.optString("candidate_source")) }
    var scanning by remember(account) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val editorScroll = rememberScrollState()
    LaunchedEffect(editorId, make, model, year, vin, notes, candidate, candidateSource) {
        if (editorId != null) drafts.save(JSONObject().put("id", editorId).put("make", make).put("model", model).put("year", year)
            .put("vin", vin).put("notes", notes).put("candidate", candidate.orEmpty()).put("candidate_source", candidateSource))
        else drafts.clear()
    }
    LaunchedEffect(editorId) { if (editorId != null) editorScroll.scrollTo(0) }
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
        catch (_: IllegalArgumentException) {
            error = true; status = "Check Make, Model, Year and VIN, then save again."
            scope.launch { editorScroll.scrollTo(0) }
            return
        }
        busy = true
        scope.launch {
            try {
                check(prefs.accountKey == account)
                val updated = if (cars.any { it.id == car.id }) cars.map { if (it.id == car.id) car else it } else cars + car
                withContext(Dispatchers.IO) { store.saveVehicles(updated) }
                check(prefs.accountKey == account)
                cars = updated; editorId = null; expandedId = car.id; error = false; status = "Car saved on this phone."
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
    fun back() { if (!busy) when { editorId != null -> { editorId = null; status = "" }; expandedId != null -> expandedId = null; else -> onBack() } }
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
    if (confirmSync) AlertDialog(
        onDismissRequest = { confirmSync = false },
        title = { Text("Sync cars?") },
        text = { Text("Send saved car details, VINs and notes to your GarageAid account and retrieve its cars. Local edits are kept if sync fails.") },
        confirmButton = { TextButton(onClick = { confirmSync = false; sync() }) { Text("Sync cars") } },
        dismissButton = { TextButton(onClick = { confirmSync = false }) { Text("Cancel") } },
    )
    Column(Modifier.fillMaxSize()) {
        PageBar(if (editorId != null) if (cars.any { it.id == editorId }) "Edit car" else "Add car" else "Cars", ::back) {
            if (editorId == null) {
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
            if (editorId != null) {
                Text("Make, model and year are required.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(make, { make = it.take(64) }, label = { Text("Make") }, singleLine = true, enabled = !busy, isError = attempted && make.isBlank(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Make" })
                val modelField: @Composable (Modifier) -> Unit = { modifier ->
                    OutlinedTextField(model, { model = it.take(64) }, label = { Text("Model") }, singleLine = true, enabled = !busy, isError = attempted && model.isBlank(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = modifier.semantics { contentDescription = "Model" })
                }
                val yearField: @Composable (Modifier) -> Unit = { modifier ->
                    OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4) }, label = { Text("Year") }, supportingText = if (attempted && year.toIntOrNull() !in 1886..2099) ({ Text("1886–2099") }) else null, singleLine = true, enabled = !busy, isError = attempted && year.toIntOrNull() !in 1886..2099, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next), modifier = modifier.semantics { contentDescription = "Year" })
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
                OutlinedTextField(vin, { vin = it.uppercase(Locale.ROOT).filterNot(Char::isWhitespace).take(17) }, label = { Text("VIN (optional)") }, supportingText = { Text("17 letters and digits; I, O and Q are not used.") }, singleLine = true, enabled = !busy, isError = attempted && vin.isNotEmpty() && !Regex("[A-HJ-NPR-Z0-9]{17}").matches(vin), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "VIN" })
                VinEntryTools(prefs, !busy, { dictating = it }, { text, source -> candidate = text; candidateSource = source }, { scanning = true })
                Text("A VIN does not verify the car.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(notes, { if (it.toByteArray().size <= 4000) notes = it }, label = { Text("Notes (optional)") }, minLines = 2, enabled = !busy, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Notes" })
            } else {
                Text("For new readings", style = MaterialTheme.typography.titleSmall)
                Text("Saved sessions keep their original car.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(shape = RoundedCornerShape(16.dp), color = if (selectedId.isBlank()) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected = selectedId.isBlank(), enabled = loaded && !busy, role = Role.RadioButton, onClick = { select("") }).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("No car", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        RadioButton(selected = selectedId.isBlank(), onClick = null)
                    }
                }
                if (loaded && cars.isEmpty()) EmptyState("No cars saved", "Add a car, or continue without one.")
                cars.forEach { car ->
                    key(car.id) {
                        CarWidget(car, selectedId == car.id, expandedId == car.id, !busy,
                            { expandedId = if (expandedId == car.id) null else car.id }, { select(car.id) }, { edit(car) }) {
                            CarKnowledgePanel(prefs, car)
                        }
                    }
                }
            }
        }
        if (editorId != null) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.widthIn(max = 688.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = ::back, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                Button(onClick = ::save, enabled = loaded && !busy && !dictating, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Save car") }
            }
        }
    }
}

@Composable private fun CarWidget(car: ObdVehicle, selected: Boolean, expanded: Boolean, enabled: Boolean,
    onExpand: () -> Unit, onSelect: () -> Unit, onEdit: () -> Unit, knowledge: @Composable () -> Unit) {
    val title = "${car.make} ${car.model}"
    OutlinedCard(shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp,
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Surface(color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = enabled, role = Role.Button, onClickLabel = if (expanded) "Hide car details" else "Show car details", onClick = onExpand)
                .semantics { stateDescription = listOfNotNull(if (selected) "In use" else null, if (expanded) "Expanded" else "Collapsed").joinToString(". ") }
                .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${car.year}${if (car.vin.isNotBlank()) " · VIN …${car.vin.takeLast(6)}" else ""}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (selected) Text("In use", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                GarageAidIcon(R.drawable.ui_arrow, "${if (expanded) "Hide" else "Show"} details for $title", Modifier.rotate(if (expanded) 270f else 90f))
            }
        }
        if (expanded) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = onSelect, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Use $title" }) { Text("Use car") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onEdit, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Edit $title" }) { GarageAidIcon(R.drawable.ui_edit); Spacer(Modifier.width(8.dp)); Text("Edit") }
            }
            if (car.vin.isNotBlank()) Text("VIN · ${car.vin}", style = MaterialTheme.typography.bodySmall)
            if (car.notes.isNotBlank()) Text(car.notes, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
            knowledge()
        }
    }
}
