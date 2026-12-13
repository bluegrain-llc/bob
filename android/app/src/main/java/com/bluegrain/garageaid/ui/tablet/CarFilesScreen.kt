package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

@Composable internal fun CarFilesScreen(prefs: GarageAidPreferences, car: ObdVehicle, back: () -> Unit) {
    UiLocation("${LocalUiBasePath.current}/files", "Car files", "Browse and edit files for the selected car. Upload and deletion require their own confirmation.")
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val account = prefs.accountKey
    val store = remember(account, car.id) { CarFileStore(context, account, car.id) }
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<CarFile>>(emptyList()) }
    var revision by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var query by rememberSaveable(account, car.id) { mutableStateOf("") }
    var filtering by rememberSaveable(account, car.id) { mutableStateOf(false) }
    var fileId by rememberSaveable(account, car.id) { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var noteId by rememberSaveable(account, car.id) { mutableStateOf<String?>(null) }
    var note by rememberSaveable(account, car.id) { mutableStateOf("") }
    val authority = CarFilesDocumentsProvider.AUTHORITY
    LaunchedEffect(store, revision) {
        try { items = withContext(Dispatchers.IO) { store.all() }; loaded = true }
        catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = "Could not load car files. Go back and try again." }
    }
    DisposableEffect(store, lifecycle) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(selfChange: Boolean) { revision++ } }
        context.contentResolver.registerContentObserver(android.net.Uri.parse("content://$authority"), true, observer)
        val resumed = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        lifecycle.lifecycle.addObserver(resumed)
        onDispose { context.contentResolver.unregisterContentObserver(observer); lifecycle.lifecycle.removeObserver(resumed) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            busy = true; error = false; status = "Adding files…"
            scope.launch {
                var added = 0
                try {
                    withContext(Dispatchers.IO) {
                        for (uri in uris.distinct()) {
                            ensureActive(); check(prefs.accountKey == account)
                            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                                if (it.moveToFirst()) it.getString(0) else null
                            }?.replace(Regex("[\\p{Cntrl}/\\\\]"), "_")?.take(240)?.takeIf(String::isNotBlank) ?: "File"
                            val mime = context.contentResolver.getType(uri)?.takeIf { it != DocumentsContract.Document.MIME_TYPE_DIR } ?: "application/octet-stream"
                            val operation = currentCoroutineContext()
                            context.contentResolver.openInputStream(uri)?.use { input -> store.import(name, mime, input) { operation.ensureActive() } }
                                ?: error("Could not open file")
                            added++
                            CarFilesDocumentsProvider.notify(context, prefs, car.id)
                        }
                    }
                    status = if (added == 1) "File added on this phone." else "$added files added on this phone."
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive(); error = true
                    status = if (added == 0) "Could not add the files. Choose them again and retry."
                        else "$added files added. Choose the remaining files and try again."
                } finally { busy = false; revision++ }
            }
        }
    }
    fun browse() {
        try {
            check(prefs.accountKey == account)
            val root = DocumentsContract.buildRootUri(authority, CarFilesDocumentsProvider.folder(prefs, car.id))
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(root, DocumentsContract.Root.MIME_TYPE_ITEM))
        } catch (_: Exception) { error = true; status = "No file browser is available. You can still add and open files here." }
    }
    fun open(item: CarFile) {
        try {
            check(prefs.accountKey == account)
            context.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(CarFilesDocumentsProvider.document(prefs, car.id, item.id), item.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        } catch (_: Exception) { error = true; status = "No app can open this file. Use Browse files to copy or manage it." }
    }
    fun up() { if (fileId != null) fileId = null else back() }
    val detail = items.firstOrNull { it.id == fileId }
    if (filtering && fileId == null) RecordSearchDialog("Filter car files", "File name or note", query, { filtering = false }) {
        query = it; filtering = false
    }
    if (deleting && detail != null) DeleteRecordDialog(
        "Delete ${detail.name}?", "This permanently removes the file and its note from the car’s folder.",
        { deleting = false },
    ) {
        deleting = false
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { check(prefs.accountKey == account); store.delete(detail.id) }
                fileId = null; error = false; status = ""
                CarFilesDocumentsProvider.notify(context, prefs, car.id)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive(); error = true; status = "Could not delete this file. Try again."
            } finally { busy = false; revision++ }
        }
    }
    val editing = items.firstOrNull { it.id == noteId }
    val noteTitle = editing?.let { "Note for ${it.name}" }
    if (noteTitle != null) UiLocation("${LocalUiBasePath.current}/files/note", noteTitle, "Edit a note kept on this phone.")
    if (editing != null) AlertDialog(
        onDismissRequest = { if (!busy) noteId = null },
        title = { Text(requireNotNull(noteTitle)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(note, { if (it.toByteArray().size <= 4000) note = it }, label = { Text("File note (optional)") }, minLines = 3, enabled = !busy, modifier = Modifier.fillMaxWidth())
                if (error) Text(status, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { EditorAction({
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { check(prefs.accountKey == account); store.note(editing.id, note) }
                    noteId = null; error = false; status = "Note saved on this phone."
                    CarFilesDocumentsProvider.notify(context, prefs, car.id)
                } catch (e: Exception) { currentCoroutineContext().ensureActive(); error = true; status = "Could not save the note. Your text is kept; try again." }
                finally { busy = false; revision++ }
            }
        }, enabled = !busy, label = "Save note", text = "Save", style = EditorActionStyle.Primary) },
        dismissButton = { EditorAction({ noteId = null }, enabled = !busy, label = "Cancel") },
    )
    Column(Modifier.fillMaxSize()) {
        PageBar(if (fileId == null) "Car files" else "Car file", ::up, onUp = ::up, actions = if (fileId == null) ({
            TaskAction(::browse, enabled = !busy, label = "Browse files", navigates = true)
        }) else null)
        RecordListFilter("Filter car files", query.isNotBlank(), if (fileId == null) ({ filtering = true }) else null)
        Column(Modifier.weight(1f).widthIn(max = RecordListWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
            .uiName("Scroll page").verticalScroll(rememberScrollState()).padding(RecordListPadding), verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
            if (!loaded || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (status.isNotBlank()) Text(status, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (detail != null) {
                Text(detail.name, style = MaterialTheme.typography.titleMedium)
                if (detail.note.isNotBlank()) Text(detail.note)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TaskAction({ open(detail) }, enabled = !busy, label = "Open file", icon = R.drawable.ui_arrow, navigates = true)
                    TaskAction({ error = false; note = detail.note; noteId = detail.id }, enabled = !busy,
                        label = "${if (detail.note.isBlank()) "Add" else "Edit"} note for ${detail.name}", icon = R.drawable.ui_edit)
                    EditorAction({ deleting = true }, enabled = !busy, label = "Delete file", text = "Delete",
                        style = EditorActionStyle.Destructive)
                }
            } else if (fileId == null) {
                Text("${car.name} · ${car.year}", style = MaterialTheme.typography.titleMedium)
                AddRecordCard("Add files", !busy) { picker.launch(arrayOf("*/*")) }
                val files = items.filter { !it.isDirectory && "${it.name} ${it.note}".contains(query, ignoreCase = true) }
                if (loaded && files.isEmpty()) Text(if (query.isBlank()) "No files attached" else "No files match this filter.")
                files.forEach { item ->
                    val folder = items.firstOrNull { it.id == item.parent }?.name.orEmpty()
                    RecordLink(item.name, folder, item.note, icon = R.drawable.ui_attach) { fileId = item.id }
                }
            } else if (loaded) Text("This file is no longer available.")
        }
    }
}
