package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class ObdBluetoothTest {
    private class GattFixture : ObdGattDriver {
        override val events = ObdGattEvents()
        override val pipe = ObdBytePipe()
        val operations = mutableListOf<String>()
        val commands = mutableListOf<String>()
        val packets = mutableListOf<ByteArray>()
        var closed = false
        var notifyProperties = 0x10
        var writeProperties = 0x08
        var cccd = true
        var subscribeStatus = 0
        var acknowledgeWrite = true
        var response: (String) -> String = { command -> when {
            command == "ATDPN" -> "A6\r>"
            command.startsWith("AT") -> "OK\r>"
            command in listOf("0100", "0120", "0140") -> "7E8 06 41 ${command.takeLast(2)} FF FF FF FF\r>"
            else -> "NO DATA\r>"
        } }
        val discoveryStarted = CompletableDeferred<Unit>()
        private val command = StringBuilder()
        override fun begin(): Boolean { operations += "connect"; events.event("connect", 0); return true }
        override fun discover(): Boolean { operations += "services"; events.event("services", 0); return true }
        override fun prepareProfile() { operations += "profile"; ObdCxProfile.validate(notifyProperties, writeProperties, cccd) }
        override fun subscribe(): Boolean { operations += "subscribe"; events.event("subscribe", subscribeStatus); return true }
        override fun write(bytes: ByteArray): Boolean {
            operations += "write"; packets += bytes.copyOf()
            if (acknowledgeWrite) events.event("write", 0)
            for (byte in bytes) {
                if (byte.toInt() == 13) {
                    val text = command.toString(); command.clear(); commands += text
                    response(text).chunked(2).forEach { pipe.receive(it.toByteArray(Charsets.US_ASCII)) }
                    if (text == "0100") discoveryStarted.complete(Unit)
                } else command.append(byte.toInt().toChar())
            }
            return true
        }
        override fun close() { closed = true; operations += "close" }
    }
    private fun connector(fixture: GattFixture) = object : ObdConnector {
        override val description = "Simulated OBDLink CX profile; not physical evidence"
        override val protocols = 3..9
        override suspend fun open(): ObdLink {
            val link = ObdGattLink(fixture)
            try { link.connect(); return link } catch (error: Throwable) { link.close(); throw error }
        }
    }
    @Test fun gattSubscriptionPrecedesElmCommandsAndAll24ReadsUseCommonPlanner() = runBlocking {
        val fixture = GattFixture()
        var retained: ObdRead? = null
        val result = ObdReader.snapshot(connector(fixture), ObdEcu(6, "7E8"), onRetained = { retained = it })
        assertFalse(result.interrupted)
        assertEquals(24, result.results.size)
        assertEquals(39, result.events.size)
        assertEquals(listOf("connect", "services", "profile", "subscribe", "write"), fixture.operations.take(5))
        assertTrue(fixture.commands.containsAll(ObdPlan.metrics.map { it.request }))
        assertEquals(fixture.commands.size, fixture.commands.distinct().size)
        assertEquals(result.events, retained!!.events)
        assertEquals("Simulated OBDLink CX profile; not physical evidence", retained!!.adapter)
        assertTrue(fixture.closed)
    }
    @Test fun attWritesAreAcknowledgedAndLimitedToDefaultMtu() = runBlocking {
        val fixture = GattFixture()
        val link = ObdGattLink(fixture)
        try {
            link.connect()
            val bytes = "A".repeat(45).toByteArray()
            link.write(bytes)
            assertEquals(listOf(20, 20, 5), fixture.packets.map { it.size })
            assertArrayEquals(bytes, fixture.packets.fold(byteArrayOf()) { result, part -> result + part })
        } finally { link.close() }
        assertTrue(fixture.closed)
    }
    @Test fun missingProfileCapabilitiesOrRejectedSubscriptionNeverSendElm() = runBlocking {
        for (scenario in 0..3) {
            val fixture = GattFixture().apply {
                when (scenario) { 0 -> notifyProperties = 0; 1 -> writeProperties = 0x04; 2 -> cccd = false; 3 -> subscribeStatus = 5 }
            }
            try { ObdReader.discover(connector(fixture)); fail("Unsupported or unauthenticated profile accepted") }
            catch (_: IOException) { /* profile/CCCD errors remain explicit */ }
            assertTrue(fixture.commands.isEmpty())
            assertTrue(fixture.closed)
        }
    }
    @Test fun missingWriteCallbackHonorsCommandDeadlineAndRetainsAttempt() = runBlocking {
        val fixture = GattFixture().apply { acknowledgeWrite = false }
        var retained: ObdRead? = null
        try { ObdReader.discover(connector(fixture), onRetained = { retained = it }, commandMillis = 30); fail("Missing acknowledgement accepted") }
        catch (_: IOException) { /* bounded command failure */ }
        assertEquals(listOf("ATZ"), fixture.commands)
        assertEquals("OK\r", retained!!.setupEvents.single().text)
        assertFalse(retained!!.setupEvents.single().complete)
        assertTrue(retained!!.interrupted)
        assertTrue(fixture.closed)
    }
    @Test fun cancellationDuringGattDiscoveryRetainsPartialBytesAndCloses() = runBlocking {
        val fixture = GattFixture().apply {
            val original = response
            response = { if (it == "0100") "7E8 06 41 00 FF" else original(it) }
        }
        var retained: ObdRead? = null
        val job = launch { ObdReader.discover(connector(fixture), onRetained = { retained = it }) }
        try {
            withTimeout(2000) {
                fixture.discoveryStarted.await()
                while (fixture.pipe.available() != 0) delay(1)
            }
            job.cancelAndJoin()
            assertEquals("7E8 06 41 00 FF", retained!!.setupEvents.last().text)
            assertFalse(retained!!.setupEvents.last().complete)
            assertTrue(fixture.closed)
        } finally { job.cancelAndJoin() }
    }
    @Test fun disconnectRetainsReceivedPrefixAndExplicitReconnectStartsFresh() = runBlocking {
        val broken = GattFixture().apply {
            val original = response
            response = { if (it == "0100") {
                pipe.receive("7E8 06 41".toByteArray()); pipe.fail(); ""
            } else original(it) }
        }
        var retained: ObdRead? = null
        try { ObdReader.discover(connector(broken), onRetained = { retained = it }); fail("Disconnect accepted") }
        catch (_: IOException) { }
        assertEquals("7E8 06 41", retained!!.setupEvents.last().text)
        assertTrue(broken.closed)
        val fresh = GattFixture()
        assertEquals(listOf(ObdEcu(6, "7E8")), ObdReader.discover(connector(fresh)).ecus)
        assertEquals("ATZ", fresh.commands.first())
        assertTrue(fresh.closed)
    }
    @Test fun namedCxProfileRejectsJ1850WithoutInventingSupport() = runBlocking {
        val fixture = GattFixture().apply {
            val original = response; response = { if (it == "ATDPN") "A2\r>" else original(it) }
        }
        var retained: ObdRead? = null
        try { ObdReader.discover(connector(fixture), onRetained = { retained = it }); fail("CX advertised J1850") }
        catch (_: IOException) { }
        assertEquals(2, retained!!.discoveredProtocol)
        assertTrue(retained!!.interrupted)
        assertTrue(fixture.closed)
    }
    @Test fun pendingWriteAcknowledgementCancellationRetainsAlreadyReceivedNotification() = runBlocking {
        val fixture = GattFixture().apply { acknowledgeWrite = false }
        var retained: ObdRead? = null
        val job = launch { ObdReader.discover(connector(fixture), onRetained = { retained = it }) }
        try {
            withTimeout(2000) { while (fixture.pipe.available() == 0) delay(1) }
            job.cancelAndJoin()
            assertEquals("OK\r", retained!!.setupEvents.single().text)
            assertFalse(retained!!.setupEvents.single().complete)
            assertTrue(fixture.closed)
        } finally { job.cancelAndJoin() }
    }
    @Test fun failedVehicleWriteAcknowledgementRetainsItsRawReply() = runBlocking {
        val fixture = GattFixture().apply {
            val original = response
            // Acknowledgements are inserted explicitly so only discovery is rejected.
            acknowledgeWrite = false
            response = { command ->
                events.event("write", if (command == "0100") 5 else 0)
                original(command)
            }
        }
        var retained: ObdRead? = null
        try { ObdReader.discover(connector(fixture), onRetained = { retained = it }); fail("Rejected write accepted") }
        catch (_: IOException) { }
        assertEquals("0100", retained!!.setupEvents.last().command)
        assertEquals("7E8 06 41 00 FF FF FF FF\r", retained!!.setupEvents.last().text)
        assertFalse(retained!!.setupEvents.last().complete)
        assertTrue(fixture.closed)
    }
    @Test fun rejectedQuantityWriteRetainsItsReplyAndInterruptedEventIndex() = runBlocking {
        val fixture = GattFixture().apply {
            val original = response
            acknowledgeWrite = false
            response = { command ->
                events.event("write", if (command == "010C") 5 else 0)
                if (command == "010C") "7E8 04 41 0C 1A F8\r>" else original(command)
            }
        }
        var retained: ObdRead? = null
        val read = ObdReader.snapshot(connector(fixture), ObdEcu(6, "7E8"), onRetained = { retained = it })
        assertTrue(read.interrupted)
        assertEquals("010C", retained!!.events.last().request)
        assertEquals("7E8 04 41 0C 1A F8\r", retained!!.events.last().text)
        val rpm = retained!!.results.single { it.request == "010C" }
        assertEquals("interrupted", rpm.status)
        assertEquals(retained!!.events.lastIndex, rpm.eventIndex)
        assertTrue(fixture.closed)
    }
    @Test fun cancellationBetweenWakeDeliveryAndResumeCannotConsumePayload() {
        val tasks = LinkedBlockingQueue<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.add(block) }
        }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val pipe = ObdBytePipe()
        val read = scope.async { pipe.read() }
        try {
            checkNotNull(tasks.poll(1, TimeUnit.SECONDS)).run()
            pipe.receive(byteArrayOf(65))
            // The wake is delivered, but its continuation has not resumed yet.
            read.cancel()
            checkNotNull(tasks.poll(1, TimeUnit.SECONDS)).run()
            assertTrue(read.isCompleted)
            assertTrue(read.isCancelled)
            assertEquals(1, pipe.available())
            assertEquals(65, pipe.poll())
            assertEquals(0, pipe.available())
        } finally {
            scope.cancel()
            while (true) (tasks.poll() ?: break).run()
        }
    }
    @Test fun emptyNotificationsCannotExtendTheReadPollForever() = runBlocking {
        val pipe = ObdBytePipe()
        // Enter the pending read before delivering empty callbacks.
        val read = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(1000) {
                try { pipe.read(); fail("Empty pipe produced a byte") }
                catch (_: java.net.SocketTimeoutException) { /* locally bounded poll */ }
            }
        }
        var delivered = 0
        try {
            withTimeout(1500) {
                while (!read.isCompleted) { pipe.receive(byteArrayOf()); delivered++; delay(1) }
            }
            read.await()
            assertTrue("The pending read must receive empty notifications", delivered > 0)
            assertEquals(0, pipe.available())
        } finally { read.cancelAndJoin() }
    }
    @Test fun invalidWireByteNeverJoinsItsPrintableSuffixIntoRawEvidence() = runBlocking {
        for (badCommand in listOf("ATZ", "010C")) {
            val fixture = GattFixture().apply {
                val original = response
                response = { command -> if (command == badCommand) "7E8 04 41 0C \u00001A F8\r>" else original(command) }
            }
            var retained: ObdRead? = null
            if (badCommand == "ATZ") {
                try { ObdReader.discover(connector(fixture), onRetained = { retained = it }); fail("Invalid byte accepted") }
                catch (_: IOException) { }
                assertEquals("7E8 04 41 0C ", retained!!.setupEvents.last().text)
                assertFalse(retained!!.setupEvents.last().complete)
            } else {
                val read = ObdReader.snapshot(connector(fixture), ObdEcu(6, "7E8"), onRetained = { retained = it })
                assertTrue(read.interrupted)
                assertEquals("7E8 04 41 0C ", retained!!.events.last().text)
                assertEquals("interrupted", retained!!.results.single { it.request == "010C" }.status)
            }
            assertTrue(retained!!.interrupted)
            assertTrue(fixture.closed)
        }
    }
    @Test fun byteQueuePreservesPrefixAndRejectsOverflow() = runBlocking {
        val pipe = ObdBytePipe(4)
        pipe.receive("12345".toByteArray())
        assertEquals(4, pipe.available())
        assertEquals("1234", (1..4).map { pipe.read().toChar() }.joinToString(""))
        try { pipe.read(); fail("Overflow was hidden") } catch (_: IOException) { }
    }
    @Test fun terminalCallbackFailureWinsOverBufferedSuccesses() = runBlocking {
        val overflow = ObdGattEvents()
        repeat(17) { overflow.event("write", 0) }
        try { overflow.await("write"); fail("Buffered success concealed callback overflow") }
        catch (error: IOException) { assertTrue(error.message!!.contains("overflow")) }
        val disconnected = ObdGattEvents()
        disconnected.event("write", 0)
        disconnected.fail(IOException("disconnected before acknowledgement consumption"))
        try { disconnected.await("write"); fail("Buffered success concealed disconnect") }
        catch (error: IOException) { assertEquals("disconnected before acknowledgement consumption", error.message) }
    }
    @Test fun callbackOverflowDuringAWriteRetainsEvidenceAndStopsPlan() = runBlocking {
        val fixture = GattFixture().apply {
            val original = response
            acknowledgeWrite = false
            response = { command ->
                repeat(if (command == "0100") 17 else 1) { events.event("write", 0) }
                original(command)
            }
        }
        var retained: ObdRead? = null
        try { ObdReader.discover(connector(fixture), onRetained = { retained = it }); fail("Overflow accepted") }
        catch (error: IOException) { assertTrue(error.message!!.contains("overflow")) }
        assertEquals("0100", fixture.commands.last())
        assertEquals("7E8 06 41 00 FF FF FF FF\r", retained!!.setupEvents.last().text)
        assertFalse(retained!!.setupEvents.last().complete)
        assertTrue(fixture.closed)
    }
    @Test fun unexpectedOrMissingGattCallbacksFailRatherThanAdvancing() = runBlocking {
        val wrong = ObdGattEvents()
        wrong.event("write", 0)
        try { wrong.await("subscribe"); fail("Wrong callback accepted") } catch (_: IOException) { }
        val missing = ObdGattEvents()
        try { missing.await("connect", 20); fail("Missing callback accepted") } catch (_: IOException) { }
    }
    @Test fun permissionsAreContextualAndNeverRequestAdvertising() {
        assertTrue(ObdBluetoothPolicy.permissions(30, false).isEmpty())
        assertArrayEquals(arrayOf("android.permission.ACCESS_FINE_LOCATION"), ObdBluetoothPolicy.permissions(30, true))
        assertEquals(setOf("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN"), ObdBluetoothPolicy.permissions(31, false).toSet())
        assertFalse(ObdBluetoothPolicy.permissions(36, true).any { "LOCATION" in it || "ADVERTISE" in it })
    }
}
