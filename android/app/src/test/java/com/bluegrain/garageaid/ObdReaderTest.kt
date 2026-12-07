package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ObdReaderTest {
    private fun simulate(protocol: String = "A6", reply: (String) -> String = { "NO DATA\r" }, test: (Int, List<String>) -> Unit) {
        ServerSocket(0).use { server ->
            val commands = Collections.synchronizedList(mutableListOf<String>())
            val executor = Executors.newSingleThreadExecutor()
            val future = executor.submit {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    val input = socket.getInputStream(); val output = socket.getOutputStream()
                    while (true) {
                        val command = StringBuilder()
                        while (true) {
                            val byte = input.read()
                            if (byte == -1) return@submit
                            if (byte == 13) break
                            command.append(byte.toChar())
                        }
                        val cmd = command.toString(); commands += cmd
                        val text = when {
                            cmd == "ATDPN" -> protocol + "\r"
                            cmd.startsWith("AT") -> "OK\r"
                            else -> reply(cmd)
                        }
                        output.write((text + ">").toByteArray(Charsets.US_ASCII)); output.flush()
                    }
                }
            }
            try { test(server.localPort, commands); future.get(5, TimeUnit.SECONDS) }
            finally { executor.shutdownNow() }
        }
    }
    @Test fun canSnapshotKeepsNoDataAndDistinctEcuRepliesWithoutWrites() {
        simulate(reply = { if (it == "010C") "7E8 04 41 0C 1A F8\r7E9 04 41 0C 00 00\r" else "NO DATA\r" }) { port, commands ->
            val snapshot = runBlocking { ObdReader.snapshot("127.0.0.1", port) }
            assertFalse(snapshot.interrupted)
            assertEquals(22, snapshot.events.size)
            assertTrue(snapshot.events.all { it.protocol == 6 })
            assertEquals("NO DATA\r", snapshot.events[0].text)
            assertTrue(snapshot.events.first { it.request == "010C" }.text.contains("7E9"))
            assertEquals("0A", snapshot.events.last().request)
            assertEquals(listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATSP0", "0100", "ATDPN"), commands.take(10))
            assertTrue(commands.filterNot { it.startsWith("AT") }.all { it == "0100" || it in ObdReader.requests || it == "0A" })
        }
    }
    @Test fun legacyDoesNotRequestPermanentFaultsOrGuessCan() {
        simulate(protocol = "A3") { port, commands ->
            val snapshot = runBlocking { ObdReader.snapshot("127.0.0.1", port) }
            assertEquals(21, snapshot.events.size)
            assertTrue(snapshot.events.all { it.protocol == 3 })
            assertFalse("0A" in commands)
        }
    }
    @Test fun oversizedReplyRetainsOnlyFinishedEarlierEvents() {
        simulate(reply = { if (it == "0101") "X".repeat(8193) else "NO DATA\r" }) { port, _ ->
            val snapshot = runBlocking { ObdReader.snapshot("127.0.0.1", port) }
            assertTrue(snapshot.interrupted)
            assertEquals(listOf("0100"), snapshot.events.map { it.request })
        }
    }
    @Test fun invalidProtocolNeverBecomesAnObservation() {
        simulate(protocol = "AB") { port, _ ->
            assertThrows(java.io.IOException::class.java) { runBlocking { ObdReader.snapshot("127.0.0.1", port) } }
        }
    }
    @Test fun hostnamesAreRejectedWithoutDnsOrConnection() {
        assertThrows(IllegalArgumentException::class.java) { runBlocking { ObdReader.snapshot("example.com", 35000) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { ObdReader.snapshot("999.1.1.1", 35000) } }
    }
    @Test fun cancellationClosesSocketDuringMissingPrompt(): Unit = runBlocking {
        ServerSocket(0).use { server ->
            val executor = Executors.newSingleThreadExecutor()
            val connected = CompletableDeferred<Unit>()
            val future = executor.submit {
                server.accept().use { socket ->
                    socket.soTimeout = 2000
                    val input = socket.getInputStream()
                    while (input.read() != 13) { }
                    connected.complete(Unit)
                    assertEquals(-1, input.read())
                }
            }
            try {
                val read = launch { ObdReader.snapshot("127.0.0.1", server.localPort) }
                withTimeout(3000) { connected.await() }
                read.cancelAndJoin()
                future.get(3, TimeUnit.SECONDS)
            } finally { executor.shutdownNow() }
        }
    }
}
