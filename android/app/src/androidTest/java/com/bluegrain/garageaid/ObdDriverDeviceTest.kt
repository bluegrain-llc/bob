package com.bluegrain.garageaid

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opt-in physical emissions read; no pairing, scanning, settings changes, clearing or upload. */
@RunWith(AndroidJUnit4::class)
class ObdDriverDeviceTest {
    @Test fun explicitPhysicalQuickRead() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidObdHardware") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = GarageAidPreferences(context)
        // This opt-in harness is also re-signed against the production APK.
        // Kotlin internal property accessors carry the target build variant.
        val account = prefs.javaClass.methods.single { it.name.startsWith("getAccountKey$") }.invoke(prefs) as String
        val device = androidx.test.uiautomator.UiDevice.getInstance(instrumentation)
        instrumentation.startActivitySync(android.content.Intent(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("obd"))
        val adapter = checkNotNull(ObdDrivers.automaticClassic(ObdBluetooth.paired(context), ObdDrivers.catalog(context)))
        val button = device.wait(androidx.test.uiautomator.Until.findObject(androidx.test.uiautomator.By.text("Read ${adapter.name}")), 10_000)
        val variant = InstrumentationRegistry.getArguments().getString("garageaidObdVariant") ?: "phone"
        require(variant.matches(Regex("[a-z0-9-]+")))
        val folder = File(context.getExternalFilesDir(null), "obd-hardware/$variant").apply { mkdirs() }
        device.takeScreenshot(File(folder, "quick-read.png"))
        device.dumpWindowHierarchy(File(folder, "quick-read.xml"))
        checkNotNull(button) { "No direct read control; transport=${prefs.obdTransport}, address=${prefs.obdBluetoothAddress}" }
        if (InstrumentationRegistry.getArguments().getString("garageaidObdScreenshotsOnly") == "true") return
        val wasRunning = GarageAidRuntime.state.value.running
        val prior = ObdTelemetry(context, account).use { store -> store.sessions().let { rows ->
            (0 until rows.length()).map { rows.getJSONObject(it).getString("id") }.toSet()
        } }
        button.click()
        val until = System.nanoTime() + 90_000_000_000L
        var result: JSONObject? = null
        while (System.nanoTime() < until) {
            ObdTelemetry(context, account).use { store ->
                val dialog = prefs.selectedDialog
                val view = dialog?.let { store.views(it).maxByOrNull { row -> ObdTelemetry.focusOrder(row) } }
                if (view != null) {
                    val id = view.getString("session_id")
                    val state = store.session(id)?.optString("state")
                    if (id !in prior && state in setOf("complete", "interrupted")) result = JSONObject().put("state", state).put("samples", store.samples(id))
                }
            }
            if (result != null) break
            android.os.SystemClock.sleep(250)
        }
        android.os.SystemClock.sleep(1_200) // Let the conversation refresh its saved readings.
        device.takeScreenshot(File(folder, "quick-read-result.png"))
        instrumentation.sendStatus(0, android.os.Bundle().apply { putString("stream", "\nOBD_QUICK_READ=$result\n") })
        assertNotNull("Read never completed", result)
        assertEquals("complete", result!!.getString("state"))
        val samples = result!!.getJSONArray("samples")
        assertTrue("No decoded measurements", (0 until samples.length()).any { samples.getJSONObject(it).optJSONObject("reading")?.isNull("value") == false })
        assertEquals("A read must not start voice", wasRunning, GarageAidRuntime.state.value.running)
    }

    @Test fun explicitPhysicalAdapterProbe() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidObdHardware") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val selected = checkNotNull(ObdDrivers.automaticClassic(ObdBluetooth.paired(context), ObdDrivers.catalog(context)))
        val arguments = InstrumentationRegistry.getArguments()
        val reset = arguments.getString("garageaidObdReset") ?: "ATZ"
        require(reset in setOf("ATZ", "ATD"))
        val commands = mutableListOf("ATI", "ATRV", "ATDP", "ATDPN", reset, "ATE0", "ATL0", "ATS1", "ATH1")
        if (arguments.getString("garageaidObdCanSetup") == "true") commands += listOf("ATCAF1", "ATCFC1")
        commands += listOf("ATSP0", "0100", "ATDPN")
        ObdBluetoothConnector(context, selected.address, false).open().use { link ->
            for (command in commands) {
                val reply = StringBuilder()
                link.write((command + "\r").toByteArray(Charsets.US_ASCII))
                val until = System.nanoTime() + 20_000_000_000L
                while (System.nanoTime() < until) {
                    val byte = try { link.read() } catch (_: java.net.SocketTimeoutException) { continue }
                    if (byte < 0) error("Adapter disconnected")
                    reply.append(byte.toChar())
                    if (byte == '>'.code) break
                }
                InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                    putString("stream", "\nOBD_PROBE=${JSONObject().put("command", command).put("reply", reply.toString())}\n")
                })
                check(reply.endsWith(">")) { "No complete response to $command" }
            }
        }
    }

    @Test fun explicitPhysicalBasicRead() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidObdHardware") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Bluetooth access must already be granted", ObdBluetooth.permitted(context))
        val devices = ObdBluetooth.paired(context)
        val catalog = ObdDrivers.catalog(context)
        val selected = checkNotNull(ObdDrivers.automaticClassic(devices, catalog)) { "No single paired OBD candidate" }
        val connector = ObdDrivers.connector(context, ObdDriverTarget("elm_spp", address = selected.address, automaticCandidate = true))
        val commands = JSONArray(); val samples = JSONArray(); val exchanges = JSONArray()
        val trace = object : ObdConnector {
            override val description = connector.description
            override val protocols = connector.protocols
            override suspend fun open(): ObdLink {
                val link = connector.open()
                val settle = InstrumentationRegistry.getArguments().getString("garageaidObdConnectSettleMillis")?.toLong() ?: 0L
                if (settle > 0) kotlinx.coroutines.delay(settle)
                return object : ObdLink by link {
                    private var command = ""
                    private val reply = StringBuilder()
                    override suspend fun write(bytes: ByteArray) {
                        val pause = InstrumentationRegistry.getArguments().getString("garageaidObdPaceMillis")?.toLong() ?: 0L
                        if (pause > 0) kotlinx.coroutines.delay(pause)
                        command = bytes.toString(Charsets.US_ASCII).trim()
                        commands.put(command)
                        reply.clear()
                        link.write(bytes)
                    }
                    override suspend fun read(): Int = link.read().also { byte ->
                        if (byte >= 0) reply.append(byte.toChar())
                        if (byte == '>'.code) exchanges.put(JSONObject().put("command", command).put("reply", reply.toString()).put("elapsed_ms", android.os.SystemClock.elapsedRealtime()))
                    }
                }
            }
        }
        var failure: Throwable? = null
        try {
            runBlocking { ObdReader.monitor(trace, { ObdMonitoringService.defaultMetrics }, { event, ecu, status ->
                samples.put(JSONObject().put("request", event.request).put("protocol", event.protocol)
                    .put("ecu", ecu?.address).put("text", event.text).put("status", status)
                    .also { if (ecu != null && event.request in ObdBasicFaults.requests) it.put("faults", ObdBasicFaults.decode(event, ecu)) })
            }, cycles = 1, includeFaults = true) }
        } catch (e: Throwable) { failure = e }
        finally {
            val result = JSONObject().put("adapter_name", selected.name).put("driver", connector.description)
                .put("commands", commands).put("exchanges", exchanges).put("samples", samples).put("failure", failure?.message ?: JSONObject.NULL)
            File(context.filesDir, "obd-driver-hardware-result.json").writeText(result.toString(2))
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                putString("stream", "\nOBD_HARDWARE_RESULT=${result}\n")
            })
        }
        failure?.let { throw it }
        assertTrue("No vehicle samples", samples.length() > 0)
    }
}
