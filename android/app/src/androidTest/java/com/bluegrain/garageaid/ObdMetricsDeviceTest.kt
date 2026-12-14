package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ObdMetricsDeviceTest {
    @Test fun conversationCardOpensTheSameMetricPanelAndReading() {
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("garageaidMetricsE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val settings = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val original = settings.all.toMap()
        val runtime = GarageAidRuntime.state.value
        val prefs = GarageAidPreferences(context)
        var activity: android.app.Activity? = null
        try {
            device.wakeUp()
            device.executeShellCommand("wm dismiss-keyguard")
            prefs.saveServer("http://127.0.0.1:19891", "compact-metrics-${java.util.UUID.randomUUID()}")
            prefs.appView = args.getString("metricsAppView")?.let(AppView::valueOf) ?: AppView.PERSONAL
            prefs.finishSetup()
            val dialog = LocalLibrary(context, prefs).use { it.newSession("Compact metrics fixture").id }
            prefs.selectedDialog = dialog
            val firstSampleTime = Instant.now().minusSeconds(182)
            val choices = ObdMetricPreferences(context, prefs.accountKey)
            val layout = ObdMetricLayout(java.util.UUID.randomUUID().toString(), "Road test", listOf("010C", "010B"))
            choices.saveLayouts(listOf(layout))
            choices.saveGraphs(setOf("0106"))
            val session = ObdTelemetry(context, prefs.accountKey).use { store ->
                val session = store.create(dialog)
                store.append(session, JSONObject().put("request", "0100").put("status", "support_evidence")
                    .put("observed_at", firstSampleTime.minusSeconds(2).toString()).put("protocol", 6).put("segment", 1)
                    .put("raw_reply", "7E8 06 41 00 15 30 00 00").put("origin", "simulator"))
                for ((request, status) in listOf("0107" to "unsupported_or_unknown", "0108" to "interrupted")) {
                    val failure = metricSample(request, null, firstSampleTime.minusSeconds(1), 1).put("status", status)
                    failure.remove("reading")
                    store.append(session, failure)
                }
                store.append(session, metricSample("010C", 844.0, firstSampleTime, 1))
                store.append(session, metricSample("010B", 34.0, firstSampleTime, 1))
                store.append(session, metricSample("0104", 19.2, firstSampleTime, 1))
                val older = metricSample("0106", 3.0, firstSampleTime, 1)
                older.getJSONObject("reading").put("source_review_required", true)
                store.append(session, older)
                store.append(session, metricSample("0106", 8.0, firstSampleTime.plusSeconds(1), 1))
                store.state(session, "complete")
                store.view(dialog, session, "summary", listOf("0106", "0107", "0108", "010C", "010B", "0104"))
                store.focus(store.view(dialog, session, "graph", listOf("0106", "0107", "0108"))
                    .put("signal_group", "Fuel / air").put("selected_seq", 7L).put("cutoff_seq", 8L))
                val other = store.create(dialog)
                store.append(other, metricSample("010C", 2000.0, Instant.now(), 1))
                store.state(other, "complete")
                session
            }
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            args.getString("metricsVariant")?.let { variant ->
                assertEquals(variant == "phone", activity.usesPhoneActivities())
            }
            instrumentation.runOnMainSync {
                GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("obd-ask:$dialog"))
            }
            val open = By.desc("Open Fuel & air")
            val graph = By.descStartsWith("Short-term fuel trim bank 1 time graph")
            assertTrue(device.wait(Until.hasObject(open), 12000))
            assertTrue(device.wait(Until.hasObject(graph), 5000))
            assertFalse(device.hasObject(By.text("Long-term fuel trim bank 1")))
            assertTrue("Visible metrics: " + device.findObjects(By.descStartsWith("Metric widget ")).map { it.contentDescription },
                device.hasObject(By.desc("Metric widget Short-term fuel trim bank 2")))
            assertFalse(device.hasObject(By.text("OBD readings")))
            assertFalse(device.hasObject(By.text("Owner")))
            assertFalse(device.hasObject(By.text("Earlier readings")))
            val sourceWarning = By.textStartsWith("Source policies differ")
            assertFalse(device.hasObject(sourceWarning))
            assertFalse(device.hasObject(By.textStartsWith("Last read")))
            assertFalse(device.hasObject(By.text("Support unknown")))
            assertFalse(device.hasObject(By.text("No valid reply")))
            assertFalse(device.hasObject(By.textContains("interrupted")))
            assertEquals(1, device.findObjects(By.text("—")).size)
            val timestamp = DateTimeFormatter.ofPattern("MMM d · HH:mm:ss")
                .withZone(ZoneId.systemDefault()).format(firstSampleTime)
            assertFalse(device.hasObject(By.text(timestamp)))
            val graphTimestamp = DateTimeFormatter.ofPattern("HH:mm:ss")
                .withZone(ZoneId.systemDefault()).format(firstSampleTime)
            assertFalse(device.hasObject(By.text(graphTimestamp)))
            assertNotNull(device.findObject(By.text("3.0")))
            val ecu = By.text("ECU 7E8")
            val help = By.desc("Graph help for Short-term fuel trim bank 1")
            assertFalse(device.hasObject(ecu))
            assertFalse(device.hasObject(By.descContains("ECU 7E8")))
            device.findObject(help).click()
            assertTrue(device.wait(Until.hasObject(ecu), 5000))
            device.findObject(By.text("Close")).click()
            assertTrue(device.wait(Until.gone(ecu), 5000))
            val fourth = By.desc("Metric widget Calculated load")
            if (!device.hasObject(fourth)) {
                val scrollable = device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }
                scrollable?.scroll(androidx.test.uiautomator.Direction.DOWN, 0.35f)
            }
            assertTrue(device.wait(Until.hasObject(fourth), 5000))
            if (!device.hasObject(open)) {
                val scrollable = device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }
                scrollable?.scroll(androidx.test.uiautomator.Direction.UP, 0.35f)
                assertTrue(device.wait(Until.hasObject(open), 5000))
            }
            device.findObject(open).click()
            val full = By.desc("Inspect Short-term fuel trim bank 1")
            assertTrue(device.wait(Until.hasObject(full), 12000))
            assertTrue(device.hasObject(By.text("Fuel & air")))
            assertTrue(device.hasObject(graph))
            assertTrue(device.hasObject(By.text(graphTimestamp)))
            assertTrue(device.hasObject(sourceWarning))
            assertFalse(device.hasObject(ecu))
            assertFalse(device.hasObject(By.descContains("ECU 7E8")))
            device.findObject(help).click()
            assertTrue(device.wait(Until.hasObject(ecu), 5000))
            device.findObject(By.text("Close")).click()
            assertTrue(device.wait(Until.gone(ecu), 5000))
            assertFalse(device.hasObject(By.descStartsWith("Inspect Engine speed")))
            val back = By.desc("Back")
            assertTrue(device.wait(Until.hasObject(back), 5000))
            device.findObject(back).click()
            assertTrue(device.wait(Until.hasObject(open), 12000))
            device.findObject(open).click()
            assertTrue(device.wait(Until.hasObject(full), 12000))
            device.pressBack()
            assertTrue(device.wait(Until.hasObject(open), 12000))
            assertTrue(device.hasObject(By.text("3.0")))
            ObdTelemetry(context, prefs.accountKey).use { store ->
                val named = store.views(dialog).first { it.optString("signal_group") == "Fuel / air" }
                val current = store.views(dialog).first { view ->
                    view.getString("session_id") == named.getString("session_id") && view.optString("format") == "summary"
                }
                store.focus(current)
            }
            assertTrue(device.wait(Until.hasObject(By.text("8.0")), 12000))
            assertTrue(device.hasObject(open))
            val warmup = By.desc("Open Warm-up")
            if (!device.hasObject(warmup)) {
                val x = device.displayWidth / 2
                device.swipe(x, device.displayHeight * 80 / 100, x, device.displayHeight / 3, 24)
                device.waitForIdle()
                if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            }
            assertTrue(device.wait(Until.hasObject(warmup), 5000))
            assertFalse(device.hasObject(By.desc("Open Signals")))
            assertFalse(device.hasObject(By.desc("Open Metrics")))
            val shown = kotlinx.coroutines.runBlocking {
                ObdTelemetryActions.execute(context, prefs, dialog, "obd.present", JSONObject()
                    .put("session_id", session).put("requests", JSONObject.NULL).put("format", "graph")
                    .put("focus", JSONObject().put("panel_id", layout.id)))
            }
            assertEquals(layout.id, shown.getJSONObject("view").getString("panel_id"))
            val visible = shown.getJSONObject("data")
            assertEquals("Road test", visible.getJSONArray("panels").getJSONObject(0).getString("title"))
            assertFalse(SavedReadingsModel.rows(visible.getJSONArray("samples")).any { it.optString("request") == "0106" })
            val custom = By.desc("Open Road test")
            assertTrue(device.wait(Until.hasObject(custom), 12000))
            assertFalse(device.hasObject(open))
            assertTrue(device.hasObject(By.text("34")))
            assertFalse(device.hasObject(By.descStartsWith("Engine speed time graph")))
            device.findObject(custom).click()
            assertTrue(device.wait(Until.hasObject(By.desc("Inspect Engine speed")), 12000))
            assertTrue(device.hasObject(By.text("Road test")))
            assertFalse(device.hasObject(By.descStartsWith("Inspect Short-term fuel trim bank 1")))
        } finally {
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            val edit = settings.edit().clear()
            original.forEach { (key, value) -> when (value) {
                is String -> edit.putString(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
            } }
            edit.commit()
            GarageAidRuntime.state.value = runtime
        }
    }

    @Test fun compactMetricViewsReorderLiveReadingsAndRecordingControl() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidMetricsE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val settings = context.getSharedPreferences("garageaid",Context.MODE_PRIVATE)
        val original = settings.all.toMap()
        val runtime = GarageAidRuntime.state.value
        val oldMetrics = ObdMonitoringService.selectedMetrics.value
        val prefs = GarageAidPreferences(context)
        val variant = InstrumentationRegistry.getArguments().getString("metricsVariant") ?: "phone"
        val appView = InstrumentationRegistry.getArguments().getString("metricsAppView")
            ?.let(AppView::valueOf) ?: AppView.PERSONAL
        val fake = MetricAdapter()
        var account = ""
        fun await(predicate: () -> Boolean) {
            val until = SystemClock.uptimeMillis()+20000
            while(!predicate() && SystemClock.uptimeMillis()<until) Thread.sleep(100)
            assertTrue("Timed out waiting for metrics UI/state",predicate())
        }
        fun find(selector: androidx.test.uiautomator.BySelector): androidx.test.uiautomator.UiObject2 {
            repeat(16) { attempt ->
                val node = device.wait(Until.findObject(selector),1000)
                if(node != null) {
                    try {
                        if(!node.visibleBounds.isEmpty) return node
                    } catch(_: StaleObjectException) {
                        return@repeat
                    }
                }
                runCatching { device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }?.scroll(
                    if(attempt < 8) androidx.test.uiautomator.Direction.DOWN else androidx.test.uiautomator.Direction.UP,.55f) }
                Thread.sleep(200)
            }
            throw AssertionError("Missing $selector")
        }
        fun click(selector: androidx.test.uiautomator.BySelector) {
            find(selector).click(); Thread.sleep(250)
        }
        fun recreate() {
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().single().recreate()
            }
            instrumentation.waitForIdleSync()
        }
        fun capture(name: String) {
            val root = context.getExternalFilesDir(null)!!
            device.takeScreenshot(File(root,"metrics-$variant-$name.png"))
            device.dumpWindowHierarchy(File(root,"metrics-$variant-$name.xml"))
        }
        try {
            device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard")
            prefs.saveServer("http://127.0.0.1:19891","metrics-fixture-${java.util.UUID.randomUUID()}")
            account = prefs.accountKey
            prefs.appView = appView
            prefs.finishSetup(); prefs.workingVehicleId = ""
            prefs.obdTransport = "tcp"; prefs.obdHost = "127.0.0.1"; prefs.obdPort = fake.port
            PhoneActivities.report(context, account, PhoneActivity.VIDEO, "metrics-fixture", ActivityPhase.RECORDING)
            PhoneActivities.report(context, account, PhoneActivity.VIDEO, "metrics-fixture", ActivityPhase.SAVED)
            val dialog = LocalLibrary(context,prefs,account).use { it.newSession("Metrics fixture").id }
            prefs.selectedDialog = dialog
            val selected = listOf("010C","0105","0104","0142","0106","010D")
            val choices = ObdMetricPreferences(context,account)
            choices.saveSelection(selected); choices.saveGraphs(setOf("0105"))
            val id = ObdTelemetry(context,account).use { store ->
                val previous = store.create(dialog)
                store.append(previous,metricSample("0105",42.0,Instant.now().minusSeconds(7200),1))
                store.state(previous,"complete")
                val session = store.create(dialog)
                val base = Instant.now().minusSeconds(100)
                for(request in listOf("0100","0120","0140")) store.append(session,JSONObject().put("request",request).put("status","support_evidence")
                    .put("observed_at",base.toString()).put("protocol",6).put("segment",1).put("raw_reply",fake.reply(request)).put("origin","simulator"))
                repeat(24) { cycle -> (selected + "010F").forEachIndexed { index, request ->
                    val value = when(request) { "010C" -> 1200.0-cycle*15; "0105" -> if(cycle == 8) null else 42.0+cycle*2
                        "010F" -> 19.0 + cycle / 3.0; "0104" -> 19.0+Math.sin(cycle.toDouble()); "0142" -> 14.1; "0106" -> 2.0+Math.sin(cycle*.8); else -> 0.0 }
                    store.append(session,metricSample(request,value,base.plusMillis(cycle*3000L+index*100),1))
                } }
                store.state(session,"complete")
                session
            }
            choices.saveSession(id)
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("diagnostics")) }
            await { device.hasObject(By.text("Metrics")) }
            assertFalse(device.hasObject(By.text("Read and monitor")))
            capture("diagnostics")
            if (context.usesPhoneActivities()) find(By.desc("Video"))
            click(By.text("Metrics"))
            await { device.hasObject(By.text("Warm-up")) }
            assertFalse(device.hasObject(By.desc("Video")))
            assertNull(ObdMonitoringService.active.value)
            assertEquals("Opening the UI must not contact an adapter",0,fake.commands.get())
            Thread.sleep(6500) // Let the isolated account's offline notice finish before visual captures.
            assertFalse(device.hasObject(By.text("Live")))
            assertFalse(device.hasObject(By.text("History")))
            assertFalse("The Metrics menu must not show readings",device.hasObject(By.descStartsWith("Metric widget ")))
            val recording = find(By.desc("Recording"))
            val menuRowWidth = recording.visibleBounds.width()
            assertTrue(recording.visibleBounds.bottom <= find(By.text("Warm-up")).visibleBounds.top)
            assertFalse(device.hasObject(By.text("Selected metrics")))
            assertEquals(menuRowWidth, find(By.desc("Add metrics layout")).visibleBounds.width())
            assertEquals(selected, choices.layouts().single { it.name == "My metrics" }.requests)
            assertFalse(device.hasObject(By.desc("Start OBD recording")))
            assertFalse(device.hasObject(By.textStartsWith("OBD Stopped")))
            capture("menu")
            click(By.desc("Recording"))
            await { device.hasObject(By.desc("Start OBD recording")) }
            val actionBounds = find(By.desc("Start OBD recording")).visibleBounds
            assertTrue("Recording uses the menu row width",kotlin.math.abs(menuRowWidth - actionBounds.width()) <= 1)
            assertTrue(actionBounds.height() >= (80 * context.resources.displayMetrics.density).toInt())
            assertTrue(device.hasObject(By.text("Not recording")))
            assertFalse(device.hasObject(By.text("Warm-up")))
            assertEquals("Opening the Recording page must not contact an adapter",0,fake.commands.get())
            capture("recording-idle")
            device.pressBack()
            await { device.hasObject(By.text("Warm-up")) }
            recreate()
            await { device.hasObject(By.text("Warm-up")) }
            assertFalse("Recreation must keep the Metrics menu",device.hasObject(By.descStartsWith("Metric widget ")))
            click(By.desc("Add metrics layout"))
            await { device.hasObject(By.text("New metrics layout")) }
            await { device.findObjects(By.clazz("android.widget.EditText")).size >= 2 }
            val fields = device.findObjects(By.clazz("android.widget.EditText")).sortedBy { it.visibleBounds.top }
            fields.first().text = "Road test"
            fields.last().text = "airflow"
            click(By.desc("Select Mass airflow"))
            recreate()
            assertTrue(find(By.text("Save layout")).isEnabled)
            capture("new-layout")
            click(By.text("Save layout"))
            await { device.hasObject(By.text("Road test")) }
            assertEquals(listOf("0110"), choices.layouts().single { it.name == "Road test" }.requests)
            assertFalse(device.hasObject(By.text("Not read in this window")))
            assertTrue(device.hasObject(By.desc("Unit: g/s")))
            click(By.desc("Layout options"))
            capture("layout-options")
            click(By.text("Rename"))
            find(By.clazz("android.widget.EditText")).text = "Airflow check"
            await { find(By.clazz("android.widget.EditText")).text == "Airflow check" }
            capture("rename-layout")
            click(By.text("Save name"))
            assertEquals("Airflow check", choices.layouts().single { it.id != "migrated" }.name)
            await { device.hasObject(By.text("Airflow check")) }
            recreate()
            await { device.hasObject(By.text("Airflow check")) }
            device.pressBack()
            await { device.hasObject(By.desc("Airflow check")) }
            click(By.desc("Airflow check"))
            click(By.desc("Layout options"))
            click(By.text("Delete"))
            click(By.text("Cancel"))
            assertTrue(device.hasObject(By.text("Airflow check")))
            click(By.desc("Layout options"))
            click(By.text("Delete"))
            click(By.text("Delete layout"))
            assertFalse(choices.layouts().any { it.name == "Airflow check" })
            assertEquals(selected, choices.selection())
            click(By.desc("My metrics"))
            val engineMode = By.desc("Display mode for Engine speed")
            await { device.hasObject(engineMode) }
            assertFalse(device.hasObject(By.desc("Start OBD recording")))
            assertFalse(device.hasObject(By.textStartsWith("Current · PID")))
            assertFalse(device.hasObject(By.textStartsWith("Graph · PID")))
            assertFalse(device.hasObject(By.textContains("· 23 samples")))
            capture("selected")
            click(engineMode)
            await { find(engineMode).isChecked }
            assertTrue(choices.layouts().single().graphs.contains("010C"))
            assertFalse(choices.graphs().contains("010C"))
            click(By.descStartsWith("Arrange Engine speed"))
            click(By.text("Move down"))
            await { choices.layouts().single().requests.first() == "0105" }
            // Long-press drag is separate from the accessible move menu.
            if(variant == "phone") {
                await {
                    find(By.descStartsWith("Arrange Coolant temperature")).visibleCenter.y <
                        find(By.descStartsWith("Arrange Engine speed")).visibleCenter.y
                }
                find(By.descStartsWith("Arrange Calculated load"))
                val start = device.findObject(By.descStartsWith("Arrange Engine speed")).visibleCenter
                val target = device.findObject(By.descStartsWith("Arrange Calculated load")).visibleCenter
                val down = SystemClock.uptimeMillis()
                fun pointer(action: Int, x: Float, y: Float) {
                    val event = MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    instrumentation.sendPointerSync(event); event.recycle()
                }
                pointer(MotionEvent.ACTION_DOWN,start.x.toFloat(),start.y.toFloat()); Thread.sleep(700)
                repeat(18) { i -> pointer(MotionEvent.ACTION_MOVE,start.x.toFloat(),start.y+(target.y-start.y)*(i+1)/18f);Thread.sleep(24) }
                pointer(MotionEvent.ACTION_UP,start.x.toFloat(),target.y.toFloat())
                await { choices.layouts().single().requests.run { indexOf("010C") > indexOf("0104") } }
            }
            click(By.text("Choose metrics"))
            capture("choose")
            val apply = find(By.text("Apply")).visibleBounds
            assertFalse(device.hasObject(By.desc("Start OBD recording")))
            val choicesGrid = device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }!!
            choicesGrid.scroll(androidx.test.uiautomator.Direction.DOWN,.65f)
            assertEquals(apply, device.findObject(By.text("Apply")).visibleBounds)
            choicesGrid.scroll(androidx.test.uiautomator.Direction.UP,.95f)
            device.waitForIdle(1000)
            val search = find(By.clazz("android.widget.EditText"))
            search.text = "Intake air"
            click(By.desc("Select Intake air temperature"))
            click(By.text("Apply"))
            await { "010F" in choices.layouts().single().requests }
            assertEquals(selected, choices.selection())
            assertEquals(0,fake.commands.get())
            click(By.desc("Inspect Engine speed"))
            val slider = find(By.desc("Shared metric time cursor"))
            assertNotNull(slider)
            val bounds = slider.visibleBounds
            device.click(bounds.left+bounds.width()/3,bounds.centerY())
            await { ObdTelemetry(context,account).use { store -> store.views(dialog).any { it.optLong("selected_seq") > 0 } } }
            capture("inspected-sample")
            device.pressBack()
            await { device.hasObject(By.text("Choose metrics")) }
            for((label,name) in listOf("Warm-up" to "warmup","Fuel & air" to "fuel","Electrical" to "electrical")) {
                device.pressBack()
                await { device.hasObject(By.text("My metrics")) && device.hasObject(By.text("Warm-up")) &&
                    !device.hasObject(By.descStartsWith("Metric widget ")) }
                click(By.text(label))
                val graph = when (name) {
                    "warmup" -> "Temperatures"
                    "fuel" -> "Short-term fuel trim bank 1"
                    else -> "Control module voltage"
                }
                find(By.desc("Graph help for $graph"))
                if (name == "warmup") {
                    val mode = By.desc("Display mode for Temperatures")
                    val plot = By.descStartsWith("Temperatures time graph")
                    assertTrue(find(mode).isChecked)
                    assertNotNull(find(plot))
                    click(mode)
                    assertFalse(find(mode).isChecked)
                    assertFalse(device.hasObject(plot))
                    assertTrue(device.hasObject(By.desc("Unit: °C")))
                    assertFalse(choices.warmupGraph())
                    capture("temperatures-current")
                    recreate()
                    assertFalse(find(mode).isChecked)
                    click(mode)
                    assertNotNull(find(plot))
                    assertTrue(choices.warmupGraph())
                }
                assertFalse(device.hasObject(By.desc("Video")))
                assertFalse(device.hasObject(By.desc("OBD connection settings")))
                if (name == "fuel") {
                    assertFalse(device.hasObject(By.text("0%")))
                    assertFalse(device.hasObject(By.desc("Graph help for Fuel trim")))
                    assertFalse(device.hasObject(By.textStartsWith("Fuel trim shows how much fuel")))
                }
                capture(name)
                click(By.desc("Graph help for $graph"))
                val help = when (name) {
                    "warmup" -> "Coolant temperature uses the solid line."
                    "fuel" -> "Fuel trim shows how much fuel the ECU adds or removes"
                    else -> "The ECU reports its own voltage."
                }
                assertTrue(device.wait(Until.hasObject(By.textStartsWith(help)),5000))
                capture("$name-help")
                if (name == "warmup") device.pressBack() else click(By.text("Close"))
                await { !device.hasObject(By.textStartsWith(help)) }
            }
            click(By.desc("Inspect Control module voltage"))
            assertTrue(device.wait(Until.hasObject(By.desc("Shared metric time cursor")),5000))
            capture("detail")
            device.pressBack()
            recreate()
            await { device.hasObject(By.text("Electrical")) && device.hasObject(By.descStartsWith("Inspect Control module voltage")) }
            assertTrue(choices.layouts().single().graphs.contains("010C"))
            assertFalse(choices.graphs().contains("010C"))
            assertTrue("010F" in choices.layouts().single().requests)
            assertEquals(selected, choices.selection())
            assertEquals(0,fake.commands.get())
            assertFalse(device.hasObject(By.desc("Start OBD recording")))
            device.pressBack()
            await { device.hasObject(By.desc("Recording")) }
            click(By.desc("Recording"))
            // The adapter can report support without returning a usable metric.
            prefs.selectedDialog = null
            fake.sendMetrics.set(false)
            click(By.desc("Start OBD recording"))
            await { ObdMonitoringService.active.value != null && fake.commands.get() > 6 }
            val empty = checkNotNull(ObdMonitoringService.active.value)
            click(By.desc("Stop OBD recording"))
            await { ObdMonitoringService.active.value == null }
            ObdTelemetry(context,account).use { assertNull(it.session(empty)) }
            LocalLibrary(context,prefs,account).use { assertTrue(it.index.sessions().none { session -> session.title == "OBD recording" }) }

            fake.sendMetrics.set(true)
            click(By.desc("Start OBD recording"))
            await { ObdMonitoringService.active.value?.let { active -> ObdTelemetry(context,account).use { it.isSaved(active) } } == true }
            val recorded = checkNotNull(ObdMonitoringService.active.value)
            assertFalse(device.hasObject(By.textContains("Viewing saved data")))
            await { device.hasObject(By.text("Recording")) }
            capture("recording-active")
            click(By.desc("Back").pkg(context.packageName))
            await { device.hasObject(By.text("Warm-up")) }
            assertFalse(device.hasObject(By.desc("Stop OBD recording")))
            click(By.text("Warm-up"))
            await { device.hasObject(By.desc("Graph help for Temperatures")) }
            assertNotNull(ObdMonitoringService.active.value)
            assertFalse(device.hasObject(By.desc("Stop OBD recording")))
            device.pressBack()
            await { device.hasObject(By.desc("Recording")) }
            click(By.desc("Recording"))
            click(By.desc("Stop OBD recording"))
            await { ObdMonitoringService.active.value == null }
            ObdTelemetry(context,account).use { store ->
                val saved = checkNotNull(store.session(recorded))
                assertEquals("stopped", saved.getString("state"))
                assertTrue(Instant.parse(saved.getString("ended_at")) >= Instant.parse(saved.getString("started_at")))
                LocalLibrary(context,prefs,account).use { assertEquals("OBD recording", it.index.session(saved.getString("dialog"))?.title) }
            }
            Thread.sleep(300)
            val stopped = fake.commands.get(); Thread.sleep(1200)
            assertEquals("Stop must end acquisition",stopped,fake.commands.get())
            assertNull(fake.failure)
            // A retained-session link selects a source. The same Metrics menu selects its panel.
            instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("diagnostics")) }
            await { device.hasObject(By.text("Saved readings")) }
            capture("diagnostics")
            instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("obd-metrics:$id")) }
            await { device.hasObject(By.desc("Warm-up")) }
            assertFalse(device.hasObject(By.descStartsWith("Metric widget ")))
            click(By.desc("Warm-up"))
            await { device.hasObject(By.textContains("Viewing saved data")) }
            find(By.desc("Inspect Engine speed"))
            capture("history")
            device.pressBack()
            await { device.hasObject(By.desc("Warm-up")) }
            device.pressBack()
            await { device.hasObject(By.text("Saved readings")) }
            instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("obd-metrics:$id")) }
            await { device.hasObject(By.desc("Warm-up")) }
            click(By.desc("Back").pkg(context.packageName))
            await { device.hasObject(By.text("Saved readings")) }
            assertFalse(device.hasObject(By.descStartsWith("Metric widget ")))
            assertEquals("Opening retained history must not acquire",stopped,fake.commands.get())
        } catch(error: Throwable) {
            runCatching { capture("failure") }
            throw error
        } finally {
            if(ObdMonitoringService.active.value != null) {
                ObdMonitoringService.stop(context)
                val until = SystemClock.uptimeMillis()+5000
                while(ObdMonitoringService.active.value != null && SystemClock.uptimeMillis()<until) Thread.sleep(50)
            }
            fake.close()
            runCatching { instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().forEach { it.finish() }
            } }
            ObdMonitoringService.selectedMetrics.value = oldMetrics
            if(account.isNotBlank()) {
                val manager = androidx.work.WorkManager.getInstance(context)
                for(name in listOf("obd-upload-$account","obd-periodic-$account")) runCatching { manager.cancelUniqueWork(name).result.get(5,java.util.concurrent.TimeUnit.SECONDS) }
                context.deleteDatabase("obd-stream-${account.take(24)}.db")
                context.deleteSharedPreferences("obd-metrics-${account.take(24)}")
                context.getSharedPreferences("activity_status", Context.MODE_PRIVATE).edit()
                    .remove("$account:${PhoneActivity.VIDEO.name}").apply()
            }
            val edit = settings.edit().clear()
            original.forEach { (key,value) -> when(value) { is String -> edit.putString(key,value); is Boolean -> edit.putBoolean(key,value); is Int -> edit.putInt(key,value); is Long -> edit.putLong(key,value); is Float -> edit.putFloat(key,value) } }
            edit.commit(); GarageAidRuntime.state.value = runtime
        }
    }
    private fun metricSample(request: String,value: Double?, at: Instant, segment: Int) = JSONObject().put("request",request).put("ecu","7E8")
        .put("observed_at",at.toString()).put("segment",segment).put("protocol",6).put("origin","simulator").put("status","reply_retained_unverified")
        .put("reading",JSONObject().put("value",value ?: JSONObject.NULL).put("unit",ObdMetricsModel.unit(request)).put("status",if(value == null) "source_null" else "decoded"))

    private class MetricAdapter : AutoCloseable {
        val commands = AtomicInteger()
        val sendMetrics = AtomicBoolean(true)
        private val running = AtomicBoolean(true)
        private val server = java.net.ServerSocket(0).apply { soTimeout = 1000 }
        val port get() = server.localPort
        @Volatile var failure: Exception? = null
        @Volatile private var socket: java.net.Socket? = null
        private val thread = kotlin.concurrent.thread {
            while(running.get()) try { server.accept().use { client ->
                socket = client; client.soTimeout = 4000
                while(running.get()) {
                    val command = StringBuilder()
                    while(true) { val byte = client.getInputStream().read(); if(byte < 0) return@use; if(byte == 13) break; command.append(byte.toChar()) }
                    commands.incrementAndGet()
                    val request = command.toString()
                    val response = if (!sendMetrics.get() && ObdPlan.metrics.any { it.request == request }) "NO DATA" else reply(request)
                    client.getOutputStream().write((response+"\r>").toByteArray());client.getOutputStream().flush()
                }
            } } catch(_: java.net.SocketTimeoutException) { } catch(error: java.io.IOException) { if(running.get() && error !is java.net.SocketException) failure = error }
        }
        fun reply(command: String): String = when(command) {
            "ATDPN" -> "A6"; "03","07","0A" -> "NO DATA"
            "0100","0120","0140" -> {
                val base = command.drop(2).toInt(16)
                var bitmap = 0L
                ObdPlan.metrics.forEach { val pid = it.request.drop(2).toInt(16); if(pid > base && pid <= base+32) bitmap = bitmap or (1L shl (32-(pid-base))) }
                if(base < 64) bitmap = bitmap or 1L
                "7E8 06 41 ${command.drop(2)} "+(3 downTo 0).joinToString(" ") { "%02X".format((bitmap shr (it*8)) and 255) }
            }
            "010C" -> "7E8 04 41 0C 0F A0"; "0105" -> "7E8 03 41 05 82"; "0142" -> "7E8 04 41 42 37 14"
            else -> if(command.startsWith("01")) {
                val width = ObdPlan.metrics.firstOrNull { it.request == command }?.width ?: 1
                "7E8 %02X 41 ${command.drop(2)} ".format(width+2)+(1..width).joinToString(" ") { "20" }
            } else "OK"
        }
        override fun close() { running.set(false);socket?.close();server.close();thread.join(3000) }
    }
}
