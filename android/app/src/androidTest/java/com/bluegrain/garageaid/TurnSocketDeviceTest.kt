package com.bluegrain.garageaid

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Real Android OkHttp sockets, with no camera, microphone or production credential. */
class TurnSocketDeviceTest {
    private class Fixture : AutoCloseable {
        val server = MockWebServer()
        val client = OkHttpClient()
        // Instrumentation runs with the target UID, which cannot write the
        // test APK's data directory. Use separate preferences under that UID.
        val prefs = GarageAidPreferences(object : android.content.ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences =
                super.getSharedPreferences("turn-socket-test-$name", mode)
        })
        private val oldUrl = prefs.serverUrl
        private val oldToken = prefs.token
        val incoming = Channel<Pair<WebSocket, JSONObject>>(16)
        val disconnected = CompletableDeferred<Unit>()
        val socket: TurnSocket
        init {
            server.start()
            prefs.serverUrl = server.url("/").toString(); prefs.token = "socket-test-only"
            socket = TurnSocket(client, prefs)
        }
        fun connection() {
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    check(incoming.trySend(webSocket to JSONObject(text)).isSuccess)
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { disconnected.complete(Unit) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { disconnected.complete(Unit) }
            }))
        }
        suspend fun next() = withTimeout(5_000) { incoming.receive() }
        fun payload() = JSONObject().put("id", UUID.randomUUID().toString()).put("revision", 7)
        fun result(ws: WebSocket, payload: JSONObject) {
            assertTrue(ws.send(JSONObject().put("type", "result").put("request_id", payload.getString("id"))
                .put("response", JSONObject().put("answer", "Done")).toString()))
        }
        override fun close() {
            socket.close(); server.close(); client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll()
            incoming.close(); prefs.serverUrl = oldUrl; prefs.token = oldToken
        }
    }
    @Test fun reuseConnectionAndReturnExactToolReceipt() = runBlocking {
        Fixture().use { f -> withTimeout(15_000) {
            f.connection(); f.socket.warm()
            val payload = f.payload(); val actionId = UUID.randomUUID().toString()
            var captures = 0
            val first = async { f.socket.turn(payload) { action ->
                assertEquals(actionId, action.getString("id")); captures++
                JSONObject().put("status", "saved")
            } }
            val (ws, request) = f.next()
            assertEquals("turn", request.getString("type"))
            ws.send(JSONObject().put("type", "action").put("request_id", payload.getString("id"))
                .put("action", JSONObject().put("id", actionId).put("expires_at", 12345)).toString())
            val (_, receipt) = f.next()
            assertEquals("tool_result", receipt.getString("type"))
            with(receipt.getJSONObject("request")) {
                assertEquals(actionId, getString("id")); assertEquals(payload.getString("id"), getString("turn_id"))
                assertEquals(7L, getLong("revision")); assertEquals(12345L, getLong("expires_at"))
                assertEquals("saved", getJSONObject("result").getString("status"))
            }
            f.result(ws, payload); assertEquals("Done", first.await().getString("answer"))
            val next = f.payload()
            val second = async { f.socket.turn(next) { error("No capture expected") } }
            val (same, again) = f.next()
            assertSame(ws, same); assertEquals(next.getString("id"), again.getJSONObject("request").getString("id"))
            // A late response for another turn cannot finish the current one.
            f.result(ws, payload); f.result(ws, next); second.await()
            val handshake = f.server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("/v1/socket", handshake.path); assertEquals("Bearer socket-test-only", handshake.getHeader("Authorization"))
            assertEquals(1, f.server.requestCount); assertEquals(1, captures)
        } }
    }
    @Test fun cancellationSendsCancelAndDoesNotReplayAction() = runBlocking {
        Fixture().use { f -> withTimeout(15_000) {
            f.connection()
            val payload = f.payload(); val entered = CompletableDeferred<Unit>()
            val first = async { f.socket.turn(payload) { entered.complete(Unit); awaitCancellation() } }
            val (ws, _) = f.next()
            ws.send(JSONObject().put("type", "action").put("request_id", payload.getString("id"))
                .put("action", JSONObject().put("id", UUID.randomUUID().toString()).put("expires_at", 12345)).toString())
            entered.await(); first.cancelAndJoin()
            val (_, cancel) = f.next()
            assertEquals("cancel", cancel.getString("type")); assertEquals(payload.getString("id"), cancel.getString("id"))
            val next = f.payload()
            val second = async { f.socket.turn(next) { error("Cancelled capture must not repeat") } }
            val (same, request) = f.next()
            assertSame(ws, same); assertEquals("turn", request.getString("type"))
            assertEquals(next.getString("id"), request.getJSONObject("request").getString("id"))
            f.result(same, next); second.await(); assertEquals(1, f.server.requestCount)
        } }
    }
    @Test fun disconnectFailsDraftAndOnlyExplicitNewTurnReconnects() = runBlocking {
        Fixture().use { f -> withTimeout(15_000) {
            f.connection()
            val first = async { runCatching { f.socket.turn(f.payload()) { error("No capture expected") } } }
            val (ws, _) = f.next(); ws.close(1001, "fixture disconnect")
            assertTrue(first.await().exceptionOrNull() is IOException)
            assertEquals(1, f.server.requestCount)
            f.connection()
            val payload = f.payload()
            val second = async { f.socket.turn(payload) { error("No capture expected") } }
            val (fresh, request) = f.next()
            assertNotSame(ws, fresh)
            assertEquals(payload.getString("id"), request.getJSONObject("request").getString("id"))
            f.result(fresh, payload); second.await(); assertEquals(2, f.server.requestCount)
        } }
    }
    @Test fun disconnectDiscardsActionsQueuedBehindPausedVoiceDelivery() = runBlocking {
        Fixture().use { f -> withTimeout(15_000) {
            f.connection()
            val paused = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val captures = java.util.concurrent.atomic.AtomicInteger()
            val payload = f.payload()
            val result = async(Dispatchers.Default) { runCatching { f.socket.turn(payload, onEvent = {
                paused.countDown(); check(release.await(5, TimeUnit.SECONDS))
            }) { captures.incrementAndGet(); JSONObject().put("status", "saved") } } }
            try {
                val (ws, _) = f.next()
                assertTrue(ws.send(JSONObject().put("type", "voice_text").put("request_id", payload.getString("id")).toString()))
                withContext(Dispatchers.IO) { assertTrue(paused.await(5, TimeUnit.SECONDS)) }
                assertTrue(ws.send(JSONObject().put("type", "action").put("request_id", payload.getString("id"))
                    .put("action", JSONObject().put("id", "queued-action").put("expires_at", 12345)).toString()))
                // An invalid frame fails the client connection while the action is buffered.
                assertTrue(ws.send("invalid-json"))
                withTimeout(5000) { f.disconnected.await() }
                release.countDown()
                assertTrue(result.await().exceptionOrNull() is IOException)
                assertEquals(0, captures.get())
            } finally { release.countDown(); result.cancelAndJoin() }
        } }
    }
    @Test fun protocolErrorWithoutTurnIdFailsPromptly() = runBlocking {
        Fixture().use { f -> withTimeout(15_000) {
            f.connection()
            val result = async { runCatching { f.socket.turn(f.payload()) { error("No capture expected") } } }
            val (ws, _) = f.next()
            ws.send("""{"type":"error","request_id":null,"error":{"code":"invalid_request"}}""")
            assertTrue(result.await().exceptionOrNull() is IOException)
        } }
    }
    @Test fun statusAndVoiceStayOrderedAndLateEventsCannotReachAnotherTurn(): Unit = runBlocking {
        Fixture().use { f -> withTimeout(15_000) {
            f.connection()
            val payload = f.payload()
            val heard = mutableListOf<String>()
            val first = async { f.socket.turn(payload, onEvent = { heard.add(it.getString("type")) }) { error("No capture expected") } }
            val (ws, _) = f.next()
            val types = listOf("agent_status", "voice_text", "audio", "audio")
            for (type in types) ws.send(JSONObject().put("type", type).put("request_id", payload.getString("id")).toString())
            f.result(ws, payload); first.await()
            assertEquals(types, heard)
            val next = f.payload()
            val second = async { f.socket.turn(next, onEvent = { error("Late event reached another turn") }) { error("No capture expected") } }
            f.next()
            ws.send(JSONObject().put("type", "audio").put("request_id", payload.getString("id")).toString())
            ws.send(JSONObject().put("type", "agent_status").put("request_id", payload.getString("id")).toString())
            f.result(ws, next); second.await()
        } }
    }
    @Test fun oversizedPayloadUsesHttpBeforeSubmittingAnything() = runBlocking {
        Fixture().use { f -> withTimeout(15_000) {
            val client = BackendClient(f.prefs)
            try {
                f.server.enqueue(MockResponse().setBody("""{"answer":"Done"}"""))
                val payload = f.payload().put("attachment_fixture", "a".repeat(16 * 1024 * 1024))
                assertEquals("Done", client.turn(payload) { error("No capture expected") }.getString("answer"))
                val request = f.server.takeRequest(1, TimeUnit.SECONDS)!!
                assertEquals("POST", request.method); assertEquals("/v1/turns", request.path)
                assertEquals(1, f.server.requestCount)
            } finally { client.close() }
        } }
    }
}
