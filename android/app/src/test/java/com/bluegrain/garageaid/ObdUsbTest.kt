package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ObdUsbTest {
    private val endpoints = listOf(ObdUsbEndpoint(2, 0x80, 64), ObdUsbEndpoint(2, 0, 64))
    private val identity = ObdUsbIdentity("/dev/bus/usb/001/002", 1002, 0x0403, 0x6001)
    private class Permission(override val identity: ObdUsbIdentity) : ObdUsbPermissionHost {
        var present = true; var allowed = false; var listening = false; var cancelled = false; var requests = 0
        lateinit var callback: (ObdUsbPermissionEvent) -> Unit
        var requested = CompletableDeferred<Unit>()
        override fun attached() = present
        override fun granted() = allowed
        override fun listen(receive: (ObdUsbPermissionEvent) -> Unit): Closeable {
            callback = receive; listening = true
            return Closeable { listening = false }
        }
        override fun request() { check(listening); requests++; requested.complete(Unit) }
        override fun cancel() { cancelled = true }
    }
    private class Serial(private val response: (String) -> String?) : ObdUsbSerialDriver {
        val packets = LinkedBlockingQueue<ByteArray>()
        val closed = AtomicBoolean(false)
        val commands = mutableListOf<String>()
        var rate = 0; var shortWrite = false
        var afterWrite: (String) -> Unit = {}
        override suspend fun configure(baud: Int) { rate = baud }
        override fun readPacket(timeoutMillis: Int): ByteArray? {
            if (closed.get()) throw IOException("USB detached")
            return packets.poll(timeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        }
        fun feed(text: String, status: Int = 0x60) {
            text.toByteArray(Charsets.US_ASCII).toList().chunked(62).forEach { packets.add(byteArrayOf(1, status.toByte()) + it.toByteArray()) }
        }
        override fun write(bytes: ByteArray): Int {
            val command = bytes.toString(Charsets.US_ASCII).trimEnd('\r')
            synchronized(commands) { commands.add(command) }
            response(command)?.let(::feed)
            afterWrite(command)
            return if (shortWrite) bytes.size - 1 else bytes.size
        }
        override fun close() { closed.set(true) }
    }
    private fun response(command: String) = when {
        command == "0100" || command == "0120" || command == "0140" -> "7E8 06 41 ${command.takeLast(2)} FF FF FF FF\r>"
        command == "ATDPN" -> "A6\r>"
        command.startsWith("AT") -> "OK\r>"
        command in ObdPlan.metrics.map { it.request } -> "NO DATA\r>"
        else -> "NO DATA\r>"
    }
    @Test fun exactProfilesRejectCamerasCompositeAndUnknownBridges() {
        assertEquals("ftdi_6001", ObdUsbProfiles.find(0x0403, 0x6001, listOf(255), endpoints)!!.id)
        assertEquals("ftdi_6015", ObdUsbProfiles.find(0x0403, 0x6015, listOf(255), endpoints)!!.id)
        assertNull(ObdUsbProfiles.find(0x0403, 0x6001, listOf(14), endpoints))
        assertNull(ObdUsbProfiles.find(0x0403, 0x6001, listOf(255, 14), endpoints))
        assertNull(ObdUsbProfiles.find(0x10c4, 0xea60, listOf(255), endpoints))
        assertEquals(26, ObdUsbProfiles.divisor(115200)); assertEquals(0xc04e, ObdUsbProfiles.divisor(38400)); assertEquals(0x4138, ObdUsbProfiles.divisor(9600))
        assertEquals(listOf(Triple(0, 0, 1), Triple(1, 0x0303, 1), Triple(2, 0, 1), Triple(3, 0xc04e, 0), Triple(4, 8, 1), Triple(9, 16, 1)), ObdUsbProfiles.controls(38400))
        try { ObdUsbProfiles.divisor(0); fail("Unknown rate accepted") } catch (_: IOException) { }
    }
    @Test fun selectedPermissionIgnoresOtherDeviceAndCleansUpAfterGrant() = runBlocking {
        val host = Permission(identity)
        val job = async { grantObdUsb(host) }
        try {
            withTimeout(1000) { host.requested.await() }
            host.callback(ObdUsbPermissionEvent(identity.copy(deviceId = 3), true))
            yield(); assertFalse(job.isCompleted)
            host.allowed = true; host.callback(ObdUsbPermissionEvent(identity, true))
            withTimeout(1000) { job.await() }
            assertFalse(host.listening); assertTrue(host.cancelled); assertEquals(1, host.requests)
        } finally { job.cancelAndJoin() }
    }
    @Test fun deniedPermissionIsRetryableAndNeverOpensTransport() = runBlocking {
        val host = Permission(identity)
        supervisorScope {
            val job = async { grantObdUsb(host) }
            try {
                withTimeout(1000) { host.requested.await() }; host.callback(ObdUsbPermissionEvent(identity, false))
                try { job.await(); fail("Denial accepted") } catch (e: IOException) { assertTrue(e.message!!.contains("denied")) }
                assertFalse(host.listening); assertTrue(host.cancelled)
            } finally { job.cancelAndJoin() }
        }
        host.requested = CompletableDeferred()
        host.cancelled = false
        val retry = async { grantObdUsb(host) }
        try {
            withTimeout(1000) { host.requested.await() }
            assertEquals(2, host.requests); assertTrue(host.listening); assertFalse(host.allowed)
            host.allowed = true; host.callback(ObdUsbPermissionEvent(identity, true))
            withTimeout(1000) { retry.await() }
            assertFalse(host.listening); assertTrue(host.cancelled)
        } finally { retry.cancelAndJoin() }
    }
    @Test fun cancelledPermissionWaitUnregistersAndIgnoresLateGrant() = runBlocking {
        val host = Permission(identity)
        val job = launch { grantObdUsb(host) }
        try {
            withTimeout(1000) { host.requested.await() }; job.cancelAndJoin()
            assertFalse(host.listening); assertTrue(host.cancelled)
            host.allowed = true; host.callback(ObdUsbPermissionEvent(identity, true))
            assertTrue(job.isCancelled)
        } finally { job.cancelAndJoin() }
    }
    @Test fun permissionDetachAndTimeoutBothReleaseTheirReceiver() = runBlocking {
        supervisorScope {
            val host = Permission(identity)
            val job = async { grantObdUsb(host) }
            try {
                withTimeout(1000) { host.requested.await() }; host.present = false
                host.callback(ObdUsbPermissionEvent(identity, false, true))
                try { job.await(); fail("Detach accepted") } catch (e: IOException) { assertTrue(e.message!!.contains("disconnected")) }
                assertFalse(host.listening); assertTrue(host.cancelled)
            } finally { job.cancelAndJoin() }
        }
        val timed = Permission(identity)
        try { grantObdUsb(timed, 30); fail("Wait unbounded") } catch (e: IOException) { assertTrue(e.message!!.contains("timed out")) }
        assertFalse(timed.listening); assertTrue(timed.cancelled)
    }
    @Test fun usbPacketsUseSame24QuantityPlannerAndRetainOnlyUartBytes() = runBlocking {
        val serial = Serial(::response)
        val connector = object : ObdConnector {
            override val description = "Simulated FTDI USB serial, not physical evidence"
            override suspend fun open(): ObdLink { serial.configure(115200); return ObdUsbSerialLink(serial) }
        }
        val result = withTimeout(5000) { ObdReader.snapshot(connector, ObdEcu(6, "7E8")) }
        assertFalse(result.interrupted); assertEquals(24, result.results.size)
        assertEquals(ObdPlan.metrics.map { it.request }, result.results.map { it.request })
        assertTrue(result.results.all { it.status == "no_data" })
        assertTrue(serial.closed.get()); assertEquals(115200, serial.rate)
        assertEquals("OK\r", result.setupEvents.first().text)
    }
    @Test fun usbStatusOnlyPacketsAndFullPacketBoundariesDoNotLeakIntoReply() = runBlocking {
        val text = "A".repeat(150)
        val serial = Serial { "${text}\r>" }
        serial.packets.add(byteArrayOf(1, 0x60))
        ObdUsbSerialLink(serial).use { link ->
            link.write(byteArrayOf(65, 13))
            assertEquals("$text\r>", readUsbPrompt(link))
        }
        assertTrue(serial.closed.get())
    }
    @Test fun detachKeepsPartialDiscoveryAndReattachNeedsFreshConnection() = runBlocking {
        val serials = mutableListOf<Serial>()
        val prefixSeen = CompletableDeferred<Unit>()
        val connector = object : ObdConnector {
            override val description = "Simulated USB attachment"
            override suspend fun open(): ObdLink {
                val first = serials.isEmpty()
                val serial = Serial { command -> if (first && command == "0100") "7E8 06 41" else response(command) }
                serials += serial
                val link = ObdUsbSerialLink(serial)
                var consumed = 0
                return object : ObdLink by link {
                    override suspend fun read(): Int {
                        val byte = link.read()
                        if (first && serial.commands.lastOrNull() == "0100" && ++consumed >= 9) prefixSeen.complete(Unit)
                        return byte
                    }
                }
            }
        }
        var retained: ObdRead? = null
        supervisorScope {
            val job = async { ObdReader.discover(connector, onRetained = { retained = it }) }
            try {
                withTimeout(1000) { prefixSeen.await() }; serials.first().close()
                try { withTimeout(2000) { job.await() }; fail("Detach accepted") } catch (_: IOException) { }
                assertEquals("7E8 06 41", retained!!.setupEvents.last().text)
                assertFalse(retained!!.setupEvents.last().complete)
            } finally { job.cancelAndJoin() }
        }
        assertEquals(listOf(ObdEcu(6, "7E8")), withTimeout(2000) { ObdReader.discover(connector).ecus })
        assertEquals(2, serials.size); assertTrue(serials.all { it.closed.get() })
    }
    @Test fun cancellationDuringUsbReadRetainsPrefixAndClosesOnlySelectedAttachment() = runBlocking {
        val selectedSerial = Serial { command -> if (command == "0100") "7E8 06 41" else response(command) }
        val otherSerial = Serial(::response)
        val otherIdentity = identity.copy(name = "/dev/bus/usb/001/001", deviceId = 1001)
        val attachments = linkedMapOf(otherIdentity.name to (otherIdentity to otherSerial), identity.name to (identity to selectedSerial))
        val byteSeen = CompletableDeferred<Unit>()
        var retained: ObdRead? = null
        val connector = object : ObdConnector {
            override val description = "Selected simulated USB attachment"
            override suspend fun open(): ObdLink {
                val chosen = findObdUsbAttachment(attachments, identity) { it.first }.second
                val link = ObdUsbSerialLink(chosen)
                var count = 0
                return object : ObdLink by link {
                    override suspend fun read(): Int {
                        val value = link.read()
                        if (selectedSerial.commands.lastOrNull() == "0100" && ++count == 9) byteSeen.complete(Unit)
                        return value
                    }
                }
            }
        }
        val job = launch(Dispatchers.IO) { ObdReader.discover(connector, onRetained = { retained = it }) }
        try {
            withTimeout(1000) { byteSeen.await() }; job.cancelAndJoin()
            assertTrue(selectedSerial.closed.get()); assertFalse(otherSerial.closed.get())
            assertTrue(otherSerial.commands.isEmpty())
            assertEquals("7E8 06 41", retained!!.setupEvents.last().text)
            assertFalse(retained!!.setupEvents.last().complete)
        } finally { job.cancelAndJoin(); otherSerial.close() }
    }
    @Test fun serialLineErrorPreservesRawButCannotCompleteSuccessfulReply() = runBlocking {
        val serial = Serial { null }
        ObdUsbSerialLink(serial).use { link ->
            serial.feed("OK\r>", 0x62)
            assertThrows(IOException::class.java) { link.available() }
            // Packet bytes and line failure are published together; no response can succeed.
            try { link.write(byteArrayOf(65)); fail("Write succeeded after damaged payload became visible") } catch (_: IOException) { }
            try { link.read(); fail("Serial line error hidden") } catch (_: IOException) { }
            val raw = StringBuilder()
            while (true) raw.append((link.pollReceived() ?: break).toChar())
            assertEquals("OK\r>", raw.toString())
        }
    }
    @Test fun damagedPromptAtBridgeBatchLimitFailsBeforeItCanCompleteTheReply() = runBlocking {
        val serial = Serial { null }
        ObdUsbSerialLink(serial).use { link ->
            serial.feed("A".repeat(4095))
            serial.feed(">", 0x62)
            val raw = StringBuilder()
            try {
                raw.append(link.read().toChar())
                while (raw.length < 4096 && link.available() > 0) raw.append(link.pollReceived()!!.toChar())
                fail("Damaged byte at the batch boundary accepted")
            } catch (_: IOException) { }
            while (true) raw.append((link.pollReceived() ?: break).toChar())
            assertEquals("A".repeat(4095) + ">", raw.toString())
        }
    }
    @Test fun immutablePermissionActionCompletesWithoutDeviceOrGrantFillInExtras() {
        var allowed = false
        val route = ObdUsbPermissionRoute("request-1", identity) { allowed }
        assertNull(route.event("another-request"))
        assertEquals(ObdUsbPermissionEvent(identity, false), route.event("request-1"))
        allowed = true
        assertEquals(ObdUsbPermissionEvent(identity, true), route.event("request-1"))
        assertEquals(ObdUsbPermissionEvent(identity.copy(deviceId = 8), false, true), route.event("detached", identity.copy(deviceId = 8)))
    }
    @Test fun detachBeforeWatcherPublicationClosesLateRegistrationExactlyOnce() {
        var connectionCloses = 0; var receiverCloses = 0
        val lease = ObdUsbLease { connectionCloses++ }
        fun register(): Closeable {
            // A detach callback runs after registration but before the handle returns.
            lease.close()
            return Closeable { receiverCloses++ }
        }
        lease.publish(register())
        lease.close()
        assertEquals(1, connectionCloses); assertEquals(1, receiverCloses)
        try { lease.check(); fail("Closed lease accepted") } catch (_: IOException) { }
    }
    @Test fun ordinaryLeaseClosesWatcherAndClaimEvenIfOneCleanupFails() {
        val closed = mutableListOf<String>()
        val lease = ObdUsbLease { closed += "connection" }
        lease.publish(Closeable { closed += "watcher"; throw IOException("unregister failed") })
        lease.claim({ true }, { closed += "interface" })
        lease.close(); lease.close()
        assertEquals(listOf("watcher", "interface", "connection"), closed)
    }
    @Test fun damagedPacketWakesPendingReadOnlyAfterItsRawPayloadIsDrainable() = runBlocking {
        val inbox = ObdUsbInbox()
        var retained = ""
        val job = async(Dispatchers.Unconfined) {
            try { inbox.read(); fail("Damaged packet accepted") } catch (_: IOException) {
                retained = buildString { while (inbox.available() > 0) append(inbox.poll()!!.toChar()) }
            }
        }
        try {
            assertFalse(job.isCompleted)
            inbox.receive(byteArrayOf(1, 0x62) + "7E8 06 41\r>".toByteArray())
            withTimeout(1000) { job.await() }
            assertEquals("7E8 06 41\r>", retained)
        } finally { job.cancelAndJoin() }
    }
    @Test fun malformedPacketsAndQueueOverflowFailBeforeReturningSuccessfulPayload() = runBlocking {
        for (length in listOf(0, 1, 65)) {
            val inbox = ObdUsbInbox(); inbox.receive(ByteArray(length))
            try { inbox.read(); fail("Malformed packet accepted") } catch (_: IOException) { }
            assertEquals(0, inbox.available())
        }
        val bounded = ObdUsbInbox(3)
        bounded.receive(byteArrayOf(1, 0x60, 65, 66, 67, 68))
        try { bounded.read(); fail("Overflow accepted") } catch (_: IOException) { }
        assertEquals(3, bounded.available())
        assertEquals(listOf(65, 66, 67), List(3) { bounded.poll() })
    }
    @Test fun inactiveUsbDetachDoesNotInvalidateTcpOrBluetoothDiscovery() {
        assertTrue(usbDetachAffectsAcquisition("usb", identity, identity))
        for (transport in listOf("tcp", "classic", "ble")) assertFalse(usbDetachAffectsAcquisition(transport, identity, identity))
        assertFalse(usbDetachAffectsAcquisition("usb", identity, identity.copy(deviceId = 9)))
        assertFalse(usbDetachAffectsAcquisition("usb", null, identity))
    }
    @Test fun cancellationBetweenUsbReadReturnAndPublicationRetainsReceivedPacket() = runBlocking {
        val returned = java.util.concurrent.CountDownLatch(1)
        val publish = java.util.concurrent.CountDownLatch(1)
        val closed = AtomicBoolean(false)
        val serial = Serial { command -> if (command == "0100") "7E8 06 41" else response(command) }
        val driver = object : ObdUsbSerialDriver by serial {
            override fun readPacket(timeoutMillis: Int): ByteArray? {
                val packet = serial.readPacket(timeoutMillis)
                if (packet != null && serial.commands.lastOrNull() == "0100") {
                    returned.countDown()
                    check(publish.await(2, TimeUnit.SECONDS))
                }
                return packet
            }
            override fun close() { closed.set(true); serial.close() }
        }
        val connector = object : ObdConnector {
            override val description = "Simulated in-flight USB packet"
            override suspend fun open(): ObdLink = ObdUsbSerialLink(driver)
        }
        var retained: ObdRead? = null
        val job = launch(Dispatchers.IO) { ObdReader.discover(connector, onRetained = { retained = it }) }
        try {
            assertTrue(returned.await(2, TimeUnit.SECONDS))
            job.cancel()
            // Finalization cannot finish while the acquisition IO call is still in flight.
            assertNull(withTimeoutOrNull(50) { job.join(); true })
            assertNull(retained)
            publish.countDown()
            withTimeout(2000) { job.join() }
            assertEquals("7E8 06 41", retained!!.setupEvents.last().text)
            assertFalse(retained!!.setupEvents.last().complete); assertTrue(closed.get())
        } finally { publish.countDown(); job.cancelAndJoin() }
    }
    @Test fun unsupportedBulkGeometryNeverProducesAnEnabledInventoryProfile() {
        for (geometry in listOf(emptyList(), endpoints.take(1), endpoints.map { it.copy(packetSize = 512) },
            endpoints.map { it.copy(type = 3) }, endpoints + ObdUsbEndpoint(2, 0x80, 64))) {
            assertNull(ObdUsbProfiles.find(0x0403, 0x6001, listOf(255), geometry))
            assertNull(ObdUsbProfiles.find(0x0403, 0x6015, listOf(255), geometry))
        }
        assertNotNull(ObdUsbProfiles.find(0x0403, 0x6001, listOf(255), endpoints))
    }
    @Test fun attachmentSelectionRequiresExactPathAndCurrentIdentity() {
        val other = identity.copy(name = "/dev/bus/usb/001/001", deviceId = 1001)
        val rows = linkedMapOf(other.name to other, identity.name to identity)
        assertEquals(identity, findObdUsbAttachment(rows, identity) { it })
        for (selected in listOf(identity.copy(name = "missing"), identity.copy(deviceId = 22), identity.copy(product = 0x6015))) {
            try { findObdUsbAttachment(rows, selected) { it }; fail("Mismatched attachment accepted") } catch (_: IOException) { }
        }
    }
    private suspend fun readUsbPrompt(link: ObdLink, timeout: Long = 1000): String = withTimeout(timeout) {
        withContext(Dispatchers.IO) {
            buildString {
                while (lastOrNull() != '>') {
                    currentCoroutineContext().ensureActive()
                    try { append(link.read().toChar()) } catch (_: java.net.SocketTimeoutException) { }
                }
            }
        }
    }
    @Test fun missingPromptHonorsFixtureDeadlineAndClosesItsDriver() = runBlocking {
        val serial = Serial { "reply without terminator" }
        try {
            ObdUsbSerialLink(serial).use { link ->
                link.write("ATD\r".toByteArray())
                readUsbPrompt(link, 50)
            }
            fail("Missing prompt accepted")
        } catch (_: TimeoutCancellationException) { assertTrue(serial.closed.get()) }
    }
    @Test fun statusOnlyUartErrorAfterFinalCommandCannotMarkCaptureSuccessful() = runBlocking {
        val serial = Serial(::response)
        serial.afterWrite = { command -> if (command == "0A") {
            repeat(3) { serial.packets.add(byteArrayOf(1, 0x60)) }
            serial.packets.add(byteArrayOf(1, 0x62))
        } }
        val connector = object : ObdConnector {
            override val description = "Simulated final UART status failure"
            override suspend fun open(): ObdLink = ObdUsbSerialLink(serial)
        }
        val read = withTimeout(5000) { ObdReader.snapshot(connector, ObdEcu(6, "7E8")) }
        assertTrue(read.interrupted)
        assertTrue(read.failure!!.contains("serial"))
        assertEquals("0A", read.events.last().request)
        assertEquals("NO DATA\r>", read.events.last().text)
        assertTrue(serial.closed.get())
    }
    @Test fun unsolicitedPreflightBytesAreRetainedWithoutSendingACommand() = runBlocking {
        val serial = Serial(::response)
        repeat(3) { serial.packets.add(byteArrayOf(1, 0x60)) }
        serial.feed("ELM startup banner\r>")
        val connector = object : ObdConnector {
            override val description = "Simulated unsolicited USB preflight"
            override suspend fun open(): ObdLink = ObdUsbSerialLink(serial)
        }
        var retained: ObdRead? = null
        try {
            withTimeout(1000) { ObdReader.discover(connector, onRetained = { retained = it }) }
            fail("Unsolicited data accepted")
        } catch (_: IOException) { }
        assertTrue(serial.commands.isEmpty()); assertTrue(serial.closed.get())
        assertTrue(retained!!.interrupted)
        assertEquals("ELM startup banner\r", retained!!.setupEvents.single().text)
        assertFalse(retained!!.setupEvents.single().complete)
    }
    @Test fun unexpectedPacketAfterFinalPromptRetainsItsBoundaryAndPayload() = runBlocking {
        val serial = Serial(::response)
        serial.afterWrite = { command -> if (command == "0A") {
            repeat(3) { serial.packets.add(byteArrayOf(1, 0x60)) }
            serial.feed("UNSOLICITED\r")
        } }
        val connector = object : ObdConnector {
            override val description = "Simulated unexpected post-prompt USB packet"
            override suspend fun open(): ObdLink = ObdUsbSerialLink(serial)
        }
        val read = withTimeout(5000) { ObdReader.snapshot(connector, ObdEcu(6, "7E8")) }
        assertTrue(read.interrupted)
        assertEquals("NO DATA\r>UNSOLICITED\r", read.events.last().text)
        assertTrue(serial.closed.get())
    }
    @Test fun benignFinalStatusPacketsAreDrainedWithoutInventingAFailure() = runBlocking {
        val serial = Serial(::response)
        serial.afterWrite = { command -> if (command == "0A") {
            repeat(3) { serial.packets.add(byteArrayOf(1, 0x60)) }
        } }
        val connector = object : ObdConnector {
            override val description = "Simulated benign final USB status"
            override suspend fun open(): ObdLink = ObdUsbSerialLink(serial)
        }
        val read = withTimeout(5000) { ObdReader.snapshot(connector, ObdEcu(6, "7E8")) }
        assertFalse(read.interrupted); assertNull(read.failure)
        assertTrue(serial.packets.isEmpty()); assertTrue(serial.closed.get())
    }
    @Test fun endlessStatusPacketsFailAtBoundAndCloseWithoutSendingACommand() = runBlocking {
        var polls = 0
        var closed = false
        val driver = object : ObdUsbSerialDriver {
            override suspend fun configure(baud: Int) { }
            override fun readPacket(timeoutMillis: Int): ByteArray {
                assertEquals(1, timeoutMillis); polls++
                return byteArrayOf(1, 0x60)
            }
            override fun write(bytes: ByteArray): Int { fail("Command sent during status flood"); return 0 }
            override fun close() { closed = true }
        }
        val connector = object : ObdConnector {
            override val description = "Simulated endless USB status packets"
            override suspend fun open(): ObdLink = ObdUsbSerialLink(driver)
        }
        var retained: ObdRead? = null
        try {
            withTimeout(1000) { ObdReader.discover(connector, onRetained = { retained = it }) }
            fail("Status flood accepted")
        } catch (error: IOException) { assertTrue(error.message!!.contains("status packets")) }
        assertEquals(64, polls); assertTrue(closed)
        assertTrue(retained!!.interrupted); assertEquals("", retained!!.setupEvents.single().text)
    }
    @Test fun partialUsbWritesFailWithoutRetryOrCommandReplay() = runBlocking {
        val serial = Serial { null }; serial.shortWrite = true
        ObdUsbSerialLink(serial).use { link ->
            try { link.write("ATD\r".toByteArray()); fail("Short write accepted") } catch (e: IOException) { assertTrue(e.message!!.contains("incomplete")) }
            assertEquals(listOf("ATD"), serial.commands)
        }
    }
}
