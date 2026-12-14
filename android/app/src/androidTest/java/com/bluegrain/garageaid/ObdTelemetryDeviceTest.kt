package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ObdTelemetryDeviceTest {
    @Test fun finiteReadIncludesFaultsAndLiveValuesWithoutVehicleRegistration() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidTelemetryE2E")=="true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val settings = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = settings.all.toMap()
        val oldMetrics = ObdMonitoringService.selectedMetrics.value
        val server = java.net.ServerSocket(0).apply { soTimeout = 10000 }
        val threadFailure = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
        val thread = kotlin.concurrent.thread {
            try { server.accept().use { socket ->
                val input = socket.getInputStream(); val output = socket.getOutputStream()
                while (true) {
                    val command = StringBuilder()
                    while (true) { val b = input.read(); if (b < 0) return@thread; if (b == 13) break; command.append(b.toChar()) }
                    val response = when(command.toString()) {
                        "ATDPN" -> "A6\r"
                        "0100" -> "7E8 06 41 00 08 00 00 00\r"
                        "0105" -> "7E8 03 41 05 82\r"
                        "03" -> "7E8 04 43 01 01 33\r"
                        "07", "0A" -> "NO DATA\r"
                        else -> "OK\r"
                    }
                    output.write((response + ">").toByteArray()); output.flush()
                }
            } } catch (error: java.io.IOException) { if (!server.isClosed) threadFailure.set(error) }
        }
        try {
            val prefs = GarageAidPreferences(context)
            prefs.serverUrl = "http://127.0.0.1:19891"; prefs.token = "basic-read-fixture-000000000000000000000"
            prefs.finishSetup(); prefs.obdTransport = "tcp"; prefs.obdHost = "127.0.0.1"; prefs.obdPort = server.localPort
            ObdMonitoringService.selectedMetrics.value = ObdPlan.metrics.filter { it.request == "0105" }
            ObdTelemetry(context, prefs.accountKey).use { store ->
                prefs.workingVehicleId = ""
                val id = store.create("fixture")
                ObdMonitoringService.start(context, "fixture", id, once = true)
                val until = System.currentTimeMillis() + 20000
                while (store.session(id)?.optString("state") != "complete" && System.currentTimeMillis() < until) Thread.sleep(100)
                assertNull("Fixture transport failed", threadFailure.get())
                assertEquals("complete", store.session(id)?.optString("state"))
                val rows = store.samples(id).let { a -> (0 until a.length()).map(a::getJSONObject) }
                assertEquals("[\"P0133\"]", rows.single { it.optString("request") == "03" }.getJSONObject("faults").getJSONArray("codes").toString())
                assertEquals(90.0, rows.single { it.optString("request") == "0105" }.getJSONObject("reading").getDouble("value"), 0.0)
                assertEquals("no_data", rows.single { it.optString("request") == "07" }.getJSONObject("faults").getString("status"))
            }
        } finally {
            if (ObdMonitoringService.active.value != null) ObdMonitoringService.stop(context)
            server.close(); thread.join(3000)
            ObdMonitoringService.selectedMetrics.value = oldMetrics
            val edit = settings.edit().clear()
            before.forEach { (k,v) -> when(v) { is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v); is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v) } }; edit.commit()
        }
    }

    @Test fun monitoringWithoutACarKeepsItsUnassignedSnapshotAfterSelectionAndEdit() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidTelemetryE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val settings = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val previous = settings.all.toMap()
        val runtime = GarageAidRuntime.state.value
        val oldMetrics = ObdMonitoringService.selectedMetrics.value
        val server = java.net.ServerSocket(0).apply { soTimeout = 1000 }
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val socketRef = java.util.concurrent.atomic.AtomicReference<java.net.Socket?>(null)
        val failure = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
        val thread = kotlin.concurrent.thread {
            while (running.get()) try {
                server.accept().use { socket ->
                    socketRef.set(socket); socket.soTimeout = 2000
                    val input = socket.getInputStream(); val output = socket.getOutputStream()
                    while (running.get()) {
                        val command = StringBuilder()
                        while (true) { val value = input.read(); if (value < 0) return@use; if (value == 13) break; command.append(value.toChar()) }
                        val response = when (command.toString()) {
                            "ATDPN" -> "A6\r"
                            "0100" -> "7E8 06 41 00 08 00 00 00\r"
                            "0105" -> "7E8 03 41 05 82\r"
                            "03", "07", "0A" -> "NO DATA\r"
                            else -> "OK\r"
                        }
                        output.write((response + ">").toByteArray()); output.flush()
                    }
                }
            } catch (_: java.net.SocketTimeoutException) {
                // Bounded accept/read lets cleanup terminate without a leaked fixture thread.
            } catch (e: java.io.IOException) { if (running.get()) failure.set(e) }
        }
        var activity: android.app.Activity? = null
        var account = ""
        var sessionId: String? = null
        fun awaitState(predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 20000
            while (!predicate() && System.currentTimeMillis() < deadline) Thread.sleep(100)
            assertTrue("Timed out waiting for OBD state", predicate())
        }
        try {
            val prefs = GarageAidPreferences(context)
            prefs.saveServer("http://127.0.0.1:19891", "unassigned-monitor-" + java.util.UUID.randomUUID())
            account = prefs.accountKey
            prefs.finishSetup(); prefs.workingVehicleId = ""
            prefs.obdTransport = "tcp"; prefs.obdHost = "127.0.0.1"; prefs.obdPort = server.localPort
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val dialog = java.util.UUID.randomUUID().toString()
            fun request(operation: String, id: String = "") = kotlinx.coroutines.runBlocking {
                ObdTelemetryActions.execute(context, prefs, dialog, "obd.monitor", JSONObject()
                    .put("operation", operation).put("session_id", id).put("requests", org.json.JSONArray().put("0105")).put("format", "summary"))
            }
            val result = request("start")
            val id = result.getJSONObject("view").getString("session_id"); sessionId = id
            ObdTelemetry(context, account).use { store ->
                awaitState { store.samples(id).length() >= 2 }
                assertNull(store.vehicle(id))
                val car = ObdVehicle.profile(java.util.UUID.randomUUID().toString(), "Toyota", "Camry", 2020, "", "Selected after monitoring began")
                VehicleStore(context, account).saveVehicles(listOf(car)); prefs.workingVehicleId = car.id
                request("update", id)
                VehicleStore(context, account).saveVehicles(listOf(car.copy(year = 2021, notes = "Edited while monitoring")))
                assertEquals(id, ObdMonitoringService.active.value)
                assertNull("Selection/edit must never relabel the original stream", store.vehicle(id))
                request("stop", id)
                awaitState { ObdMonitoringService.active.value == null }
                assertEquals("stopped", store.session(id)?.getString("state"))
                assertNull(store.vehicle(id))
                assertNull("Transport fixture failed", failure.get())
            }
        } finally {
            if (sessionId != null && ObdMonitoringService.active.value == sessionId) {
                ObdMonitoringService.stop(context)
                val deadline = System.currentTimeMillis() + 5000
                while (ObdMonitoringService.active.value != null && System.currentTimeMillis() < deadline) Thread.sleep(50)
            }
            running.set(false); socketRef.get()?.close(); server.close(); thread.join(3000)
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            ObdMonitoringService.selectedMetrics.value = oldMetrics
            val edit = settings.edit().clear()
            previous.forEach { (key, value) -> when (value) { is String -> edit.putString(key,value); is Boolean -> edit.putBoolean(key,value); is Int -> edit.putInt(key,value); is Long -> edit.putLong(key,value); is Float -> edit.putFloat(key,value) } }; edit.commit()
            GarageAidRuntime.state.value = runtime
            if (account.isNotBlank()) {
                val manager = androidx.work.WorkManager.getInstance(context)
                try {
                    for (work in listOf("obd-upload-$account", "obd-periodic-$account")) {
                        manager.cancelUniqueWork(work).result.get(5, java.util.concurrent.TimeUnit.SECONDS)
                        assertTrue(manager.getWorkInfosForUniqueWork(work).get(5, java.util.concurrent.TimeUnit.SECONDS).all { it.state.isFinished })
                    }
                } finally {
                    context.deleteDatabase("obd-stream-${account.take(24)}.db")
                    val hash = CarKnowledgeStore.sha(account.toByteArray())
                    java.io.File(context.filesDir, "vehicles/$hash").deleteRecursively()
                    context.getSharedPreferences("obd-sync-${account.take(24)}", Context.MODE_PRIVATE).edit().clear().commit()
                }
            }
        }
    }

    // Ticking live views can replace semantics nodes between a lookup and a gesture.
    private fun scrollVertical(device: UiDevice, direction: androidx.test.uiautomator.Direction, amount: Float) {
        repeat(3) {
            try {
                device.findObjects(By.scrollable(true)).firstOrNull { node ->
                    runCatching { node.visibleBounds.height() > device.displayHeight/2 }.getOrDefault(false)
                }?.scroll(direction, amount)
                return
            } catch (_: androidx.test.uiautomator.StaleObjectException) { Thread.sleep(100) }
        }
    }

    @Test fun backgroundMonitoringReconnectsAndStopsWithoutVoice() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidTelemetryE2E")=="true")
        val instrumentation=InstrumentationRegistry.getInstrumentation(); val context=instrumentation.targetContext
        val settings=context.getSharedPreferences("garageaid",Context.MODE_PRIVATE); val before=settings.all.toMap()
        val runtime=GarageAidRuntime.state.value; val oldMetrics=ObdMonitoringService.selectedMetrics.value
        var knowledgeFixture: Pair<String,ObdVehicle>? = null
        val device=UiDevice.getInstance(instrumentation)
        val server=java.net.ServerSocket(0); server.soTimeout=1000
        val running=java.util.concurrent.atomic.AtomicBoolean(true)
        val connections=java.util.concurrent.atomic.AtomicInteger(0)
        val thread=kotlin.concurrent.thread {
            while(running.get()) try {
                server.accept().use { socket ->
                    socket.soTimeout=2000; val connection=connections.incrementAndGet()
                    val input=socket.getInputStream().bufferedReader(); val output=socket.getOutputStream()
                    while(running.get()) {
                        val command=StringBuilder()
                        while(true) { val b=input.read(); if(b<0)break; if(b==13)break; command.append(b.toChar()) }
                        if(command.isEmpty()) break
                        val response=when(command.toString()) { "ATDPN" -> "A6\r"; "0100" -> "7E8 06 41 00 08 00 00 00\r"; "0105" -> "7E8 03 41 05 82\r"; else -> "OK\r" }
                        output.write((response+">").toByteArray()); output.flush()
                        if(connection==1 && command.toString()=="0105") break
                    }
                }
            } catch(_: java.io.IOException) { }
        }
        try {
            val prefs=GarageAidPreferences(context); prefs.serverUrl="http://127.0.0.1:19891"; prefs.token="telemetry-background-fixture-00000000000000000"; prefs.finishSetup(); prefs.setConfiguredCamera("camera:0")
            prefs.obdTransport="tcp"; prefs.obdHost="127.0.0.1"; prefs.obdPort=server.localPort
            GarageAidRuntime.state.value=GarageAidState(running=true,mode=ListeningMode.ASLEEP)
            val activity=instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ObdMonitoringService.selectedMetrics.value=ObdPlan.metrics.filter { it.request=="0105" }
            ObdTelemetry(context,prefs.accountKey).use { store ->
                val vehicle=ObdVehicle(java.util.UUID.randomUUID().toString(),"Workshop fixture","Toyota-Camry",2020)
                ObdCaptureStore(context,prefs.accountKey).saveVehicles(listOf(vehicle)); prefs.workingVehicleId=vehicle.id
                knowledgeFixture = prefs.accountKey to vehicle
                installStandardKnowledgeFixture(context,prefs.accountKey,vehicle)
                val dialog=java.util.UUID.randomUUID().toString()
                val id=store.create(dialog,vehicle); ObdMonitoringService.start(context,dialog,id)
                fun waitFor(predicate:()->Boolean) { val until=System.currentTimeMillis()+20000; while(!predicate() && System.currentTimeMillis()<until) Thread.sleep(100); assertTrue(predicate()) }
                waitFor { store.samples(id).length()>=2 }
                val count=store.samples(id).length(); device.pressHome()
                waitFor { connections.get()>=2 && store.samples(id).length()>count+2 }
                val samples=store.samples(id); assertTrue((0 until samples.length()).any { samples.getJSONObject(it).optString("status")=="connection_gap" })
                assertTrue((0 until samples.length()).any { samples.getJSONObject(it).optJSONObject("reading")?.optDouble("value")==90.0 })
                ObdMonitoringService.stop(context); waitFor { ObdMonitoringService.active.value==null }
                assertEquals("stopped",store.sessions().getJSONObject(0).getString("state"))
                val stopped=store.samples(id).length(); Thread.sleep(1200); assertEquals(stopped,store.samples(id).length())
            }
            instrumentation.runOnMainSync { activity.finish() }
        } finally {
            running.set(false); server.close(); thread.join(3000)
            if(ObdMonitoringService.active.value!=null) ObdMonitoringService.stop(context)
            knowledgeFixture?.let { (account,car) -> CarKnowledgeStore(context,account).remove(car) }
            ObdMonitoringService.selectedMetrics.value=oldMetrics
            val edit=settings.edit().clear(); before.forEach { (k,v) -> when(v) { is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v); is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v) } }; edit.commit()
            GarageAidRuntime.state.value=runtime
        }
    }

    @Test fun metricPanelFocusSurvivesRecreation() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidTelemetryE2E")=="true")
        val instrumentation=InstrumentationRegistry.getInstrumentation(); val context=instrumentation.targetContext
        val settings=context.getSharedPreferences("garageaid",Context.MODE_PRIVATE); val before=settings.all.toMap()
        val runtime=GarageAidRuntime.state.value; val prefs=GarageAidPreferences(context)
        val device=UiDevice.getInstance(instrumentation)
        try {
            device.wakeUp()
            device.executeShellCommand("wm dismiss-keyguard")
            prefs.saveServer("http://127.0.0.1:19891", "telemetry-panel-${java.util.UUID.randomUUID()}")
            prefs.appView = AppView.PERSONAL
            prefs.finishSetup(); prefs.setConfiguredCamera("camera:0")
            ObdMetricPreferences(context, prefs.accountKey).apply {
                saveGraphs(setOf("0105"))
                saveWarmupGraph(false)
            }
            LocalLibrary(context,prefs).use { library ->
                val dialog=library.newSession("OBD simulator review"); prefs.selectedDialog=dialog.id
                ObdTelemetry(context,prefs.accountKey).use { store ->
                    val vehicle=ObdVehicle(java.util.UUID.randomUUID().toString(),"Explorer fixture","Ford-Explorer",2015)
                    ObdCaptureStore(context,prefs.accountKey).saveVehicles(listOf(vehicle)); prefs.workingVehicleId=vehicle.id
                    val stream=store.create(dialog.id,vehicle)
                    for(i in 0..20) store.append(stream,JSONObject().put("origin","simulator").put("observed_at","2026-12-08T12:00:%02dZ".format(i)).put("request","0105").put("ecu","7E8").put("segment",1).put("status","reply_retained_unverified").put("reading",JSONObject().put("value",70+i).put("unit","celsius").put("status","decoded")))
                    store.state(stream,"complete"); store.view(dialog.id,stream,"graph",listOf("0105"))
                    GarageAidRuntime.state.value = GarageAidState(needsResume = true)
                    val activity=instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    instrumentation.runOnMainSync {
                        GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(
                            navigationRequest = NavigationRequest("obd-ask:${dialog.id}"))
                    }
                    val open = By.desc("Open Warm-up")
                    val graph = By.descStartsWith("Coolant temperature time graph")
                    assertTrue(device.wait(Until.hasObject(open), 12000))
                    val bounds = device.wait(Until.findObject(graph), 5000).visibleBounds
                    device.click(bounds.right - 8, bounds.centerY())
                    val selectedView = store.views(dialog.id).last()
                    assertEquals(21, selectedView.getInt("selected_seq"))

                    // Polling must keep both the chosen sample and the bounded graph window.
                    for (i in 21..621) store.append(stream, JSONObject()
                        .put("origin", "simulator").put("observed_at", java.time.Instant.parse("2026-12-08T12:00:00Z").plusSeconds(i.toLong()).toString())
                        .put("request", "0105").put("ecu", "7E8").put("segment", 1)
                        .put("reading", JSONObject().put("value", 91).put("unit", "celsius").put("status", "decoded")))
                    val shared = ObdTelemetryActions.context(context,prefs,dialog.id).getJSONObject("visible_data")
                    assertEquals(90, shared.getJSONObject("selected_sample").getJSONObject("reading").getInt("value"))
                    assertEquals(21, shared.getLong("window_last_seq"))

                    device.findObject(open).click()
                    val inspect = By.desc("Inspect Coolant temperature")
                    assertTrue(device.wait(Until.hasObject(inspect), 12000))
                    assertTrue(device.hasObject(graph))
                    instrumentation.runOnMainSync { activity.recreate() }
                    assertTrue(device.wait(Until.hasObject(inspect), 12000))
                    assertEquals(21, store.views(dialog.id).last().getInt("selected_seq"))
                    device.findObject(By.text("Latest")).click()
                    val deadline = android.os.SystemClock.uptimeMillis() + 5_000
                    while (store.views(dialog.id).last().has("selected_seq") && android.os.SystemClock.uptimeMillis() < deadline) Thread.sleep(100)
                    val latest = ObdTelemetryActions.context(context,prefs,dialog.id).getJSONObject("visible_data")
                    assertTrue(latest.isNull("selected_sample"))
                    assertEquals(622, latest.getLong("window_last_seq"))
                    instrumentation.runOnMainSync { activity.finish() }
                }
                library.deleteSession(dialog.id)
            }
        } finally {
            val edit=settings.edit().clear(); before.forEach { (k,v) -> when(v) { is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v); is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v) } }; edit.commit()
            GarageAidRuntime.state.value=runtime
        }
    }
}
