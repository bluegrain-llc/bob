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
    @Test fun explicitPhysicalBasicRead() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidObdHardware") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Bluetooth access must already be granted", ObdBluetooth.permitted(context))
        val devices = ObdBluetooth.paired(context)
        val catalog = ObdDrivers.catalog(context)
        val selected = checkNotNull(ObdDrivers.automaticClassic(devices, catalog)) { "No single paired OBD candidate" }
        val connector = ObdDrivers.connector(context, ObdDriverTarget("elm_spp", address = selected.address, automaticCandidate = true))
        val commands = JSONArray(); val samples = JSONArray()
        val trace = object : ObdConnector {
            override val description = connector.description
            override val protocols = connector.protocols
            override suspend fun open(): ObdLink {
                val link = connector.open()
                return object : ObdLink by link {
                    override suspend fun write(bytes: ByteArray) {
                        commands.put(bytes.toString(Charsets.US_ASCII).trim())
                        link.write(bytes)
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
                .put("commands", commands).put("samples", samples).put("failure", failure?.message ?: JSONObject.NULL)
            File(context.filesDir, "obd-driver-hardware-result.json").writeText(result.toString(2))
        }
        failure?.let { throw it }
        assertTrue("No vehicle samples", samples.length() > 0)
    }
}
