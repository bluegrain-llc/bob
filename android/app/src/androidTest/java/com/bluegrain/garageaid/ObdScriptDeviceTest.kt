package com.bluegrain.garageaid

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class ObdScriptDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    internal fun native(commands: MutableList<String>, partial: CompletableDeferred<Unit>? = null, configured: ((Map<String, Any?>) -> Unit)? = null, closed: () -> Unit) = object : ObdConnector {
        override val description = "Synthetic wire fixture; no physical vehicle"
        override suspend fun open(): ObdLink = object : ObdConfigurableLink {
            override fun services(): List<Map<String, Any?>> = listOf(mapOf("uuid" to "0000fff0-0000-1000-8000-00805f9b34fb", "characteristics" to listOf(
                mapOf("uuid" to "0000fff1-0000-1000-8000-00805f9b34fb", "properties" to 16, "cccd" to true),
                mapOf("uuid" to "0000fff2-0000-1000-8000-00805f9b34fb", "properties" to 8, "cccd" to false))))
            override suspend fun configure(options: Map<String, Any?>) { checkNotNull(configured)(options) }
            private val pipe = ObdBytePipe()
            override fun available() = pipe.available()
            override fun pollReceived() = pipe.poll()
            override suspend fun read() = pipe.read()
            override suspend fun write(bytes: ByteArray) {
                val command = bytes.toString(Charsets.US_ASCII).trim(); commands += command
                if (command == "010C" && partial != null) {
                    pipe.receive("7E8 04 41 0C 1A".toByteArray()); partial.complete(Unit); return
                }
                val reply = when (command) {
                    "ATDPN" -> "A6\r"
                    "0100" -> "7E8 06 41 00 00 10 00 00\r7E9 06 41 00 00 00 00 00\r"
                    "010C" -> "7E8 04 41 0C 1A F8\r"
                    "03" -> "7E8 04 43 01 01 33\r7E9 02 43 00\r"
                    "07", "0A" -> "NO DATA\r"
                    else -> "OK\r"
                }
                pipe.receive((reply + ">").toByteArray())
            }
            override fun close() { closed(); pipe.fail() }
        }
    }
    @Test fun runawayStartDiesBeforeOpeningDeviceAndCannotBeReplayed() = runBlocking<Unit>(Dispatchers.IO) {
        withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
        val bundled = com.bluegrain.obdscript.Json.map(com.bluegrain.obdscript.Json.parse(
            ObdScriptPackages(context).selectedPayload().bytes, 1024 * 1024)).toMutableMap()
        val modules = com.bluegrain.obdscript.Json.array(bundled["modules"]).map { value ->
            com.bluegrain.obdscript.Json.map(value).toMutableMap().apply {
                if (get("path") == bundled["entry"]) put("source",get("source").toString()+"\nmodule.exports.start=function(){while(true){}};\n")
            }
        }
        bundled["modules"] = modules
        val bytes = com.bluegrain.obdscript.Json.write(bundled).toByteArray()
        val digest = com.bluegrain.obdscript.Trust.sha(bytes)
        var opened = false
        val engine = object : ObdConnector {
            override val description = "Runaway test; must never open"
            override suspend fun open(): ObdLink { opened = true; error("Forbidden") }
        }
        val link = ObdScriptConnector(context, engine, ObdSelectedScript(bytes,digest)).open() as ObdCommandLink
        try {
            var failed = false
            try { withTimeout(5000) { link.initialize(mutableListOf()) } } catch (_: Exception) { failed = true }
            assertTrue(failed); assertFalse(opened)
        } finally { link.close(); withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) } }
        assertThrows(Exception::class.java) { ObdScriptPackages(context).checkAllowed(digest) }
    }
    @Test fun scriptSelectsBleLayoutBeforeFirstWrite() = runBlocking(Dispatchers.IO) {
        withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
        val commands = mutableListOf<String>(); var configured = false
        val engine = native(commands, configured = { options ->
            assertTrue(commands.isEmpty()); assertEquals("0000fff2-0000-1000-8000-00805f9b34fb", options["write_uuid"])
            assertEquals("acknowledged", options["write_mode"]); assertEquals(23L, options["mtu"]); configured = true
        }) {}
        val link = ObdScriptConnector(context, engine, ObdScriptPackages(context).selectedPayload(), "ble.gatt").open() as ObdCommandLink
        try { assertEquals(6, link.initialize(mutableListOf()).first); assertTrue(configured) }
        finally { link.close(); withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) } }
    }
    @Test fun failedTransportOpenLeavesTheBridgeAvailableForAnotherExplicitCheck() = runBlocking(Dispatchers.IO) {
        withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
        val packages = ObdScriptPackages(context)
        val baseline = packages.selectedPayload()
        var attempted = 0
        val disconnected = object : ObdConnector {
            override val description = "Synthetic disconnected Bluetooth adapter"
            override val transport = "ble.gatt"
            override suspend fun open(): ObdLink {
                attempted++
                throw ObdTransportException("Bluetooth connect timed out")
            }
        }
        val commandLink = ObdScriptConnector(context, disconnected, baseline).open() as ObdCommandLink
        try {
            val trace = mutableListOf<ObdSetupEvent>()
            val failure = runCatching { commandLink.initialize(trace) }.exceptionOrNull()
            assertTrue(failure is ObdTransportException)
            assertTrue(trace.isEmpty())
            assertEquals(1, attempted)
        } finally {
            commandLink.close()
            withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
        }
        assertEquals(baseline.digest, packages.selectedPayload().digest)
    }
    @Test fun cancellingAcceptedReadKeepsPrefixAndNeverReplaysCommand() = runBlocking(Dispatchers.IO) {
        withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
        val commands = mutableListOf<String>(); val partial = CompletableDeferred<Unit>(); var closed = false
        val connector = ObdScriptConnector(context, native(commands, partial) { closed = true }, ObdScriptPackages(context).selectedPayload())
        var retained: ObdRead? = null
        val work = launch { ObdReader.snapshot(connector, ObdEcu(6,"7E8"), onRetained = { retained = it }) }
        withTimeout(10000) { partial.await() }; work.cancelAndJoin()
        assertTrue(closed); assertTrue(retained!!.interrupted)
        assertEquals("7E8 04 41 0C 1A", retained!!.events.last().text)
        assertEquals(1, commands.count { it == "010C" })
        withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
    }
    @Test fun failedWriteAcknowledgementRetainsItsAlreadyReceivedReply() = runBlocking(Dispatchers.IO) {
        withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
        val commands = mutableListOf<String>()
        val base = native(commands) {}
        val engine = object : ObdConnector {
            override val description = "Synthetic failed acknowledgement"
            override suspend fun open(): ObdLink {
                val wire = base.open()
                return object : ObdLink by wire {
                    override suspend fun write(bytes: ByteArray) {
                        wire.write(bytes)
                        if (bytes.toString(Charsets.US_ASCII).trim() == "010C")
                            throw java.io.IOException("Write acknowledgement failed after notification")
                    }
                }
            }
        }
        val connector = ObdScriptConnector(context, engine, ObdScriptPackages(context).selectedPayload())
        try {
            val read = withTimeout(10000) { ObdReader.snapshot(connector, ObdEcu(6, "7E8")) }
            assertTrue(read.interrupted)
            val event = read.events.last()
            assertEquals("010C", event.request)
            assertEquals("7E8 04 41 0C 1A F8\r>", event.text)
            assertEquals(event.text, Base64.getDecoder().decode(event.adapterEvidence["wire_reply_base64"] as String).toString(Charsets.US_ASCII))
            assertEquals(1, commands.count { it == "010C" })
        } finally { withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) } }
    }
    @Test fun closingDuringOpenClosesTheLateTransportWithoutPublishingIt() = runBlocking(Dispatchers.IO) {
        withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
        val opening = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val closes = java.util.concurrent.atomic.AtomicInteger()
        val base = native(mutableListOf()) { closes.incrementAndGet() }
        val engine = object : ObdConnector {
            override val description = "Synthetic late transport"
            override suspend fun open(): ObdLink {
                opening.complete(Unit)
                withTimeout(5000) { release.await() }
                return base.open()
            }
        }
        val link = ObdScriptConnector(context, engine, ObdScriptPackages(context).selectedPayload()).open() as ObdCommandLink
        val work = async { runCatching { link.initialize(mutableListOf()) } }
        try {
            withTimeout(5000) { opening.await() }
            link.close()
            release.complete(Unit)
            assertTrue(withTimeout(5000) { work.await() }.isFailure)
            assertEquals(1, closes.get())
        } finally {
            release.complete(Unit); link.close()
            withTimeout(5000) { work.cancelAndJoin() }
            withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
        }
    }
    @Test fun isolatedHostReadsLiveAndFaultsAndRetainsBrokerWireEvidence() = runBlocking(Dispatchers.IO) {
        withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
        val commands = mutableListOf<String>(); var closed = false
        val selection = ObdScriptPackages(context).selectedPayload()
        val connector = ObdScriptConnector(context, native(commands) { closed = true }, selection)
        val readings = mutableListOf<ObdEvent>()
        try {
            ObdReader.monitor(connector, { ObdPlan.metrics.filter { it.request == "010C" } },
                { event, _, _ -> readings += event }, cycles = 1, includeFaults = true)
            assertTrue(closed)
            assertEquals(1, commands.count { it == "0100" })
            assertEquals(1, commands.count { it == "03" })
            assertFalse(commands.any { it in setOf("04", "08") })
            val rpm = readings.first { it.request == "010C" }
            assertEquals("7E8 04 41 0C 1A F8\r", rpm.text)
            assertEquals("7E8 04 41 0C 1A F8\r>", Base64.getDecoder().decode(rpm.adapterEvidence["wire_reply_base64"] as String).toString(Charsets.US_ASCII))
            assertEquals(false, rpm.adapterEvidence["normalized"])
            assertEquals("[\"P0133\"]", ObdBasicFaults.decode(readings.first { it.request == "03" }, ObdEcu(6, "7E8")).getJSONArray("codes").toString())
        } finally { withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) } }
    }
}
