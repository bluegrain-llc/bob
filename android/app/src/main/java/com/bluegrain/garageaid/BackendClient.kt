package com.bluegrain.garageaid

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class GarageAidAnswer(val transcript: String, val answer: String)
internal class BackendException(val code: String, message: String) : IOException(message) {
    companion object {
        fun from(error: JSONObject) = BackendException(error.optString("code"), error.optString("message", "Server error"))
    }
}
class BackendClient internal constructor(private val prefs: GarageAidPreferences, private val connection: ServerConnection) {
    constructor(prefs: GarageAidPreferences) : this(prefs, prefs.connection)
    private val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(155, TimeUnit.SECONDS).callTimeout(160, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).pingInterval(15, TimeUnit.SECONDS).build()
    private val socket = TurnSocket(client, prefs, connection)
    suspend fun warm() = socket.warm()
    suspend fun ask(wav: ByteArray, frame: VisualFrame): GarageAidAnswer = ask(frame, wav = wav)
    suspend fun ask(transcript: String, frame: VisualFrame): GarageAidAnswer = ask(frame, transcript = transcript)
    private suspend fun ask(frame: VisualFrame, wav: ByteArray? = null, transcript: String? = null): GarageAidAnswer {
        val id = UUID.randomUUID().toString()
        val source = JSONObject().put("source_id", frame.sourceId).put("captured_at", frame.capturedAt).put("width", frame.width).put("height", frame.height)
        val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("image", "capture.jpg", frame.jpeg.toRequestBody("image/jpeg".toMediaType()))
            .addFormDataPart("request_id", id).addFormDataPart("source", source.toString())
        if (transcript != null) builder.addFormDataPart("transcript", transcript)
        else builder.addFormDataPart("audio", "question.wav", checkNotNull(wav).toRequestBody("audio/wav".toMediaType()))
        val body = builder.build()
        val request = Request.Builder().url(connection.url.trimEnd('/') + "/v1/ask").header("Authorization", "Bearer ${connection.token}").post(body).build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("The server is unavailable. Check Tailscale and your network, then repeat your question", e))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            val raw = boundedResponse(checkNotNull(it.body) { "The server returned an empty answer" }, 256 * 1024)
                            val json = try { JSONObject(raw) } catch (_: Exception) { error("The server returned an invalid response. Try again or contact your administrator") }
                            if (!it.isSuccessful) error(json.optJSONObject("error")?.optString("message") ?: "Server error (${it.code}). Repeat your question")
                            check(json.getString("request_id") == id) { "The server returned an answer for a different request" }
                            val answer = GarageAidAnswer(json.getString("transcript"), json.getString("answer"))
                            check(answer.answer.isNotBlank() && answer.answer.length <= 16_000) { "Invalid server response" }
                            if (continuation.isActive) continuation.resume(answer)
                        }
                    } catch (e: Exception) { if (continuation.isActive) continuation.resumeWithException(e) }
                }
            })
        }
    }
    suspend fun json(path: String, body: JSONObject? = null): String {
        val request = Request.Builder().url(connection.url.trimEnd('/') + path).header("Authorization", "Bearer ${connection.token}")
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request.build()); continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (continuation.isActive) continuation.resumeWithException(IOException("The server is unavailable. Your files and draft are saved", e)) }
                override fun onResponse(call: Call, response: Response) {
                    try { response.use {
                        val raw = boundedResponse(checkNotNull(it.body) { "The server returned an empty answer" }, 8 * 1024 * 1024)
                        if (!it.isSuccessful) throw runCatching { BackendException.from(JSONObject(raw).getJSONObject("error")) }
                            .getOrDefault(BackendException("http_error", "Server error: ${it.code}"))
                        if (continuation.isActive) continuation.resume(raw)
                    } } catch (e: Exception) { if (continuation.isActive) continuation.resumeWithException(e) }
                }
            })
        }
    }
    /** Knowledge downloads are bounded even when the server omits Content-Length. */
    internal suspend fun knowledgeBytes(path: String, limit: Int): ByteArray = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(connection.url.trimEnd('/') + path)
            .header("Authorization", "Bearer ${connection.token}").build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (continuation.isActive) continuation.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                try { response.use {
                    check(it.isSuccessful) { "Car knowledge download failed (${it.code}). Check connectivity and server package availability." }
                    val body = checkNotNull(it.body)
                    require(body.contentLength() in -1..limit.toLong())
                    val bytes = body.byteStream().use { input ->
                        val out = java.io.ByteArrayOutputStream(); val chunk = ByteArray(8192)
                        while (true) { val count = input.read(chunk); if (count < 0) break
                            require(out.size() + count <= limit); out.write(chunk, 0, count)
                        }
                        out.toByteArray()
                    }
                    if (continuation.isActive) continuation.resume(bytes)
                } } catch (e: Exception) { if (continuation.isActive) continuation.resumeWithException(e) }
            }
        })
    }
    suspend fun turn(payload: JSONObject, voiceEvent: (JSONObject) -> Unit = {}, action: suspend (JSONObject) -> JSONObject): JSONObject {
        // OkHttp limits its WebSocket send queue to 16 MiB. Preserve the HTTP
        // upload path for unusually large valid attachments, before any send.
        if (payload.toString().toByteArray().size <= 16 * 1024 * 1024 - 1024) return socket.turn(payload, voiceEvent, action)
        check(payload.optString("voice_provider") != VoiceProvider.GEMINI_LIVE.name) { "Reduce attachment count or size to use the AI voice service" }
        return coroutineScope {
            val response = async { JSONObject(json("/v1/turns", payload)) }
            val events = launch {
                val handled = mutableSetOf<String>()
                while (isActive) {
                    delay(400)
                    val request = JSONObject(json("/v1/turns/${payload.getString("id")}/actions?device_id=${prefs.deviceId}&revision=${payload.getLong("revision")}")).optJSONObject("action") ?: continue
                    if (!handled.add(request.getString("id"))) continue
                    val result = action(request)
                    json("/v1/tool-results", JSONObject().put("id", request.getString("id")).put("turn_id", payload.getString("id"))
                        .put("revision", payload.getLong("revision")).put("expires_at", request.getLong("expires_at")).put("result", result))
                }
            }
            try { response.await() } finally { events.cancelAndJoin() }
        }
    }
    suspend fun syncSession(item: LibraryDatabase.Session) = JSONObject(json("/v1/sessions", JSONObject().put("id", item.id).put("title", item.title).put("configuration", item.configuration)))
    suspend fun event(kind: String, selected: String?, revision: Long) = json("/v1/device-events", JSONObject().put("id", UUID.randomUUID().toString()).put("device_id", prefs.deviceId).put("revision", revision).put("selected_session_id", selected ?: JSONObject.NULL).put("kind", kind).put("expires_at", System.currentTimeMillis() / 1000 + 30))
    suspend fun cancel(id: String) = json("/v1/turns/$id/cancel", JSONObject())
    suspend fun transcribe(wav: ByteArray): String = JSONObject(json("/v1/transcribe", JSONObject().put("audio", android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP)))).getString("text")
    fun close() {
        socket.close(); client.dispatcher.cancelAll()
        // Closing a pooled TLS socket can write close_notify. Service teardown
        // runs on the main thread; perform transport cleanup independently of
        // the service's cancelled scope.
        CoroutineScope(Dispatchers.IO).launch {
            try { client.connectionPool.evictAll() }
            finally { client.dispatcher.executorService.shutdown() }
        }
    }
}

/** Bound bytes before decoding, including chunked/error responses and decompressed bodies. */
internal fun boundedResponse(body: ResponseBody, limit: Int): String {
    require(body.contentLength() in -1..limit.toLong()) { "The server response is too large" }
    check(!body.source().request(limit.toLong() + 1)) { "The server response is too large" }
    return body.string()
}
