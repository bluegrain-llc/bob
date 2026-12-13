package com.bluegrain.garageaid

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import org.json.JSONObject
import java.io.IOException

/** Reuses one authenticated connection. Disconnects fail drafts; they never replay a turn. */
internal class TurnSocket(private val client: OkHttpClient, private val prefs: GarageAidPreferences,
    private val connection: ServerConnection = prefs.connection) : AutoCloseable {
    private val lock = Any()
    private val turns = Mutex()
    private var socket: WebSocket? = null
    private var connected: CompletableDeferred<WebSocket>? = null
    private var address = ""
    private var credential = ""
    private var generation = 0L
    private var activeId: String? = null
    private var active: Channel<JSONObject>? = null
    private var closed = false

    suspend fun warm() { connect() }
    private suspend fun connect(): WebSocket {
        val pending = synchronized(lock) {
            check(!closed) { "Connection closed" }
            val url = connection.url.trimEnd('/') + "/v1/socket"
            val token = connection.token
            if (address == url && credential == token && connected != null) connected!! else {
                socket?.cancel(); generation++
                val revision = generation
                address = url; credential = token
                val ready = CompletableDeferred<WebSocket>(); connected = ready
                val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
                socket = client.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) = synchronized(lock) {
                        if (generation == revision && !closed) ready.complete(webSocket) else webSocket.cancel()
                        Unit
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        synchronized(lock) {
                            if (generation != revision || closed) return
                            val message = runCatching { check(text.length <= 200_000); JSONObject(text) }.getOrElse {
                                fail(revision, IOException("The server returned an invalid response")); webSocket.cancel(); return
                            }
                            if (message.optString("type") == "error" && message.isNull("request_id")) {
                                fail(revision, IOException("The server rejected the message")); webSocket.cancel(); return
                            }
                            if (activeId == null || message.optString("request_id") != activeId) return
                            if (active?.trySend(message)?.isFailure == true) {
                                fail(revision, IOException("Too many server events")); webSocket.cancel()
                            }
                        }
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { fail(revision, IOException("Connection closed. Your draft is saved")) }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { fail(revision, IOException("The server is unavailable. Your files and draft are saved", t)) }
                })
                ready
            }
        }
        return withTimeout(10_000) { pending.await() }
    }
    private fun fail(revision: Long, error: Exception) = synchronized(lock) {
        if (generation == revision) {
            connected?.completeExceptionally(error); connected = null; socket = null
            active?.cancel(CancellationException(error.message, error))
        }
    }
    suspend fun turn(payload: JSONObject, onEvent: (JSONObject) -> Unit = {}, action: suspend (JSONObject) -> JSONObject): JSONObject = turns.withLock {
        val connection = connect()
        val id = payload.getString("id")
        val messages = Channel<JSONObject>(16)
        synchronized(lock) { activeId = id; active = messages }
        var complete = false
        try {
            check(connection.send(JSONObject().put("type", "turn").put("request", payload).toString())) { "Could not send the question. Your draft is saved" }
            withTimeout(160_000) {
                for (message in messages) {
                    currentCoroutineContext().ensureActive()
                    synchronized(lock) { check(active === messages && socket === connection) { "Connection interrupted. Your draft is saved" } }
                    when (message.getString("type")) {
                        "audio", "voice_text", "agent_status" -> onEvent(message)
                        "action" -> {
                            val request = message.getJSONObject("action")
                            val result = action(request)
                            currentCoroutineContext().ensureActive()
                            val receipt = JSONObject().put("id", request.getString("id")).put("turn_id", id)
                                .put("revision", payload.getLong("revision")).put("expires_at", request.getLong("expires_at")).put("result", result)
                            check(connection.send(JSONObject().put("type", "tool_result").put("request", receipt).toString())) { "Could not send the result. Your file is saved" }
                        }
                        "result" -> { complete = true; return@withTimeout message.getJSONObject("response") }
                        "error" -> throw BackendException.from(message.getJSONObject("error"))
                        else -> error("Unknown server event")
                    }
                }
                error("Connection interrupted. Your draft is saved")
            }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw (e.cause as? IOException ?: e)
        } finally {
            if (!complete) connection.send(JSONObject().put("type", "cancel").put("id", id).toString())
            synchronized(lock) { if (activeId == id) { activeId = null; active = null } }
            messages.close()
        }
    }
    override fun close() = synchronized(lock) {
        closed = true; generation++
        val error = IOException("Connection closed")
        active?.cancel(CancellationException(error.message, error)); connected?.completeExceptionally(error)
        socket?.cancel(); socket = null; connected = null
    }
}
