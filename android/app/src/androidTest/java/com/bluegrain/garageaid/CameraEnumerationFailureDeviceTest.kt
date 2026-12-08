package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraXConfig
import androidx.camera.core.InitializationException
import androidx.camera.core.RetryPolicy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Run each opt-in case alone in a fresh process: its CameraX factory deliberately fails or waits. */
class CameraEnumerationFailureDeviceTest {
    @Test fun ordinaryQuestionReachesAuthenticatedAIWithAnHonestUnavailableInventory() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidCameraEnumerationFailure") == "true")
        runFixture("failure")
    }
    @Test fun delayedEnumerationHonorsCancellationAndNewerQuestions() {
        val mode = InstrumentationRegistry.getArguments().getString("garageaidCameraEnumerationDelay")
        org.junit.Assume.assumeTrue(mode in setOf("cancel", "newer"))
        runFixture(checkNotNull(mode))
    }
    private fun runFixture(mode: String) = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val defaults = Camera2Config.defaultConfig()
        ProcessCameraProvider.configureInstance(CameraXConfig.Builder.fromConfig(defaults)
            .setCameraFactoryProvider { cameraContext, threads, selector, retry ->
                if (mode == "failure") throw InitializationException(IllegalStateException("Fixture camera factory unavailable"))
                entered.countDown()
                check(release.await(20, java.util.concurrent.TimeUnit.SECONDS)) { "Fixture camera initialization was not released" }
                checkNotNull(defaults.getCameraFactoryProvider(null)).newInstance(cameraContext, threads, selector, retry)
            }
            .setCameraProviderInitRetryPolicy(RetryPolicy.NEVER).build())
        if (mode == "failure") {
            val enumerationFailure = runCatching { withTimeout(10_000) { CameraSource.cameras(context) } }.exceptionOrNull()
            assertNotNull("The actual CameraX provider must fail", enumerationFailure)
            assertFalse("A timeout is not evidence of the configured initialization failure", enumerationFailure is TimeoutCancellationException)
        }
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val incoming = Channel<Pair<WebSocket, JSONObject>>(8)
        val turns = java.util.concurrent.atomic.AtomicInteger()
        val token = "camera-failure-fixture-00000000000000000000"
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                if (request.getHeader("Authorization") != "Bearer $token") return MockResponse().setResponseCode(401)
                if (request.path == "/v1/voice") return MockResponse().setBody("{\"gemini_live\":{\"available\":true}}")
                if (request.path == "/v1/socket") return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(socket: WebSocket, text: String) {
                        val message = JSONObject(text)
                        if (message.optString("type") == "turn") { turns.incrementAndGet(); incoming.trySend(socket to message.getJSONObject("request")) }
                    }
                    override fun onClosing(socket: WebSocket, code: Int, reason: String) { socket.close(code, null) }
                })
                return MockResponse().setBody("{}")
            }
        }
        server.start()
        val prefs = GarageAidPreferences(context)
        var activity: android.app.Activity? = null
        var originalSessions = emptySet<String>(); var opened = false
        suspend fun awaitState(predicate: () -> Boolean) {
            try { withTimeout(40_000) { while (!predicate()) delay(50) } }
            catch (e: TimeoutCancellationException) { throw AssertionError("Native state: ${GarageAidRuntime.state.value.status}", e) }
        }
        fun command(text: String) { context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text)) }
        try {
            context.stopService(Intent(context, GarageAidService::class.java)); delay(500)
            prefs.saveServer(server.url("/").toString().trimEnd('/'), token)
            LocalLibrary(context, prefs).use { originalSessions = it.index.sessions().map { row -> row.id }.toSet() }; opened = true
            prefs.helperName = "Sam"; prefs.finishSetup(); prefs.voiceProvider = VoiceProvider.GEMINI_LIVE
            prefs.setConfiguredCamera("camera:0"); prefs.selectCamera("camera:1"); prefs.selectedDialog = null; prefs.wanted = true
            GarageAidRuntime.state.value = GarageAidState()
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            awaitState { GarageAidRuntime.state.value.running && GarageAidRuntime.state.value.status.startsWith("Asleep") }
            command("Sam, wake up"); awaitState { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE }
            command("Use the torque wrench")
            val expectedText = if (mode == "newer") "Explain the connector" else "Use the torque wrench"
            if (mode != "failure") {
                assertTrue("The old request must actually suspend during CameraX initialization", entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
                if (mode == "cancel") {
                    val revision = prefs.selectionRevision
                    command("Sam, cancel")
                    awaitState { prefs.selectionRevision > revision && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
                } else {
                    command(expectedText)
                    awaitState { GarageAidRuntime.state.value.history.any { it.role == "user" && it.text == expectedText } }
                }
                release.countDown()
                assertTrue(withTimeout(10_000) { CameraSource.cameras(context) }.isNotEmpty())
                instrumentation.waitForIdleSync()
                if (mode == "cancel") {
                    delay(500)
                    assertEquals("A cancelled lookup must not transmit after initialization completes", 0, turns.get())
                    assertFalse(GarageAidRuntime.state.value.history.any { it.text == "Use the torque wrench" })
                    assertEquals(ListeningMode.AWAKE, GarageAidRuntime.state.value.mode)
                    return@runBlocking
                }
            }
            val (socket, request) = withTimeout(15_000) { incoming.receive() }
            assertEquals(expectedText, request.getString("text"))
            assertEquals(VoiceProvider.GEMINI_LIVE.name, request.getString("voice_provider"))
            val cameras = request.getJSONObject("device_context").getJSONObject("cameras")
            assertEquals("camera:1", cameras.getString("selected")); assertEquals("camera:0", cameras.getString("configured_default"))
            if (mode == "failure") {
                assertEquals(0, cameras.getJSONArray("cameras").length()); assertTrue(cameras.getString("inventory_error").isNotBlank())
            } else assertFalse(cameras.has("inventory_error"))
            assertEquals(0, request.getJSONArray("attachments").length())
            LocalLibrary(context, prefs).use { local ->
                val saved = JSONObject(java.io.File(local.root, "drafts/${request.getString("id")}.json").readText())
                assertEquals(request.getString("id"), saved.getString("id"))
                assertEquals(expectedText, saved.getString("text"))
                assertTrue(local.index.media().isEmpty())
            }
            socket.send(JSONObject().put("type", "result").put("request_id", request.getString("id"))
                .put("response", JSONObject().put("request_id", request.getString("id")).put("session_id", request.getString("session_id"))
                    .put("revision", request.getLong("revision")).put("transcript", request.getString("text")).put("answer", "")).toString())
            awaitState { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            delay(300)
            assertEquals("No automatic replay or extra question", 1, turns.get())
            assertEquals("camera:1", prefs.source); assertEquals("camera:0", prefs.configuredCamera)
        } finally {
            release.countDown()
            context.stopService(Intent(context, GarageAidService::class.java))
            try { withTimeout(10_000) { while (GarageAidRuntime.state.value.running) delay(50) } }
            finally {
                activity?.let { instrumentation.runOnMainSync { it.finish() } }
                if (opened) LocalLibrary(context, prefs).use { local -> local.index.sessions().filter { it.id !in originalSessions }.forEach { local.deleteSession(it.id) } }
                val edit = storage.edit().clear()
                before.forEach { (key, value) -> when (value) {
                    is String -> edit.putString(key, value); is Boolean -> edit.putBoolean(key, value); is Long -> edit.putLong(key, value)
                    is Int -> edit.putInt(key, value); is Float -> edit.putFloat(key, value)
                    is Set<*> -> { @Suppress("UNCHECKED_CAST") edit.putStringSet(key, value as Set<String>) }
                } }; edit.commit()
                GarageAidRuntime.state.value = runtime; incoming.close(); server.shutdown()
            }
        }
    }
}
