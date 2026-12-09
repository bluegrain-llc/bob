package com.bluegrain.garageaid

import android.content.Context
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

internal object ObdTelemetryActions {
    fun page(store: ObdTelemetry, view: JSONObject): List<JSONObject> {
        val before=minOf(view.optLong("before_seq",Long.MAX_VALUE),if(view.has("cutoff_seq")) view.getLong("cutoff_seq")+1 else Long.MAX_VALUE)
        val page=store.page(view.getString("session_id"),before)
        return (0 until page.length()).map { page.getJSONObject(it) }
    }
    fun compact(store: ObdTelemetry, id: String, view: JSONObject?=null): JSONObject {
        val page=view?.let { page(store,it) } ?: store.page(id).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val requests=view?.optJSONArray("requests")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        val matching=page.filter { requests.isEmpty() || it.optString("request") in requests || it.has("faults") || !it.has("request") }
        val rows=JSONArray(matching.takeLast(40))
        for(i in 0 until rows.length()) {
            rows.getJSONObject(i).remove("raw_reply")
            rows.getJSONObject(i).optJSONObject("adapter_evidence")?.let { evidence ->
                evidence.remove("wire_reply_base64"); evidence.remove("wire_command_base64")
            }
        }
        return JSONObject().put("session_id",id).put("vehicle",store.session(id)?.optJSONObject("vehicle") ?: JSONObject.NULL).put("samples",rows).put("checks",if(rows.length()>0)store.checks(id,rows.getJSONObject(0).getLong("seq"),rows.getJSONObject(rows.length()-1).getLong("seq")) else JSONArray()).put("page_sample_count",matching.size).put("truncated",matching.size>40).put("as_of",java.time.Instant.now().toString())
    }
    fun context(context: Context,prefs: GarageAidPreferences,dialog: String?): JSONObject = ObdTelemetry(context,prefs.accountKey).use { store ->
        val view=dialog?.let { store.views(it).maxByOrNull { v -> v.optLong("revision") } }
        JSONObject().put("working_vehicle", runCatching { ObdCaptureStore(context,prefs.accountKey).workingVehicle(prefs)?.json() }.getOrNull() ?: JSONObject.NULL).put("active_session",ObdMonitoringService.active.value ?: JSONObject.NULL).put("sessions",store.sessions())
            .put("focused_view",view ?: JSONObject.NULL).put("visible_data",view?.let { compact(store,it.getString("session_id"),it).put("selected_sample",if(it.has("selected_seq")) store.sample(it.getString("session_id"),it.getLong("selected_seq")) else JSONObject.NULL) } ?: JSONObject.NULL)
    }
    suspend fun execute(context: Context,prefs: GarageAidPreferences,dialog: String,name: String,args: JSONObject): JSONObject = ObdTelemetry(context,prefs.accountKey).use { store ->
        val requested=args.optJSONArray("requests") ?: JSONArray()
        require(requested.length()<=24)
        if(name=="obd.monitor") require(args.getString("operation") in setOf("start","update","stop"))
        val metrics=(0 until requested.length()).map { id -> ObdPlan.metrics.single { it.request==requested.getString(id) } }.distinct()
        val supplied=args.optString("session_id").takeIf { it.isNotBlank() }
        val car = ObdCaptureStore(context,prefs.accountKey).workingVehicle(prefs)
        val id=supplied ?: ObdMonitoringService.active.value ?: car?.let { store.sessionsFor(it).firstOrNull()?.getString("id") }
        if(name=="obd.monitor" && args.getString("operation")=="stop") {
            check(id!=null) { "No OBD session is selected" }
            if(ObdMonitoringService.active.value==null) return@use JSONObject().put("session_id",id).put("state","not_monitoring")
            check(id==ObdMonitoringService.active.value) { "A different monitoring session is active" }
            ObdMonitoringService.stop(context)
            return@use JSONObject().put("session_id",id).put("state","stopping")
        }
        if(name=="obd.read" || name=="obd.monitor") {
            if(car==null && name=="obd.monitor") {
                GarageAidRuntime.state.value=GarageAidRuntime.state.value.copy(navigationRequest=NavigationRequest("vehicles"))
                throw ObdTransportException("Choose your working vehicle in Vehicles before starting OBD. No reading was started.")
            }
            ObdMonitoringService.active.value?.let { active ->
                check(store.vehicle(active) == car) { "Monitoring belongs to another vehicle. Stop it before starting work on this vehicle." }
            }
        }
        if(name=="obd.monitor" && args.getString("operation")=="update") check(ObdMonitoringService.active.value!=null) { "No active session to update" }
        if(supplied!=null && name in setOf("obd.read","obd.monitor") && ObdMonitoringService.active.value!=null) check(supplied==ObdMonitoringService.active.value) { "A different OBD session is active" }
        var stream=id
        if(name=="obd.read" || name=="obd.monitor") {
            if(metrics.isNotEmpty()) ObdMonitoringService.selectedMetrics.value=if(ObdMonitoringService.active.value!=null && (name=="obd.read" || args.optString("operation")=="start")) (ObdMonitoringService.selectedMetrics.value+metrics).distinct() else metrics
            else if(ObdMonitoringService.active.value==null) ObdMonitoringService.selectedMetrics.value=ObdMonitoringService.defaultMetrics
            if(ObdMonitoringService.active.value==null) {
                // Only an explicit read may use one unambiguous paired OBD candidate.
                // A saved endpoint always wins; failed saved connections never switch devices.
                val hasSavedEndpoint = prefs.obdBluetoothAddress.isNotBlank() || prefs.obdHost.isNotBlank() || prefs.obdTransport == "usb"
                val automatic = if (!hasSavedEndpoint && prefs.obdPairingPending.isBlank() && ObdBluetooth.permitted(context))
                    ObdDrivers.automaticClassic(runCatching { ObdBluetooth.paired(context) }.getOrDefault(emptyList()), ObdDrivers.catalog(context)) else null
                val needsSetup=automatic == null && when(prefs.obdTransport) {
                    "classic","ble" -> !ObdBluetooth.permitted(context) || prefs.obdBluetoothAddress.isBlank()
                    "usb" -> ObdUsb.inventory(context).count { it.profile!=null && it.permitted }!=1
                    "tcp" -> prefs.obdPort !in 1..65535 || !Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}").matches(prefs.obdHost) || prefs.obdHost.split('.').any { it.toIntOrNull() !in 0..255 }
                    else -> true
                }
                if(needsSetup) {
                    GarageAidRuntime.state.value=GarageAidRuntime.state.value.copy(navigationRequest=NavigationRequest("obd"))
                    throw ObdTransportException("Select your adapter and allow Android access in OBD setup. Your conversation stays open.")
                }
                stream=store.create(dialog,car)
                ObdMonitoringService.start(context,dialog,stream,once=name=="obd.read",automaticClassicAddress=automatic?.address)
                repeat(15) { if(ObdMonitoringService.active.value==null) delay(100) }
            } else {
                stream=ObdMonitoringService.active.value
                if(name=="obd.monitor") ObdMonitoringService.start(context,dialog,checkNotNull(stream))
            }
        }
        check(stream!=null && store.session(stream)!=null) { "No saved OBD session. Request a reading first" }
        val format=args.optString("format","summary")
        require(format in setOf("graph","table","summary"))
        val view=store.view(dialog,stream,format,metrics.map { it.request })
        JSONObject().put("view",view).put("data",compact(store,stream,view)).put("state",if(ObdMonitoringService.active.value==stream)"monitoring_requested" else "saved")
    }
}
