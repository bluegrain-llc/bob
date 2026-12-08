package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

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
        assertEquals(listOf("ATD"), fixture.commands)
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
        assertEquals("ATD", fresh.commands.first())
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
    @Test fun byteQueuePreservesPrefixAndRejectsOverflow() = runBlocking {
        val pipe = ObdBytePipe(4)
        pipe.receive("12345".toByteArray())
        assertEquals(4, pipe.available())
        assertEquals("1234", (1..4).map { pipe.read().toChar() }.joinToString(""))
        try { pipe.read(); fail("Overflow was hidden") } catch (_: IOException) { }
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
