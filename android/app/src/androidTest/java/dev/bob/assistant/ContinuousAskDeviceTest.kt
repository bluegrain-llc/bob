package dev.bob.assistant

import android.content.Intent
import android.media.MediaExtractor
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Real service, TTS callbacks, sockets and camera; model responses are local fixtures. */
class ContinuousAskDeviceTest {
    @Test fun completedAsksReplaceReplyAndPhotoWorkAndReachAiWhileFilming() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobContinuousAskE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val checkPlaybackEcho = InstrumentationRegistry.getArguments().getString("bobPlaybackEchoCheck") == "true"
        val echoStatus = AtomicReference("")
        val oldDiagnostics = BobRuntime.voiceDiagnostics
        suspend fun waitFor(timeout: Long = 30_000, check: () -> Boolean) {
            try { withTimeout(timeout) { while (!check()) delay(20) } }
            catch (e: TimeoutCancellationException) { throw AssertionError("${BobRuntime.state.value.status}; activity=${BobRuntime.state.value.activity}", e) }
        }
        fun command(text: String) { context.startService(Intent(context, BobService::class.java).setAction(BobService.COMMAND).putExtra(BobService.TEXT, text)) }
        context.stopService(Intent(context, BobService::class.java))
        waitFor { !BobRuntime.state.value.running }; delay(500)
        val prefs = BobPreferences(context)
        val oldUrl = prefs.serverUrl; val oldToken = prefs.token; val oldWanted = prefs.wanted
        val oldSelection = prefs.selectedDialog; val oldRevision = prefs.selectionRevision
        val oldPhoto = prefs.photoSource; val oldVideo = prefs.videoSource
        val oldEngine = prefs.transcriptionEngine; val oldVoice = prefs.ttsVoice
        val server = MockWebServer()
        var fixtureAccount: String? = null
        val received = Channel<JSONObject>(8)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/v1/socket" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = JSONObject(text)
                        if (frame.optString("type") != "turn") return
                        val payload = frame.getJSONObject("request")
                        check(received.trySend(payload).isSuccess)
                        webSocket.send(JSONObject().put("type", "result").put("request_id", payload.getString("id"))
                            .put("response", JSONObject().put("request_id", payload.getString("id"))
                                .put("session_id", payload.getString("session_id")).put("revision", payload.getLong("revision"))
                                .put("transcript", payload.getString("text")).put("answer", if (checkPlaybackEcho)
                                    "Длинный проверочный ответ. Сейчас проверяется работа голосового помощника. Он продолжает слушать во время ответа и распознавать новый вопрос. После окончания вопроса текст передаётся для обработки. Во время видеозаписи работа микрофона продолжается, а готовый ответ отображается на экране. Проверка скоро завершится."
                                    else "Длинный проверочный ответ")).toString())
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                })
                request.path == "/v1/sessions" || request.path == "/v1/device-events" || request.path?.endsWith("/cancel") == true -> MockResponse().setBody("{}")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            prefs.serverUrl = server.url("/").toString(); prefs.token = "continuous-ask-${UUID.randomUUID()}"
            fixtureAccount = prefs.accountKey
            prefs.wanted = true; prefs.selectedDialog = null; prefs.transcriptionEngine = TranscriptionEngine.VOSK; prefs.ttsVoice = ""
            val camera = withContext(Dispatchers.Main) { CameraSource.cameras(context).first().first }
            prefs.setCaptureSources(camera, camera)
            BobRuntime.voiceDiagnostics = { if (it.startsWith("echo_cancellation:")) echoStatus.set(it) }
            BobRuntime.state.value = BobState()
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            waitFor(60_000) { BobRuntime.state.value.needsResume || BobRuntime.state.value.running && BobRuntime.state.value.status.startsWith("Спит") }
            assertTrue(BobRuntime.state.value.status, BobRuntime.state.value.running && !BobRuntime.state.value.needsResume)
            command("Боб, проснись"); waitFor { BobRuntime.state.value.mode == ListeningMode.AWAKE }
            suspend fun ask(text: String): JSONObject {
                command(text)
                return withTimeout(15_000) { received.receive() }.also { assertEquals(text, it.getString("text")) }
            }
            ask("Первый проверочный вопрос")
            waitFor { BobRuntime.state.value.activity == InteractionActivity.SPEAKING }
            ask("Второй проверочный вопрос")
            waitFor { BobRuntime.state.value.activity == InteractionActivity.SPEAKING }
            ask("Третий проверочный вопрос")
            waitFor { BobRuntime.state.value.activity == InteractionActivity.SPEAKING }
            if (checkPlaybackEcho) {
                waitFor(60_000) { BobRuntime.state.value.activity == InteractionActivity.IDLE }
                delay(2000)
                assertTrue("The reply must not submit its own audio", received.tryReceive().isFailure)
            }
            assertEquals(3, BobRuntime.state.value.history.count { it.role == "user" })
            command("Боб, сделай фото")
            waitFor { BobRuntime.state.value.status == "Делаю фото…" }
            ask("Вопрос во время фотографии")
            waitFor { BobRuntime.state.value.activity == InteractionActivity.SPEAKING }
            // The interrupted photo must not leave the camera unusable.
            command("Боб, начни запись видео")
            waitFor { BobRuntime.state.value.activity == InteractionActivity.RECORDING }
            val duringVideo = ask("Вопрос во время записи")
            assertTrue(duringVideo.getJSONObject("device_context").getBoolean("recording"))
            waitFor { BobRuntime.state.value.activity == InteractionActivity.RECORDING }
            delay(1200)
            command("Боб, останови запись")
            ask("Вопрос во время сохранения записи")
            waitFor(45_000) { BobRuntime.state.value.media.any { it.type == "video" } && BobRuntime.state.value.activity == InteractionActivity.SPEAKING }
            val video = BobRuntime.state.value.media.single { it.type == "video" }
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(video.path)
                val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) }
                assertTrue(tracks.any { it?.startsWith("video/") == true })
                assertTrue(tracks.any { it?.startsWith("audio/") == true })
            } finally { extractor.release() }
            command("Боб, спи")
            waitFor { BobRuntime.state.value.mode == ListeningMode.ASLEEP && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            assertTrue(received.tryReceive().isFailure)
            java.io.File(context.filesDir, "continuous-ask-check.json").writeText(JSONObject()
                .put("passed", true).put("playback_echo_check", checkPlaybackEcho)
                .put("aec_available", echoStatus.get().contains("available=true"))
                .put("aec_enabled", echoStatus.get().contains("enabled=true"))
                .put("asks_during_replies_photo_recording_and_finalization", true)
                .put("saved_video_has_audio_and_video", true).toString())
        } finally {
            try {
                context.stopService(Intent(context, BobService::class.java))
                waitFor { !BobRuntime.state.value.running }; delay(500)
                if (fixtureAccount != null && prefs.accountKey == fixtureAccount) LocalLibrary(context, prefs).use { local ->
                    local.index.media().forEach { local.deleteMedia(it.id) }
                    local.index.sessions().forEach { local.deleteSession(it.id) }
                }
            } finally {
                prefs.serverUrl = oldUrl; prefs.token = oldToken; prefs.wanted = oldWanted; prefs.selectedDialog = oldSelection
                prefs.photoSource = oldPhoto; prefs.videoSource = oldVideo; prefs.transcriptionEngine = oldEngine; prefs.ttsVoice = oldVoice
                prefs.selectionRevision = maxOf(oldRevision, prefs.selectionRevision + 1)
                BobRuntime.voiceDiagnostics = oldDiagnostics
                server.close(); received.close(); BobRuntime.state.value = BobState(needsResume = true)
            }
        }
    }
}
