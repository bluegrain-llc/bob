package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.net.SocketException
import java.io.File
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ObdReaderTest {
    private val ecu = ObdEcu(6, "7E8")
    private fun simulate(protocol: String = "A6", prompt: (String) -> Boolean = { true },
        afterReply: (String) -> Unit = {}, disconnect: (String) -> Boolean = { false },
        adapterReply: (String) -> String? = { null }, reply: (String) -> String = { "NO DATA\r" }, test: (Int, List<String>) -> Unit) {
        ServerSocket(0).use { server ->
            server.soTimeout = 5000
            val commands = Collections.synchronizedList(mutableListOf<String>())
            val executor = Executors.newSingleThreadExecutor()
            val future = executor.submit {
                server.accept().use { socket ->
                    socket.soTimeout = 4000
                    val input = socket.getInputStream(); val output = socket.getOutputStream()
                    try {
                        while (true) {
                            val command = StringBuilder()
                            while (true) {
                                val byte = input.read()
                                if (byte == -1) return@submit
                                if (byte == 13) break
                                command.append(byte.toChar())
                            }
                            val cmd = command.toString(); commands += cmd
                            if (disconnect(cmd)) return@submit
                            val text = adapterReply(cmd) ?: when {
                                cmd == "ATDPN" -> protocol + "\r"
                                cmd.startsWith("AT") -> "OK\r"
                                else -> reply(cmd)
                            }
                            // Deliberately fragmented stream, including response/prompt boundaries.
                            (text + if (prompt(cmd)) ">" else "").chunked(3).forEach {
                                output.write(it.toByteArray(Charsets.US_ASCII)); output.flush()
                            }
                            afterReply(cmd)
                        }
                    } catch (_: SocketException) { /* cancellation closes the client */ }
                }
            }
            try { test(server.localPort, commands); future.get(5, TimeUnit.SECONDS) }
            finally { server.close(); executor.shutdownNow(); executor.awaitTermination(5, TimeUnit.SECONDS) }
        }
    }
    private fun allSupport(command: String) = when (command) {
        "0100" -> "7E8 06 41 00 FF FF FF FF\r7E9 06 41 00 00 00 00 00\r"
        "0120" -> "7E8 06 41 20 FF FF FF FF\r"
        "0140" -> "7E8 06 41 40 FF FF FF FF\r"
        else -> "NO DATA\r"
    }

    @Test fun setupDiscoveryUsesSeparateSupportPagesAndNeverReadsLiveValues() {
        simulate(reply = { request -> when (request) {
            "0100" -> "7E8 06 41 00 00 10 00 01\r7E9 06 41 00 08 00 00 00\r"
            "0120" -> "7E8 06 41 20 80 00 00 00\r"
            else -> "NO DATA\r"
        } }) { port, commands ->
            val result = runBlocking { ObdReader.discoverForSetup(ObdTcpConnector("127.0.0.1", port)) }
            assertNull(result.vin)
            assertEquals(listOf("010C", "0121"), result.readings(ecu).map { it.request })
            assertEquals(listOf("0105"), result.readings(ObdEcu(6, "7E9")).map { it.request })
            assertFalse(result.incompleteSupport)
            assertEquals(listOf("0100", "0120", "0902"), commands.filterNot { it.startsWith("AT") })
        }
    }

    @Test fun setupDiscoveryStopsAfterInterruptedSupportExchangeAndKeepsFirstPage() {
        simulate(reply = { "7E8 06 41 00 00 10 00 01\r" }, disconnect = { it == "0120" }) { port, commands ->
            val result = runBlocking { ObdReader.discoverForSetup(ObdTcpConnector("127.0.0.1", port)) }
            assertNull(result.vin)
            assertEquals(listOf("010C"), result.readings(ecu).map { it.request })
            assertTrue(result.incompleteSupport)
            assertEquals(listOf("0100", "0120"), commands.filterNot { it.startsWith("AT") })
        }
    }

    @Test fun setupVinRequiresCompleteConsistentFramesAndSupportsLegacyNumberedReplies() {
        val frames = listOf("7E8 10 14 49 02 01 31 47 31", "7E8 21 4A 43 35 34 34 34 52", "7E8 22 37 32 35 32 33 36 37")
        val can = frames.joinToString("\r")
        val legacy = "486B104902010000003100\r486B1049020247314A4300\r486B104902033534343400\r486B104902045237323500\r486B104902053233363700"
        assertEquals("1G1JC5444R7252367", obdSetupVin(can, 6))
        assertEquals("1G1JC5444R7252367", obdSetupVin(can.replace("7E8", "18DAF110"), 7))
        assertEquals("1G1JC5444R7252367", obdSetupVin(legacy, 1))
        assertNull(obdSetupVin(frames.take(2).joinToString("\r"), 6))
        assertNull(obdSetupVin(can.replace("7E8 22", "7E9 22"), 6))
        assertNull(obdSetupVin(can + "\r" + can.replace("7E8", "7E9").replace("36 37", "36 38"), 6))
        assertNull(obdSetupVin("NO DATA", 6))
    }

    private class SetupConnector(private val onClose: () -> Unit = {},
        private val reply: (Int, String) -> String?) : ObdConnector {
        override val description = "Simulated BLE adapter"
        val sessions = mutableListOf<MutableList<String>>()
        var closed = 0
            private set

        override suspend fun open(): ObdLink {
            check(closed == sessions.size) { "The previous link is still open" }
            val session = sessions.size
            val commands = mutableListOf<String>().also(sessions::add)
            return object : ObdLink {
                private var input = java.io.ByteArrayInputStream(byteArrayOf())
                override fun available() = input.available()
                override fun pollReceived() = input.read().takeIf { it >= 0 }
                override suspend fun read() = input.read()
                override suspend fun write(bytes: ByteArray) {
                    check(available() == 0)
                    val command = bytes.toString(Charsets.US_ASCII).removeSuffix("\r")
                    commands += command
                    val response = reply(session, command) ?: when (command) {
                        "ATZ" -> "ELM327 v1.5\r>"
                        "ATDPN" -> "A6\r>"
                        "0100" -> "7E8 06 41 00 00 10 00 00\r>"
                        else -> "OK\r>"
                    }
                    input = response.byteInputStream(Charsets.US_ASCII)
                }
                override fun close() { closed++; onClose() }
            }
        }
    }

    @Test fun trailingAdapterSetupDataRestartsWithFreshLinksBeforeProbingVehicle() = runBlocking {
        val connector = SetupConnector { session, command ->
            if (session < 2 && command == "ATCAF1") "OK\r>SEARCHING.\r" else null
        }
        val retained = mutableListOf<ObdRead>()
        assertEquals(ObdDiscovery(6, listOf(ecu)), ObdReader.discover(connector, { retained.add(it) }))
        assertEquals(3, connector.closed)
        assertEquals(listOf("ATZ", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1"), connector.sessions[0])
        assertEquals(connector.sessions[0], connector.sessions[1])
        val successful = connector.sessions[2]
        assertEquals(listOf("0100"), successful.filterNot { it.startsWith("AT") })
        val read = retained.single()
        assertFalse(read.interrupted)
        assertEquals(successful, read.setupEvents.map { it.command })
        assertTrue(read.setupEvents.all { it.complete })
    }

    @Test fun persistentTrailingSetupDataStopsAfterTwoRetriesAndRetainsFailure() = runBlocking {
        val reply = "OK\r>SEARCHING.\r"
        val connector = SetupConnector { _, command -> reply.takeIf { command == "ATCAF1" } }
        val retained = mutableListOf<ObdRead>()
        val error = runCatching { ObdReader.discover(connector, { retained.add(it) }) }.exceptionOrNull()
        assertTrue(error is ObdTransportException)
        assertTrue(error!!.message!!.contains("extra data after replying to ATCAF1"))
        assertEquals(3, connector.closed)
        val read = retained.single()
        assertTrue(read.interrupted)
        assertNull(read.discoveredProtocol)
        assertEquals(error.message, read.failure)
        assertEquals("ATCAF1", read.setupEvents.last().command)
        assertEquals(reply, read.setupEvents.last().text)
        assertFalse(read.setupEvents.last().complete)
        assertTrue(connector.sessions.all { "0100" !in it })
    }

    @Test fun rejectedSettingAndTrailingVehicleDataDoNotReconnect() = runBlocking {
        for ((failedCommand, reply) in listOf("ATE0" to "?\r>", "0100" to "7E8 06 41 00 00 10 00 00\r>EXTRA")) {
            val connector = SetupConnector { _, command -> reply.takeIf { command == failedCommand } }
            val error = runCatching { ObdReader.discover(connector) }.exceptionOrNull()
            assertTrue(error is java.io.IOException)
            assertEquals(1, connector.closed)
            assertEquals(failedCommand, connector.sessions.single().last())
        }
    }

    @Test fun cancellingSetupAfterFramingErrorDoesNotOpenAnotherLink() = runBlocking {
        lateinit var task: Job
        val connector = SetupConnector(onClose = { task.cancel() }) { _, command ->
            "OK\r>EXTRA".takeIf { command == "ATCAF1" }
        }
        val retained = mutableListOf<ObdRead>()
        task = launch(start = CoroutineStart.LAZY) { ObdReader.discover(connector, { retained.add(it) }) }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(1, connector.closed)
        assertEquals(1, connector.sessions.size)
        assertTrue(retained.single().interrupted)
    }

    @Test fun setupVerifiesAdvertisedLiveSignalsInOrderAndAcceptsZero() {
        val directory = File("src/main/assets/obd")
        val decoder = ObdDecoder(JSONObject(File(directory, "review.json").readText()),
            JSONObject(File(directory, "default.json").readText()))
        simulate(reply = { command -> when (command) {
            "0100" -> "7E8 06 41 00 08 18 00 00\r7E9 06 41 00 00 00 00 00\r"
            "010C" -> "7E9 04 41 0C 01 00\r" // This ECU did not advertise RPM.
            "0105" -> "7E8 03 41 05 28 00 00 00 00\r"
            else -> "NO DATA\r"
        } }) { port, commands ->
            val result = runBlocking { ObdReader.checkSetup(ObdTcpConnector("127.0.0.1", port), decoder, {}) }
            val reading = checkNotNull(result.reading)
            assertEquals(ecu, reading.ecu)
            assertEquals("0105", reading.metric.request)
            assertEquals(0.0, reading.value, 0.0)
            assertEquals("7E803410528", reading.reply)
            assertEquals(listOf("0100", "010C", "0105"), commands.filter { it.startsWith("01") })
        }
        for ((mask, advertised) in listOf("00" to false, "10" to true)) {
            simulate(disconnect = { it == "010C" }, reply = { "7E8 06 41 00 00 $mask 00 00\r" }) { port, commands ->
                val result = runBlocking { ObdReader.checkSetup(ObdTcpConnector("127.0.0.1", port), decoder, {}) }
                assertTrue(result.vehicleReplied)
                assertEquals(advertised, result.metricAdvertised)
                assertNull(result.reading)
                assertEquals(advertised, "010C" in commands)
            }
        }
    }
    @Test fun resetBannerInitializesLegacyVehicleWithoutRestoringBrokenDefaults() {
        simulate(protocol = "A3", adapterReply = { command -> when (command) {
            "ATZ" -> "ATZ\r\rELM327 v1.5\r\r"
            "ATD" -> "?\r"
            else -> null
        } }, reply = { "SEARCHING...\r48 6B 00 41 00 BF 9F B9 90 9B\r" }) { port, commands ->
            var retained: ObdRead? = null
            val found = runBlocking { ObdReader.discover(ObdTcpConnector("127.0.0.1", port), { retained = it }) }
            assertEquals(ObdDiscovery(3, listOf(ObdEcu(3, "486B00"))), found)
            assertEquals("ATZ", commands.first())
            assertFalse(commands.contains("ATD"))
            assertTrue(retained!!.setupEvents.first().text.contains("ELM327 v1.5"))
            assertTrue(retained!!.setupEvents.first().complete)
        }
    }
    @Test fun failedVehicleSearchExplainsThatTheDongleItselfResponded() {
        simulate(reply = { "SEARCHING...\rUNABLE TO CONNECT\r" }) { port, commands ->
            var retained: ObdRead? = null
            val failed = runBlocking { runCatching { ObdReader.discover(ObdTcpConnector("127.0.0.1", port), { retained = it }) }.exceptionOrNull() }
            assertTrue(failed!!.message!!.contains("dongle responded"))
            assertFalse(commands.contains("ATDPN"))
            assertEquals(1, commands.count { it == "ATZ" })
            assertEquals(10, commands.count { it == "0100" })
            assertTrue(commands.none { it in ObdReader.requests || it == "04" })
            assertTrue(retained!!.setupEvents.last().text.contains("UNABLE TO CONNECT"))
        }
    }

    @Test fun definitiveAutomaticSearchFailureProbesLegacySupportWithoutRepeatingAcquisition() {
        var selected = 0
        simulate(protocol = "3", adapterReply = { command ->
            if (command.startsWith("ATSP")) selected = command.removePrefix("ATSP").toInt(16)
            null
        }, reply = { if (selected == 3) "48 6B 00 41 00 BF 9F B9 90 9B\r" else "UNABLE TO CONNECT\r" }) { port, commands ->
            val found = runBlocking { ObdReader.discover(ObdTcpConnector("127.0.0.1", port)) }
            assertEquals(ObdDiscovery(3, listOf(ObdEcu(3, "486B00"))), found)
            assertEquals(1, commands.count { it == "ATSP3" })
            assertEquals(2, commands.count { it == "0100" })
            assertFalse(commands.any { it in ObdReader.requests })
        }
    }

    @Test fun continuousReadsRetainIndependentEcusAndStopAfterRequestedCycles() {
        simulate(reply = { command -> when(command) {
            "0100" -> "7E8 06 41 00 08 00 00 00\r7E9 06 41 00 00 00 00 00\r"
            "0105" -> "7E8 03 41 05 82\r7E9 03 41 05 70\r"
            else -> "NO DATA\r"
        } }) { port, commands ->
            val rows=mutableListOf<Pair<String,String?>>()
            runBlocking { ObdReader.monitor(ObdTcpConnector("127.0.0.1",port), { ObdPlan.metrics.filter { it.request=="0105" } }, { event,ecu,_ -> rows+=event.request to ecu?.address },cycles=2) }
            assertEquals(2,commands.count { it=="0105" })
            assertEquals(listOf("7E8","7E8"),rows.filter { it.first=="0105" }.map { it.second })
            assertFalse(commands.any { it in setOf("04","08") })
        }
    }
    @Test fun oneTimeReadCompletesTheMetricCycleWithoutStartingAnother() {
        simulate(reply = ::allSupport) { port,commands ->
            runBlocking { ObdReader.monitor(ObdTcpConnector("127.0.0.1",port),
                { ObdPlan.metrics.filter { it.request in setOf("0105","010C") } },
                { _,_,_ -> },continueReading={ false }) }
            assertEquals(1,commands.count { it=="0105" })
            assertEquals(1,commands.count { it=="010C" })
        }
    }

    @Test fun basicReadNeedsNoVehicleAndKeepsFaultRepliesSeparateByEcuOnOneConnection() {
        simulate(reply = { command -> when (command) {
            "0100" -> "7E8 06 41 00 08 00 00 00\r7E9 06 41 00 00 00 00 00\r"
            "0105" -> "7E8 03 41 05 82\r"
            "03" -> "7E8 04 43 01 01 33\r7E9 02 43 00\r"
            "07" -> "NO DATA\r"
            "0A" -> "7E8 02 4A 00\r"
            else -> "NO DATA\r"
        } }) { port, commands ->
            val faults = mutableListOf<Pair<String, String>>()
            runBlocking { ObdReader.monitor(ObdTcpConnector("127.0.0.1", port),
                { ObdPlan.metrics.filter { it.request == "0105" } }, { event, ecu, _ ->
                    if (event.request == "03" && ecu != null)
                        faults += ecu.address to ObdBasicFaults.decode(event, ecu).getJSONArray("codes").toString()
                }, cycles = 1, includeFaults = true) }
            assertEquals(listOf("7E8" to "[\"P0133\"]", "7E9" to "[]"), faults)
            assertEquals(1, commands.count { it == "0100" })
            assertEquals(1, commands.count { it == "03" })
            assertEquals(1, commands.count { it == "07" })
            assertEquals(1, commands.count { it == "0A" })
            assertEquals(1, commands.count { it == "0105" })
            assertFalse(commands.any { it in setOf("04", "08") })
        }
    }

    @Test fun selectedEcuAcquiresAll24ReviewedQuantitiesAndPreservesExistingReads() {
        simulate(reply = ::allSupport) { port, commands ->
            val snapshot = runBlocking { ObdReader.snapshot("127.0.0.1", port, ecu) }
            assertFalse(snapshot.interrupted)
            assertEquals(24, snapshot.results.size)
            assertTrue(snapshot.results.all { it.status == "no_data" })
            assertEquals(39, snapshot.events.size)
            assertTrue(snapshot.events.all { it.protocol == 6 })
            assertEquals(listOf("0100", "0120", "0140"), snapshot.events.take(3).map { it.request })
            assertTrue(commands.containsAll(ObdPlan.metrics.map { it.request }))
            assertTrue(commands.containsAll(ObdReader.requests + "0A"))
            assertTrue(commands.filterNot { it.startsWith("AT") }.all {
                it in listOf("0100", "0120", "0140", "0A") + ObdReader.requests + ObdPlan.metrics.map { m -> m.request }
            })
        }
    }
    @Test fun supportNeverUnionsEcusAndReconnectRechecksSelectedAddress() {
        simulate(reply = ::allSupport) { port, commands ->
            val selectedOther = runBlocking { ObdReader.snapshot("127.0.0.1", port, ObdEcu(6, "7E9")) }
            assertTrue(selectedOther.results.all { it.status == "unsupported" })
            assertFalse("010C" in commands)
            assertFalse("0120" in commands)
        }
        simulate(reply = { "7E8 06 41 00 00 00 00 00\r" }) { port, commands ->
            val gone = runBlocking { ObdReader.snapshot("127.0.0.1", port, ObdEcu(6, "7E9")) }
            assertTrue(gone.interrupted)
            assertTrue(gone.failure!!.startsWith("Selected ECU"))
            assertTrue(gone.results.all { it.status == "not_attempted" })
            assertEquals(10, commands.size) // Setup only; never read a different ECU after reconnect.
        }
    }
    @Test fun discoveryPreservesComplete29BitAndLegacyHeaders() {
        simulate(protocol = "A7", reply = { "18 DA F1 10 06 41 00 00 10 00 00\r18 DA F1 18 06 41 00 00 00 00 00\r" }) { port, _ ->
            assertEquals(listOf(ObdEcu(7, "18DAF110"), ObdEcu(7, "18DAF118")),
                runBlocking { ObdReader.discover("127.0.0.1", port) }.ecus)
        }
        simulate(protocol = "A3", reply = { "48 6B 10 41 00 00 10 00 00 AA\r" }) { port, _ ->
            assertEquals(listOf(ObdEcu(3, "486B10")), runBlocking { ObdReader.discover("127.0.0.1", port) }.ecus)
        }
    }
    @Test fun negativePendingOtherEcuAndMalformedRepliesKeepDistinctStates() {
        val cases = mapOf("NO DATA\r" to "no_data", "7E8 03 7F 01 78\r" to "response_pending",
            "7E8 03 7F 01 12\r" to "negative_response", "7E9 04 41 0C 1A F8\r" to "missing_or_malformed_selected_reply",
            "7E8 03 41 0C 1A\r" to "malformed_selected_reply", "7E8 04 41 0C 1A F8\r" to "reply_retained_unverified")
        for ((reply, expected) in cases) simulate(reply = { if (it == "0100") "7E8 06 41 00 00 10 00 00\r" else reply }) { port, _ ->
            val read = runBlocking { ObdReader.snapshot("127.0.0.1", port, ecu) }
            assertEquals(expected, read.results.first { it.request == "010C" }.status)
            assertEquals(reply, read.events[1].text)
            assertTrue(read.results.filter { it.request != "010C" }.all { it.status == "unsupported" })
        }
    }
    @Test fun missingSupportChainIsUnknownAndProtocolChangeStopsPlan() {
        simulate(reply = { if (it == "0100") "7E8 06 41 00 00 00 00 01\r" else "NO DATA\r" }) { port, commands ->
            val read = runBlocking { ObdReader.snapshot("127.0.0.1", port, ecu) }
            assertEquals("support_unknown", read.results.first { it.request == "0146" }.status)
            assertFalse("0140" in commands)
            assertFalse("0146" in commands)
        }
        simulate(protocol = "A8", reply = ::allSupport) { port, commands ->
            val read = runBlocking { ObdReader.snapshot("127.0.0.1", port, ecu) }
            assertTrue(read.interrupted)
            assertEquals("Vehicle protocol changed. Discover ECUs again", read.failure)
            assertEquals(1, read.events.size)
            assertFalse("010C" in commands)
        }
    }
    @Test fun timeoutRetainsUnfinishedReplyAndSupportsCleanReconnect() {
        simulate(prompt = { it != "010C" }, reply = { if (it == "0100") "7E8 06 41 00 00 10 00 00\r" else "7E8 04 41 0C 1A" }) { port, _ ->
            val read = runBlocking { ObdReader.snapshot("127.0.0.1", port, ecu, commandMillis = 150) }
            assertTrue(read.interrupted)
            assertEquals("7E8 04 41 0C 1A", read.events.last().text)
            assertEquals("interrupted", read.results.first().status)
        }
        simulate(reply = ::allSupport) { port, _ ->
            assertFalse(runBlocking { ObdReader.snapshot("127.0.0.1", port, ecu) }.interrupted)
        }
    }
    @Test fun cancellationRetainsCompletedAndPartialRepliesAndClosesSocket() = runBlocking {
        val partialSent = CompletableDeferred<Unit>()
        var retained: ObdRead? = null
        simulate(prompt = { it != "010C" }, afterReply = { if (it == "010C") partialSent.complete(Unit) }, reply = {
            if (it == "0100") "7E8 06 41 00 00 10 00 00\r" else "7E8 04 41"
        }) { port, _ -> runBlocking {
            val task = launch { ObdReader.snapshot("127.0.0.1", port, ecu, onRetained = { retained = it }) }
            try { withTimeout(3000) { partialSent.await() } }
            finally { withTimeout(3000) { task.cancelAndJoin() } }
            assertTrue(retained!!.interrupted)
            assertEquals(listOf("0100", "010C"), retained!!.events.map { it.request })
            // Cancellation can race with socket delivery: preserve exactly the received prefix.
            assertTrue("7E8 04 41".startsWith(retained!!.events.last().text))
        } }
    }
    @Test fun detachAndOversizedRepliesRetainEarlierSupportEvidence() {
        for (oversized in listOf(false, true)) simulate(disconnect = { !oversized && it == "010C" }, reply = {
            if (it == "0100") "7E8 06 41 00 00 10 00 00\r" else "X".repeat(8193)
        }) { port, _ ->
            val read = runBlocking { ObdReader.snapshot("127.0.0.1", port, ecu) }
            assertTrue(read.interrupted)
            assertEquals("0100", read.events.first().request)
            assertEquals("010C", read.events.last().request)
            assertEquals(if (oversized) 8192 else 0, read.events.last().text.length)
        }
    }
    @Test fun setupFailuresRetainRawAttemptsWithoutInventingAProtocol() {
        for (fault in listOf("timeout", "detach", "invalid_protocol", "rejected_initialization")) {
            simulate(protocol = if (fault == "invalid_protocol") "AB" else "A6",
                prompt = { fault != "timeout" || it != "ATDPN" },
                disconnect = { fault == "detach" && it == "ATDPN" },
                adapterReply = { if (fault == "rejected_initialization" && it == "ATE0") "?\r" else null },
                reply = { "7E8 06 41 00 00 10 00 00\r" }) { port, _ ->
                var saved: ObdRead? = null
                val read = runBlocking { ObdReader.snapshot("127.0.0.1", port, ecu,
                    onRetained = { saved = it }, commandMillis = 150) }
                assertEquals(read, saved)
                assertTrue(read.interrupted)
                assertTrue(read.events.isEmpty())
                assertNotNull(read.failure)
                assertTrue(read.results.all { it.status == "not_attempted" })
                if (fault == "rejected_initialization") {
                    assertEquals(listOf("ATZ", "ATE0"), read.setupEvents.map { it.command })
                    assertTrue(read.failure!!.contains("ATE0"))
                } else {
                    assertEquals("7E8 06 41 00 00 10 00 00\r", read.setupEvents.first { it.command == "0100" }.text)
                    assertEquals("ATDPN", read.setupEvents.last().command)
                }
            }
        }
    }
    @Test fun cancellationDuringSnapshotSetupRetainsTheUnfinishedAttempt() {
        val sent = CompletableDeferred<Unit>()
        var saved: ObdRead? = null
        simulate(prompt = { it != "0100" }, afterReply = { if (it == "0100") sent.complete(Unit) },
            reply = { "7E8 06 41 00" }) { port, _ -> runBlocking {
            val task = launch { ObdReader.snapshot("127.0.0.1", port, ecu, onRetained = { saved = it }) }
            try { withTimeout(3000) { sent.await() } } finally { withTimeout(3000) { task.cancelAndJoin() } }
            assertTrue(saved!!.events.isEmpty())
            assertEquals("0100", saved!!.setupEvents.last().command)
            assertFalse(saved!!.setupEvents.last().complete)
            assertTrue("7E8 06 41 00".startsWith(saved!!.setupEvents.last().text))
        } }
    }
    @Test fun initialDiscoveryRetainsRawSetupWithoutSelectingAnEcu() {
        for (noData in listOf(false, true)) simulate(reply = {
            if (noData) "NO DATA\r" else "7E8 06 41 00 00 10 00 00\r"
        }) { port, _ ->
            var saved: ObdRead? = null
            val discovery = runBlocking { ObdReader.discover("127.0.0.1", port, onRetained = { saved = it }) }
            assertEquals(if (noData) emptyList<ObdEcu>() else listOf(ecu), discovery.ecus)
            assertNull(saved!!.selectedEcu)
            assertEquals(6, saved!!.discoveredProtocol)
            assertFalse(saved!!.interrupted)
            assertTrue(saved!!.events.isEmpty())
            assertEquals(10, saved!!.setupEvents.size)
            assertTrue(saved!!.results.all { it.status == "not_attempted" })
        }
    }
    @Test fun initialDiscoveryFailureRetainsAttemptsBeforeProtocolConfirmation() {
        simulate(protocol = "AB", reply = { "7E8 06 41 00 00 10 00 00\r" }) { port, _ ->
            var saved: ObdRead? = null
            assertThrows(java.io.IOException::class.java) {
                runBlocking { ObdReader.discover("127.0.0.1", port, onRetained = { saved = it }) }
            }
            assertTrue(saved!!.interrupted)
            assertNull(saved!!.selectedEcu)
            assertNull(saved!!.discoveredProtocol)
            assertEquals("Vehicle protocol could not be identified", saved!!.failure)
            assertEquals("7E8 06 41 00 00 10 00 00\r", saved!!.setupEvents.first { it.command == "0100" }.text)
        }
    }
    @Test fun cancellingInitialDiscoveryRetainsItsUnfinishedResponse() {
        val sent = CompletableDeferred<Unit>()
        var saved: ObdRead? = null
        simulate(prompt = { it != "0100" }, afterReply = { if (it == "0100") sent.complete(Unit) },
            reply = { "7E8 06 41 00" }) { port, _ -> runBlocking {
            val task = launch { ObdReader.discover("127.0.0.1", port, onRetained = { saved = it }) }
            try { withTimeout(3000) { sent.await() } } finally { withTimeout(3000) { task.cancelAndJoin() } }
            assertTrue(saved!!.interrupted)
            assertNull(saved!!.discoveredProtocol)
            assertNull(saved!!.selectedEcu)
            assertEquals("0100", saved!!.setupEvents.last().command)
            assertFalse(saved!!.setupEvents.last().complete)
            assertTrue("7E8 06 41 00".startsWith(saved!!.setupEvents.last().text))
        } }
    }
    @Test fun malformedDuplicateSupportLinesNeverAuthorizeConditionalReads() {
        for (bad in listOf("7E8", "7E8 06 41 00 00 10 ZZ", "garbage")) {
            simulate(reply = { if (it == "0100") "7E8 06 41 00 00 10 00 00\r$bad\r" else "NO DATA\r" }) { port, commands ->
                val read = runBlocking { ObdReader.snapshot("127.0.0.1", port, ecu) }
                assertTrue(read.interrupted)
                assertTrue(read.results.all { it.status == "not_attempted" })
                assertEquals(10, commands.size)
            }
        }
    }
    @Test fun kwpPayloadLengthDoesNotChangeTheSelectedEcu() {
        for (protocol in listOf(4, 5)) simulate(protocol = "A$protocol", reply = { command -> when (command) {
            "0100" -> "86 F1 10 41 00 00 10 00 00 D8\r"
            "010C" -> "84 F1 10 41 0C 1A F8 E4\r"
            else -> "NO DATA\r"
        } }) { port, _ ->
            val selected = ObdEcu(protocol, "86F110")
            val read = runBlocking { ObdReader.snapshot("127.0.0.1", port, selected) }
            assertFalse(read.interrupted)
            assertEquals("reply_retained_unverified", read.results.first { it.request == "010C" }.status)
            assertEquals("84 F1 10 41 0C 1A F8 E4\r", read.events.first { it.request == "010C" }.text)
            assertEquals(selected, read.selectedEcu)
        }
        assertFalse(ObdPlan.matchesEcu(3, "84F110", "86F110"))
        assertFalse(ObdPlan.matchesEcu(4, "84F111", "86F110"))
        assertFalse(ObdPlan.matchesEcu(5, "84F210", "86F110"))
        assertFalse(ObdPlan.matchesEcu(4, "C4F110", "86F110"))
        assertFalse(ObdPlan.matchesEcu(6, "7E9", "7E8"))
    }
    @Test fun interruptedSupportExtensionRetainsItsPrefixBeforeClosing() = runBlocking {
        for (request in listOf("0120", "0140")) for (cancelled in listOf(false, true)) {
            var closed = false
            val commands = mutableListOf<String>()
            val rows = mutableListOf<Pair<ObdEvent, String>>()
            val connector = object : ObdConnector {
                override val description = "Interrupted support fixture, no physical vehicle"
                override suspend fun open() = object : ObdCommandLink {
                    override var unfinished = ""; private set
                    override fun evidence(): Map<String, Any?> = emptyMap()
                    override suspend fun initialize(trace: MutableList<ObdSetupEvent>) = 6 to "7E8 06 41 00 FF FF FF FF\r"
                    override suspend fun exchange(command: String, timeoutMillis: Long): String {
                        commands += command
                        if (command != request) return "7E8 06 41 20 FF FF FF FF\r"
                        unfinished = "7E8 06 41 " + command.takeLast(2)
                        if (cancelled) throw CancellationException("Cancelled support extension")
                        throw java.io.IOException("Adapter disconnected")
                    }
                    override fun available() = 0
                    override fun pollReceived(): Int? = null
                    override suspend fun read(): Int = error("Command fixture")
                    override suspend fun write(bytes: ByteArray): Unit = error("Command fixture")
                    override fun close() { closed = true }
                }
            }
            try {
                ObdReader.monitor(connector, { emptyList() }, { event, ecu, status ->
                    assertNull(ecu); rows += event to status
                }, cycles = 1)
                fail("Interrupted support reply accepted")
            } catch (_: java.io.IOException) { assertFalse(cancelled) }
            catch (_: CancellationException) { assertTrue(cancelled) }
            assertTrue(closed)
            assertEquals(1, commands.count { it == request })
            assertEquals(request, rows.last().first.request)
            assertEquals("7E8 06 41 " + request.takeLast(2), rows.last().first.text)
            assertEquals("interrupted", rows.last().second)
        }
    }
    @Test fun invalidProtocolAndHostnamesAreRejected() {
        simulate(protocol = "AB") { port, _ ->
            assertThrows(java.io.IOException::class.java) { runBlocking { ObdReader.discover("127.0.0.1", port) } }
        }
        for (host in listOf("example.com", "999.1.1.1")) assertThrows(IllegalArgumentException::class.java) {
            runBlocking { ObdReader.discover(host, 35000) }
        }
    }
    @Test fun ambiguousAndTruncatedSupportNeverAdvertisesAPid() {
        assertNull(ObdPlan.bitmap("7E8 06 41 00 00 10 00 00\r7E8 06 41 00 00 10 00 00\r", ecu, 0))
        assertNull(ObdPlan.bitmap("7E8 06 41 00 00 10\r", ecu, 0))
        assertNull(ObdPlan.bitmap("7E8 06 41 00 00 10 00 00\r7E8 06 41 00 00 10\r", ecu, 0))
    }
}
