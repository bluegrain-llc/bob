package com.bluegrain.garageaid

import com.bluegrain.garageaid.ui.phone.ObdEvidenceWorkspace

import android.content.Context
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ObdAiEvidenceDeviceTest {
    @Test fun openWorkspaceFollowsAssistantToAnotherSessionOfTheSameCar() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val settings = context.getSharedPreferences("garageaid",Context.MODE_PRIVATE)
        val original = settings.all.toMap()
        val runtime = GarageAidRuntime.state.value
        val prefs = GarageAidPreferences(context)
        var activity: MainActivity? = null
        try {
            prefs.serverUrl = "http://127.0.0.1:19891"
            prefs.token = "obd-workspace-fixture-${UUID.randomUUID()}"
            prefs.finishSetup()
            val vehicle = ObdVehicle(UUID.randomUUID().toString(),"Workspace fixture","Ford-Explorer",2015)
            ObdCaptureStore(context,prefs.accountKey).saveVehicles(listOf(vehicle))
            prefs.workingVehicleId = vehicle.id
            GarageAidRuntime.state.value = GarageAidState(running=true,mode=ListeningMode.ASLEEP)
            ObdTelemetry(context,prefs.accountKey).use { store ->
                val dialog = UUID.randomUUID().toString()
                fun session(car: ObdVehicle, value: Int): String = store.create(dialog,car).also { id ->
                    store.append(id,JSONObject().put("request","0105").put("ecu","7E8").put("segment",1)
                        .put("observed_at","2026-12-08T12:00:00Z").put("status","reply_retained_unverified")
                        .put("reading",JSONObject().put("value",value).put("unit","celsius").put("status","decoded")))
                    store.state(id,"complete")
                }
                val first = session(vehicle,70)
                val second = session(vehicle,90)
                val other = session(vehicle.copy(id=UUID.randomUUID().toString()),99)
                store.focus(store.view(dialog,first,"summary",listOf("0105")).put("lens","SIGNALS"))
                val opened = instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
                activity = opened
                instrumentation.runOnMainSync { opened.setContent { MaterialTheme { ObdEvidenceWorkspace(prefs,vehicle,{}) {} } } }
                val device = UiDevice.getInstance(instrumentation)
                assertTrue(device.wait(Until.hasObject(By.text("Read once")),5_000))
                repeat(8) {
                    if (!device.hasObject(By.text("70.00 °C"))) runCatching {
                        device.findObjects(By.scrollable(true)).firstOrNull()?.scroll(androidx.test.uiautomator.Direction.DOWN,0.2f)
                    }
                }
                assertTrue(device.wait(Until.hasObject(By.text("70.00 °C")),5_000))
                fun args(id: String) = JSONObject().put("session_id",id).put("requests",JSONObject.NULL).put("format","summary")
                    .put("focus",JSONObject().put("lens","SIGNALS"))
                ObdTelemetryActions.execute(context,prefs,dialog,"obd.present",args(second))
                assertTrue(device.wait(Until.hasObject(By.text("90.00 °C")),5_000))
                assertEquals(second,store.focusedVehicleView(vehicle)!!.getString("session_id"))
                assertFalse(device.hasObject(By.text("70.00 °C")))
                ObdTelemetryActions.execute(context,prefs,dialog,"obd.present",args(other))
                assertEquals(second,store.focusedVehicleView(vehicle)!!.getString("session_id"))
            }
        } finally {
            activity?.let { opened -> instrumentation.runOnMainSync { opened.finish() } }
            settings.edit().clear().apply {
                original.forEach { (key,value) -> when(value) {
                    is String -> putString(key,value)
                    is Boolean -> putBoolean(key,value)
                    is Int -> putInt(key,value)
                    is Long -> putLong(key,value)
                    is Float -> putFloat(key,value)
                } }
            }.commit()
            GarageAidRuntime.state.value = runtime
        }
    }

    @Test fun savedQueriesAndFocusShareEvidenceWithoutAcquisitionOrUpload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val settings = context.getSharedPreferences("garageaid",Context.MODE_PRIVATE)
        val original = settings.all.toMap()
        val prefs = GarageAidPreferences(context)
        try {
            prefs.token = "obd-evidence-fixture-${UUID.randomUUID()}"
            val vehicle = ObdVehicle(UUID.randomUUID().toString(),"Evidence fixture","Ford-Explorer",2015)
            ObdCaptureStore(context,prefs.accountKey).saveVehicles(listOf(vehicle))
            prefs.workingVehicleId = vehicle.id
            val dialog = UUID.randomUUID().toString()
            val activeBefore = ObdMonitoringService.active.value
            ObdTelemetry(context,prefs.accountKey).use { store ->
                val earlier = store.create(dialog,vehicle)
                val current = store.create(dialog,vehicle)
                val other = store.create(dialog,vehicle.copy(id=UUID.randomUUID().toString()))
                fun row(value: Int) = JSONObject().put("request","0105").put("ecu","7E8").put("protocol",6)
                    .put("decoder_version","source-v1").put("observed_at","2026-12-08T12:00:00Z")
                    .put("raw_reply","7E8 03 41 05 82").put("reading",JSONObject().put("value",value).put("unit","celsius").put("status","decoded"))
                store.append(earlier,row(80))
                store.saveChecks(earlier,JSONArray().put(JSONObject().put("seq",1).put("version","review").put("status","source_unavailable")))
                for (i in 1..620) store.append(current,row(90))
                val view = store.view(dialog,current,"graph",listOf("0105"))
                val sessions = store.sessions().toString()
                val beforeViews = store.views(dialog).map { it.toString() }
                val query = JSONObject().put("session_id",current).put("before_seq",JSONObject.NULL).put("limit",40)
                val latest = ObdTelemetryActions.execute(context,prefs,dialog,"obd.query",query)
                assertEquals(581,latest.getJSONArray("samples").getJSONObject(0).getInt("seq"))
                assertEquals(581,latest.getInt("next_before_seq"))
                // A later arrival must not shift or duplicate the next historical page.
                store.append(current,row(91))
                val page = ObdTelemetryActions.execute(context,prefs,dialog,"obd.query",query.put("before_seq",581))
                assertEquals(580,page.getJSONArray("samples").getJSONObject(39).getInt("seq"))
                assertEquals(beforeViews,store.views(dialog).map { it.toString() })
                assertEquals(sessions,store.sessions().toString())
                assertEquals(activeBefore,ObdMonitoringService.active.value)
                assertFalse(page.toString().contains("raw_reply"))

                val focus = JSONObject().put("lens","COMPARE").put("audience","mechanic").put("before_seq",0)
                    .put("selected_seq",5).put("comparison_session",earlier)
                val args = JSONObject().put("session_id",current).put("requests",JSONArray().put("0105")).put("format","table").put("focus",focus)
                val shown = ObdTelemetryActions.execute(context,prefs,dialog,"obd.present",args)
                assertEquals(view.getString("id"),shown.getJSONObject("view").getString("id"))
                val shared = ObdTelemetryActions.context(context,prefs,dialog)
                assertEquals("COMPARE",shared.getJSONObject("focused_view").getString("lens"))
                assertEquals("mechanic",shared.getJSONObject("focused_view").getString("audience"))
                val data = shared.getJSONObject("visible_data")
                assertEquals(5,data.getJSONObject("selected_sample").getInt("seq"))
                assertFalse(data.getJSONObject("selected_sample").has("raw_reply"))
                val pair = data.getJSONObject("comparison").getJSONArray("pairs").getJSONObject(0)
                assertEquals(80,pair.getJSONObject("before").getJSONObject("reading").getInt("value"))
                assertEquals(90,pair.getJSONObject("after").getJSONObject("reading").getInt("value"))
                assertEquals("source_unavailable",data.getJSONObject("comparison").getJSONArray("before_checks").getJSONObject(0).getString("status"))

                val preserved = ObdTelemetryActions.execute(context,prefs,dialog,"obd.present",JSONObject()
                    .put("session_id","").put("requests",JSONObject.NULL).put("format","graph").put("focus",JSONObject.NULL)).getJSONObject("view")
                assertEquals(view.getString("id"),preserved.getString("id"))
                assertEquals("COMPARE",preserved.getString("lens"))
                assertEquals("0105",preserved.getJSONArray("requests").getString(0))
                assertEquals(5,preserved.getInt("selected_seq"))

                val newer = ObdTelemetryActions.execute(context,prefs,dialog,"obd.present",JSONObject()
                    .put("session_id",current).put("requests",JSONObject.NULL).put("format","graph")
                    .put("focus",JSONObject().put("selected_seq",600)))
                assertEquals(600,newer.getJSONObject("view").getInt("selected_seq"))
                assertEquals(600,newer.getJSONObject("view").getInt("cutoff_seq"))
                assertEquals(600,ObdTelemetryActions.page(store,newer.getJSONObject("view")).last().getInt("seq"))
                assertEquals(600,newer.getJSONObject("data").getJSONObject("selected_sample").getInt("seq"))
                assertEquals(600,newer.getJSONObject("data").getInt("window_last_seq"))
                assertEquals("mechanic",newer.getJSONObject("view").getString("audience"))
                ObdTelemetryActions.execute(context,prefs,dialog,"obd.present",JSONObject()
                    .put("session_id",current).put("requests",JSONObject.NULL).put("format","graph")
                    .put("focus",JSONObject().put("selected_seq",5)))

                val pinned = store.savedView(view.getString("id"))!!.toString()
                try {
                    ObdTelemetryActions.execute(context,prefs,dialog,"obd.present",args.put("focus",JSONObject().put("comparison_session",other)))
                    fail("Cross-car comparison was accepted")
                } catch (_: IllegalStateException) { }
                assertEquals(pinned,store.savedView(view.getString("id"))!!.toString())
                store.saveChecks(current,JSONArray().put(JSONObject().put("seq",1).put("version","review").put("status","decoder_mismatch"))
                    .put(JSONObject().put("seq",5).put("version","review").put("status","source_unavailable")))
                val checked = ObdTelemetryActions.context(context,prefs,dialog).getJSONObject("visible_data")
                assertTrue(checked.getBoolean("window_has_decoder_mismatch"))
                assertEquals("source_unavailable",checked.getJSONArray("selected_sample_checks").getJSONObject(0).getString("status"))
                assertEquals(0,checked.getJSONObject("comparison").getJSONArray("pairs").length())
                val comparisonSelection = JSONObject().put("capture_id","a".repeat(64)).put("event_index",4).put("status","analysis_requested")
                store.captureSelection(view.getString("id"),ObdLens.COMPARE,comparisonSelection)
                store.captureSelection(view.getString("id"),ObdLens.COMPARE,JSONObject(comparisonSelection.toString()).put("status","analyzed_saved_reply")
                    .put("analysis",ObdAiEvidence.captureAnalysis(JSONObject().put("request","03").put("results",JSONArray()))))
                assertEquals("03",ObdTelemetryActions.context(context,prefs,dialog).getJSONObject("focused_view").getJSONObject("capture_selection").getJSONObject("analysis").getString("request"))

                ObdTelemetryActions.execute(context,prefs,dialog,"obd.present",JSONObject()
                    .put("session_id",current).put("requests",JSONObject.NULL).put("format","table")
                    .put("focus",JSONObject().put("lens","FAULTS")))
                val pending = JSONObject().put("capture_id","a".repeat(64)).put("event_index",4)
                    .put("message_offset",0).put("selected_ecu","7E8").put("status","analysis_requested")
                val beforeRequest = store.savedView(view.getString("id"))!!
                store.captureSelection(view.getString("id"),ObdLens.FAULTS,pending)
                store.focus(beforeRequest.put("audience","owner"))
                val started = store.savedView(view.getString("id"))!!
                assertEquals("analysis_requested",started.getJSONObject("capture_selection").getString("status"))
                val otherView = store.view(dialog,earlier,"graph",emptyList())
                    .put("revision",ObdTelemetry.focusOrder(started)+1)
                store.writableDatabase.execSQL("UPDATE views SET document=? WHERE id=?",arrayOf(otherView.toString(),otherView.getString("id")))
                assertEquals(otherView.getString("id"),ObdTelemetryActions.context(context,prefs,dialog).getJSONObject("focused_view").getString("id"))
                val completed = JSONObject(pending.toString()).put("status","analyzed_saved_reply")
                    .put("analysis",ObdAiEvidence.captureAnalysis(JSONObject().put("request","03").put("results",JSONArray())))
                store.captureSelection(view.getString("id"),ObdLens.FAULTS,completed)
                val retained = store.savedView(view.getString("id"))!!
                assertEquals("analyzed_saved_reply",retained.getJSONObject("capture_selection").getString("status"))
                assertTrue(retained.getLong("revision") > started.getLong("revision"))
                assertEquals(ObdTelemetry.focusOrder(started),ObdTelemetry.focusOrder(retained))
                assertEquals(otherView.getString("id"),ObdTelemetryActions.context(context,prefs,dialog).getJSONObject("focused_view").getString("id"))
                store.focus(started.put("audience","mechanic"))
                val afterToggle = ObdTelemetryActions.context(context,prefs,dialog).getJSONObject("focused_view")
                assertEquals("mechanic",afterToggle.getString("audience"))
                assertEquals("analyzed_saved_reply",afterToggle.getJSONObject("capture_selection").getString("status"))
                val unchanged = store.savedView(view.getString("id"))!!.toString()
                store.captureSelection(view.getString("id"),ObdLens.FAULTS,JSONObject(completed.toString()).put("event_index",9))
                assertEquals(unchanged,store.savedView(view.getString("id"))!!.toString())
                store.captureSelection(view.getString("id"),ObdLens.READINESS,completed)
                assertEquals(unchanged,store.savedView(view.getString("id"))!!.toString())
                prefs.token = "another-account-${UUID.randomUUID()}"
                try {
                    ObdTelemetryActions.execute(context,prefs,dialog,"obd.query",query)
                    fail("Another account's evidence was returned")
                } catch (_: IllegalStateException) { }
                assertEquals(activeBefore,ObdMonitoringService.active.value)
            }
        } finally {
            settings.edit().clear().apply {
                original.forEach { (key,value) -> when(value) {
                    is String -> putString(key,value)
                    is Boolean -> putBoolean(key,value)
                    is Int -> putInt(key,value)
                    is Long -> putLong(key,value)
                    is Float -> putFloat(key,value)
                } }
            }.commit()
        }
    }
}
