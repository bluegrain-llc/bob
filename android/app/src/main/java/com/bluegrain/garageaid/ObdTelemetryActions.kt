package com.bluegrain.garageaid

import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal object ObdTelemetryActions {
    fun metricsView(store: ObdTelemetry, dialog: String, session: String, panel: ObdMetricPanel): JSONObject =
        store.views(dialog).lastOrNull {
            it.getString("session_id") == session && it.optString("panel_id") == panel.id &&
                it.optString("lens") == ObdLens.SIGNALS.name
        } ?: store.view(dialog, session, "summary", panel.requests)

    fun focusMetrics(store: ObdTelemetry, view: JSONObject, panel: ObdMetricPanel, cursor: Long, before: Long) {
        view.put("requests", JSONArray(panel.requests)).put("lens", ObdLens.SIGNALS.name)
            .put("panel_id", panel.id).remove("signal_group")
        focusWindow(store, view, cursor, before)
    }

    fun focusWindow(store: ObdTelemetry, view: JSONObject, cursor: Long, before: Long) {
        if (cursor > 0) view.put("selected_seq", cursor) else view.remove("selected_seq")
        view.remove("cutoff_seq")
        if (before == Long.MAX_VALUE) view.remove("before_seq") else view.put("before_seq", before)
        store.focus(view)
    }

    fun comparisonRows(store: ObdTelemetry, id: String, previous: String): List<JSONObject> {
        val car = store.vehicle(id) ?: return emptyList()
        if (previous.isBlank() || previous == id || store.vehicle(previous)?.id != car.id) return emptyList()
        val checks = store.checks(previous, 0, Long.MAX_VALUE)
        if (ObdPresentation.hasMismatch(checks)) return emptyList()
        return SavedReadingsModel.rows(store.page(previous))
    }

    private fun visibleRows(rows: List<JSONObject>, panels: List<ObdMetricPanel>): List<JSONObject> {
        val requests = panels.flatMap { it.requests }.toSet()
        return rows.filter { row ->
            val request = row.optString("request")
            request in requests || ObdMetricsModel.selection(listOf(request)).isEmpty()
        }
    }

    /** A local button uses the same acquisition path as an explicit assistant read. */
    suspend fun readFromPhone(context: Context, prefs: GarageAidPreferences): String {
        val account = prefs.accountKey
        val dialog = withContext(Dispatchers.IO) {
            LocalLibrary(context, prefs, account).use { library ->
                prefs.selectedDialog?.let { library.index.session(it) }?.takeIf { !it.closed && !it.configuration }?.id
                    ?: library.newSession(UiCatalog.METRICS).id
            }
        }
        check(prefs.accountKey == account) { "The account changed. Open OBD again." }
        prefs.moveNewDraft(dialog, account)
        prefs.selectedDialog = dialog
        execute(context, prefs, dialog, "obd.read", JSONObject().put("format", "table"))
        return dialog
    }

    fun before(view: JSONObject): Long = minOf(
        view.optLong("before_seq", Long.MAX_VALUE),
        view.optLong("cutoff_seq", Long.MAX_VALUE - 1).coerceAtMost(Long.MAX_VALUE - 1) + 1,
    )

    fun page(store: ObdTelemetry, view: JSONObject): List<JSONObject> {
        val page=store.page(view.getString("session_id"),before(view))
        return (0 until page.length()).map { page.getJSONObject(it) }
    }
    private fun compact(store: ObdTelemetry, id: String, page: List<JSONObject>, panels: List<ObdMetricPanel>): JSONObject {
        val matching = visibleRows(page, panels)
        // The UI holds the whole window on any mismatch, including one outside the compact tail.
        val checks = windowChecks(store, id, page)
        return ObdAiEvidence.window(matching, checks).put("session_id",id)
            .put("vehicle",store.vehicle(id)?.identityJson() ?: JSONObject.NULL)
            .put("as_of",java.time.Instant.now().toString())
    }
    private fun windowChecks(store: ObdTelemetry, id: String, rows: List<JSONObject>): JSONArray =
        if (rows.isEmpty()) JSONArray() else store.checks(id,rows.first().getLong("seq"),rows.last().getLong("seq"))

    private fun shared(store: ObdTelemetry, view: JSONObject, definitions: List<ObdMetricPanel>): JSONObject {
        val id = view.getString("session_id")
        val rows = page(store, view)
        val panels = ObdMetricPanel.matching(view, rows, definitions)
        val selected = view.optLong("selected_seq").takeIf { it > 0 }?.let { store.sample(id, it) }
            ?.takeIf { visibleRows(listOf(it), panels).isNotEmpty() }
        val data = compact(store, id, rows, panels)
            .put("panels", JSONArray(panels.map { JSONObject().put("id", it.id).put("title", it.title) }))
            .put("selected_sample", selected?.let(ObdAiEvidence::sample) ?: JSONObject.NULL)
            .put("selected_sample_checks", selected?.let { store.checks(id,it.getLong("seq"),it.getLong("seq")) } ?: JSONArray())
        view.optString("comparison_session").takeIf { it.isNotBlank() }?.let { previous ->
            val vehicle = store.vehicle(id)
            if (vehicle != null && previous != id && store.vehicle(previous)?.id == vehicle.id) {
                val before = store.samples(previous).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                val after = visibleRows(rows, panels)
                val blocked = data.getBoolean("window_has_decoder_mismatch") ||
                    store.checks(previous,0,Long.MAX_VALUE).let { a -> (0 until a.length()).any { a.getJSONObject(it).optString("status") == "decoder_mismatch" } }
                val comparison = ObdAiEvidence.comparison(before,after,blocked).put("session_id",previous).put("vehicle",vehicle.identityJson())
                val pairs = comparison.getJSONArray("pairs")
                for ((side,session) in listOf("before" to previous,"after" to id)) {
                    val checks = JSONArray()
                    for (i in 0 until pairs.length()) {
                        val seq = pairs.getJSONObject(i).getJSONObject(side).getLong("seq")
                        val sampleChecks = store.checks(session,seq,seq)
                        for (j in 0 until sampleChecks.length()) checks.put(sampleChecks.getJSONObject(j))
                    }
                    comparison.put("${side}_checks",checks)
                }
                data.put("comparison",comparison)
            } else data.put("comparison",JSONObject().put("status","unavailable_or_different_vehicle"))
        }
        return data
    }
    fun context(context: Context,prefs: GarageAidPreferences,dialog: String?): JSONObject = ObdTelemetry(context,prefs.accountKey).use { store ->
        val preferences = ObdMetricPreferences(context, prefs.accountKey)
        val panels = ObdMetricPanel.all(preferences.layouts())
        val view=dialog?.let { store.views(it).maxByOrNull { v -> ObdTelemetry.focusOrder(v) } }
        val sessions = store.sessions().let { rows -> org.json.JSONArray().also { safe ->
            for (i in 0 until rows.length()) safe.put(obdSessionTransport(rows.getJSONObject(i)))
        } }
        JSONObject().put("working_vehicle", runCatching { VehicleStore(context,prefs.accountKey).workingVehicle(prefs)?.identityJson() }.getOrNull() ?: JSONObject.NULL).put("active_session",ObdMonitoringService.active.value ?: JSONObject.NULL).put("sessions",sessions)
            .put("focused_view",view ?: JSONObject.NULL).put("visible_data",view?.let { shared(store,it,panels) } ?: JSONObject.NULL)
            .put("car_knowledge", CarKnowledgeActions.context(context, prefs))
            .put("metric_dashboard", preferences.context())
    }
    suspend fun execute(context: Context,prefs: GarageAidPreferences,dialog: String,name: String,args: JSONObject,
        createRecordingDialog: Boolean = false, viewRevision: Long = prefs.appViewRevision,
        loadWorkingVehicle: suspend () -> ObdVehicle? = {
            withContext(Dispatchers.IO) { VehicleStore(context,prefs.accountKey).workingVehicle(prefs) }
        }): JSONObject =
        ObdTelemetry(context,prefs.accountKey).use { store ->
        val panels = ObdMetricPanel.all(ObdMetricPreferences(context, prefs.accountKey).layouts())
        if (name == "obd.query") {
            val id = args.getString("session_id")
            check(store.isSaved(id)) { "No saved OBD session with this ID" }
            val before = if (args.isNull("before_seq") || args.getLong("before_seq") == 0L) Long.MAX_VALUE else args.getLong("before_seq")
            require(before > 0)
            val limit = args.getInt("limit").also { require(it in 1..100) }
            val rows = store.page(id,before).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            val focus = store.views(dialog).filter { it.optString("session_id") == id }.maxByOrNull(ObdTelemetry::focusOrder)
            val matching = ObdMetricPanel.matching(focus ?: JSONObject(), rows, panels)
            val result = ObdAiEvidence.window(visibleRows(rows, matching), windowChecks(store,id,rows), limit)
                .put("panels", JSONArray(matching.map { JSONObject().put("id", it.id).put("title", it.title) }))
            val samples = result.getJSONArray("samples")
            val next = if (samples.length() > 0) samples.getJSONObject(0).getLong("seq") else rows.firstOrNull()?.getLong("seq")
            return@use result.put("session_id",id).put("vehicle",store.vehicle(id)?.identityJson() ?: JSONObject.NULL)
                .put("next_before_seq", if (next != null && store.page(id,next).length() > 0) next else JSONObject.NULL)
                .put("state","saved_evidence_only")
        }
        val requested=args.optJSONArray("requests") ?: JSONArray()
        require(requested.length()<=24)
        if(name=="obd.monitor") require(args.getString("operation") in setOf("start","update","stop"))
        val metrics=(0 until requested.length()).map { id -> ObdPlan.metrics.single { it.request==requested.getString(id) } }.distinct()
        val supplied=args.optString("session_id").takeIf { it.isNotBlank() }
        val newAcquisition = name == "obd.read" || name == "obd.monitor" && args.optString("operation") == "start"
        val car = if (newAcquisition && ObdMonitoringService.active.value == null) try {
            loadWorkingVehicle()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            GarageAidRuntime.status("Saved cars could not be loaded. This OBD session will remain unassigned.")
            null
        } else null
        check(viewRevision == prefs.appViewRevision) { "The app view changed. Review the adapter before starting a read." }
        val focusedSession = if (name == "obd.present") store.views(dialog).maxByOrNull { ObdTelemetry.focusOrder(it) }?.getString("session_id") else null
        val id=supplied ?: focusedSession ?: ObdMonitoringService.active.value
        if(name=="obd.monitor" && args.getString("operation")=="stop") {
            check(id!=null) { "No OBD session is selected" }
            if(ObdMonitoringService.active.value==null) return@use JSONObject().put("session_id",id).put("state","not_monitoring")
            check(id==ObdMonitoringService.active.value) { "A different monitoring session is active" }
            ObdMonitoringService.stop(context)
            return@use JSONObject().put("session_id",id).put("state","stopping")
        }
        if(name=="obd.monitor" && args.getString("operation")=="update") check(ObdMonitoringService.active.value!=null) { "No active session to update" }
        if(supplied!=null && name in setOf("obd.read","obd.monitor") && ObdMonitoringService.active.value!=null) check(supplied==ObdMonitoringService.active.value) { "A different OBD session is active" }
        var stream=id
        if(name=="obd.read" || name=="obd.monitor") {
            if(metrics.isNotEmpty()) ObdMonitoringService.selectedMetrics.value=if(ObdMonitoringService.active.value!=null && (name=="obd.read" || args.optString("operation")=="start")) (ObdMonitoringService.selectedMetrics.value+metrics).distinct() else metrics
            else if(ObdMonitoringService.active.value==null) ObdMonitoringService.selectedMetrics.value=ObdMonitoringService.defaultMetrics
            if(ObdMonitoringService.active.value==null) {
                // Resolve only for an explicit read. Keep a saved device selected;
                // the CX-profile correction uses Classic on that same address.
                val automatic = if (ObdBluetooth.permitted(context) && (prefs.appView != AppView.WORKSHOP || prefs.obdBluetoothAddress.isNotBlank())) ObdDrivers.classicReadCandidate(
                    prefs.obdTransport, prefs.obdBluetoothAddress, prefs.obdHost, prefs.obdPairingPending.isNotBlank(),
                    runCatching { ObdBluetooth.paired(context) }.getOrDefault(emptyList()), ObdDrivers.catalog(context)) else null
                val needsSetup=automatic == null && when(prefs.obdTransport) {
                    "classic","ble" -> !ObdBluetooth.permitted(context) || prefs.obdBluetoothAddress.isBlank()
                    "usb" -> ObdUsb.inventory(context).filter { it.profile!=null && it.permitted }.let { rows ->
                        if (prefs.appView == AppView.WORKSHOP || prefs.obdUsbIdentity != null) rows.none { it.identity == prefs.obdUsbIdentity } else rows.size != 1
                    }
                    "tcp", "udp" -> !TaskReadiness.tcpConfigured(prefs.obdHost, prefs.obdPort)
                    else -> true
                }
                if(needsSetup) {
                    GarageAidRuntime.state.value=GarageAidRuntime.state.value.copy(
                        navigationRequest=NavigationRequest("obd", explicit = false, viewRevision = viewRevision))
                    throw ObdTransportException("Select your adapter and allow Android access in OBD setup. Your conversation stays open.")
                }
                stream=store.create(dialog,car,requireMetric=name=="obd.monitor")
                try {
                    ObdMonitoringService.start(context,dialog,stream,once=name=="obd.read",automaticClassicAddress=automatic?.address,
                        createDialog=createRecordingDialog)
                } catch (e: Exception) {
                    store.finish(stream,"interrupted")
                    throw e
                }
                repeat(15) { if(ObdMonitoringService.active.value==null) delay(100) }
            } else {
                stream=ObdMonitoringService.active.value
                if(name=="obd.monitor") ObdMonitoringService.start(context,dialog,checkNotNull(stream))
            }
        }
        check(stream!=null && store.session(stream)!=null) { "No saved OBD session. Request a reading first" }
        val format=args.optString("format","summary")
        require(format in setOf("graph","table","summary"))
        val previous = if (name == "obd.present") store.views(dialog).filter { it.getString("session_id") == stream }.maxByOrNull { ObdTelemetry.focusOrder(it) } else null
        val view = previous?.let { JSONObject(it.toString()) } ?: JSONObject().put("session_id",stream)
        view.put("format",format)
        if (name != "obd.present" || !args.isNull("requests") || previous == null) {
            view.put("requests",JSONArray(metrics.map { it.request }))
            view.remove("signal_group")
            view.remove("panel_id")
        }
        args.optJSONObject("focus")?.let { applyFocus(store,view,it,panels) }
        if (previous == null) {
            val saved = store.view(dialog,stream,format,metrics.map { it.request })
            view.put("id",saved.getString("id"))
        }
        store.focus(view)
        JSONObject().put("view",view).put("data",shared(store,view,panels)).put("state",if(name=="obd.present")"saved_evidence_only" else if(ObdMonitoringService.active.value==stream)"monitoring_requested" else "saved")
    }

    private fun applyFocus(store: ObdTelemetry, view: JSONObject, focus: JSONObject, panels: List<ObdMetricPanel>) {
        val allowed = setOf("lens","audience","before_seq","selected_seq","comparison_session","panel_id")
        require(focus.keys().asSequence().all { it in allowed })
        if (!focus.isNull("lens")) {
            val lens = ObdLens.valueOf(focus.getString("lens")).name
            if (view.optString("lens") != lens) view.remove("capture_selection")
            view.put("lens",lens)
        }
        if (!focus.isNull("panel_id")) {
            val panel = panels.firstOrNull { it.id == focus.getString("panel_id") }
                ?: error("Choose a built-in Metrics panel or an existing metrics layout.")
            view.put("panel_id", panel.id).put("requests", JSONArray(panel.requests)).remove("signal_group")
            if (focus.isNull("lens")) view.put("lens", ObdLens.SIGNALS.name)
        }
        if (!focus.isNull("audience")) view.put("audience",focus.getString("audience").also { require(it in setOf("owner","mechanic")) })
        if (!focus.isNull("before_seq")) {
            val before = focus.getLong("before_seq").also { require(it >= 0) }
            view.remove("cutoff_seq"); view.remove("selected_seq")
            if (before == 0L) view.remove("before_seq") else view.put("before_seq",before)
        }
        if (!focus.isNull("selected_seq")) {
            val seq = focus.getLong("selected_seq").also { require(it >= 0) }
            if (seq == 0L) { view.remove("selected_seq"); view.remove("cutoff_seq") }
            else {
                check(store.sample(view.getString("session_id"),seq) != null) { "No sample at this sequence in this session" }
                val rows = page(store,view)
                if (rows.none { it.getLong("seq") == seq }) {
                    view.remove("cutoff_seq")
                    view.put("before_seq",seq+1)
                }
                view.put("selected_seq",seq).put("cutoff_seq",page(store,view).last().getLong("seq"))
            }
        }
        if (!focus.isNull("comparison_session")) {
            val id = focus.getString("comparison_session")
            if (id.isEmpty()) view.remove("comparison_session") else {
                val vehicle = store.vehicle(view.getString("session_id"))
                check(vehicle != null && id != view.getString("session_id") && store.vehicle(id)?.id == vehicle.id) { "Comparison requires another saved session for the same car" }
                view.put("comparison_session",id)
            }
        }
    }
}
