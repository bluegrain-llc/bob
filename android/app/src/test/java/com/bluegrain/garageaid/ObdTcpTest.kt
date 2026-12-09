package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket

class ObdTcpTest {
    @Test fun cancellingBackpressuredWriteClosesSocketAndReturnsPromptly() = runBlocking<Unit> {
        ServerSocket(0).use { server ->
            server.receiveBufferSize = 1024
            server.soTimeout = 2000
            ObdTcpConnector("127.0.0.1", server.localPort).open().use { link ->
                server.accept().use { peer ->
                    peer.receiveBufferSize = 1024
                    supervisorScope {
                        val writing = async(Dispatchers.IO) { link.write(ByteArray(8 * 1024 * 1024)) }
                        try {
                            // The peer deliberately never drains its receive window.
                            delay(100)
                            assertFalse("Write did not encounter backpressure", writing.isCompleted)
                            writing.cancel()
                            withTimeout(2000) { writing.join() }
                            assertThrows(IOException::class.java) { link.available() }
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
