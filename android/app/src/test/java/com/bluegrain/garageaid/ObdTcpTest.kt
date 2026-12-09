package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.net.SocketTimeoutException

class ObdTcpTest {
    @Test fun cancellingBackpressuredWritePreservesReplyAndReturnsPromptly() = runBlocking<Unit> {
        backpressuredWrite(cancel = true)
    }
    @Test fun timedOutBackpressuredWritePreservesReplyAndReturnsPromptly() = runBlocking<Unit> {
        backpressuredWrite(cancel = false)
    }
    @Test fun closingRetainsOnlyTheBoundedIncomingPrefix() = runBlocking<Unit> {
        ServerSocket(0).use { server ->
            server.soTimeout = 2000
            ObdTcpConnector("127.0.0.1", server.localPort).open().use { link ->
                server.accept().use { peer ->
                    val input = ByteArray(65537) { 'A'.code.toByte() }
                    peer.getOutputStream().apply { write(input); flush() }
                    withTimeout(2000) { while (link.available() < input.size) delay(1) }
                    link.close()
                    val retained = buildString { while (true) append((link.pollReceived() ?: break).toChar()) }
                    assertEquals("A".repeat(65536), retained)
                    assertEquals(0, link.available())
                }
            }
        }
    }
    @Test fun openIdleConnectionIsRejectedByClosedConnectionCheck() = runBlocking<Unit> {
        ServerSocket(0).use { server ->
            server.soTimeout = 2000
            ObdTcpConnector("127.0.0.1", server.localPort).open().use { link ->
                server.accept().use {
                    try { withTimeout(2000) { assertClosed(link) }; fail("Open connection passed the closure check") }
                    catch (_: SocketTimeoutException) { }
                }
            }
        }
    }
    private suspend fun assertClosed(link: ObdLink) {
        try { link.read(); fail("Closed connection accepted a read") }
        catch (error: ObdTransportException) { assertEquals("TCP connection is closed", error.message) }
    }
    private suspend fun backpressuredWrite(cancel: Boolean) {
        ServerSocket(0).use { server ->
            server.receiveBufferSize = 1024
            server.soTimeout = 2000
            ObdTcpConnector("127.0.0.1", server.localPort).open().use { link ->
                server.accept().use { peer ->
                    peer.receiveBufferSize = 1024
                    peer.soTimeout = 2000
                    supervisorScope {
                        val writing = async(Dispatchers.IO) { link.write(ByteArray(8 * 1024 * 1024)) }
                        try {
                            // Receiving the first byte proves the worker entered output.write.
                            assertEquals(0, peer.getInputStream().read())
                            val prefix = "7E8 04 41 0C 1A"
                            peer.getOutputStream().apply { write(prefix.toByteArray()); flush() }
                            withTimeout(2000) { while (link.available() < prefix.length) delay(1) }
                            // No further outbound bytes are drained: the large write stays pending.
                            assertFalse("Write did not encounter backpressure", writing.isCompleted)
                            if (cancel) {
                                writing.cancel()
                                withTimeout(2000) { writing.join() }
                            } else {
                                try { withTimeout(5000) { writing.await() }; fail("Blocked write did not time out") }
                                catch (error: ObdTransportException) { assertTrue(error.message!!.contains("TCP write timed out")) }
                            }
                            val retained = buildString { while (true) append((link.pollReceived() ?: break).toChar()) }
                            assertEquals(prefix, retained)
                            assertEquals(0, link.available())
                            assertClosed(link)
                        } finally {
                            link.close()
                            withTimeout(2000) { writing.cancelAndJoin() }
                        }
                    }
                }
            }
        }
    }
}
