package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

private data class SavedReadingWindow(val rows: List<JSONObject> = emptyList(), val held: Boolean = false, val loaded: Boolean = false)

/** Account-private retained evidence. This workspace never opens an adapter. */
@Composable internal fun SavedReadingsWorkspace(prefs: GarageAidPreferences, dismiss: () -> Unit) {
    val context = LocalContext.current
    val account = prefs.accountKey
    val telemetry = remember(account) { ObdTelemetry(context,account) }
    val captures = remember(account) { ObdCaptureStore(context,account) }
    val decoder = remember(account) { lazy { ObdDecoder.load(context) } }
    DisposableEffect(telemetry) { onDispose { telemetry.close() } }
    val active by ObdMonitoringService.active.collectAsState()
    var records by remember(account) { mutableStateOf(emptyList<SavedReading>()) }
    var loaded by remember(account) { mutableStateOf(false) }
    var error by remember(account) { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var recordKey by rememberSaveable(account) { mutableStateOf<String?>(null) }
    var section by rememberSaveable(account) { mutableStateOf("") }
    var traceKey by rememberSaveable(account,recordKey) { mutableStateOf<String?>(null) }
    var comparisonKey by rememberSaveable(account,recordKey) { mutableStateOf<String?>(null) }
    var before by rememberSaveable(account,recordKey) { mutableLongStateOf(Long.MAX_VALUE) }
    var filterCar by rememberSaveable(account) { mutableStateOf("all") }
    var filterKind by rememberSaveable(account) { mutableStateOf("all") }
    var filterPeriod by rememberSaveable(account) { mutableStateOf("all") }
    var filterState by rememberSaveable(account) { mutableStateOf("all") }
    var filtering by rememberSaveable(account) { mutableStateOf(false) }
    val filter = SavedReadingsFilter(filterCar,filterKind,filterPeriod,filterState)
    val listState = rememberLazyListState()
    val detailState = rememberLazyListState()
    val selected = records.firstOrNull { it.key == recordKey }
    var window by remember(account,recordKey,before) { mutableStateOf(SavedReadingWindow()) }
    var comparison by remember(account,recordKey,comparisonKey) { mutableStateOf(SavedReadingWindow()) }
    var uploadRevision by remember(account,recordKey) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var deleteTarget by remember(account) { mutableStateOf<SavedReading?>(null) }
    var deleting by remember(account) { mutableStateOf(false) }

    fun deleteRecord(record: SavedReading) {
        if(deleting || prefs.accountKey != account) return
        deleting = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(prefs.accountKey == account) { "Account changed. Reopen this reading." }
                    if(record.kind == SavedReadingKind.SNAPSHOT) captures.deleteSavedCapture(record.id)
                    else telemetry.deleteSavedSession(record.id)
                }
                records = records.filter { it.key != record.key }
                recordKey = null; section = ""; traceKey = null; comparisonKey = null
                error = ""; retry++
            } catch(e: Exception) {
                currentCoroutineContext().ensureActive()
                error = e.obdMessage("The reading could not be deleted. Try again.")
            } finally { deleting = false; deleteTarget = null }
        }
    }

    LaunchedEffect(account,recordKey,active,retry) {
        try {
            records = withContext(Dispatchers.IO) {
                check(prefs.accountKey == account)
                SavedReadingsModel.sorted(captures.savedCaptures().map { (id,capture) -> SavedReadingsModel.snapshot(id,capture) } +
                    telemetry.savedReadingSummaries().map { SavedReadingsModel.recording(it,active) })
            }
            error = ""; loaded = true
        } catch(e: Exception) { currentCoroutineContext().ensureActive(); loaded = true; error = e.obdMessage("Saved readings could not be opened. Your data has been kept.") }
    }
    suspend fun loadWindow(record: SavedReading): SavedReadingWindow = withContext(Dispatchers.IO) {
        check(prefs.accountKey == account)
        val rows = if(record.kind == SavedReadingKind.SNAPSHOT) record.document?.let { SavedReadingsModel.snapshotSignals(it,decoder.value) }.orEmpty()
            else SavedReadingsModel.rows(telemetry.page(record.id,if(record.key == recordKey) before else Long.MAX_VALUE))
        val held = record.kind == SavedReadingKind.RECORDING && rows.isNotEmpty() &&
            ObdPresentation.hasMismatch(telemetry.checks(record.id,rows.first().getLong("seq"),rows.last().getLong("seq")))
        SavedReadingWindow(rows,held,true)
    }
    LaunchedEffect(selected?.key,before,retry) {
        selected?.let { record -> try { window = loadWindow(record) }
            catch(e: Exception) { currentCoroutineContext().ensureActive(); error = e.obdMessage("This record could not be opened. The original is kept.") } }
    }
    LaunchedEffect(comparisonKey,selected?.key,retry) {
        comparison = SavedReadingWindow()
        records.firstOrNull { it.key == comparisonKey }?.let { record -> try { comparison = loadWindow(record) }
            catch(e: Exception) { currentCoroutineContext().ensureActive(); error = e.obdMessage("The comparison record could not be opened.") } }
    }
    LaunchedEffect(recordKey,section,traceKey) { detailState.scrollToItem(0) }
    fun back() { when { traceKey != null -> traceKey = null; section.isNotBlank() -> section = ""; recordKey != null -> recordKey = null; else -> dismiss() } }
    fun clearFilters() { filterCar = "all"; filterKind = "all"; filterPeriod = "all"; filterState = "all" }
    val pageTitle = when {
        recordKey == null -> "Saved readings"
        traceKey != null -> ObdPlan.metrics.firstOrNull { it.request == traceKey!!.substringBefore(':') }?.name ?: "Saved signal"
        section == "faults" -> "Fault evidence"; section == "freeze" -> "Freeze frames"; section == "readiness" -> "Readiness"
        section == "signals" -> "Signals"; section == "comparison" -> "Compare readings"; section == "coverage" -> "Coverage"
        section == "costs" -> "Running costs"; else -> "Saved reading"
    }
    val uiBase = UiFilesystem.basePath()
    val recordPath = "$uiBase/records/${recordKey.orEmpty().replace(':','-')}/${section.ifBlank { "summary" }}"
    val uiPath = when {
        recordKey == null -> uiBase
        traceKey != null -> "$recordPath/${traceKey!!.replace(':', '-')}"
        else -> recordPath
    }
    UiLocation(uiPath, pageTitle, selected?.let { listOfNotNull(it.carLabel,it.time?.let { at -> SavedReadingsModel.date(at) },it.source,it.kind.label,"saved evidence only.").joinToString("; ") } ?: "Browse saved snapshots and recordings without acquisition.")
    UiDynamicDirectory("$uiBase/records", "Saved readings", "Saved records with their original car, time and source",records.map { record ->
        UiDynamicEntry(record.key.replace(':','-'),record.carName, listOfNotNull(record.carLabel, record.time?.let { SavedReadingsModel.date(it) }, record.kind.label, record.summary).joinToString(" · "),
            JSONObject().put("key",record.key).put("kind",record.kind.name).put("source",record.source)) {
            recordKey = record.key; section = ""; traceKey = null
        }
    })

    RecoveryPage(::back, maxWidth = 840.dp, onUp = if (recordKey != null || section.isNotBlank() || traceKey != null) ::back else null) {
        Column(Modifier.fillMaxSize()) {
            PageBar(pageTitle,::back,actions = {
                if(recordKey == null) GarageAidIconButton(R.drawable.ui_filter,if(filter.active) "Filter saved readings, filters applied" else "Filter saved readings",{ filtering = true })
                else if(selected != null && section.isBlank()) TaskAction({ deleteTarget = selected },label = "Delete saved reading",enabled = !deleting && selected.state != "recording")
            })
            LazyColumn(Modifier.weight(1f).fillMaxWidth(),state = if(recordKey == null) listState else detailState,
                contentPadding = PaddingValues(horizontal = 24.dp,vertical = 16.dp),verticalArrangement = Arrangement.spacedBy(0.dp)) {
                if(error.isNotBlank()) item { Column(Modifier.padding(vertical = 12.dp)) {
                    Text(error,color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { retry++ }) { Text("Try again") }
                } }
                if(!loaded) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if(recordKey == null) {
                    val visible = records.filter { filter.matches(it) }
                    if(filter.active) item { Surface(color = MaterialTheme.colorScheme.primaryContainer,shape = MaterialTheme.shapes.small) {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp),verticalAlignment = Alignment.CenterVertically) {
                            Text(listOfNotNull(records.firstOrNull { it.car == filterCar }?.carLabel?.takeIf { filterCar != "all" },
                                SavedReadingKind.entries.firstOrNull { it.name == filterKind }?.label,
                                if(filterPeriod == "all") null else if(filterPeriod == "today") "Today" else "Last 7 days",
                                filterState.takeIf { it != "all" }?.replaceFirstChar(Char::uppercase)).joinToString(" · "),
                                Modifier.weight(1f),style = MaterialTheme.typography.labelMedium,color = MaterialTheme.colorScheme.onPrimaryContainer)
                            TextButton(onClick = ::clearFilters) { Text("Clear") }
                        }
                    } }
                    if(loaded && visible.isEmpty()) item { Column(Modifier.padding(vertical = 40.dp),verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        GarageAidIcon(if(records.isEmpty()) R.drawable.ui_obd else R.drawable.ui_filter,modifier = Modifier.size(40.dp))
                        Text(if(records.isEmpty()) "No saved readings yet" else "No readings match",style = MaterialTheme.typography.titleMedium)
                        Text(if(records.isEmpty()) "Snapshots and metric recordings appear here with the car and time they were saved. Collect readings from Diagnostics."
                            else "Try another car, reading type or date. Your saved records are still here.",color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if(filter.active) OutlinedButton(onClick = ::clearFilters) { Text("Clear filters") }
                    } }
                    visible.groupBy { SavedReadingsModel.group(it.time) }.forEach { (day,group) ->
                        if(group.first().time != null) item(key = "day:$day") { Text(day,Modifier.padding(top = 24.dp,bottom = 8.dp),style = MaterialTheme.typography.labelLarge,color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        items(group,key = { it.key }) { record ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 108.dp).uiLink(record.carName, record.summary).clickable { recordKey = record.key; section = "" }
                                .padding(vertical = 18.dp),verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                GarageAidIcon(if(record.kind == SavedReadingKind.SNAPSHOT) R.drawable.ui_obd else R.drawable.ui_metrics_graph,modifier = Modifier.width(24.dp))
                                Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(record.carName,style = MaterialTheme.typography.bodyLarge,fontWeight = FontWeight.Medium)
                                    Text(listOfNotNull(record.year?.toString(),record.time?.let { SavedReadingsModel.date(it,"HH:mm") },record.kind.label).joinToString(" · "),style = MaterialTheme.typography.labelMedium,color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(record.summary + if(record.simulator) " · Simulator data" else "",style = MaterialTheme.typography.labelMedium,
                                        color = if(record.state in setOf("interrupted","unavailable")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                                    if(record.state == "recording") Text("Recording",style = MaterialTheme.typography.labelMedium,color = MaterialTheme.colorScheme.primary)
                                }
                                GarageAidIcon(R.drawable.ui_arrow,modifier = Modifier.size(18.dp))
                            }
                            HorizontalDivider()
                        }
                    }
                } else if(selected == null) {
                    if(loaded) item { Text("This record is not available in the current account. Return to Saved readings.") }
                } else {
                    val record = selected
                    item { SavedReadingContext(record,section.isNotBlank()) }
                    if(record.state == "recording" && section.isBlank()) item { Text("Stop recording in Live metrics before deleting this reading.",style = MaterialTheme.typography.bodySmall) }
                    if(record.document == null) item { Text(record.summary,Modifier.padding(vertical = 16.dp)) }
                    else if(section.isBlank()) {
                        if(record.state == "interrupted") item { Text("Collection was interrupted. Missing replies remain unknown; the received evidence is kept.",Modifier.padding(vertical = 16.dp),color = MaterialTheme.colorScheme.error) }
                        val destinations = buildList {
                            if(record.kind == SavedReadingKind.SNAPSHOT) {
                                add(Triple("Fault evidence","Stored, pending and permanent replies","faults"))
                                add(Triple("Freeze frames","Conditions retained at a fault event","freeze"))
                                add(Triple("Readiness","Saved support and monitor completion","readiness"))
                            }
                            add(Triple("Signals","Values, time graphs and original sources","signals"))
                            add(Triple("Compare readings",if(record.car == "unassigned") "Car identity not recorded" else "Compare an earlier record for this car","comparison"))
                            add(Triple("Coverage",record.summary,"coverage"))
                            add(Triple("Running costs","Check which required inputs are available","costs"))
                        }
                        items(destinations,key = { it.third }) { (title,detail,target) ->
                            SettingRow(if(target == "signals") R.drawable.ui_metrics_graph else if(target == "readiness") R.drawable.ui_check else R.drawable.ui_obd,title,detail,{ section = target })
                            HorizontalDivider()
                        }
                        if(record.kind == SavedReadingKind.RECORDING) item { Text("Fault codes, freeze frames and readiness are captured in separate snapshots.",Modifier.padding(top = 24.dp),style = MaterialTheme.typography.bodySmall,color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    } else if(section == "signals") {
                        if(!window.loaded) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        if(window.held) item { Text("Readings held for decoder review", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp)) }
                        val requests = window.rows.map { it.optString("request") }.filter { id -> ObdPlan.metrics.any { it.request == id } }.distinct()
                        val traces = ObdMetricsModel.traces(requests,window.rows,emptyMap())
                        if(traceKey == null) {
                            if(window.loaded && traces.isEmpty()) item { Text("No saved signals",Modifier.padding(vertical = 24.dp)) }
                            items(traces,key = { it.key }) { trace ->
                                val value = ObdMetricsModel.current(trace,window.rows,null,window.held,emptyMap())
                                SettingRow(R.drawable.ui_metrics_graph,trace.name,
                                    listOfNotNull(value.value?.let { "${ObdMetricsModel.formatted(trace.request,it)} ${ObdMetricsModel.unit(trace.request)}" }
                                        ?: value.label.takeIf { !window.held && it.isNotBlank() },
                                        trace.source,SavedReadingsModel.time(value.row)?.let { SavedReadingsModel.date(it,"HH:mm:ss") }).joinToString(" · "),{ traceKey = trace.key })
                                HorizontalDivider()
                            }
                        } else {
                            val trace = traces.firstOrNull { it.key == traceKey }
                            if(trace != null) item { var graph by rememberSaveable(record.key,trace.key) { mutableStateOf(record.kind == SavedReadingKind.RECORDING) }
                                var selectedSeq by rememberSaveable(record.key,trace.key) { mutableLongStateOf(0L) }
                                MetricWidget(trace,window.rows,emptyMap(),window.rows.firstOrNull { it.optLong("seq") == selectedSeq },window.held,true,graph,
                                    { graph = it },{}, { selectedSeq = it },null, showEcu = true)
                            }
                        }
                        if(record.kind == SavedReadingKind.RECORDING && window.rows.isNotEmpty()) item { Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { before = window.rows.first().getLong("seq") },enabled = window.rows.first().getLong("seq") > 1,modifier = Modifier.heightIn(min = 48.dp)) { Text("Earlier") }
                            TextButton(onClick = { before = Long.MAX_VALUE },modifier = Modifier.heightIn(min = 48.dp)) { Text("Latest") }
                        } }
                    } else if(section == "comparison") {
                        val options = SavedReadingsModel.comparisons(record,records)
                        item { Text("Compare the same car and reading type. Original ECU, protocol, decoder and units must match.",Modifier.padding(vertical = 16.dp),style = MaterialTheme.typography.bodyMedium) }
                        if(options.isEmpty()) item { Text(if(record.car == "unassigned") "The original car was not recorded. Unassigned records may be from different cars and are not paired automatically." else "No earlier record of this type is saved for this car.") }
                        else {
                            item { SavedReadingChoice("Earlier reading",comparisonKey ?: "none",listOf("none" to "Choose an earlier reading") + options.map { it.key to listOfNotNull(it.carLabel,it.time?.let { at -> SavedReadingsModel.date(at) }).joinToString(" · ") }) { comparisonKey = it.takeIf { key -> key != "none" } } }
                            if(comparisonKey != null && !comparison.loaded) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                            if(comparison.loaded) {
                                val pairs = if(window.held || comparison.held) emptyList() else ObdEvidenceComparison.pairs(comparison.rows,window.rows)
                                if(pairs.isEmpty()) item { Text("No compatible decoded measurements in these saved windows. Source mismatches and missing values are kept separate.",Modifier.padding(vertical = 16.dp)) }
                                items(pairs) { (earlier,now) ->
                                    Column(Modifier.padding(vertical = 16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        val request = now.optString("request")
                                        Text(ObdPlan.metrics.firstOrNull { it.request == request }?.name ?: request,style = MaterialTheme.typography.titleSmall)
                                        Text("Earlier: ${earlier.getJSONObject("reading").opt("value")} · Selected: ${now.getJSONObject("reading").opt("value")} ${ObdMetricsModel.unit(request)}")
                                        Text(listOfNotNull("ECU ${now.optString("ecu")}",SavedReadingsModel.time(earlier)?.let { "Earlier ${SavedReadingsModel.date(it)}" },SavedReadingsModel.time(now)?.let { "Selected ${SavedReadingsModel.date(it)}" }).joinToString(" · "),style = MaterialTheme.typography.bodySmall,color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }; HorizontalDivider()
                                }
                            }
                        }
                        item { Text("Operating conditions have not been matched. A numerical difference does not establish repair improvement.",Modifier.padding(vertical = 24.dp),style = MaterialTheme.typography.bodySmall) }
                    } else if(section == "coverage") {
                        item { SavedReadingFacts(listOf("Reading type" to record.kind.label,"Collection state" to record.state.replaceFirstChar(Char::uppercase),"Saved scope" to record.summary,
                            "Source" to record.source,"Origin" to (record.document.optString("origin").takeIf(String::isNotBlank) ?: "Recorded telemetry"),"Other controllers" to "Not established")) }
                        if(record.kind == SavedReadingKind.SNAPSHOT) item { SavedCaptureReplies(record.document,null) }
                    } else if(section == "costs") item {
                        Text("No supported running-cost calculation is available from this record.",Modifier.padding(vertical = 24.dp))
                        SavedReadingFacts(listOf("Measured fuel / energy rate" to "Not available","Distance over the same interval" to "Not available","Price" to "Not supplied"))
                        Text("A defensible estimate needs these inputs in compatible units. Missing data is never shown as zero cost.",Modifier.padding(vertical = 24.dp),style = MaterialTheme.typography.bodySmall)
                    } else if(record.kind == SavedReadingKind.SNAPSHOT) item {
                        val requests = when(section) { "readiness" -> setOf("0101"); "faults" -> setOf("03","07","0A"); else -> SavedReadingsModel.rows(record.document.optJSONArray("events")).map { it.optString("request") }.filter { it.startsWith("02") }.toSet() }
                        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp),verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            if(section == "faults") SavedFaultCodes(record.document)
                            if(section == "freeze") Text("Historical freeze frames are separate from current signals. The time the fault event occurred is not established.",style = MaterialTheme.typography.bodyMedium)
                            if(section == "readiness") Text("Unsupported, incomplete and unknown remain separate. Monitor completion does not establish inspection eligibility.",style = MaterialTheme.typography.bodyMedium)
                            SavedCaptureReplies(record.document,requests)
                            SavedCaptureTransfer(prefs,captures,record.document) { uploadRevision++ }
                            key(record.key,section,uploadRevision) { ObdCapturedEvidence(prefs,captures,record.document,section == "readiness",false,requests,
                                "Use Send capture for interpretation on this exact record. Opening it never uploads data.") {} }
                        }
                    }
                }
            }
        }
    }
    if(filtering) SavedReadingsFilterDialog(filter,records,{ filtering = false },{ applied ->
        filterCar = applied.car; filterKind = applied.kind; filterPeriod = applied.period; filterState = applied.state; filtering = false
    })
    deleteTarget?.let { record ->
        AlertDialog(onDismissRequest = { if(!deleting) deleteTarget = null },title = { Text("Delete saved reading?") },text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(listOfNotNull(record.carLabel,record.time?.let { SavedReadingsModel.date(it) },record.kind.label,record.source).joinToString("\n"))
                Text(if(record.kind == SavedReadingKind.SNAPSHOT) "Delete this snapshot from this device? This cannot be undone. Any uploaded server copy remains."
                    else "Delete this recording, its samples and saved views from this device? This cannot be undone. Any server copy remains and will not be downloaded again on this device.")
                if(deleting) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },confirmButton = { TaskAction({ deleteRecord(record) },label = "Delete reading from device",enabled = !deleting) },
            dismissButton = { TaskAction({ deleteTarget = null },label = "Cancel",enabled = !deleting) })
    }
}

@Composable private fun SavedReadingContext(record: SavedReading, compact: Boolean) {
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(record.carLabel,style = MaterialTheme.typography.titleLarge)
        val dates = if (record.kind == SavedReadingKind.RECORDING) listOfNotNull(
            record.time?.let { "Started ${SavedReadingsModel.date(it)}" },
            record.end?.let { "Ended ${SavedReadingsModel.date(it)}" },
        ) else listOfNotNull(record.time?.let { SavedReadingsModel.date(it) })
        if (dates.isNotEmpty()) Text(dates.joinToString("\n"),style = MaterialTheme.typography.bodySmall,color = MaterialTheme.colorScheme.onSurfaceVariant)
        if(!compact) Text("${record.kind.label} · ${record.state.replaceFirstChar(Char::uppercase)}",style = MaterialTheme.typography.bodyMedium)
        Text("Original saved record · ${record.source}" + if(record.simulator) " · Simulator data" else "",style = MaterialTheme.typography.labelMedium,color = MaterialTheme.colorScheme.onSurfaceVariant)
    }; HorizontalDivider()
}
@Composable private fun SavedReadingFacts(rows: List<Pair<String,String>>) {
    rows.forEach { (label,value) -> Column(Modifier.fillMaxWidth().padding(vertical = 12.dp),verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label,style = MaterialTheme.typography.labelMedium,color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value,style = MaterialTheme.typography.bodyMedium)
    }; HorizontalDivider() }
}
@Composable private fun SavedCaptureReplies(capture: JSONObject, requests: Set<String>?) {
    var expanded by rememberSaveable(capture.toString(),requests.toString()) { mutableStateOf(false) }
    val rows = SavedReadingsModel.rows(capture.optJSONArray("events")).filter { requests == null || it.optString("request") in requests }
    if(rows.isEmpty()) Text("No matching reply was captured. This does not establish a zero value or a completed monitor.")
    else {
        TextButton(onClick = { expanded = !expanded }) { Text(if(expanded) "Hide original replies" else "Show original replies (${rows.size})") }
        if(expanded) rows.forEach { row ->
            Text("${row.optString("request")} · ${row.optString("observed_at")} · Protocol ${row.optInt("protocol")}",style = MaterialTheme.typography.labelMedium)
            Text(row.optString("text").trim().replace('\r','\n').ifBlank { "No response received" },style = MaterialTheme.typography.bodySmall)
        }
    }
}
@Composable private fun SavedFaultCodes(capture: JSONObject) {
    val events = SavedReadingsModel.rows(capture.optJSONArray("events")).filter { it.optString("request") in ObdBasicFaults.requests }
    events.forEach { row ->
        val event = SavedReadingsModel.event(row)
        val ecus = SavedReadingsModel.eventEcus(listOf(row))
        ecus.forEach { ecu ->
            val decoded = runCatching { ObdBasicFaults.decode(event,ObdEcu(event.protocol,ecu)) }.getOrNull()
            Text("${when(event.request) { "03" -> "Stored codes"; "07" -> "Pending codes"; else -> "Permanent codes" }} · ECU $ecu",style = MaterialTheme.typography.titleSmall)
            val codes = decoded?.optJSONArray("codes")
            if(codes == null) Text("No complete interpreted reply · ${decoded?.optString("status")?.replace('_',' ') ?: "Unknown"}")
            else {
                if(codes.length() == 0 && decoded?.optBoolean("complete_reply") == true) Text("None reported in this saved reply")
                else if(codes.length() == 0) Text("No codes in this retained fragment; the reply is incomplete.")
                for(i in 0 until codes.length()) Text(codes.getString(i),style = MaterialTheme.typography.titleMedium)
                if(decoded?.optBoolean("complete_reply") != true) Text("Retained fragment · completeness not established",style = MaterialTheme.typography.bodySmall)
            }
            Text(event.observedAt,style = MaterialTheme.typography.labelSmall,color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Text("A code alone does not identify a failed part. These replies are not a complete vehicle fault inventory.",style = MaterialTheme.typography.bodySmall)
}
@Composable private fun SavedReadingChoice(title: String, selected: String, options: List<Pair<String,String>>, choose: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box { OutlinedButton(onClick = { expanded = true },modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text("$title: ${options.firstOrNull { it.first == selected }?.second ?: "Unavailable"}")
    }; DropdownMenu(expanded,{ expanded = false }) { options.forEach { (id,label) -> DropdownMenuItem(text = { Text(label) },onClick = { choose(id); expanded = false }) } } }
}
@Composable private fun SavedReadingsFilterDialog(filter: SavedReadingsFilter, records: List<SavedReading>, dismiss: () -> Unit, apply: (SavedReadingsFilter) -> Unit) {
    var car by rememberSaveable { mutableStateOf(filter.car) }; var kind by rememberSaveable { mutableStateOf(filter.kind) }
    var period by rememberSaveable { mutableStateOf(filter.period) }; var state by rememberSaveable { mutableStateOf(filter.state) }
    AlertDialog(onDismissRequest = dismiss,title = { Text("Filter saved readings") },text = {
        rememberScrollState().let { scroll ->
            Column(Modifier.fillMaxWidth().verticalScroll(scroll),verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SavedReadingChoice("Car",car,listOf("all" to "All cars") + records.distinctBy { it.car }.map { it.car to it.carLabel }) { car = it }
                SavedReadingChoice("Reading type",kind,listOf("all" to "Snapshots and recordings") + SavedReadingKind.entries.map { it.name to it.label }) { kind = it }
                SavedReadingChoice("Date",period,listOf("all" to "Any time","today" to "Today","week" to "Last 7 days")) { period = it }
                SavedReadingChoice("Collection state",state,listOf("all" to "All states","saved" to "Saved","interrupted" to "Interrupted","recording" to "Recording","unknown" to "Unknown","unavailable" to "Unreadable")) { state = it }
                TextButton(onClick = { apply(SavedReadingsFilter()) }) { Text("Clear filters") }
            }
        }
    },confirmButton = { TextButton(onClick = { apply(SavedReadingsFilter(car,kind,period,state)) }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
