package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.time.Instant

@Composable internal fun ObdConversationViews(dialog: String, prefs: GarageAidPreferences) {
    val context=LocalContext.current
    val store=remember(prefs.accountKey) { ObdTelemetry(context,prefs.accountKey) }
    DisposableEffect(store) { onDispose { store.close() } }
    var tick by remember { mutableLongStateOf(0) }
    LaunchedEffect(dialog) { while(true) { delay(1000); tick++ } }
    val views=remember(dialog,tick) { store.views(dialog).sortedByDescending { ObdTelemetry.focusOrder(it) } }
    Column(verticalArrangement=Arrangement.spacedBy(16.dp)) { views.forEach { view -> key(view.getString("id")) { ObdDataView(store,view) } } }
}

@Composable private fun ObdDataView(store: ObdTelemetry, view: JSONObject) {
    val active by ObdMonitoringService.active.collectAsState()
    val context = LocalContext.current
    var expanded by rememberSaveable(view.getString("id")) { mutableStateOf(false) }
    if(expanded) Dialog(onDismissRequest={expanded=false},properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        Surface(Modifier.fillMaxSize()) { Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            androidx.activity.compose.BackHandler { expanded = false }
            WorkspaceTopBar(onBack = { expanded = false }, title = "OBD readings")
            if(active==view.optString("session_id")) TaskAction(onClick={ObdMonitoringService.stop(context)},modifier=Modifier.heightIn(min=48.dp), label = "Stop monitoring", primary = false)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp)) { ObdDataContent(store,view,compact=false) }
        } }
    }
    OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("OBD readings",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
            TaskAction(onClick={ GarageAidRuntime.state.value=GarageAidRuntime.state.value.copy(navigationRequest=NavigationRequest("obd-metrics:${view.getString("session_id")}")) }, label = "Metrics", icon = R.drawable.ui_metrics_graph)
            TaskAction(onClick={expanded=true}, label = "Expand OBD view", icon = R.drawable.ui_arrow)
        }
        ObdDataContent(store,view)
    } }
}

@Composable internal fun ObdDataContent(store: ObdTelemetry, view: JSONObject?, compact: Boolean=true, knownVehicle: ObdVehicle?=null) {
    Column(verticalArrangement=Arrangement.spacedBy(12.dp), modifier=Modifier.fillMaxWidth()) {
        ObdDataBody(store, view, compact, knownVehicle)
    }
}

@Composable private fun ObdDataBody(store: ObdTelemetry, initialView: JSONObject?, compact: Boolean, knownVehicle: ObdVehicle?) {
    val context=LocalContext.current
    val active by ObdMonitoringService.active.collectAsState()
    var tick by remember { mutableLongStateOf(0) }
    LaunchedEffect(initialView?.optString("id")) { while(true) { delay(1000); tick++ } }
    val view = remember(tick,initialView.toString()) { initialView?.let { store.savedView(it.getString("id")) ?: it } }
    val vehicle = if (view != null) store.vehicle(view.getString("session_id")) else knownVehicle
    var lens by remember(view?.optString("id"), vehicle?.id,view?.optString("lens")) { mutableStateOf(view?.optString("lens")?.let { runCatching { ObdLens.valueOf(it) }.getOrNull() } ?: if(view!=null) ObdLens.SIGNALS else ObdLens.OVERVIEW) }
    var mechanic by remember(view?.optString("id"), vehicle?.id,view?.optString("audience")) { mutableStateOf(view?.optString("audience") == "mechanic") }
    fun focus() {
        if (view?.optString("lens") != lens.name) view?.remove("capture_selection")
        view?.put("lens", lens.name)?.put("audience", if(mechanic) "mechanic" else "owner")
        view?.let(store::focus); tick++
    }
    Text(vehicle?.let { "${it.name} · ${it.dataset} · ${it.year}" } ?: "No car recorded · Unassigned evidence", style=MaterialTheme.typography.titleMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        FilterChip(!mechanic, { mechanic=false; focus() }, label={Text("Owner")}, modifier=Modifier.heightIn(min=48.dp))
        FilterChip(mechanic, { mechanic=true; focus() }, label={Text("Mechanic")}, modifier=Modifier.heightIn(min=48.dp))
    }
    var lensMenu by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick={lensMenu=true},modifier=Modifier.heightIn(min=48.dp).semantics { contentDescription="Choose evidence view" }) { Text("View: ${lens.label}") }
        DropdownMenu(expanded=lensMenu,onDismissRequest={lensMenu=false}) {
            ObdLens.entries.forEach { item -> DropdownMenuItem(text={Text(item.label)},onClick={lens=item; lensMenu=false; focus()}) }
        }
    }
    if(lens==ObdLens.SIGNALS && view!=null) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        mapOf("All signals" to emptyList(), "Warm-up" to listOf("0105","010C","010F"), "Fuel / air" to listOf("0106","0107","0108","0109","0110","010B"), "Electrical" to listOf("0142")).forEach { (label, ids) ->
            FilterChip(view.optString("signal_group", "All signals")==label, { view.put("signal_group",label).put("requests",org.json.JSONArray(ids)); focus() }, label={Text(label)},modifier=Modifier.heightIn(min=48.dp))
        }
    }
    val rows=remember(tick,view.toString()) { view?.let { ObdTelemetryActions.page(store,it) }.orEmpty() }
    val mismatch = view?.let { v -> if(rows.isEmpty()) false else store.checks(v.getString("session_id"),rows.first().getLong("seq"),rows.last().getLong("seq")).let { a -> (0 until a.length()).any { a.getJSONObject(it).optString("status")=="decoder_mismatch" } } } ?: false
    val filteredRows = rows.filter { row ->
        val requested = view?.optJSONArray("requests")
        requested==null || requested.length()==0 || (0 until requested.length()).any { requested.getString(it)==row.optString("request") }
    }
    ObdEvidenceSummary(lens, mechanic, store, view, vehicle, if(lens==ObdLens.COMPARE) filteredRows else rows, mismatch)
    if(view==null) return
    val checks=remember(tick,rows.firstOrNull()?.optLong("seq"),rows.lastOrNull()?.optLong("seq")) { if(rows.isEmpty()) emptyList() else store.checks(view.getString("session_id"),rows.first().getLong("seq"),rows.last().getLong("seq")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } } }
    val format=view.getString("format")
    val requests=view.getJSONArray("requests").let { a -> (0 until a.length()).map { a.getString(it) } }
    val groups=rows.filter { it.has("reading") && (requests.isEmpty() || it.optString("request") in requests) }.groupBy { it.optString("request")+":"+it.optString("ecu") }
    val state=store.session(view.getString("session_id"))?.optString("state") ?: "unavailable"
    if(rows.any { it.optString("origin")=="simulator" }) Text("Simulator data",style=MaterialTheme.typography.labelMedium)
    val displayState=if(state in setOf("starting","connecting","monitoring","reconnecting") && active!=view.getString("session_id")) "interrupted" else state
    Text("${displayState.replace('_',' ')} · ${view.getString("session_id").take(8)}",style=MaterialTheme.typography.labelMedium)
    if(checks.any { it.optString("status")=="decoder_mismatch" }) Text("Decoder mismatch: the server and phone calculated different results. Original readings are retained for review.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
    if(lens in setOf(ObdLens.OVERVIEW, ObdLens.SIGNALS)) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        listOf("summary","table","graph").forEach { kind -> FilterChip(format==kind,{tick++; view.put("format",kind); store.focus(view)},label={Text(kind.replaceFirstChar { it.uppercase() })}) }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        TextButton(enabled=rows.isNotEmpty() && rows.first().getLong("seq")>1,onClick={view.put("before_seq",rows.first().getLong("seq")); view.remove("cutoff_seq"); store.focus(view); tick++}, modifier=Modifier.heightIn(min=48.dp)) { Text("Earlier readings") }
        TextButton(onClick={view.remove("before_seq"); view.remove("cutoff_seq"); view.remove("selected_seq"); store.focus(view); tick++}, modifier=Modifier.heightIn(min=48.dp)) { Text("Latest readings") }
    }
    if(view.has("selected_seq")) store.sample(view.getString("session_id"),view.getLong("selected_seq"))?.let { selected ->
        val name=ObdPlan.metrics.firstOrNull { it.request==selected.optString("request") }?.name ?: selected.optString("request")
        val selectedChecks = store.checks(view.getString("session_id"),selected.getLong("seq"),selected.getLong("seq"))
        val selectedValue = ObdPresentation.selectedValue(selected, mismatch, selectedChecks)
        if (ObdPresentation.hasMismatch(selectedChecks)) Text("Selected reading held for decoder review.", color=MaterialTheme.colorScheme.error)
        Text(listOfNotNull("Selected: $name", ecuLabel(selected), selected.getString("observed_at"), selectedValue).joinToString(" · "),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.primary)
    }
    if (groups.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
        Text("No supported measurements in this window.", modifier = Modifier.weight(1f))
        if (format == "graph") ObdGraphHelp("Readings", listOf(ObdTimeGraphHelp))
    }
    groups.values.take(if(compact || lens==ObdLens.OVERVIEW)3 else 24).forEach { samples ->
        key(samples.first().optString("request"),samples.first().optString("ecu")) {
        val last=samples.last(); val reading=last.getJSONObject("reading")
        val label=ObdPlan.metrics.firstOrNull { it.request==last.getString("request") }?.name ?: last.getString("request")
        val unit=reading.getString("unit").let { mapOf("celsius" to "°C","kilometersPerHour" to "km/h","percent" to "%","volts" to "V","gramsPerSecond" to "g/s","kilopascal" to "kPa","kilometers" to "km","seconds" to "s","degrees" to "°","scalar" to "").getOrDefault(it,it) }
        val age=java.time.Duration.between(Instant.parse(last.getString("observed_at")),Instant.now()).seconds.coerceAtLeast(0)
        val value=if(mismatch || reading.isNull("value")) "—" else "${"%.2f".format(reading.getDouble("value"))} $unit".trimEnd()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(listOfNotNull(label, ecuLabel(last)).joinToString(" · "),modifier=Modifier.weight(1f),style=MaterialTheme.typography.labelLarge)
            if(format=="graph") ObdGraphHelp(label, listOf(ObdTimeGraphHelp, "Tap a point to inspect the closest reading. Open Table for exact values and timestamps."))
        }
        Text(value,style=MaterialTheme.typography.titleLarge)
        val status = reading.getString("status").takeUnless { it == "decoded" || mismatch }?.replace('_',' ')
        Text(listOfNotNull(last.getString("observed_at").substringAfter('T'), status).joinToString(" · "),style=MaterialTheme.typography.bodySmall)
        if(age>10) Text("Last read ${if(age<60) "$age seconds" else "${age/60} minutes"} ago",style=MaterialTheme.typography.labelMedium)
        if(reading.optBoolean("source_review_required")) Text("Source policies differ; this value follows the bundled source.",style=MaterialTheme.typography.bodySmall)
        if(format=="graph" && !mismatch) {
            val color=MaterialTheme.colorScheme.primary
            val valid=samples.filter { !it.getJSONObject("reading").isNull("value") }
            val selected=valid.firstOrNull { it.getLong("seq")==view.optLong("selected_seq",-1) }
            if(valid.isNotEmpty()) {
                val times=valid.map { Instant.parse(it.getString("observed_at")).toEpochMilli() }
                val values=valid.map { it.getJSONObject("reading").getDouble("value") }
                val firstTime=times.min(); val lastTime=times.max()
                val min=values.min(); val max=values.max(); val span=(max-min).coerceAtLeast(0.01)
                if (min != max) Text("${"%.2f".format(min)}–${"%.2f".format(max)} $unit",style=MaterialTheme.typography.bodySmall)
                Canvas(Modifier.fillMaxWidth().height(if(compact)100.dp else 180.dp).semantics { contentDescription="$label over time" }
                    .pointerInput(view.toString(),valid.map { it.getLong("seq") }) { detectTapGestures { point ->
                        val inset = 6.dp.toPx()
                        val fraction = ((point.x-inset)/(size.width-2*inset).coerceAtLeast(1f)).coerceIn(0f,1f)
                        val target = firstTime+fraction*(lastTime-firstTime)
                        val index = times.indices.minBy { kotlin.math.abs(times[it]-target) }
                        view.put("selected_seq",valid[index].getLong("seq"))
                        view.put("cutoff_seq",valid.last().getLong("seq"))
                        store.focus(view); tick++
                    } }) {
                    val inset = 6.dp.toPx()
                    fun point(i:Int)=Offset(inset+((times[i]-firstTime).toDouble()/(lastTime-firstTime).coerceAtLeast(1)*(size.width-2*inset)).toFloat(),(size.height-inset-(values[i]-min)/span*(size.height-2*inset)).toFloat())
                    selected?.let { selected -> val index=valid.indexOf(selected); if(index>=0) drawCircle(color,6.dp.toPx(),point(index)) }
                    valid.indices.forEach { drawCircle(color,2.dp.toPx(),point(it)) }
                    for(i in 1 until valid.size) {
                        val previous=valid[i-1]; val next=valid[i]
                        val missing=rows.any { row -> row.getLong("seq")>previous.getLong("seq") && row.getLong("seq")<next.getLong("seq") &&
                            (row.optString("status")=="connection_gap" || row.optString("request")==next.optString("request") && (row.isNull("ecu") || row.optString("ecu")==next.optString("ecu")) && (row.optJSONObject("reading")==null || row.getJSONObject("reading").isNull("value"))) }
                        if(!missing && ObdPresentation.connected(previous,next)) drawLine(color,point(i-1),point(i),3.dp.toPx())
                    }
                }
                if (firstTime != lastTime) Text("${valid.first().getString("observed_at").substringAfter('T')} → ${valid.last().getString("observed_at").substringAfter('T')}",style=MaterialTheme.typography.bodySmall)

            }
        }
        if(format=="table" && !mismatch) {
            @Composable fun TableObservation(sample: JSONObject) {
                val selected=sample.getLong("seq")==view.optLong("selected_seq",-1)
                TextButton(onClick={view.put("selected_seq",sample.getLong("seq")); view.put("cutoff_seq",rows.last().getLong("seq")); store.focus(view); tick++}, modifier=Modifier.heightIn(min=48.dp)) {
                    val sampleValue = if (sample.getJSONObject("reading").isNull("value")) "—" else "${sample.getJSONObject("reading").get("value")} $unit".trimEnd()
                    Text("${if(selected) "Selected · " else ""}${sample.getString("observed_at")} · $sampleValue")
                }
            }
            if(compact) samples.takeLast(3).forEach { TableObservation(it) }
            else {
                val tableState=rememberLazyListState(initialFirstVisibleItemIndex=(samples.size-12).coerceAtLeast(0))
                LazyColumn(Modifier.fillMaxWidth().height(360.dp).semantics { contentDescription="Readings table" },state=tableState) {
                    items(samples,key={it.getLong("seq")}) { TableObservation(it) }
                }
            }
        }
    }
    }
    }
    val unavailable=rows.filter { !it.has("reading") && it.optString("status")!="support_evidence" }.takeLast(4)
    unavailable.forEach { Text("${it.optString("request")} · ${it.optString("status").replace('_',' ')}",style=MaterialTheme.typography.bodySmall) }
    unavailable.lastOrNull { it.has("reason") }?.let { Text(it.getString("reason"),style=MaterialTheme.typography.bodySmall) }
    if(active==view.getString("session_id")) TaskAction(onClick={ObdMonitoringService.stop(context)}, label = "Stop monitoring", primary = false)
    TaskAction(onClick={
        store.focus(view)
        val prefs=GarageAidPreferences(context)
        val dialog=store.session(view.getString("session_id"))?.optString("dialog")
        if(dialog!=null) {
            prefs.selectedDialog=dialog
            val question="Help me understand the ${lens.label.lowercase()} for ${vehicle?.name ?: "this saved session"}, with ${if(mechanic) "mechanic" else "owner"} detail. Use the focused OBD evidence and its limits."
            if(prefs.draft(dialog).isBlank()) prefs.draft(dialog,question)
            GarageAidRuntime.state.value=GarageAidRuntime.state.value.copy(selectedDialog=dialog,navigationRequest=NavigationRequest("obd-ask:$dialog"))
        }
    },modifier=Modifier.heightIn(min=48.dp), label = "Ask about this evidence", icon = R.drawable.ui_chat)
}

private fun ecuLabel(row: JSONObject) = row.optString("ecu").takeUnless { row.isNull("ecu") || it.isBlank() }?.let { "ECU $it" }

@Composable internal fun ObdMonitoringIndicator(prefs: GarageAidPreferences, onOpen: (String)->Unit) {
    val active by ObdMonitoringService.active.collectAsState()
    val context=LocalContext.current
    val origin=remember(active,prefs.accountKey) { active?.let { id -> ObdTelemetry(context,prefs.accountKey).use { store -> store.session(id)?.optString("dialog") } } }
    if(active!=null && origin!=null) Surface(color=MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Text("OBD monitoring enabled",Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
            TaskAction(onClick={onOpen(origin)}, label = "Open", primary = false)
            TaskAction(onClick={ObdMonitoringService.stop(context)}, label = "Stop", primary = false)
        }
    }
}
