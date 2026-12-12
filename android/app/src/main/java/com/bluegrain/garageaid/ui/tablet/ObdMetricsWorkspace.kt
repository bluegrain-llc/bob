package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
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
import kotlin.math.abs

private data class MetricWindow(
    val loaded: Boolean = false, val session: JSONObject? = null, val rows: List<JSONObject> = emptyList(),
    val support: Map<String, Map<String, Boolean?>> = emptyMap(), val held: Boolean = false,
    val activeState: String = "", val viewId: String? = null, val supportEvidence: List<JSONObject> = emptyList(),
    val start: Long? = null, val end: Long? = null,
)
private fun metricTime(row: JSONObject?, date: Boolean = false): String = row?.let(ObdMetricsModel::time)?.let {
    DateTimeFormatter.ofPattern(if(date) "MMM d · HH:mm:ss" else "HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it))
} ?: "No timestamp"

/** Real local telemetry only. Presentation and navigation never authorize acquisition. */
@Composable internal fun ObdMetricsWorkspace(prefs: GarageAidPreferences, initialSession: String? = null,
    dismiss: () -> Unit) {
    val context = LocalContext.current
    val account = prefs.accountKey
    val store = remember(account) { ObdTelemetry(context, account) }
    val choices = remember(account) { ObdMetricPreferences(context, account) }
    DisposableEffect(store) { onDispose { store.close() } }
    val scope = rememberCoroutineScope()
    val active by ObdMonitoringService.active.collectAsState()
    var selected by remember(account) { mutableStateOf(choices.selection()) }
    var graphs by remember(account) { mutableStateOf(choices.graphs()) }
    var page by rememberSaveable(account) { mutableStateOf(if(initialSession == null) null else ObdMetricPage.SELECTED) }
    var history by rememberSaveable(account) { mutableStateOf(initialSession != null && initialSession != active) }
    var liveSession by rememberSaveable(account) { mutableStateOf(initialSession ?: choices.lastSession()) }
    var savedSession by rememberSaveable(account) { mutableStateOf(initialSession ?: choices.lastSession()) }
    val sessionId = if(history) savedSession else active ?: liveSession
    var before by rememberSaveable(account, sessionId) { mutableLongStateOf(Long.MAX_VALUE) }
    var cursorSeq by rememberSaveable(account, sessionId) { mutableLongStateOf(0L) }
    var sessions by remember(account) { mutableStateOf(emptyList<JSONObject>()) }
    var window by remember(account, sessionId) { mutableStateOf(MetricWindow()) }
    val support = remember(window.support,window.supportEvidence,cursorSeq) {
        if(cursorSeq > 0) ObdMetricsModel.support(window.supportEvidence.filter { it.optLong("seq") <= cursorSeq }) else window.support
    }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var recordingPage by rememberSaveable(account) { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var draft by remember { mutableStateOf(selected) }
    var search by rememberSaveable { mutableStateOf("") }
    var availableOnly by rememberSaveable { mutableStateOf(false) }
    var detailKey by rememberSaveable { mutableStateOf<String?>(null) }
    var investigation by remember(account) { mutableStateOf<ObdInvestigationEvidence?>(null) }
    val grid = rememberLazyGridState()
    LaunchedEffect(choosing,page,detailKey,sessionId,history) { grid.scrollToItem(0) }
    var dragged by remember { mutableStateOf<String?>(null) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var originalOrder by remember { mutableStateOf(selected) }
    val focusedPage = page?.takeUnless { it == ObdMetricPage.SELECTED }
    val requested = if(detailKey != null) listOf(detailKey!!.substringBefore(':')) else if(page == ObdMetricPage.SELECTED) selected else page?.requests.orEmpty()
    val traces = remember(requested, window.rows, support) { ObdMetricsModel.traces(requested, window.rows, support) }
    val timeline = remember(window.rows) { window.rows.filter { it.optString("request") in ObdPlan.metrics.map(ObdMetric::request) && ObdMetricsModel.time(it) != null } }
    val cursor = timeline.lastOrNull { it.optLong("seq") == cursorSeq } ?: if(history) timeline.lastOrNull() else null
    val historical = history || cursor != null || before != Long.MAX_VALUE
    val showing = if(detailKey == null) traces else traces.filter { it.key == detailKey }
    val multiEcuRequests = remember(showing) {
        showing.groupingBy(ObdMetricTrace::request).eachCount().filterValues { it > 1 }.keys
    }
    fun investigate(trace: ObdMetricTrace) {
        investigation = obdMetricInvestigation(prefs.deviceId, sessionId, window.session, trace.request,
            trace.ecu, cursor, window.rows, window.supportEvidence)
    }

    LaunchedEffect(account, sessionId, before, active) {
        while(isActive) {
            try {
                val result = withContext(Dispatchers.IO) {
                    check(prefs.accountKey == account) { "Account changed. Reopen metrics." }
                    val all = store.sessions(all = true).let { a -> (0 until a.length()).map(a::getJSONObject) }
                    val session = all.firstOrNull { it.getString("id") == sessionId } ?: active?.takeIf { it == sessionId }?.let(store::session)
                    val rows = session?.let { store.page(sessionId, before).let { a -> (0 until a.length()).map(a::getJSONObject) } }.orEmpty()
                    val view = session?.let {
                        ObdTelemetryActions.metricsView(store, it.getString("dialog"), sessionId, selected)
                    }
                    val labeled = all.map { saved -> saved.put("metrics_time",
                        SavedReadingsModel.recordingStart(saved) { store.firstSample(saved.getString("id")) }?.let { SavedReadingsModel.date(it) }) }
                    val start = session?.let { SavedReadingsModel.recordingStart(it) { store.firstSample(sessionId) } }
                    val end = session?.takeUnless { sessionId == active }?.let {
                        SavedReadingsModel.recordingEnd(it) { store.samples(sessionId, limit = 1).optJSONObject(0) }
                    }
                    val supportRows = session?.let { store.supportSamples(sessionId,rows.lastOrNull()?.optLong("seq") ?: Long.MAX_VALUE) }.orEmpty()
                    labeled to MetricWindow(true,session,rows,ObdMetricsModel.support(supportRows),
                        rows.isNotEmpty() && ObdPresentation.hasMismatch(store.checks(sessionId,rows.first().getLong("seq"),rows.last().getLong("seq"))),
                        active?.let(store::session)?.optString("state").orEmpty(), view?.getString("id"),supportRows,start,end)
                }
                sessions = result.first
                window = result.second
                if (!history && liveSession != choices.lastSession() && sessions.any { it.getString("id") == liveSession }) choices.saveSession(liveSession)
                if(sessionId != active && sessions.none { it.getString("id") == sessionId }) {
                    val id = sessions.firstOrNull()?.getString("id").orEmpty()
                    if(history) savedSession = id else liveSession = id
                }
                if(active == null) stopping = false
            } catch(e: Exception) { currentCoroutineContext().ensureActive(); message = e.obdMessage("Saved metrics could not be opened. Reopen this screen to try again.") }
            delay(1000)
        }
    }
    LaunchedEffect(window.viewId, page, requested, cursorSeq, before) {
        if(page == null && detailKey == null) return@LaunchedEffect
        delay(100)
        val viewId = window.viewId ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            ObdTelemetryActions.focusMetrics(store, viewId, requested, page?.label ?: "Selected metrics", cursorSeq, before)
        }
    }
    fun saveSelection(ids: List<String>, updateRecording: Boolean) {
        val normalized = ObdMetricsModel.selection(ids)
        selected = normalized; choices.saveSelection(normalized)
        if(updateRecording && active != null && normalized.isNotEmpty()) {
            check(prefs.accountKey == account)
            ObdMonitoringService.selectedMetrics.value = ObdPlan.metrics.filter { it.request in normalized }
        }
    }
    fun inspect(seq: Long) {
        cursorSeq = seq
        // Keep the inspected page stable while recording continues appending elsewhere.
        if(before == Long.MAX_VALUE) window.rows.lastOrNull()?.optLong("seq")?.let { before = it+1 }
    }
    fun move(request: String, target: Int) { saveSelection(ObdMetricsModel.move(selected,request,target), false) }
    fun hover(y: Float) {
        val request = dragged ?: return
        val target = grid.layoutInfo.visibleItemsInfo.firstOrNull { item -> item.key.toString().startsWith("metric:") && y >= item.offset.y && y <= item.offset.y + item.size.height }
            ?.key?.toString()?.removePrefix("metric:")?.substringBefore(':') ?: return
        if(target != request && target in selected) selected = ObdMetricsModel.move(selected,request,selected.indexOf(target))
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
        if(selected.isEmpty()) { choosing = true; draft = selected; return }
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
    fun back() { when { detailKey != null -> detailKey = null; choosing -> choosing = false; recordingPage -> recordingPage = false; page != null && initialSession == null -> page = null; else -> dismiss() } }
    val uiBase = UiFilesystem.basePath()
    val uiSession = "$uiBase/sessions/${sessionId.ifBlank { "unassigned" }}"
    val title = when {
        choosing -> "Choose metrics"
        recordingPage -> "Recording"
        else -> page?.label ?: UiCatalog.METRICS
    }
    val uiPath = when {
        choosing -> "$uiBase/choose"
        recordingPage -> "$uiBase/recording"
        detailKey != null -> "$uiSession/signals/${detailKey!!.replace(':', '-')}"
        history -> uiSession
        page != null -> "$uiBase/${page?.name?.lowercase()}"
        else -> uiBase
    }
    UiLocation(uiPath, title, "OBD metrics for session ${sessionId.ifBlank { "none" }}; exact ECU traces, retained support and missing values stay separate.")
    UiDynamicDirectory("$uiBase/sessions", "Earlier readings", "Saved OBD recording sessions; opening inspects history without acquisition.", sessions.map { saved ->
        val id = saved.getString("id")
        UiDynamicEntry(id, saved.optString("metrics_time", id), "Open retained metric history for recording $id.",
            JSONObject().put("session_id",id).put("state",saved.optString("state"))) { savedSession = id; history = true; page = ObdMetricPage.SELECTED; detailKey = null; choosing = false; recordingPage = false; cursorSeq = 0; before = Long.MAX_VALUE }
    })
    UiDynamicDirectory("$uiSession/signals", "Signals", "Metric definitions and ECU-specific traces in the selected session. Support unknown is not supported or a zero reading.",
        ObdMetricsModel.traces(ObdPlan.metrics.map { it.request }, window.rows, support).map { trace ->
            UiDynamicEntry(trace.key.replace(':','-'), trace.name + if(trace.ecu.isEmpty()) "" else " · ECU ${trace.ecu}",
                "Inspect ${trace.name}, PID ${trace.request}, ECU ${trace.ecu.ifBlank { "unknown" }} in session ${sessionId.ifBlank { "none" }}; opening performs no vehicle read.",
                JSONObject().put("session_id",sessionId).put("request",trace.request).put("ecu",trace.ecu.ifBlank { "unknown" })
                    .put("availability",ObdMetricsModel.availability(trace.request,
                        support.mapValues { (_,ecus) -> ecus.filterKeys { it == trace.ecu } },
                        window.rows.filter { it.optString("ecu") == trace.ecu }))) { page = page ?: ObdMetricPage.SELECTED; detailKey = trace.key; choosing = false; recordingPage = false }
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

    val insideMetrics = detailKey != null || choosing || recordingPage || (page != null && initialSession == null)
    RecoveryPage(dismiss = ::back, maxWidth = 1200.dp, onUp = if (insideMetrics) ::back else null) {
        if(recordingPage && !choosing) {
            Column(Modifier.fillMaxSize()) {
                PageBar("Recording", onBack = ::back)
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
                    if(message.isNotBlank()) {
                        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = 8.dp))
                    }
                }
            }
            return@RecoveryPage
        }
        Column(Modifier.fillMaxSize()) {
            PageBar(title, onBack = ::back)
            val sourceControls: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth()) {
            if(!choosing && page == null && detailKey == null) {
                SettingRow(R.drawable.ui_metrics_record, "Recording", "Start or stop collecting OBD metrics", { recordingPage = true })
                HorizontalDivider()
                MetricNavigation(null,
                    changePage = { page = it; detailKey = null },
                    choose = null)
            } else if(!choosing && page == ObdMetricPage.SELECTED && detailKey == null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    GarageAidIconButton(R.drawable.ui_plus, "Choose metrics", { draft = selected; choosing = true })
                }
            }
            if(history && !choosing && page != null) {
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
            if (!choosing && page != null && window.session != null) {
                val dates = listOfNotNull(window.start?.takeUnless { history }?.let { "Started ${SavedReadingsModel.date(it)}" },
                    window.end?.let { "Ended ${SavedReadingsModel.date(it)}" })
                if (dates.isNotEmpty()) Text(dates.joinToString("\n"), modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
            }
            if((history || detailKey != null || cursor != null) && !choosing && page != null && timeline.isNotEmpty()) {
                MetricTimeCursor(timeline,cursorSeq,onSelect = ::inspect,earlier = window.rows.firstOrNull()?.optLong("seq")?.takeIf { it > 1 }?.let { first -> { before = first; cursorSeq = 0 } },latest = { before = Long.MAX_VALUE; cursorSeq = 0 })
            }
            }
            }
            val fontScale = LocalDensity.current.fontScale
            LazyVerticalGrid(columns = GridCells.Adaptive(if(fontScale > 1.3f) 440.dp else 320.dp), state = grid,
                modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp,vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                item(key = "source",span = { GridItemSpan(maxLineSpan) }) { sourceControls() }
                if(message.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) { Text(message,color = MaterialTheme.colorScheme.error,style = MaterialTheme.typography.bodyMedium,modifier = Modifier.padding(vertical = 8.dp)) }
                if(window.held && page != null && !choosing) item(span = { GridItemSpan(maxLineSpan) }) { Text("Readings held for decoder review",color = MaterialTheme.colorScheme.error,style = MaterialTheme.typography.bodyMedium,modifier = Modifier.padding(vertical = 8.dp)) }
                if(choosing) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(search,{search = it},label = { Text("Find a metric or PID") },singleLine = true,modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(availableOnly,{availableOnly = !availableOnly},label = { Text("Available") },modifier = Modifier.heightIn(min = 48.dp))
                            TextButton(onClick = { draft = selected.filter { id -> support[id]?.values?.any { it == true } == true } + ObdPlan.metrics.map { it.request }.filter { id -> id !in selected && support[id]?.values?.any { it == true } == true } }, enabled = support.values.any { responders -> responders.values.any { it == true } }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Select available") }
                        }
                        if(active != null && draft.isEmpty()) Text("Keep a metric selected while recording, or stop first.",style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    val matches = ObdPlan.metrics.filter { (!availableOnly || support[it.request]?.values?.any { supported -> supported == true } == true) && (it.name + it.request).contains(search,true) }
                    if(matches.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text("No matching metrics. Change the search or availability filter.",Modifier.padding(vertical = 16.dp)) }
                    items(matches,key = { "choice:${it.request}" }) { metric ->
                        Column {
                        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp),verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(metric.request in draft,{checked -> draft = if(checked) draft + metric.request else draft - metric.request},modifier = Modifier.uiHelp("Include ${metric.name}, PID ${metric.request}, in the draft metric selection. Apply saves the selection; support is from the current session.", "metric-${metric.request}").semantics { contentDescription = "Select ${metric.name}" })
                            Column(Modifier.weight(1f)) { Text(metric.name,style = MaterialTheme.typography.bodyMedium); Text("${metric.request} · ${ObdMetricsModel.unit(metric.request)} · ${ObdMetricsModel.availability(metric.request,support,window.rows)}",style = MaterialTheme.typography.labelSmall,color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                } else if(page != null) {
                    if(!window.loaded) item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    if(detailKey == null && focusedPage != null) item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FocusedMetricIntro(focusedPage,traces,window.rows,cursor,window.held,support,onSelect = ::inspect)
                        if(focusedPage.requests.any { it !in selected }) TextButton(onClick = { saveSelection(selected + focusedPage.requests.filter { it !in selected },true) },modifier = Modifier.heightIn(min = 48.dp)) {
                            GarageAidIcon(R.drawable.ui_plus)
                            Spacer(Modifier.width(8.dp))
                            Text("Add to recording")
                        }
                        }
                    }
                    if(showing.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("Choose metrics before starting a recording.",style = MaterialTheme.typography.bodyMedium,modifier = Modifier.padding(vertical = 12.dp))
                    }
                    items(showing,key = { "metric:${it.key}" }) { trace ->
                        val arrange = page == ObdMetricPage.SELECTED && detailKey == null
                        val index = selected.indexOf(trace.request)
                        Column(Modifier.fillMaxWidth().background(if(dragged == trace.request) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)) {
                            MetricWidget(trace,window.rows,support,cursor,window.held,historical,trace.request in graphs,
                                setGraph = { graph -> graphs = if(graph) graphs + trace.request else graphs - trace.request; choices.saveGraphs(graphs) },
                                open = { detailKey = trace.key },onSelect = ::inspect,
                                showEcu = trace.request in multiEcuRequests,
                                arrangement = if(!arrange) null else { {
                                    MetricArrangeHandle(trace.name,index,selected.size,move = { position -> move(trace.request,position) },modifier = Modifier.pointerInput(trace.key) {
                                        detectDragGesturesAfterLongPress(onDragStart = { point ->
                                            originalOrder = selected; dragged = trace.request
                                            dragY = (grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "metric:${trace.key}" }?.offset?.y ?: 0) + point.y
                                        },onDrag = { change, amount -> change.consume(); dragY += amount.y; hover(dragY) },
                                            onDragEnd = { saveSelection(selected,false); dragged = null },onDragCancel = { selected = originalOrder; dragged = null })
                                    })
                                } })
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                    if(detailKey != null) {
                        val trace = showing.firstOrNull()
                        if(trace != null) {
                            item(span = { GridItemSpan(maxLineSpan) }) { Text(listOfNotNull("PID ${trace.request}", trace.source).joinToString(" · "),style = MaterialTheme.typography.bodyMedium,modifier = Modifier.padding(vertical = 8.dp)) }
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                TextButton(onClick = { investigate(trace) }, modifier = Modifier.uiNavigates().heightIn(min = 48.dp)) {
                                    Text("Investigate this metric")
                                }
                            }
                            val observations = ObdMetricsModel.observations(window.rows,trace)
                            items(observations.asReversed(),key = { "sample:${it.getLong("seq")}" },span = { GridItemSpan(maxLineSpan) }) { row ->
                                TextButton(onClick = { inspect(row.getLong("seq")) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    val sample = if(window.held) "Held for review" else ObdMetricsModel.number(row)?.let { ObdMetricsModel.formatted(trace.request,it) + " " + ObdMetricsModel.unit(trace.request,row) } ?: "—"
                                    Text("${metricTime(row,true)} · $sample")
                                }
                            }
                        }
                    }
                }
            }
            if(choosing) {
                HorizontalDivider(Modifier.padding(horizontal = 12.dp))
                TextButton(onClick = { saveSelection(draft,true); choosing = false }, enabled = active == null || draft.isNotEmpty(),
                    modifier = Modifier.align(Alignment.End).padding(horizontal = 12.dp).heightIn(min = 48.dp)
                        .semantics { contentDescription = "Apply (${draft.size})" }) { Text("Apply") }
            }
        }
    }
}

@Composable internal fun MetricNavigation(page: ObdMetricPage?, changePage: (ObdMetricPage) -> Unit,
    choose: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.fillMaxWidth()) {
            ObdMetricPage.entries.forEach { option ->
                val detail = when(option) {
                    ObdMetricPage.SELECTED -> "Your chosen metrics, in saved order"
                    ObdMetricPage.WARMUP -> "Temperatures, engine speed and run time"
                    ObdMetricPage.FUEL -> "Fuel trim, airflow, pressure and load"
                    ObdMetricPage.ELECTRICAL -> "Control module voltage and engine speed"
                }
                SettingRow(if(option == ObdMetricPage.SELECTED) R.drawable.ui_metrics_current else R.drawable.ui_metrics_graph,
                    option.label, if(page == option) "Current view · $detail" else detail, { changePage(option) },
                    modifier = Modifier.semantics { selected = page == option })
                HorizontalDivider()
            }
        }
        choose?.let { action ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                GarageAidIconButton(R.drawable.ui_plus, "Choose metrics", action)
            }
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
    historical: Boolean, graph: Boolean, setGraph: (Boolean) -> Unit, open: () -> Unit, onSelect: (Long) -> Unit, arrangement: (@Composable () -> Unit)?,
    showEcu: Boolean = false) {
    val value = ObdMetricsModel.current(trace,rows,cursor,held,support)
    val age = value.row?.let(ObdMetricsModel::time)?.let { ((System.currentTimeMillis()-it)/1000).coerceAtLeast(0) }
    val largeText = LocalDensity.current.fontScale > 1.3f
    val unit = ObdMetricsModel.unit(trace.request, value.row)
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).metricWidgetSemantics(trace)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            arrangement?.invoke()
            TextButton(onClick = open, modifier = Modifier.weight(1f).heightIn(min = 48.dp).inspectMetricSemantics(trace), contentPadding = PaddingValues(4.dp)) {
                Text(trace.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if(showEcu && trace.ecu.isNotBlank()) Text(trace.ecu,
                    Modifier.widthIn(max = 72.dp).padding(start = 4.dp), style = MaterialTheme.typography.labelSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            MetricGraphHelp(trace.name, if(trace.request == "0142") voltageGraphHelp else emptyList())
            IconToggleButton(graph, setGraph, modifier = Modifier.size(48.dp).metricDisplaySemantics(trace, graph), colors = IconButtonDefaults.iconToggleButtonColors(
                checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )) {
                GarageAidIcon(if(graph) R.drawable.ui_metrics_graph else R.drawable.ui_metrics_current)
            }
        }
        if(graph) {
            // Held data must keep the graph footprint without presenting untrusted samples.
            MetricPlot(listOf(trace), rows, cursor, onSelect, held = held)
        } else if(largeText) Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            Text(value.value?.let { ObdMetricsModel.formatted(trace.request,it) } ?: "—", style = MaterialTheme.typography.headlineMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(unit, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        } else Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(value.value?.let { ObdMetricsModel.formatted(trace.request,it) } ?: "—", style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(unit, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        val sampleStatus = if(value.value == null) value.label.takeUnless { held }.orEmpty() else {
            val time = if(historical || graph) "Sample ${metricTime(value.row)}" else "${metricTime(value.row)}${if(age != null && age > 10) " · ${age}s old" else ""}"
            if(graph) "${ObdMetricsModel.formatted(trace.request,value.value)} $unit · $time" else time
        }
        MetricTextSlot(sampleStatus, listOf("Not supported", "Support unknown", "Not read in this window",
            "No sample after connection loss", "Source returned no value", "No valid reply", "23:59:59 · 999999999s old",
            "−999,999.99 $unit · Sample 23:59:59"), Modifier.padding(horizontal = 4.dp))
        val reading = value.row?.optJSONObject("reading")
        val notes = if(held) "" else buildList {
            if(reading?.optBoolean("source_review_required") == true) add("Source policies differ; bundled definition used.")
            reading?.optString("status")?.takeIf { value.value != null && it != "decoded" }?.let { add(it.replace('_',' ')) }
        }.joinToString("\n")
        MetricTextSlot(notes, listOf("Source policies differ; bundled definition used.\noutside source encoding range"), style = MaterialTheme.typography.bodySmall)
    }
}

private val voltageGraphHelp = listOf(
    "The ECU reports its own voltage. To check battery-terminal voltage, measure at the battery. The graph cannot establish battery health or current.",
)

@Composable private fun MetricGraphHelp(title: String, details: List<String>) {
    ObdGraphHelp(title, details + listOf(ObdTimeGraphHelp, "Tap the graph to select the nearest recorded time. The vertical marker shows the selected time."))
}

@Composable private fun MetricPlot(traces: List<ObdMetricTrace>, rows: List<JSONObject>, cursor: JSONObject?, onSelect: (Long) -> Unit,
    held: Boolean = false, heading: String? = null) {
    val firstTrace = traces.first()
    val unit = ObdMetricsModel.unit(firstTrace.request, cursor ?: ObdMetricsModel.observations(rows, firstTrace).lastOrNull())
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
        points.isEmpty() -> unit
        low == high -> "${ObdMetricsModel.formatted(firstTrace.request,low)} $unit"
        else -> "${ObdMetricsModel.formatted(firstTrace.request,low)}–${ObdMetricsModel.formatted(firstTrace.request,high)} $unit"
    }
    if(heading != null) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(listOf(heading, firstTrace.sourceLabel()).joinToString(" · "), Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val instructions = if(firstTrace.request == "0142") voltageGraphHelp else {
                traces.mapIndexed { index, trace -> "${trace.name} uses the ${if(index == 0) "solid" else "dashed"} line." } +
                    listOfNotNull("Both temperatures use the same scale.".takeIf { traces.size > 1 },
                        "Temperature trends alone cannot confirm that the thermostat, fan or cooling system is working.")
            }
            MetricGraphHelp(heading, instructions)
        }
    }
    MetricTextSlot(range, listOf("−999,999.99–999,999.99 $unit"), Modifier.padding(horizontal = 4.dp))
    val sequences = points.map { it.getLong("seq") }
    val earliest = sequences.getOrNull(times.indexOf(first))
    val latest = sequences.getOrNull(times.indexOf(last))
    val selectSample by rememberUpdatedState(onSelect)
    Canvas(Modifier.fillMaxWidth().height(136.dp).metricPlotSemantics(traces, heading, held, earliest, latest, onSelect)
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
            val color = colors[index%colors.size]
            samples.forEach { drawCircle(color,2.dp.toPx(),point(it)) }
            samples.zipWithNext().forEach { (a,b) -> if(ObdMetricsModel.connected(a,b,rows)) drawLine(color,point(a),point(b),2.dp.toPx(),pathEffect = if(index == 0) null else PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(),5.dp.toPx()))) }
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

@Composable private fun FocusedMetricIntro(page: ObdMetricPage, traces: List<ObdMetricTrace>, rows: List<JSONObject>, cursor: JSONObject?, held: Boolean,
    support: Map<String,Map<String,Boolean?>>, onSelect: (Long) -> Unit) {
    when(page) {
        ObdMetricPage.WARMUP -> {
            traces.filter { it.request in setOf("0105","010F") }.groupBy { it.ecu }.values.forEach { temperatures ->
                MetricPlot(temperatures,rows,cursor,onSelect,held,heading = "Temperatures")
            }
        }
        ObdMetricPage.FUEL -> {
            val trims = traces.filter { it.request in setOf("0106","0107","0108","0109") }
            val extent = trims.mapNotNull { ObdMetricsModel.current(it,rows,cursor,held,support).value?.let(::abs) }.maxOrNull()?.coerceAtLeast(10.0) ?: 10.0
            val barColor = MaterialTheme.colorScheme.primary
            val referenceColor = MaterialTheme.colorScheme.outline
            trims.forEachIndexed { index, trace ->
                val reading = ObdMetricsModel.current(trace,rows,cursor,held,support)
                val measurement = reading.value?.let { ObdMetricsModel.formatted(trace.request,it) + "%" } ?: reading.label.takeUnless { held }.orEmpty().ifBlank { "—" }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(listOf(trace.name, trace.sourceLabel(), measurement).joinToString(" · "),style = MaterialTheme.typography.bodySmall,modifier = Modifier.weight(1f).padding(vertical = 2.dp))
                    if(index == 0) ObdGraphHelp("Fuel trim", listOf(
                        "The center line is 0%. A bar to the right shows fuel added to the ECU baseline. A bar to the left shows fuel removed. A dash means the value is unavailable or held for decoder review.",
                        "Read the trims alongside air flow, manifold pressure and engine load. The scale shows the size of the adjustment. It does not mark a pass or fail."
                    ))
                }
                Canvas(Modifier.fillMaxWidth().height(12.dp).padding(horizontal = 4.dp)) {
                    val center = size.width/2
                    drawLine(referenceColor,Offset(center,0f),Offset(center,size.height),1.dp.toPx())
                    reading.value?.let { value ->
                        val width = (abs(value)/extent*center).toFloat()
                        drawRect(barColor,Offset(if(value < 0) center-width else center,2.dp.toPx()),androidx.compose.ui.geometry.Size(width,(size.height-4.dp.toPx()).coerceAtLeast(1f)))
                    }
                }
            }
            val limit = ObdMetricsModel.formatted("0106",extent)
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("−$limit%", style = MaterialTheme.typography.labelSmall)
                Text("0%", style = MaterialTheme.typography.labelSmall)
                Text("+$limit%", style = MaterialTheme.typography.labelSmall)
            }
        }
        ObdMetricPage.ELECTRICAL -> {
            traces.filter { it.request == "0142" }.forEach { trace -> MetricPlot(listOf(trace),rows,cursor,onSelect,held,heading = trace.name) }
        }
        else -> Unit
    }
}
