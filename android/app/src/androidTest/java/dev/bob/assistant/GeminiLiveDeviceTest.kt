package dev.bob.assistant

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.Channel
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

class GeminiLiveDeviceTest {
    @Test fun serviceUsesNativeSpeechWithoutAndroidTtsAndSleepCancelsIt(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("bob", Context.MODE_PRIVATE)
        val original = storage.all.toMap()
        val requests = Channel<Pair<WebSocket, JSONObject>>(8)
        val cancelled = CompletableDeferred<Unit>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/v1/socket" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = JSONObject(text)
                        if (frame.optString("type") == "cancel") cancelled.complete(Unit)
                        if (frame.optString("type") == "turn") requests.trySend(webSocket to frame.getJSONObject("request"))
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                })
                else -> MockResponse().setBody("{}")
            }
        }
        server.start()
        var scenario: ActivityScenario<MainActivity>? = null
        suspend fun waitFor(check: () -> Boolean) {
            try { withTimeout(40_000) { while (!check()) delay(20) } }
            catch (e: TimeoutCancellationException) { throw AssertionError("${BobRuntime.state.value.status}; running=${BobRuntime.state.value.running}; mode=${BobRuntime.state.value.mode}; activity=${BobRuntime.state.value.activity}", e) }
        }
        fun command(text: String) { context.startService(Intent(context, BobService::class.java).setAction(BobService.COMMAND).putExtra(BobService.TEXT, text)) }
        fun audio(ws: WebSocket, body: JSONObject, bytes: Int) {
            ws.send(JSONObject().put("type", "voice_text").put("request_id", body.getString("id")).put("text", "Голосовой ответ Google").toString())
            ws.send(JSONObject().put("type", "audio").put("request_id", body.getString("id")).put("sample_rate", 24000)
                .put("data", android.util.Base64.encodeToString(ByteArray(bytes), android.util.Base64.NO_WRAP)).toString())
        }
        try {
            context.stopService(Intent(context, BobService::class.java)); delay(500)
            val prefs = BobPreferences(context)
            prefs.serverUrl = server.url("/").toString(); prefs.token = "live-service-${UUID.randomUUID()}"
            prefs.voiceProvider = VoiceProvider.GEMINI_LIVE; prefs.ttsVoice = "missing-voice-must-not-load"
            prefs.transcriptionEngine = TranscriptionEngine.OPENAI; prefs.selectedDialog = null; prefs.photoSource = "camera:0"
            prefs.wanted = true; BobRuntime.state.value = BobState()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            waitFor { BobRuntime.state.value.running && BobRuntime.state.value.status.startsWith("Спит") }
            assertFalse(BobRuntime.state.value.voiceMissing)
            command("Боб, проснись"); waitFor { BobRuntime.state.value.mode == ListeningMode.AWAKE }
            command("Сколько будет два плюс два?")
            val (ws, body) = withTimeout(10_000) { requests.receive() }
            assertEquals("GEMINI_LIVE", body.getString("voice_provider"))
            assertEquals("Сколько будет два плюс два?", body.getString("text"))
            audio(ws, body, 96_000)
            waitFor { BobRuntime.state.value.activity == InteractionActivity.SPEAKING }
            command("Боб, спи")
            waitFor { BobRuntime.state.value.mode == ListeningMode.ASLEEP && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            withTimeout(5000) { cancelled.await() }
            command("Боб, проснись"); waitFor { BobRuntime.state.value.mode == ListeningMode.AWAKE }
            command("Сколько будет три плюс три?")
            val (same, next) = withTimeout(10_000) { requests.receive() }
            audio(same, next, 4800)
            same.send(JSONObject().put("type", "result").put("request_id", next.getString("id"))
                .put("response", JSONObject().put("request_id", next.getString("id")).put("session_id", next.getString("session_id"))
                    .put("revision", next.getLong("revision")).put("transcript", next.getString("text")).put("answer", "Голосовой ответ Google")).toString())
            waitFor { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.history.any { it.role == "assistant" && it.text == "Голосовой ответ Google" } }
            assertEquals(ListeningMode.AWAKE, BobRuntime.state.value.mode)
        } finally {
            context.stopService(Intent(context, BobService::class.java)); delay(700)
            scenario?.close(); server.close(); requests.close()
            val editor = storage.edit().clear()
            for ((key, value) in original) when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
            }
            editor.commit(); BobRuntime.state.value = BobState()
        }
    }
    @Test fun providerChoiceIsDurableAndKeepsTheLocalRecognizer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "live-voice-${UUID.randomUUID()}"
        val wrapper = object : ContextWrapper(context) {
            override fun getSharedPreferences(ignored: String, mode: Int) = super.getSharedPreferences(name, mode)
        }
        try {
            val prefs = BobPreferences(wrapper)
            assertEquals(VoiceProvider.LOCAL, prefs.voiceProvider)
            prefs.transcriptionEngine = TranscriptionEngine.OPENAI
            prefs.voiceProvider = VoiceProvider.GEMINI_LIVE
            assertEquals(VoiceProvider.GEMINI_LIVE, BobPreferences(wrapper).voiceProvider)
            prefs.voiceProvider = VoiceProvider.LOCAL
            assertEquals(TranscriptionEngine.OPENAI, BobPreferences(wrapper).transcriptionEngine)
        } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun pcmPlaysItsTailAndCancellationDiscardsQueuedSpeech() = runBlocking {
        withTimeout(10_000) {
            val player = LiveAudioSpeaker(InstrumentationRegistry.getInstrumentation().targetContext, this)
            try { player.append(ByteArray(4800)); player.finish(); assertTrue(player.receivedAudio) }
            finally { player.close() }
            val cancelled = LiveAudioSpeaker(InstrumentationRegistry.getInstrumentation().targetContext, this)
            cancelled.append(ByteArray(96_000)); cancelled.close()
            assertTrue(runCatching { cancelled.append(ByteArray(4800)) }.isFailure)
        }
    }

    @Test fun settingsShowReadinessSaveTheProviderAndAllowReturningToLocal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val storage = context.getSharedPreferences("bob", Context.MODE_PRIVATE)
        val original = storage.all.toMap()
        val available = AtomicBoolean(false)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = if (request.path == "/v1/voice") {
                MockResponse().setBody("""{"gemini_live":{"available":${available.get()},"model":"gemini-4-live"}}""")
            } else MockResponse().setResponseCode(404)
        }
        server.start()
        var scenario: ActivityScenario<MainActivity>? = null
        fun click(text: String) {
            val item = device.wait(Until.findObject(By.text(text)), 5000)
            assertNotNull("Missing $text", item); item.click(); instrumentation.waitForIdleSync()
        }
        fun navigate() {
            instrumentation.runOnMainSync { BobRuntime.state.update { it.copy(navigationRequest = NavigationRequest("configuration")) } }
            assertNotNull(device.wait(Until.findObject(By.text("Голос Боба")), 5000))
        }
        fun screenshot(name: String) {
            val folder = File(context.filesDir, "design-review").apply { mkdirs() }
            assertTrue(device.takeScreenshot(File(folder, "gemini-live-$name.png")))
        }
        try {
            context.stopService(Intent(context, BobService::class.java)); Thread.sleep(500)
            val prefs = BobPreferences(context)
            prefs.serverUrl = server.url("/").toString(); prefs.token = "live-ui-fixture-no-real-key-00000000"
            prefs.wanted = false; prefs.voiceProvider = VoiceProvider.LOCAL
            BobRuntime.state.value = BobState()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            navigate(); click("Голос Боба")
            assertNotNull(device.wait(Until.findObject(By.text("Русский · Системный голос Android")), 5000))
            screenshot("local")
            click("AI-сервис (платно)")
            assertNotNull(device.wait(Until.findObject(By.text("AI-сервис не настроен. Обратитесь к администратору сервера")), 5000))
            click("Применить")
            assertEquals(VoiceProvider.LOCAL, prefs.voiceProvider)
            assertNotNull(device.findObject(By.text("AI-сервис (платно)")))
            screenshot("missing-key")
            click("Отмена")
            available.set(true)
            click("Голос Боба"); click("AI-сервис (платно)")
            assertNotNull(device.wait(Until.findObject(By.text("AI-сервис настроен на сервере")), 5000))
            screenshot("ready"); click("Применить")
            assertEquals(VoiceProvider.GEMINI_LIVE, prefs.voiceProvider)
            assertNull(device.findObject(By.text("Распознавание речи")))
            click("Голос Боба"); click("Локальный голос"); click("Применить")
            assertEquals(VoiceProvider.LOCAL, prefs.voiceProvider)
            assertNotNull(device.wait(Until.findObject(By.text("Распознавание речи")), 5000))
        } finally {
            scenario?.close(); server.close()
            val editor = storage.edit().clear()
            for ((key, value) in original) when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
            }
            editor.commit(); BobRuntime.state.value = BobState()
        }
    }
}
