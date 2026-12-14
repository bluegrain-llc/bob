package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private data class MetricWindow(
    val loaded: Boolean = false, val session: JSONObject? = null, val rows: List<JSONObject> = emptyList(),
    val support: Map<String, Map<String, Boolean?>> = emptyMap(), val held: Boolean = false,
    val activeState: String = "", val supportEvidence: List<JSONObject> = emptyList(),
    val start: Long? = null, val end: Long? = null, val comparison: List<JSONObject> = emptyList(),
)
private fun metricTime(row: JSONObject?, date: Boolean = false): String = row?.let(ObdMetricsModel::time)?.let {
    DateTimeFormatter.ofPattern(if(date) "MMM d · HH:mm:ss" else "HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it))
} ?: "No timestamp"

/** Real local telemetry only. Presentation and navigation never authorize acquisition. */
@Composable internal fun ObdMetricsWorkspace(prefs: GarageAidPreferences, initialSession: String? = null,
    initialViewId: String? = null, initialPanel: String? = null,
    record: SavedReading? = null, comparisonRows: List<JSONObject> = emptyList(), dismiss: () -> Unit) {
    val context = LocalContext.current
    val account = prefs.accountKey
    val store = remember(account) { ObdTelemetry(context, account) }
    val choices = remember(account) { ObdMetricPreferences(context, account) }
    DisposableEffect(store) { onDispose { store.close() } }
    val scope = rememberCoroutineScope()
    val active by ObdMonitoringService.active.collectAsState()
    var selected by remember(account) { mutableStateOf(choices.selection()) }
    var graphs by remember(account) { mutableStateOf(choices.graphs()) }
    var warmupGraph by remember(account) { mutableStateOf(choices.warmupGraph()) }
    var layouts by remember(account) { mutableStateOf(choices.layouts()) }
    val panels = remember(layouts) { ObdMetricPanel.all(layouts) }
    val snapshot = record?.takeIf { it.kind == SavedReadingKind.SNAPSHOT }
    val retainedSession = record?.id ?: initialSession
    val fromConversation = initialViewId != null
    val linkedView = remember(account, initialViewId, retainedSession) {
        initialViewId?.let(store::savedView)?.takeIf { it.optString("session_id") == retainedSession }
    }
    var pageKey by rememberSaveable(account) {
        mutableStateOf(initialPanel?.takeIf { id -> panels.any { it.id == id } }
            ?: linkedView?.let { ObdMetricPanel.explicit(it, panels)?.id })
    }
    val panel = panels.firstOrNull { it.id == pageKey }
    val focusedPage = panel?.page
    val layout = panel?.layout
    var history by rememberSaveable(account) { mutableStateOf(retainedSession != null) }
    var liveSession by rememberSaveable(account) { mutableStateOf(retainedSession ?: choices.lastSession()) }
    var savedSession by rememberSaveable(account) { mutableStateOf(retainedSession ?: choices.lastSession()) }
    val sessionId = if (retainedSession != null) retainedSession else if(history) savedSession else active ?: liveSession
    var before by if (linkedView != null) remember(linkedView) { mutableLongStateOf(ObdTelemetryActions.before(linkedView)) }
        else rememberSaveable(account, sessionId) { mutableLongStateOf(Long.MAX_VALUE) }
    var cursorSeq by if (linkedView != null) remember(linkedView) { mutableLongStateOf(linkedView.optLong("selected_seq")) }
        else rememberSaveable(account, sessionId) { mutableLongStateOf(0L) }
    var sessions by remember(account) { mutableStateOf(emptyList<JSONObject>()) }
    var window by remember(account, sessionId) { mutableStateOf(MetricWindow()) }
    val support = remember(window.support,window.supportEvidence,cursorSeq) {
        if(cursorSeq > 0) ObdMetricsModel.support(window.supportEvidence.filter { it.optLong("seq") <= cursorSeq }) else window.support
    }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var recordingPage by rememberSaveable(account) { mutableStateOf(false) }
    var editor by rememberSaveable(account) { mutableStateOf<ObdMetricEditor?>(null) }
    val choosing = editor != null
    var draft by rememberSaveable(account) { mutableStateOf(arrayListOf<String>()) }
    var draftName by rememberSaveable(account) { mutableStateOf("") }
    var search by rememberSaveable(account) { mutableStateOf("") }
    var availableOnly by rememberSaveable(account) { mutableStateOf(false) }
    var renaming by rememberSaveable(account) { mutableStateOf(false) }
    var deleting by rememberSaveable(account) { mutableStateOf(false) }
    var detailKey by rememberSaveable(account) { mutableStateOf<String?>(null) }
    var investigation by remember(account) { mutableStateOf<ObdInvestigationEvidence?>(null) }
    val grid = key(editor, pageKey, detailKey) { rememberLazyGridState() }
    LaunchedEffect(sessionId, history) { grid.scrollToItem(0) }
    var dragged by remember(pageKey) { mutableStateOf<String?>(null) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var dragOrder by remember(pageKey) { mutableStateOf<List<String>?>(null) }
    val panelRequests = panel?.requests.orEmpty()
    val order = dragOrder ?: panelRequests
    val requested = detailKey?.let { listOf(it.substringBefore(':')) } ?: order
    val showingReadings = panel != null
    val panelTitle = panel?.title ?: UiCatalog.METRICS
    val timeline = remember(window.rows) {
        window.rows.filter { it.optString("request") in panelRequests && ObdMetricsModel.time(it) != null }
    }
    val cursor = window.rows.lastOrNull { it.optLong("seq") == cursorSeq } ?: if(history) window.rows.lastOrNull() else null
    val traces = remember(panel, requested, window.rows, support, cursor, history) {
        panel?.traces(requested, window.rows, support, cursor, includeUnobserved = !history).orEmpty()
    }
    val historical = history || cursor != null || before != Long.MAX_VALUE
    val pairs = remember(window.rows, window.comparison, comparisonRows, cursor, window.held) {
        ObdMetricsModel.comparisonPairs(comparisonRows.ifEmpty { window.comparison }, window.rows, cursor, window.held)
    }
    val showing = if(detailKey == null) traces else traces.filter { it.key == detailKey }
    fun investigate(trace: ObdMetricTrace) {
        investigation = obdMetricInvestigation(prefs.deviceId, sessionId, window.session, trace.request,
            trace.ecu, cursor, window.rows, window.supportEvidence)
    }

    LaunchedEffect(account, sessionId, before, active) {
        while(isActive) {
            try {
                if (snapshot != null) {
                    val rows = withContext(Dispatchers.IO) {
                        check(prefs.accountKey == account)
                        snapshot.document?.let { SavedReadingsModel.snapshotSignals(it, ObdDecoder.load(context)) }.orEmpty()
                            .filter { it.getLong("seq") < before }
                    }
                    window = MetricWindow(loaded = true, rows = rows, start = snapshot.time, end = snapshot.end)
                    break
                }
                val result = withContext(Dispatchers.IO) {
                    check(prefs.accountKey == account) { "Account changed. Reopen metrics." }
                    val all = store.sessions(all = true).let { a -> (0 until a.length()).map(a::getJSONObject) }
                    val session = all.firstOrNull { it.getString("id") == sessionId }
                        ?: sessionId.takeIf { it == active || retainedSession != null }?.let(store::session)
                    val rows = session?.let { store.page(sessionId, before).let { a -> (0 until a.length()).map(a::getJSONObject) } }.orEmpty()
                    val earlier = linkedView?.optString("comparison_session")
                        ?.let { ObdTelemetryActions.comparisonRows(store, sessionId, it) }.orEmpty()
                    val labeled = all.map { saved -> saved.put("metrics_time",
                        SavedReadingsModel.recordingStart(saved) { store.firstSample(saved.getString("id")) }?.let { SavedReadingsModel.date(it) }) }
                    val start = session?.let { SavedReadingsModel.recordingStart(it) { store.firstSample(sessionId) } }
                    val end = session?.takeUnless { sessionId == active }?.let {
                        SavedReadingsModel.recordingEnd(it) { store.samples(sessionId, limit = 1).optJSONObject(0) }
                    }
                    val supportRows = session?.let { store.supportSamples(sessionId,rows.lastOrNull()?.optLong("seq") ?: Long.MAX_VALUE) }.orEmpty()
                    labeled to MetricWindow(true,session,rows,ObdMetricsModel.support(supportRows),
                        rows.isNotEmpty() && ObdPresentation.hasMismatch(store.checks(sessionId,rows.first().getLong("seq"),rows.last().getLong("seq"))),
                        active?.let(store::session)?.optString("state").orEmpty(),supportRows,start,end,earlier)
                }
                sessions = result.first
                window = result.second
                if (!history && liveSession != choices.lastSession() && sessions.any { it.getString("id") == liveSession }) choices.saveSession(liveSession)
                if(retainedSession == null && sessionId != active && sessions.none { it.getString("id") == sessionId }) {
                    val id = sessions.firstOrNull()?.getString("id").orEmpty()
                    if(history) savedSession = id else liveSession = id
                }
                if(active == null) stopping = false
            } catch(e: Exception) { currentCoroutineContext().ensureActive(); message = e.obdMessage("Readings could not be opened. Reopen this screen to try again.") }
            delay(1000)
        }
    }
    val sessionDialog = window.session?.optString("dialog")
    LaunchedEffect(sessionDialog, sessionId, panel?.id, cursorSeq, before, choosing) {
        val currentPanel = panel ?: return@LaunchedEffect
        val dialog = sessionDialog ?: return@LaunchedEffect
        if (choosing) return@LaunchedEffect
        delay(100)
        withContext(Dispatchers.IO) {
            if (linkedView != null) {
                store.savedView(linkedView.getString("id"))?.let { view ->
                    if (ObdTelemetryActions.before(view) != before || view.optLong("selected_seq") != cursorSeq) {
                        ObdTelemetryActions.focusWindow(store, view, cursorSeq, before)
                    }
                }
            } else {
                val view = ObdTelemetryActions.metricsView(store, dialog, sessionId, currentPanel)
                ObdTelemetryActions.focusMetrics(store, view, currentPanel, cursorSeq, before)
            }
        }
    }
    fun saveSelection(ids: List<String>) {
        if (prefs.accountKey != account) return
        val normalized = ObdMetricsModel.selection(ids)
        if (active != null && normalized.isEmpty()) return
        selected = normalized
        choices.saveSelection(normalized)
        if (active != null) ObdMonitoringService.selectedMetrics.value = ObdPlan.metrics.filter { it.request in normalized }
    }
    fun saveLayouts(updated: List<ObdMetricLayout>) {
        if (prefs.accountKey != account) return
        choices.saveLayouts(updated)
        layouts = updated
    }
    fun updateLayout(id: String, update: (ObdMetricLayout) -> ObdMetricLayout) {
        saveLayouts(layouts.map { if (it.id == id) update(it) else it })
    }
    fun openEditor(mode: ObdMetricEditor, requests: List<String> = emptyList()) {
        draft = ArrayList(requests)
        draftName = ""
        search = ""
        availableOnly = false
        editor = mode
    }
    fun inspect(seq: Long) {
        cursorSeq = seq
        // Keep the inspected page stable while recording continues appending elsewhere.
        if(before == Long.MAX_VALUE) window.rows.lastOrNull()?.optLong("seq")?.let { before = it+1 }
    }
    fun hover(y: Float) {
        val request = dragged ?: return
        val current = dragOrder ?: return
        val target = grid.layoutInfo.visibleItemsInfo.firstOrNull { item -> item.key.toString().startsWith("metric:") && y >= item.offset.y && y <= item.offset.y + item.size.height }
            ?.key?.toString()?.removePrefix("metric:")?.substringBefore(':') ?: return
        if (target != request && target in current) dragOrder = ObdMetricsModel.move(current, request, current.indexOf(target))
    }
    LaunchedEffect(dragged, dragY) {
        if(dragged == null) return@LaunchedEffect
        while(isActive) {
            val layout = grid.layoutInfo
            val delta = when { dragY < layout.viewportStartOffset + 64 -> -16f; dragY > layout.viewportEndOffset - 64 -> 16f; else -> 0f }
            if(delta == 0f) break
            grid.scrollBy(delta); hover(dragY); delay(24)
        }
    }
    fun toggleRecording() {
        if(busy || stopping) return
        if(active != null) { stopping = true; ObdMonitoringService.stop(context); return }
        if (selected.isEmpty()) { openEditor(ObdMetricEditor.RECORDING, selected); return }
        busy = true; message = ""
        scope.launch {
            try {
                check(prefs.accountKey == account) { "Account changed. Reopen metrics." }
                val dialog = withContext(Dispatchers.IO) { LocalLibrary(context,prefs,account).use { library ->
                    prefs.selectedDialog?.let { library.index.session(it) }?.takeIf { !it.closed && !it.configuration }?.id
                } }
                val result = ObdTelemetryActions.execute(context,prefs,dialog ?: UUID.randomUUID().toString(),"obd.monitor",JSONObject().put("operation","start")
                    .put("session_id", "").put("requests",JSONArray(selected)).put("format","summary"), createRecordingDialog = dialog == null)
                val id = result.getJSONObject("view").getString("session_id")
                liveSession = id
                if(!history) { cursorSeq = 0; before = Long.MAX_VALUE }
            } catch(e: Exception) { currentCoroutineContext().ensureActive(); message = e.obdMessage("Could not start OBD recording. Check the adapter and try again.") }
            finally { busy = false }
        }
    }
    val recordingLabel = when { stopping -> "Stopping"; busy -> "Starting"; active == null -> "Stopped"
        window.activeState == "reconnecting" -> "Reconnecting"; window.activeState in setOf("starting", "connecting") -> "Connecting"; else -> "Recording" }
    val recordingAction = if(active == null) "Start OBD recording" else "Stop OBD recording"
    fun back() {
        when {
            choosing -> editor = null
            detailKey != null -> detailKey = null
            recordingPage -> recordingPage = false
            pageKey != null && initialPanel == null -> {
                pageKey = null
                if (retainedSession == null) history = false
            }
            else -> dismiss()
        }
    }
    val uiBase = LocalUiBasePath.current
    val uiSession = "$uiBase/sessions/${sessionId.ifBlank { "unassigned" }}"
    val title = when {
        editor == ObdMetricEditor.CREATE -> "New metrics layout"
        editor == ObdMetricEditor.RECORDING -> "Recording metrics"
        choosing -> "Choose metrics"
        recordingPage -> "Recording"
        else -> panelTitle
    }
    val uiPath = when {
        choosing -> "$uiBase/choose"
        recordingPage -> "$uiBase/recording"
        detailKey != null -> "$uiSession/panels/${panel?.id}/measurements/${detailKey!!.replace(':', '-')}"
        history -> "${uiSession}/panels/${panel?.id ?: "menu"}"
        layout != null -> "$uiBase/layouts/${layout.id}"
        focusedPage != null -> "$uiBase/${focusedPage.name.lowercase()}"
        else -> uiBase
    }
    UiLocation(uiPath, title, "OBD metrics for session ${sessionId.ifBlank { "none" }}; exact ECU traces, retained support and missing values stay separate.")
    if (retainedSession == null) {
        UiDynamicDirectory("$uiBase/sessions", "Earlier readings", "Saved OBD recording sessions; opening inspects history without acquisition.", sessions.map { saved ->
            val id = saved.getString("id")
            UiDynamicEntry(id, saved.optString("metrics_time", id), "Open retained metric history for recording $id.",
                JSONObject().put("session_id",id).put("state",saved.optString("state"))) { savedSession = id; history = true; detailKey = null; editor = null; recordingPage = false; cursorSeq = 0; before = Long.MAX_VALUE }
        })
    }
    UiDynamicDirectory("$uiBase/panels", UiCatalog.METRICS, "Open a built-in or custom metrics panel.",
        panels.map { definition ->
            UiDynamicEntry(definition.id, definition.title, "Open the metrics panel with the current reading source.",
                JSONObject().put("panel_id", definition.id)) {
                pageKey = definition.id
                detailKey = null
                editor = null
                recordingPage = false
            }
        })
    if (showingReadings) UiDynamicDirectory("$uiSession/panels/${panel?.id}/measurements", panelTitle,
        "ECU-specific readings in this Metrics panel.", traces.map { trace ->
            UiDynamicEntry(trace.key.replace(':','-'), trace.name,
                "Inspect ${trace.name}, PID ${trace.request} in session ${sessionId.ifBlank { "none" }}; opening performs no vehicle read.",
                JSONObject().put("session_id",sessionId).put("request",trace.request).put("ecu",trace.ecu.ifBlank { "unknown" })
                    .put("availability",ObdMetricsModel.availability(trace.request,
                        support.mapValues { (_,ecus) -> ecus.filterKeys { it == trace.ecu } },
                        window.rows.filter { it.optString("ecu") == trace.ecu }))) { detailKey = trace.key; editor = null; recordingPage = false }
        })
    UiDynamicDirectory("$uiSession/investigations", "Investigate a metric", "Open a private investigation for a missing or suspect reading in this Metrics window. Opens a preview only.",
        showing.map { trace ->
            UiDynamicEntry(trace.key.replace(':', '-'), "Investigate ${trace.name}",
                "Review saved evidence for ${trace.name} in the displayed window. No vehicle operation or upload.",
                JSONObject().put("session_id", sessionId).put("request", trace.request).put("ecu", trace.ecu)) {
                if (prefs.accountKey == account) investigate(trace)
            }
        })
    investigation?.let { evidence ->
        WorkspaceUpHandler { investigation = null }
        ObdReports(prefs, evidence.capture, evidence.target) { investigation = null }
        return
    }

    val layoutActions: (@Composable () -> Unit)? = if (layout != null && !choosing && detailKey == null) ({
        key(layout.id) {
            MetricLayoutMenu(
                rename = { draftName = layout.name; renaming = true },
                delete = { deleting = true },
            )
        }
    }) else null
    val insideMetrics = detailKey != null || choosing || recordingPage || pageKey != null || retainedSession != null
    BackHandler { back() }
    WorkspaceUpHandler(if (insideMetrics || fromConversation) ::back else null)
    PageBar(title, titleAction = layoutActions)
    if(recordingPage && !choosing) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                val progress = when {
                    recordingLabel == "Stopped" -> "Not recording"
                    else -> recordingLabel
                }
                SettingRowContent(
                    icon = R.drawable.ui_obd, title = recordingAction, value = progress,
                    modifier = Modifier
                        .uiHelp("Start or stop OBD recording.", "obd-recording", name = recordingAction)
                        .clickable(enabled = !busy && !stopping, role = Role.Button, onClick = ::toggleRecording)
                        .semantics { stateDescription = progress; liveRegion = LiveRegionMode.Polite },
                ) {
                    when(recordingLabel) {
                        "Stopped" -> Icon(painterResource(R.drawable.ui_recording_idle), contentDescription = null,
                            modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        "Recording" -> Icon(painterResource(R.drawable.ui_recording_active), contentDescription = null,
                            modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.error)
                        else -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }
                HorizontalDivider()
                SettingRow(R.drawable.ui_metrics_current, "Choose recording metrics", "",
                    { openEditor(ObdMetricEditor.RECORDING, selected) })
                HorizontalDivider()
                if(message.isNotBlank()) {
                    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp))
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        if (layout != null && renaming) {
            AlertDialog(
                onDismissRequest = { renaming = false },
                title = { Text("Rename layout") },
                text = {
                    OutlinedTextField(draftName, { draftName = it }, label = { Text("Layout name") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                },
                confirmButton = {
                    TextButton(onClick = {
                        updateLayout(layout.id) { it.copy(name = draftName.trim()) }
                        renaming = false
                    }, enabled = draftName.isNotBlank()) { Text("Save name") }
                },
                dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
            )
        }
        if (layout != null && deleting) {
            AlertDialog(
                onDismissRequest = { deleting = false },
                title = { Text("Delete layout?") },
                text = { Text(layout.name) },
                confirmButton = {
                    TextButton(onClick = {
                        saveLayouts(layouts.filterNot { it.id == layout.id })
                        deleting = false
                        pageKey = null
                    }, modifier = Modifier.uiHelp("Delete this metrics layout.", localConsent = true)) { Text("Delete layout") }
                },
                dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
            )
        }
        val sourceControls: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
        if (!choosing && layout != null && detailKey == null) {
            TextButton(onClick = { openEditor(ObdMetricEditor.LAYOUT, layout.requests) },
                modifier = Modifier.heightIn(min = 48.dp).uiNavigates()) { Text("Choose metrics") }
        }
        if(history && retainedSession == null && !choosing && showingReadings) {
            var sessionMenu by remember { mutableStateOf(false) }
            Box(Modifier.padding(horizontal = 12.dp)) {
                TextButton(onClick = { sessionMenu = true }, enabled = sessions.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(window.session?.let {
                        listOfNotNull(window.start?.let { start -> SavedReadingsModel.date(start) },
                            it.optJSONObject("vehicle")?.optString("name")?.takeIf(String::isNotBlank) ?: "Unassigned", sessionId.take(8)).joinToString(" · ")
                    } ?: "Choose a saved session")
                }
                DropdownMenu(sessionMenu,{sessionMenu = false}) { sessions.forEach { session ->
                    val id = session.getString("id")
                    DropdownMenuItem(text = { Text(listOfNotNull(session.opt("metrics_time") as? String,
                        session.optJSONObject("vehicle")?.optString("name")?.takeIf(String::isNotBlank) ?: "Unassigned",
                        id.take(8), session.getString("state")).joinToString(" · ")) },onClick = { savedSession = id; choices.saveSession(id); before = Long.MAX_VALUE; cursorSeq = 0; sessionMenu = false })
                } }
            }
        }
        val status = buildList {
            if(history) add("Viewing saved data")
            when(window.session?.optString("state")) {
                "interrupted" -> add("Recording interrupted")
                "decoder_unavailable" -> add("Decoder unavailable")
            }
            if(window.rows.any { it.optString("origin") == "simulator" }) add("Simulator data")
        }
        if(status.isNotEmpty()) {
            Text(status.joinToString(" · "),modifier = Modifier.padding(horizontal = 16.dp,vertical = 2.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelSmall,color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!choosing && record != null) {
            val source = listOfNotNull(record.carLabel, record.time?.let { SavedReadingsModel.date(it) })
            Text(source.joinToString(" · "), modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
        }
        if (!choosing && showingReadings && window.session != null && record == null) {
            val dates = listOfNotNull(window.start?.takeUnless { history }?.let { "Started ${SavedReadingsModel.date(it)}" },
                window.end?.let { "Ended ${SavedReadingsModel.date(it)}" })
            if (dates.isNotEmpty()) Text(dates.joinToString("\n"), modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
        }
        if((history || detailKey != null || cursor != null) && !choosing && showingReadings && timeline.isNotEmpty()) {
            MetricTimeCursor(timeline,cursorSeq,onSelect = ::inspect,earlier = window.rows.firstOrNull()?.optLong("seq")?.takeIf { it > 1 }?.let { first -> { before = first; cursorSeq = 0 } },latest = { before = Long.MAX_VALUE; cursorSeq = 0 })
        }
        }
        }
        if (choosing) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (editor == ObdMetricEditor.CREATE) {
                    OutlinedTextField(draftName, { draftName = it }, label = { Text("Layout name") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(search, { search = it }, label = { Text("Find a metric or PID") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        }
        val fontScale = LocalDensity.current.fontScale
        LazyVerticalGrid(columns = GridCells.Adaptive(if(fontScale > 1.3f) 440.dp else 320.dp), state = grid,
            modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp,vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!choosing && !showingReadings) {
                item(key = "built-in-panels", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        if (retainedSession == null && !history) {
                            SettingRow(R.drawable.ui_metrics_record, "Recording", "Start or stop collecting OBD metrics",
                                { recordingPage = true })
                            HorizontalDivider()
                        }
                        MetricNavigation(null, changePage = { pageKey = it.name })
                    }
                }
                items(layouts, key = { it.id }, span = { GridItemSpan(maxLineSpan) }) { custom ->
                    Column {
                        SettingRow(R.drawable.ui_metrics_graph, custom.name, "", { pageKey = custom.id })
                        HorizontalDivider()
                    }
                }
                item(key = "add-layout", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        SettingRow(R.drawable.ui_plus, "Add metrics layout", "", { openEditor(ObdMetricEditor.CREATE) })
                        HorizontalDivider()
                    }
                }
            }
            if (!choosing) item(key = "source", span = { GridItemSpan(maxLineSpan) }) { sourceControls() }
            if(message.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) { Text(message,color = MaterialTheme.colorScheme.error,style = MaterialTheme.typography.bodyMedium,modifier = Modifier.padding(vertical = 8.dp)) }
            if(window.held && showingReadings && !choosing) item(span = { GridItemSpan(maxLineSpan) }) { Text("Readings held for decoder review",color = MaterialTheme.colorScheme.error,style = MaterialTheme.typography.bodyMedium,modifier = Modifier.padding(vertical = 8.dp)) }
            if(choosing) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(availableOnly,{availableOnly = !availableOnly},label = { Text("Available") },modifier = Modifier.heightIn(min = 48.dp))
                        val available = ObdPlan.metrics.map { it.request }.filter { id -> support[id]?.values?.any { it == true } == true }
                        TextButton(onClick = { draft = ArrayList(draft + (available - draft.toSet())) },
                            enabled = available.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) { Text("Select available") }
                    }
                    if(editor == ObdMetricEditor.RECORDING && active != null && draft.isEmpty()) Text("Keep a metric selected while recording, or stop first.",style = MaterialTheme.typography.bodySmall)
                    }
                }
                val matches = ObdPlan.metrics.filter { (!availableOnly || support[it.request]?.values?.any { supported -> supported == true } == true) && (it.name + it.request).contains(search,true) }
                if(matches.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text("No matching metrics. Change the search or availability filter.",Modifier.padding(vertical = 16.dp)) }
                items(matches,key = { "choice:${it.request}" }) { metric ->
                    Column {
                    val checked = metric.request in draft
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp)
                        .uiHelp("Include ${metric.name}, PID ${metric.request}. Support is from the current session.",
                            identity = "metric-${metric.request}", name = "Select ${metric.name}")
                        .toggleable(checked, role = Role.Checkbox, onValueChange = {
                            draft = ArrayList(if (it) draft + metric.request else draft - metric.request)
                        }), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                            Checkbox(checked, onCheckedChange = null)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(metric.name, style = MaterialTheme.typography.bodyMedium)
                            val metadata = listOf(metric.request, ObdMetricsModel.unit(metric.request),
                                ObdMetricsModel.availability(metric.request, support, window.rows))
                            Text(metadata.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            } else if(showingReadings) {
                if(!window.loaded) item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (detailKey == null && (focusedPage != null || layout != null)) item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (focusedPage != null) FocusedMetricIntro(
                        focusedPage, traces, window.rows, cursor, window.held, support, onSelect = ::inspect,
                        warmupGraph = warmupGraph, setWarmupGraph = {
                            warmupGraph = it
                            choices.saveWarmupGraph(it)
                        },
                    )
                    if (retainedSession == null && !history && panelRequests.any { it !in selected }) TextButton(onClick = { saveSelection(selected + panelRequests) },modifier = Modifier.heightIn(min = 48.dp)) {
                        GarageAidIcon(R.drawable.ui_plus)
                        Spacer(Modifier.width(8.dp))
                        Text("Add to recording")
                    }
                    }
                }
                if (pairs.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("Operating conditions have not been matched.", style = MaterialTheme.typography.bodySmall)
                }
                if(showing.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(if (fromConversation && window.loaded && (linkedView == null || window.session == null))
                        "This conversation’s readings are unavailable." else "No metrics to display.", style = MaterialTheme.typography.bodyMedium,modifier = Modifier.padding(vertical = 12.dp))
                }
                items(showing,key = { "metric:${it.key}" }) { trace ->
                    val arrange = layout != null && detailKey == null
                    val index = order.indexOf(trace.request)
                    Column(Modifier.fillMaxWidth().background(if(dragged == trace.request) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)) {
                        val graph = panel?.showsGraph(trace.request, graphs) == true
                        MetricWidget(trace,window.rows,support,cursor,window.held,historical,graph,
                            setGraph = { showGraph ->
                                if (layout != null) updateLayout(layout.id) {
                                    it.copy(graphs = if (showGraph) it.graphs + trace.request else it.graphs - trace.request)
                                } else {
                                    graphs = if (showGraph) graphs + trace.request else graphs - trace.request
                                    choices.saveGraphs(graphs)
                                }
                            },
                            open = { detailKey = trace.key },onSelect = ::inspect,
                            comparison = pairs[trace.key],
                            arrangement = if(!arrange) null else { {
                                val layoutId = checkNotNull(layout).id
                                val currentRequests by rememberUpdatedState(panelRequests)
                                MetricArrangeHandle(trace.name,index,order.size,move = { position ->
                                    updateLayout(layoutId) { it.copy(requests = ObdMetricsModel.move(it.requests, trace.request, position)) }
                                },modifier = Modifier.pointerInput(layoutId, trace.key) {
                                    detectDragGesturesAfterLongPress(onDragStart = { point ->
                                        dragOrder = currentRequests
                                        dragged = trace.request
                                        dragY = (grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "metric:${trace.key}" }?.offset?.y ?: 0) + point.y
                                    },onDrag = { change, amount -> change.consume(); dragY += amount.y; hover(dragY) },
                                        onDragEnd = {
                                            dragOrder?.let { newOrder -> updateLayout(layoutId) { it.copy(requests = newOrder) } }
                                            dragOrder = null
                                            dragged = null
                                        },
                                        onDragCancel = { dragOrder = null; dragged = null })
                                })
                            } })
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
                if(detailKey != null) {
                    val trace = showing.firstOrNull()
                    if(trace != null) {
                        item(span = { GridItemSpan(maxLineSpan) }) { Text("PID ${trace.request}",style = MaterialTheme.typography.bodyMedium,modifier = Modifier.padding(vertical = 8.dp)) }
                        if (snapshot == null) item(span = { GridItemSpan(maxLineSpan) }) {
                            TextButton(onClick = { investigate(trace) }, modifier = Modifier.uiNavigates().heightIn(min = 48.dp)) {
                                Text("Investigate this metric")
                            }
                        }
                        val observations = ObdMetricsModel.observations(window.rows,trace)
                        items(observations.asReversed(),key = { "sample:${it.getLong("seq")}" },span = { GridItemSpan(maxLineSpan) }) { row ->
                            MetricObservation(trace, row, cursor, window.held, ::inspect)
                        }
                    }
                }
            }
        }
        if(choosing) {
            HorizontalDivider(Modifier.padding(horizontal = 12.dp))
            val canSave = when (editor) {
                ObdMetricEditor.CREATE -> draftName.isNotBlank() && draft.isNotEmpty()
                ObdMetricEditor.LAYOUT -> layout != null && draft.isNotEmpty()
                ObdMetricEditor.RECORDING -> active == null || draft.isNotEmpty()
                null -> false
            }
            TextButton(onClick = {
                when (editor) {
                    ObdMetricEditor.CREATE -> {
                        val created = ObdMetricLayout(UUID.randomUUID().toString(), draftName.trim(), draft.toList())
                        saveLayouts(layouts + created)
                        pageKey = created.id
                    }
                    ObdMetricEditor.LAYOUT -> layout?.let { custom ->
                        updateLayout(custom.id) { it.copy(requests = draft.toList(), graphs = it.graphs.intersect(draft.toSet())) }
                    }
                    ObdMetricEditor.RECORDING -> saveSelection(draft)
                    null -> Unit
                }
                editor = null
            }, enabled = canSave, modifier = Modifier.align(Alignment.End).padding(horizontal = 12.dp).heightIn(min = 48.dp)) {
                Text(if (editor == ObdMetricEditor.CREATE) "Save layout" else "Apply")
            }
        }
    }
}

@Composable internal fun MetricNavigation(page: ObdMetricPage?, changePage: (ObdMetricPage) -> Unit) {
    ObdMetricPage.entries.forEach { option ->
        val detail = when (option) {
            ObdMetricPage.WARMUP -> "Temperatures, engine speed and run time"
            ObdMetricPage.FUEL -> "Fuel trim, airflow, pressure and load"
            ObdMetricPage.ELECTRICAL -> "Control module voltage and engine speed"
        }
        SettingRow(R.drawable.ui_metrics_graph, option.label, detail, { changePage(option) },
            modifier = Modifier.semantics { selected = page == option })
        HorizontalDivider()
    }
}

@Composable private fun MetricLayoutMenu(rename: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        GarageAidIconButton(R.drawable.ui_more, "Layout options", { menu = true })
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; rename() })
            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; delete() })
        }
    }
}

@Composable private fun MetricArrangeHandle(name: String, index: Int, count: Int, move: (Int) -> Unit, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true },modifier = modifier.size(48.dp).semantics {
            contentDescription = "Arrange $name. Hold and drag, or tap for move actions"
            customActions = buildList {
                if(index > 0) add(CustomAccessibilityAction("Move up") { move(index-1); true })
                if(index < count-1) add(CustomAccessibilityAction("Move down") { move(index+1); true })
            }
        }) { GarageAidIcon(R.drawable.ui_metrics_drag) }
        DropdownMenu(menu,{menu = false}) {
            DropdownMenuItem(text = { Text("Move up") },enabled = index > 0,onClick = { move(index-1); menu = false })
            DropdownMenuItem(text = { Text("Move down") },enabled = index < count-1,onClick = { move(index+1); menu = false })
        }
    }
}

@Composable private fun MetricTimeCursor(rows: List<JSONObject>, selected: Long, onSelect: (Long) -> Unit, earlier: (() -> Unit)?, latest: () -> Unit) {
    val index = rows.indexOfFirst { it.optLong("seq") == selected }.takeIf { it >= 0 } ?: rows.lastIndex
    val largeText = LocalDensity.current.fontScale > 1.3f
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if(largeText) Text("At ${metricTime(rows[index])}",style = MaterialTheme.typography.labelMedium)
        Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if(!largeText) Text("At ${metricTime(rows[index])}",Modifier.weight(1f),style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { earlier?.invoke() },enabled = earlier != null, modifier = Modifier.heightIn(min = 48.dp)) { Text("Earlier") }
            TextButton(onClick = latest, modifier = Modifier.heightIn(min = 48.dp)) { Text("Latest") }
        }
        if(rows.size > 1) Slider(value = index.toFloat(),onValueChange = { onSelect(rows[it.toInt().coerceIn(0,rows.lastIndex)].getLong("seq")) },valueRange = 0f..rows.lastIndex.toFloat(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Shared metric time cursor"; stateDescription = metricTime(rows[index]) })
    }
}

/** Reserve text for every known state at this width and font scale, independently of live data. */
@Composable private fun MetricTextSlot(text: String, reference: List<String>, modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.labelSmall) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = constraints.maxWidth
        val height = remember(measurer, width, style, reference) {
            reference.maxOf { measurer.measure(it, style = style, constraints = Constraints(maxWidth = width)).size.height }
        }
        val slot = Modifier.fillMaxWidth().height(with(density) { height.toDp() })
        if(text.isEmpty()) Spacer(slot)
        else Text(text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = slot, overflow = TextOverflow.Ellipsis)
    }
}

@Composable internal fun MetricWidget(trace: ObdMetricTrace, rows: List<JSONObject>, support: Map<String, Map<String, Boolean?>>, cursor: JSONObject?, held: Boolean,
    historical: Boolean, graph: Boolean, setGraph: ((Boolean) -> Unit)? = null, open: (() -> Unit)? = null,
    onSelect: (Long) -> Unit, arrangement: (@Composable () -> Unit)? = null,
    compact: Boolean = false, comparison: Pair<JSONObject, JSONObject>? = null,
) {
    val value = ObdMetricsModel.current(trace,rows,cursor,held,support)
    val readingValue = value.value?.let { ObdMetricsModel.formatted(trace.request, it) } ?: "—"
    val unit = ObdMetricsModel.unit(trace.request, value.row)

    Column(Modifier.fillMaxWidth().padding(vertical = if (compact) 8.dp else 4.dp).metricWidgetSemantics(trace)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (compact) {
                Text(trace.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Text(readingValue, style = MaterialTheme.typography.titleMedium)
            } else {
                arrangement?.invoke()
                TextButton(onClick = checkNotNull(open), modifier = Modifier.weight(1f).heightIn(min = 48.dp).inspectMetricSemantics(trace), contentPadding = PaddingValues(4.dp)) {
                    Text(trace.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            MetricGraphHelp(trace.name, listOf(trace.sourceLabel()) + when (trace.request) {
                "0106", "0107", "0108", "0109" -> fuelTrimHelp
                "0142" -> voltageGraphHelp
                else -> emptyList()
            })
            MetricUnit(unit)
            if (setGraph != null) MetricDisplayToggle(graph, setGraph, Modifier.metricDisplaySemantics(trace, graph))
        }
        if(graph) {
            // Held data must keep the graph footprint without presenting untrusted samples.
            if (!compact || (!held && ObdMetricsModel.observations(rows, trace).any { ObdMetricsModel.number(it) != null })) {
                MetricPlot(listOf(trace), rows, cursor, onSelect, held = held, unit = unit, compact = compact)
            }
        } else if (!compact) {
            Text(readingValue,
                modifier = Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.headlineMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        comparison?.let { (earlier, current) ->
            val prior = ObdMetricsModel.number(earlier)?.let { ObdMetricsModel.formatted(trace.request, it) }
            val observed = ObdMetricsModel.number(current)?.let { ObdMetricsModel.formatted(trace.request, it) }
            if (prior != null && observed != null) Text("Earlier $prior → $observed ${ObdMetricsModel.unit(trace.request, current)}",
                modifier = Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall)
        }
        if (!compact) {
            val age = value.row?.let(ObdMetricsModel::time)?.let { ((System.currentTimeMillis()-it)/1000).coerceAtLeast(0) }
            val sampleStatus = if(value.value == null) value.label.takeUnless { held }.orEmpty() else {
                val time = if(historical || graph) "Sample ${metricTime(value.row)}" else "${metricTime(value.row)}${if(age != null && age > 10) " · ${age}s old" else ""}"
                if(graph) "$readingValue · $time" else time
            }
            MetricTextSlot(sampleStatus, listOf("Not supported", "Support unknown",
                "No sample after connection loss", "Source returned no value", "No valid reply", "23:59:59 · 999999999s old",
                "−999,999.99 · Sample 23:59:59"), Modifier.padding(horizontal = 4.dp))
            val reading = value.row?.optJSONObject("reading")
            val notes = if(held) "" else buildList {
                if(reading?.optBoolean("source_review_required") == true) add("Source policies differ; bundled definition used.")
                reading?.optString("status")?.takeIf { value.value != null && it != "decoded" }?.let { add(it.replace('_',' ')) }
            }.joinToString("\n")
            MetricTextSlot(notes, listOf("Source policies differ; bundled definition used.\noutside source encoding range"), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable private fun MetricObservation(
    trace: ObdMetricTrace, row: JSONObject, cursor: JSONObject?, held: Boolean, onSelect: (Long) -> Unit,
) {
    val sequence = row.getLong("seq")
    val sample = if (held) "Held for review" else ObdMetricsModel.number(row)?.let {
        "${ObdMetricsModel.formatted(trace.request, it)} ${ObdMetricsModel.unit(trace.request, row)}"
    } ?: "—"
    TextButton(onClick = { onSelect(sequence) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
            selected = cursor?.optLong("seq") == sequence
        }, contentPadding = PaddingValues(horizontal = 4.dp)) {
        Text("${metricTime(row, date = true)} · $sample",
            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun MetricDisplayToggle(graph: Boolean, setGraph: (Boolean) -> Unit, modifier: Modifier) {
    IconToggleButton(graph, setGraph, modifier = modifier.size(48.dp), colors = IconButtonDefaults.iconToggleButtonColors(
        checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    )) {
        GarageAidIcon(if (graph) R.drawable.ui_metrics_graph else R.drawable.ui_metrics_current)
    }
}

@Composable private fun MetricUnit(unit: String) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text(unit, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp).semantics {
            contentDescription = "Unit: $unit"
        }, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

private val fuelTrimHelp = listOf(
    "Fuel trim shows how much fuel the ECU adds or removes from its baseline. Positive values add fuel, negative values remove fuel, and 0% means no adjustment.",
    "Read fuel trim alongside airflow, manifold pressure and engine load. A dash means the reading is unavailable or held for decoder review.",
)

private val voltageGraphHelp = listOf(
    "The ECU reports its own voltage. To check battery-terminal voltage, measure at the battery. The graph cannot establish battery health or current.",
)

@Composable private fun MetricGraphHelp(title: String, details: List<String>) {
    ObdGraphHelp(title, details + listOf(ObdTimeGraphHelp, "Tap the graph to select the nearest recorded time. The vertical marker shows the selected time."))
}

@Composable private fun MetricPlot(traces: List<ObdMetricTrace>, rows: List<JSONObject>, cursor: JSONObject?, onSelect: (Long) -> Unit,
    held: Boolean = false, heading: String? = null,
    unit: String = ObdMetricsModel.unit(traces.first().request, ObdMetricsModel.observations(rows, traces.first()).lastOrNull()),
    graphLabel: String? = heading,
    compact: Boolean = false,
) {
    val firstTrace = traces.first()
    val series = remember(traces,rows,held,unit) { traces.map { trace -> if(held) emptyList() else ObdMetricsModel.observations(rows,trace).filter {
        ObdMetricsModel.number(it) != null && ObdMetricsModel.time(it) != null && ObdMetricsModel.unit(trace.request,it) == unit
    } } }
    val points = series.flatten()
    val times = points.map { checkNotNull(ObdMetricsModel.time(it)) }
    val values = points.map { ObdMetricsModel.number(it)!! }
    val first = times.minOrNull() ?: 0L
    val last = times.maxOrNull() ?: first
    val low = values.minOrNull() ?: 0.0; val high = values.maxOrNull() ?: low; val span = (high-low).coerceAtLeast(1.0)
    val colors = listOf(MaterialTheme.colorScheme.primary,MaterialTheme.colorScheme.onSurfaceVariant)
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val cursorColor = MaterialTheme.colorScheme.onSurfaceVariant
    val range = when {
        points.isEmpty() -> ""
        low == high -> ObdMetricsModel.formatted(firstTrace.request, low)
        else -> "${ObdMetricsModel.formatted(firstTrace.request, low)}–${ObdMetricsModel.formatted(firstTrace.request, high)}"
    }
    if(heading != null) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(heading, Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            MetricGraphHelp(heading, listOf(firstTrace.sourceLabel()) +
                if (firstTrace.request == "0142") voltageGraphHelp else emptyList())
            MetricUnit(unit)
        }
    }
    MetricTextSlot(range, listOf("−999,999.99–999,999.99"), Modifier.padding(horizontal = 4.dp))
    val sequences = points.map { it.getLong("seq") }
    val earliest = sequences.getOrNull(times.indexOf(first))
    val latest = sequences.getOrNull(times.indexOf(last))
    val selectSample by rememberUpdatedState(onSelect)
    Canvas(Modifier.fillMaxWidth().height(if (compact) 76.dp else 136.dp).metricPlotSemantics(traces, graphLabel, held, earliest, latest, onSelect)
        .pointerInput(sequences, times) {
            detectTapGestures { tap ->
                val index = ObdPresentation.nearestTimestampIndex(times, first, last, tap.x, size.width.toFloat(), 5.dp.toPx())
                if (index != null) selectSample(sequences[index])
            }
        }) {
        val inset = 5.dp.toPx()
        fun point(row: JSONObject) = Offset(inset+((ObdMetricsModel.time(row)!!-first).toDouble()/(last-first).coerceAtLeast(1)*(size.width-2*inset)).toFloat(),
            size.height-inset-((ObdMetricsModel.number(row)!!-low)/span*(size.height-2*inset)).toFloat())
        for(f in listOf(0f,.5f,1f)) drawLine(gridColor,Offset(inset,inset+(size.height-2*inset)*f),Offset(size.width-inset,inset+(size.height-2*inset)*f),1.dp.toPx())
        series.forEachIndexed { index, samples ->
            val line = if (graphLabel == "Temperatures" && traces[index].request == "010F") 1 else index
            val color = colors[line % colors.size]
            samples.forEach { drawCircle(color,2.dp.toPx(),point(it)) }
            samples.zipWithNext().forEach { (a,b) -> if(ObdMetricsModel.connected(a,b,rows)) drawLine(color,point(a),point(b),2.dp.toPx(),pathEffect = if(line == 0) null else PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(),5.dp.toPx()))) }
        }
        cursor?.let(ObdMetricsModel::time)?.takeIf { points.isNotEmpty() && it in first..last }?.let { t ->
            val x = inset+((t-first).toDouble()/(last-first).coerceAtLeast(1)*(size.width-2*inset)).toFloat()
            drawLine(cursorColor,Offset(x,inset),Offset(x,size.height-inset),1.dp.toPx(),pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(),4.dp.toPx())))
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp),horizontalArrangement = Arrangement.SpaceBetween) {
        val timeStyle = MaterialTheme.typography.labelSmall
        // Leave room for the timestamps as readings arrive, without showing empty axis labels.
        if(points.isEmpty()) MetricTextSlot("", listOf("23:59:59"), style = timeStyle)
        else {
            Text(metricTime(points.minBy { ObdMetricsModel.time(it)!! }), style = timeStyle, maxLines = 1)
            if(first != last) Text(metricTime(points.maxBy { ObdMetricsModel.time(it)!! }), style = timeStyle, maxLines = 1)
        }
    }
}

@Composable private fun TemperatureComparison(
    traces: List<ObdMetricTrace>, rows: List<JSONObject>, cursor: JSONObject?, held: Boolean,
    support: Map<String, Map<String, Boolean?>>, graph: Boolean, setGraph: ((Boolean) -> Unit)?, onSelect: (Long) -> Unit,
    compact: Boolean,
) {
    val unit = "°C"
    val temperatures = traces.filter { it.request in setOf("0105", "010F") }.groupBy { it.ecu }
    if (compact && (held || temperatures.isEmpty())) return
    Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Temperatures", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        val legend = temperatures.values.flatten().distinctBy { it.request }.map {
            "${it.name} uses the ${if (it.request == "0105") "solid" else "dashed"} line."
        }
        val sources = temperatures.values.map { it.first().sourceLabel() }
        val sourceDetails = if (sources.size > 1) sources.mapIndexed { index, source ->
            val group = if (graph) "Graph" else "Reading group"
            "$group ${index + 1} · $source"
        } else sources
        MetricGraphHelp("Temperatures", sourceDetails + legend + listOf(
            "Each graph compares temperatures from the same ECU on the same scale.",
            "Temperature trends alone cannot confirm that the thermostat, fan or cooling system is working.",
        ))
        MetricUnit(unit)
        if (setGraph != null) MetricDisplayToggle(graph, setGraph, Modifier.semantics {
            contentDescription = "Display mode for Temperatures"
            stateDescription = if (graph) "Graph" else "Current value"
        })
    }
    temperatures.values.forEach { group ->
        if (graph) {
            MetricPlot(group, rows, cursor, onSelect, held = held, unit = unit, graphLabel = "Temperatures", compact = compact)
        } else {
            group.forEach { trace ->
                val value = ObdMetricsModel.current(trace, rows, cursor, held, support)
                val reading = value.value?.let { number ->
                    val measuredUnit = ObdMetricsModel.unit(trace.request, value.row)
                    ObdMetricsModel.formatted(trace.request, number) + if (measuredUnit == unit) "" else " $measuredUnit"
                } ?: "—"
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(trace.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(reading, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable internal fun FocusedMetricIntro(
    page: ObdMetricPage, traces: List<ObdMetricTrace>, rows: List<JSONObject>, cursor: JSONObject?, held: Boolean,
    support: Map<String, Map<String, Boolean?>>, onSelect: (Long) -> Unit,
    warmupGraph: Boolean, setWarmupGraph: ((Boolean) -> Unit)? = null, compact: Boolean = false,
) {
    when(page) {
        ObdMetricPage.WARMUP -> TemperatureComparison(traces, rows, cursor, held, support, warmupGraph, setWarmupGraph, onSelect, compact)
        ObdMetricPage.FUEL -> Unit
        ObdMetricPage.ELECTRICAL -> {
            if (!compact || !held) traces.filter { it.request == "0142" }.forEach { trace ->
                MetricPlot(listOf(trace), rows, cursor, onSelect, held, heading = trace.name, compact = compact)
            }
        }
    }
}
