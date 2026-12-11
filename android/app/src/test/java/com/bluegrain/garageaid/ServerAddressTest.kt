package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class ServerAddressTest {
    @Test fun acceptsHttpsBasePathsAndPrivateHttp() {
        assertEquals("https://example.com/bob", ServerAddress.normalize(" https://example.com/bob/ "))
        assertEquals("https://example.com", ServerAddress.normalize("https://example.com/"))
        assertEquals("http://100.83.203.0:18787", ServerAddress.normalize("http://100.83.203.0:18787"))
        assertEquals("http://127.0.0.1:18790/bob", ServerAddress.normalize("http://127.0.0.1:18790/bob"))
    }
    @Test fun configuredAppIgnoresOldAddressesAndTokens() {
        val embedded = ServerConnection("https://garage.example/api", "built-in")
        assertEquals(embedded, ServerAddress.connection(embedded, null, null, false))
        for (address in listOf(null, embedded.url, "https://old.example/api")) {
            assertEquals(embedded, ServerAddress.connection(embedded, address, "old-token", false))
        }
    }
    @Test fun pendingCredentialEditsFromAnOlderInstallAreRejected() {
        for (kind in listOf("server", "all")) {
            val legacy = """{"id":"old","account":"account","kind":"$kind","server":"https://old.example","token":"old-token","recognition":"VOSK"}"""
            assertThrows(IllegalArgumentException::class.java) { PendingStopAction.decode(legacy) }
        }
    }
    @Test fun testFixturesCanConnectToALocalEndpoint() {
        val embedded = ServerConnection("https://garage.example/api", "built-in")
        assertEquals(ServerConnection("http://127.0.0.1:9", "fixture"),
            ServerAddress.connection(embedded, "http://127.0.0.1:9", "fixture", true))
    }
    @Test fun rejectsCleartextPublicHostsCredentialsAndUrlParameters() {
        listOf("", "ftp://example.com", "http://example.com", "http://192.168.0.7", "http://100.63.0.1",
            "http://100.128.0.1", "http://100.64.foo.1.2", "https://example.com/bob?key=value",
            "https://example.com/bob#token", "https://user:password@example.com/bob").forEach { assertNull(it, ServerAddress.normalize(it)) }
    }
}
