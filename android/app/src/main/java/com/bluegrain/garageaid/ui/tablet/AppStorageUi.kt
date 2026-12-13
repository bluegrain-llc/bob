package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AppStoragePage(
    prefs: GarageAidPreferences, back: () -> Unit, up: (() -> Unit)?,
    files: () -> Unit, downloads: () -> Unit, cache: () -> Unit, limits: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val account = prefs.accountKey
    val usage by produceState<AppStorageUsage?>(null, account, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            value = withContext(Dispatchers.IO) { appStorageUsage(context, prefs, account) }
        }
    }
    val revision = readinessRevision()
    val space = remember(revision, prefs.recordingSeconds, prefs.recordingMiB) { TaskReadiness.storage(context, prefs) }
    val colors = MaterialTheme.colorScheme
    val mediaColor = colors.primary
    val downloadsColor = lerp(colors.primary, colors.surface, .24f)
    val cacheColor = lerp(colors.primary, colors.surface, .44f)
    val otherColor = lerp(colors.primary, colors.surface, .62f)
    var settingsError by rememberSaveable { mutableStateOf(false) }

    WorkspacePage("App storage", back, up) {
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Used by GarageAid", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(usage?.total?.let(::storageSize) ?: if (usage == null) "Checking…" else "Unavailable",
                    style = if (usage?.total == null) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.headlineSmall)
            }
            val snapshot = usage
            if (snapshot?.other != null && snapshot.total != null && snapshot.total > 0) {
                StorageBreakdown(listOf(
                    checkNotNull(snapshot.media) to mediaColor, checkNotNull(snapshot.downloads) to downloadsColor,
                    checkNotNull(snapshot.cache) to cacheColor, checkNotNull(snapshot.other) to otherColor,
                ), snapshot.total)
            }
            StorageRow(R.drawable.ui_media, "Saved media", usage?.media, usage != null,
                detail = "This account", marker = mediaColor, open = files)
            HorizontalDivider(color = colors.outlineVariant)
            StorageRow(R.drawable.ui_knowledge_download, "Offline downloads", usage?.downloads, usage != null,
                detail = "This account", marker = downloadsColor, open = downloads)
            HorizontalDivider(color = colors.outlineVariant)
            StorageRow(R.drawable.ui_trash, "Cache", usage?.cache, usage != null, marker = cacheColor, open = cache)
            HorizontalDivider(color = colors.outlineVariant)
            StorageRow(R.drawable.ui_settings, "App & other data", usage?.other, usage != null, marker = otherColor)
        }
        Surface(color = colors.surfaceContainer, shape = MaterialTheme.shapes.large) {
            StorageRow(R.drawable.ui_phone, "Free on this phone", space.available, true) {
                settingsError = !openRecoverySettings(context, Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
            }
        }
        if (settingsError) Text("Open Storage in Android Settings to check phone space.", color = colors.error)
        space.storageProblem()?.let { StorageWarning(it) }
        SettingRow(R.drawable.ui_video, "Recording limits", "${prefs.recordingSeconds} sec · ${prefs.recordingMiB} MiB per video", limits)
    }
}

@Composable
private fun StorageBreakdown(entries: List<Pair<Long, Color>>, total: Long) {
    val visible = entries.filter { it.first > 0 }
    Canvas(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp).height(10.dp).clip(MaterialTheme.shapes.extraSmall)) {
        val gap = 2.dp.toPx()
        val available = (size.width - gap * (visible.size - 1)).coerceAtLeast(0f)
        var left = 0f
        for ((bytes, color) in visible) {
            val width = (bytes.toDouble() / total * available).toFloat()
            drawRect(color, topLeft = Offset(left, 0f), size = Size(width, size.height))
            left += width + gap
        }
    }
}

@Composable
private fun StorageRow(
    @DrawableRes icon: Int, title: String, bytes: Long?, loaded: Boolean,
    detail: String? = null, marker: Color? = null, open: (() -> Unit)? = null,
) {
    val value = bytes?.let(::storageSize) ?: if (loaded) "Unavailable" else "Checking…"
    val action = if (open == null) Modifier else Modifier
        .uiLink(title, "Open $title. $value")
        .semantics { stateDescription = if (detail == null) value else "$detail · $value" }
        .clickable(role = Role.Button, onClick = open)
    Row(action.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
            GarageAidIcon(icon)
            if (marker != null) Canvas(Modifier.size(7.dp).align(Alignment.BottomEnd)) { drawCircle(marker) }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(value, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.size(18.dp)) {
            if (open != null) GarageAidIcon(R.drawable.ui_arrow, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun StorageWarning(message: String) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
        Text(message, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
    }
}

@Composable
internal fun RecordingStoragePage(prefs: GarageAidPreferences, back: () -> Unit,
    storage: () -> Unit, files: () -> Unit, continueToVideo: () -> Unit,
) {
    val context = LocalContext.current
    val revision = readinessRevision()
    var recheck by remember { mutableIntStateOf(0) }
    val space = remember(revision, recheck) { TaskReadiness.storage(context, prefs) }
    UiLocation("/capture/recording-space", "Capture media", "Review available recording space before opening the video viewfinder.")
    WorkspacePage("Capture media", back) {
        Text("Free on this phone · ${space.available?.let(::storageSize) ?: "Unavailable"}")
        Text("Estimated space to record · ${recordingHeadroom(space.required)}")
        space.storageProblem()?.let { StorageWarning(it) }
        SettingRow(R.drawable.ui_devices, "App storage", "Manage space used by GarageAid", storage)
        if (!space.ready) SettingRow(R.drawable.ui_media, "Review saved media", "Open Android Files", files)
        TextButton(onClick = { recheck++ }) { Text("Check space again") }
        if (space.ready) Button(onClick = {
            if (TaskReadiness.storage(context, prefs).ready) continueToVideo() else recheck++
        }) { Text("Open video viewfinder") }
    }
}

@Composable
internal fun StorageCachePage(back: () -> Unit) {
    val directory = LocalContext.current.cacheDir
    val owner = LocalLifecycleOwner.current
    var revision by remember { mutableIntStateOf(0) }
    val bytes by produceState<Result<Long>?>(null, directory, owner, revision) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            value = withContext(Dispatchers.IO) { runCatching { AppCache.bytes(directory) } }
        }
    }
    val scope = rememberCoroutineScope()
    var confirm by rememberSaveable { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var result by rememberSaveable { mutableStateOf("") }
    if (confirm && bytes != null) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Clear cache?") },
        text = { Text("Clear temporary files. Saved work and offline downloads stay on this phone.") },
        confirmButton = { TextButton(modifier = Modifier.uiHelp("Clear temporary files on this phone.", localConsent = true, name = "Clear cache"), onClick = {
            confirm = false
            clearing = true
            scope.launch {
                try {
                    val cleared = withContext(Dispatchers.IO) { AppCache.clear(directory) }
                    result = if (cleared) "Cache cleared." else "Some temporary files could not be cleared. Try again when current tasks finish."
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    result = "Could not clear cache. Try again."
                } finally {
                    clearing = false
                    revision++
                }
            }
        }) { Text("Clear cache") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
    )
    WorkspacePage("Cache", back) {
        val capacity = bytes?.getOrNull()
        StorageRow(R.drawable.ui_trash, "Temporary files", capacity, bytes != null)
        if (bytes?.isFailure == true) Text("Could not check temporary files.", color = MaterialTheme.colorScheme.error)
        if (capacity != null && capacity > 0) Button(onClick = { confirm = true }, enabled = !clearing) { Text("Clear cache") }
        if (result.isNotEmpty()) Text(result, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
internal fun StorageDownloadsPage(prefs: GarageAidPreferences, back: () -> Unit) {
    val context = LocalContext.current
    val account = prefs.accountKey
    val store = remember(account) { CarKnowledgeStore(context, account) }
    val owner = LocalLifecycleOwner.current
    val monitoring by ObdMonitoringService.active.collectAsState()
    var revision by remember { mutableIntStateOf(0) }
    val downloads by produceState<Result<List<Pair<ObdVehicle, Long?>>>?>(null, store, owner, revision) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            value = withContext(Dispatchers.IO) { runCatching { store.downloadedCars().sortedBy { it.first.name } } }
        }
    }
    val scope = rememberCoroutineScope()
    var query by rememberSaveable(account) { mutableStateOf("") }
    var filtering by rememberSaveable(account) { mutableStateOf(false) }
    var selectedId by rememberSaveable(account) { mutableStateOf<String?>(null) }
    var confirmId by rememberSaveable(account) { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    var result by rememberSaveable(account) { mutableStateOf("") }
    val confirm = downloads?.getOrNull()?.firstOrNull { it.first.id == confirmId }?.first
    if (confirm != null) AlertDialog(
        onDismissRequest = { confirmId = null },
        title = { Text("Remove download for ${confirm.year} ${confirm.name}?") },
        text = { Text("This removes the offline package and stops its automatic updates. Your car and saved readings stay available.") },
        confirmButton = { TextButton(enabled = monitoring == null && !removing,
            modifier = Modifier.uiHelp("Remove this car’s offline package.", localConsent = true, name = "Remove download"), onClick = {
            confirmId = null
            removing = true
            scope.launch {
                try {
                    val cleared = withContext(Dispatchers.IO) {
                        check(ObdMonitoringService.active.value == null) { "Stop monitoring before removing downloads." }
                        check(prefs.accountKey == account)
                        store.remove(confirm)
                    }
                    selectedId = null
                    result = if (cleared) "Offline download removed." else "Download removed. Some offline files could not be cleared."
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    result = if (ObdMonitoringService.active.value != null) "Stop monitoring before removing downloads."
                        else "Could not remove the download. Try again."
                } finally {
                    removing = false
                    revision++
                }
            }
        }) { Text("Remove download") } },
        dismissButton = { TextButton({ confirmId = null }) { Text("Cancel") } },
    )
    fun up() { if (selectedId != null) selectedId = null else back() }
    if (filtering && selectedId == null) RecordSearchDialog("Filter offline downloads", "Car name or year", query, { filtering = false }) {
        query = it; filtering = false
    }
    Column(Modifier.fillMaxSize()) {
        PageBar(if (selectedId == null) "Offline downloads" else "Offline download", ::up,
            onUp = if (selectedId != null) ::up else null)
        RecordListFilter("Filter offline downloads", query.isNotBlank(), if (selectedId == null) ({ filtering = true }) else null)
        Column(Modifier.widthIn(max = RecordListWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
            .uiName("Scroll page").verticalScroll(rememberScrollState()).padding(RecordListPadding), verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
            val saved = downloads?.getOrNull()
            val selected = saved?.firstOrNull { it.first.id == selectedId }
            when {
                downloads == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                saved == null -> Text("Could not read offline downloads.", color = MaterialTheme.colorScheme.error)
                selected != null -> {
                    val (car, bytes) = selected
                    Text("${car.year} ${car.name}", style = MaterialTheme.typography.titleMedium)
                    bytes?.takeIf { it > 0 }?.let { Text("${storageSize(it)} can be freed") }
                    EditorAction({ confirmId = car.id }, enabled = !removing && monitoring == null,
                        label = "Remove download for ${car.year} ${car.name}", text = "Remove download",
                        style = EditorActionStyle.Destructive)
                    if (monitoring != null) Text("Stop monitoring before removing downloads.")
                }
                selectedId != null -> Text("This offline download is no longer available.")
                else -> {
                    val visible = saved.filter { "${it.first.year} ${it.first.name}".contains(query, ignoreCase = true) }
                    if (visible.isEmpty()) Text(if (query.isBlank()) "No offline downloads for this account." else "No downloads match this filter.")
                    visible.forEach { (car, bytes) ->
                        val size = bytes?.takeIf { it > 0 }?.let(::storageSize).orEmpty()
                        RecordLink("${car.year} ${car.name}", size, icon = R.drawable.ui_knowledge_download) { selectedId = car.id }
                    }
                }
            }
            if (result.isNotEmpty()) Text(result, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}
