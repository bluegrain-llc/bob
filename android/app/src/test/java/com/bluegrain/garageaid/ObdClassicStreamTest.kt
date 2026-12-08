package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch

class ObdClassicStreamTest {
    @Test fun classicStreamUsesSameFramingAndRetainsDisconnectBeforeExplicitReconnect() {
        ServerSocket(0).use { server ->
            server.soTimeout = 3000
            val executor = Executors.newSingleThreadExecutor()
            val future = executor.submit {
                repeat(2) { attempt ->
                    server.accept().use { socket ->
                        socket.soTimeout = 3000
                        val input = socket.getInputStream(); val output = socket.getOutputStream()
                        try {
                            while (true) {
                                val command = StringBuilder()
                                while (true) {
                                    val byte = input.read()
                                    if (byte < 0) return@use
                                    if (byte == 13) break
                                    command.append(byte.toChar())
                                }
                                val text = when {
                                    command.toString() == "0100" -> if (attempt == 0) "7E8 06 41" else "7E8 06 41 00 00 10 00 00\r>"
                                    command.toString() == "ATDPN" -> "A6\r>"
                                    else -> "OK\r>"
                                }
                                text.chunked(2).forEach { output.write(it.toByteArray()); output.flush() }
                                if (command.toString() == "0100" && attempt == 0) return@use
                            }
                        } catch (_: SocketException) { /* read cancellation closes the stream */ }
                    }
                }
            }
            var closes = 0
            val connector = object : ObdConnector {
                override val description = "Simulated Classic SPP stream; not physical evidence"
                override suspend fun open(): ObdLink {
                    val socket = Socket("127.0.0.1", server.localPort)
                    return ObdStreamLink(socket.getInputStream(), socket.getOutputStream()) { closes++; socket.close() }
                }
            }
            try {
                var partial: ObdRead? = null
                runBlocking {
                    try { ObdReader.discover(connector, onRetained = { partial = it }); fail("Disconnect hidden") }
                    catch (_: IOException) { }
                    assertEquals("7E8 06 41", partial!!.setupEvents.last().text)
                    assertFalse(partial!!.setupEvents.last().complete)
                    assertEquals(listOf(ObdEcu(6, "7E8")), ObdReader.discover(connector).ecus)
                }
                assertEquals(2, closes)
                future.get(4, TimeUnit.SECONDS)
            } finally { server.close(); executor.shutdownNow(); executor.awaitTermination(4, TimeUnit.SECONDS) }
        }
    }
    @Test fun cancelledBlockingBluetoothOperationClosesUnderlyingConnection() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val released = CountDownLatch(1)
        var closed = false
        val job = launch(Dispatchers.IO) {
            boundedBluetooth({ closed = true; released.countDown() }) {
                entered.complete(Unit)
                check(released.await(2, TimeUnit.SECONDS))
            }
        }
        try {
            withTimeout(1000) { entered.await() }
            job.cancelAndJoin()
            assertTrue(closed)
        } finally { released.countDown(); job.cancelAndJoin() }
    }
    @Test fun blockedWriteIsBoundedAndClosesStream() = runBlocking {
        val released = CountDownLatch(1)
        var closed = false
        try {
            boundedBluetooth({ closed = true; released.countDown() }, 30) {
                check(released.await(1, TimeUnit.SECONDS))
            }
            fail("Blocked operation accepted")
        } catch (_: IOException) { assertTrue(closed) }
        finally { released.countDown() }
    }
}
