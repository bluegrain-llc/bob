package com.bluegrain.garageaid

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
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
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
            catch (e: TimeoutCancellationException) { throw AssertionError("${GarageAidRuntime.state.value.status}; running=${GarageAidRuntime.state.value.running}; mode=${GarageAidRuntime.state.value.mode}; activity=${GarageAidRuntime.state.value.activity}", e) }
        }
        fun command(text: String) { context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text)) }
        fun audio(ws: WebSocket, body: JSONObject, bytes: Int) {
            ws.send(JSONObject().put("type", "voice_text").put("request_id", body.getString("id")).put("text", "Google voice answer").toString())
            ws.send(JSONObject().put("type", "audio").put("request_id", body.getString("id")).put("sample_rate", 24000)
                .put("data", android.util.Base64.encodeToString(ByteArray(bytes), android.util.Base64.NO_WRAP)).toString())
        }
        try {
            context.stopService(Intent(context, GarageAidService::class.java)); delay(500)
            val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
            prefs.serverUrl = server.url("/").toString(); prefs.token = "live-service-${UUID.randomUUID()}"
            prefs.voiceProvider = VoiceProvider.GEMINI_LIVE; prefs.ttsVoice = "missing-voice-must-not-load"
            prefs.transcriptionEngine = TranscriptionEngine.OPENAI; prefs.selectedDialog = null; prefs.photoSource = "camera:0"
            prefs.wanted = true; GarageAidRuntime.state.value = GarageAidState()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            waitFor { GarageAidRuntime.state.value.running && GarageAidRuntime.state.value.status.startsWith("Asleep") }
            assertFalse(GarageAidRuntime.state.value.voiceMissing)
            command("Garage Aid, wake up"); waitFor { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE }
            command("What is two plus two?")
            val (ws, body) = withTimeout(10_000) { requests.receive() }
            assertEquals("GEMINI_LIVE", body.getString("voice_provider"))
            assertEquals("What is two plus two?", body.getString("text"))
            audio(ws, body, 96_000)
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.SPEAKING }
            command("Garage Aid, sleep")
            waitFor { GarageAidRuntime.state.value.mode == ListeningMode.ASLEEP && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            withTimeout(5000) { cancelled.await() }
            command("Garage Aid, wake up"); waitFor { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE }
            command("What is three plus three?")
            val (same, next) = withTimeout(10_000) { requests.receive() }
            audio(same, next, 4800)
            same.send(JSONObject().put("type", "result").put("request_id", next.getString("id"))
                .put("response", JSONObject().put("request_id", next.getString("id")).put("session_id", next.getString("session_id"))
                    .put("revision", next.getLong("revision")).put("transcript", next.getString("text")).put("answer", "Google voice answer")).toString())
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.history.any { it.role == "assistant" && it.text == "Google voice answer" } }
            assertEquals(ListeningMode.AWAKE, GarageAidRuntime.state.value.mode)
        } finally {
            context.stopService(Intent(context, GarageAidService::class.java)); delay(700)
            scenario?.close(); server.close(); requests.close()
            val editor = storage.edit().clear()
            for ((key, value) in original) when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
            }
            editor.commit(); GarageAidRuntime.state.value = GarageAidState()
        }
    }
    @Test fun providerChoiceIsDurableAndKeepsTheLocalRecognizer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "live-voice-${UUID.randomUUID()}"
        val wrapper = object : ContextWrapper(context) {
            override fun getSharedPreferences(ignored: String, mode: Int) = super.getSharedPreferences(name, mode)
        }
        try {
            val prefs = GarageAidPreferences(wrapper)
            assertEquals(VoiceProvider.GEMINI_LIVE, prefs.voiceProvider)
            prefs.transcriptionEngine = TranscriptionEngine.OPENAI
            prefs.voiceProvider = VoiceProvider.GEMINI_LIVE
            assertEquals(VoiceProvider.GEMINI_LIVE, GarageAidPreferences(wrapper).voiceProvider)
            prefs.voiceProvider = VoiceProvider.LOCAL
            assertEquals(TranscriptionEngine.OPENAI, GarageAidPreferences(wrapper).transcriptionEngine)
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
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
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
            instrumentation.runOnMainSync { GarageAidRuntime.state.update { it.copy(navigationRequest = NavigationRequest("configuration")) } }
            assertNotNull(device.wait(Until.findObject(By.text("GarageAid voice")), 5000))
        }
        fun screenshot(name: String) {
            val folder = File(context.filesDir, "design-review").apply { mkdirs() }
            assertTrue(device.takeScreenshot(File(folder, "gemini-live-$name.png")))
        }
        try {
            context.stopService(Intent(context, GarageAidService::class.java)); Thread.sleep(500)
            val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
            prefs.serverUrl = server.url("/").toString(); prefs.token = "live-ui-fixture-no-real-key-00000000"
            prefs.wanted = false; prefs.voiceProvider = VoiceProvider.LOCAL
            GarageAidRuntime.state.value = GarageAidState()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            navigate(); click("GarageAid voice")
            assertNotNull(device.wait(Until.findObject(By.text("English · Android system voice")), 5000))
            screenshot("local")
            click("AI service (paid)")
            assertNotNull(device.wait(Until.findObject(By.text("The AI service is not configured. Contact the server administrator")), 5000))
            click("Apply")
            assertEquals(VoiceProvider.LOCAL, prefs.voiceProvider)
            assertNotNull(device.findObject(By.text("AI service (paid)")))
            screenshot("missing-key")
            click("Cancel")
            available.set(true)
            click("GarageAid voice"); click("AI service (paid)")
            assertNotNull(device.wait(Until.findObject(By.text("The AI service is configured on the server")), 5000))
            screenshot("ready"); click("Apply")
            assertEquals(VoiceProvider.GEMINI_LIVE, prefs.voiceProvider)
            assertNull(device.findObject(By.text("Speech recognition")))
            click("GarageAid voice"); click("Local voice"); click("Apply")
            assertEquals(VoiceProvider.LOCAL, prefs.voiceProvider)
            assertNotNull(device.wait(Until.findObject(By.text("Speech recognition")), 5000))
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
            editor.commit(); GarageAidRuntime.state.value = GarageAidState()
        }
    }
}
