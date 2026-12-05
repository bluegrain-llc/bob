package dev.bob.assistant

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class BobAnswer(val transcript: String, val answer: String)
class BackendClient(private val prefs: BobPreferences) {
    private val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(155, TimeUnit.SECONDS).callTimeout(160, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    suspend fun ask(wav: ByteArray, frame: VisualFrame): BobAnswer = ask(frame, wav = wav)
    suspend fun ask(transcript: String, frame: VisualFrame): BobAnswer = ask(frame, transcript = transcript)
    private suspend fun ask(frame: VisualFrame, wav: ByteArray? = null, transcript: String? = null): BobAnswer {
        val id = UUID.randomUUID().toString()
        val source = JSONObject().put("source_id", frame.sourceId).put("captured_at", frame.capturedAt).put("width", frame.width).put("height", frame.height)
        val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("image", "capture.jpg", frame.jpeg.toRequestBody("image/jpeg".toMediaType()))
            .addFormDataPart("request_id", id).addFormDataPart("source", source.toString())
        if (transcript != null) builder.addFormDataPart("transcript", transcript)
        else builder.addFormDataPart("audio", "question.wav", checkNotNull(wav).toRequestBody("audio/wav".toMediaType()))
        val body = builder.build()
        val request = Request.Builder().url(prefs.serverUrl.trimEnd('/') + "/v1/ask").header("Authorization", "Bearer ${prefs.token}").post(body).build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("Сервер недоступен. Проверьте Tailscale и сеть. Повторите вопрос", e))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            val raw = it.body?.string() ?: error("Сервер вернул пустой ответ")
                            val json = try { JSONObject(raw) } catch (_: Exception) { error("Сервер вернул неверный ответ. Проверьте адрес сервера") }
                            if (!it.isSuccessful) error(json.optJSONObject("error")?.optString("message") ?: "Ошибка сервера (${it.code}). Повторите вопрос")
                            check(json.getString("request_id") == id) { "Сервер вернул ответ на другой запрос" }
                            val answer = BobAnswer(json.getString("transcript"), json.getString("answer"))
                            check(answer.answer.isNotBlank() && answer.answer.length <= 16_000) { "Ответ сервера некорректен" }
                            if (continuation.isActive) continuation.resume(answer)
                        }
                    } catch (e: Exception) { if (continuation.isActive) continuation.resumeWithException(e) }
                }
            })
        }
    }
    fun close() { client.dispatcher.cancelAll(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
}
