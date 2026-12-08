package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Authenticated software provider fixture, real CameraX stills, native service and recording. */
class NativeCameraContractDeviceTest {
    @Test fun labeledViewsSelectionRecordingAndReplayUseTheNativeActionPath() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidNativeCameraE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val previousRuntime = GarageAidRuntime.state.value
        val incoming = Channel<Pair<WebSocket, JSONObject>>(32)
        val paths = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val available = java.util.concurrent.atomic.AtomicBoolean(false)
        val voiceFailure = java.util.concurrent.atomic.AtomicReference<MockResponse?>(null)
        val token = "native-camera-fixture-00000000000000000000"
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                paths.add(request.path.orEmpty())
                if (request.getHeader("Authorization") != "Bearer $token") return MockResponse().setResponseCode(401)
                return when (request.path) {
                    "/v1/voice" -> voiceFailure.getAndSet(null) ?: MockResponse().setBody("{\"gemini_live\":{\"available\":${available.get()}}}")
                    "/v1/socket" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) { check(incoming.trySend(webSocket to JSONObject(text)).isSuccess) }
                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                    })
                    else -> MockResponse().setBody("{}")
                }
            }
        }
        server.start()
        val prefs = GarageAidPreferences(context)
        var activity: android.app.Activity? = null
        var fixtureAccountOpened = false
        var originalMedia = emptySet<String>(); var originalSessions = emptySet<String>()
        suspend fun awaitState(timeout: Long = 30_000, check: () -> Boolean) {
            try { withTimeout(timeout) { while (!check()) delay(100) } }
            catch (e: TimeoutCancellationException) { throw AssertionError("Native state: ${GarageAidRuntime.state.value.status}", e) }
        }
        fun command(text: String) { context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text)) }
        suspend fun next(type: String): Pair<WebSocket, JSONObject> {
            try { return withTimeout(45_000) {
                var row: Pair<WebSocket, JSONObject>
                do { row = incoming.receive() } while (row.second.optString("type") != type)
                row
            } } catch (e: TimeoutCancellationException) {
                throw AssertionError("Waiting for $type; state=${GarageAidRuntime.state.value.status}; paths=$paths", e)
            }
        }
        suspend fun begin(text: String): Pair<WebSocket, JSONObject> {
            command(text); val (ws, event) = next("turn"); return ws to event.getJSONObject("request")
        }
        fun action(request: JSONObject, name: String, args: JSONObject = JSONObject()) = JSONObject()
            .put("id", UUID.randomUUID().toString()).put("name", name).put("arguments", args)
            .put("revision", request.getLong("revision")).put("expires_at", System.currentTimeMillis() / 1000 + 60)
        suspend fun tool(ws: WebSocket, request: JSONObject, action: JSONObject): JSONObject {
            assertTrue(ws.send(JSONObject().put("type", "action").put("request_id", request.getString("id")).put("action", action).toString()))
            return next("tool_result").second.getJSONObject("request").getJSONObject("result")
        }
        suspend fun finish(ws: WebSocket, request: JSONObject) {
            ws.send(JSONObject().put("type", "result").put("request_id", request.getString("id"))
                .put("response", JSONObject().put("answer", "").put("transcript", request.optString("text"))
                    .put("revision", request.getLong("revision")).put("session_id", request.getString("session_id"))
                    .put("request_id", request.getString("id"))).toString())
            awaitState { GarageAidRuntime.state.value.activity in setOf(InteractionActivity.IDLE, InteractionActivity.RECORDING) }
        }
        try {
            context.stopService(Intent(context, GarageAidService::class.java)); delay(500)
            prefs.serverUrl = server.url("/").toString().trimEnd('/'); prefs.token = token
            LocalLibrary(context, prefs).use { local ->
                originalMedia = local.index.media().map { it.id }.toSet(); originalSessions = local.index.sessions().map { it.id }.toSet()
            }
            fixtureAccountOpened = true
            prefs.helperName = "Sam"; prefs.finishSetup(); prefs.voiceProvider = VoiceProvider.GEMINI_LIVE
            prefs.setConfiguredCamera("camera:0"); prefs.selectedDialog = null; prefs.wanted = true
            GarageAidRuntime.state.value = GarageAidState()
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            awaitState(45_000) { GarageAidRuntime.state.value.running && GarageAidRuntime.state.value.status.startsWith("Asleep") }
            command("Sam, wake up"); awaitState { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE }
            command("switch to the front camera"); awaitState { prefs.source == "camera:1" }
            assertEquals("camera:0", prefs.configuredCamera)
            val (ws, request) = begin("Compare the available views")
            assertEquals("camera:1", request.getJSONObject("device_context").getJSONObject("cameras").getString("selected"))
            if (InstrumentationRegistry.getArguments().getString("garageaidNativeCameraDenied") == "true") {
                assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED, context.checkSelfPermission(android.Manifest.permission.CAMERA))
                val denied = tool(ws, request, action(request, "cameras.inspect", JSONObject().put("ids", JSONArray(listOf("camera:0", "camera:1")))))
                assertEquals(0, denied.getJSONArray("attachments").length()); assertEquals(2, denied.getJSONArray("errors").length())
                val deniedRows = denied.getJSONArray("cameras")
                for (index in 0 until deniedRows.length()) if (deniedRows.getJSONObject(index).getString("id").startsWith("camera:")) {
                    assertFalse(deniedRows.getJSONObject(index).getBoolean("available")); assertTrue(deniedRows.getJSONObject(index).getBoolean("permission_required"))
                }
                assertEquals(originalMedia, LocalLibrary(context, prefs).use { it.index.media().map { item -> item.id }.toSet() })
                assertEquals("camera:1", prefs.source); assertEquals("camera:0", prefs.configuredCamera)
                finish(ws, request)
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
                val (recoverySocket, recoveryRequest) = begin("Inspect the views after allowing camera access")
                val recovered = tool(recoverySocket, recoveryRequest, action(recoveryRequest, "cameras.inspect", JSONObject().put("ids", JSONArray(listOf("camera:0", "camera:1")))))
                assertEquals(2, recovered.getJSONArray("attachments").length()); assertEquals(0, recovered.getJSONArray("errors").length())
                assertEquals("camera:0", recovered.getJSONArray("attachments").getJSONObject(0).getJSONObject("source").getString("source_id"))
                assertEquals("camera:1", recovered.getJSONArray("attachments").getJSONObject(1).getJSONObject("source").getString("source_id"))
                assertEquals("camera:1", prefs.source); assertEquals("camera:0", prefs.configuredCamera)
                finish(recoverySocket, recoveryRequest)
                return@runBlocking
            }
            val beforeInspection = storage.getLong("camera_last_use", 0)
            val otherView = tool(ws, request, action(request, "cameras.inspect", JSONObject().put("ids", JSONArray(listOf("camera:0")))))
            assertEquals("camera:0", otherView.getJSONArray("attachments").getJSONObject(0).getJSONObject("source").getString("source_id"))
            assertEquals("camera:1", prefs.source)
            assertTrue("Inspecting another source must preserve the pending explicit choice", storage.getBoolean("camera_pending", false))
            assertEquals(beforeInspection, storage.getLong("camera_last_use", 0))
            val inspect = action(request, "cameras.inspect", JSONObject().put("ids", JSONArray(listOf("usb:65535:65535", "camera:0", "camera:1"))))
            val result = tool(ws, request, inspect)
            val frames = result.getJSONArray("attachments")
            assertEquals(2, frames.length())
            assertEquals("camera:0", frames.getJSONObject(0).getJSONObject("source").getString("source_id"))
            assertEquals("camera:1", frames.getJSONObject(1).getJSONObject("source").getString("source_id"))
            assertEquals("usb:65535:65535", result.getJSONArray("errors").getJSONObject(0).getString("source_id"))
            assertEquals("camera:1", prefs.source); assertEquals("camera:0", prefs.configuredCamera)
            assertFalse(storage.getBoolean("camera_pending", true))
            val count = LocalLibrary(context, prefs).use { it.index.media().size }
            assertEquals(originalMedia.size + 3, count)
            finish(ws, request)
            val (retrySocket, retryRequest) = begin("Verify the accepted inspection receipt")
            assertTrue(tool(retrySocket, retryRequest, inspect).getString("error").contains("already completed"))
            assertEquals(count, GarageAidRuntime.state.value.media.size)
            finish(retrySocket, retryRequest)
            assertEquals(VoiceProvider.GEMINI_LIVE, prefs.voiceProvider)
            assertTrue(GarageAidRuntime.state.value.voiceFallback)
            val (second, secondRequest) = begin("Select the rear camera for this task")
            val selected = tool(second, secondRequest, action(secondRequest, "cameras.select", JSONObject().put("id", "camera:0")))
            assertEquals("camera:0", selected.getString("selected")); assertEquals(count, GarageAidRuntime.state.value.media.size)
            finish(second, secondRequest)
            command("use the front camera"); awaitState { prefs.source == "camera:1" }
            command("Sam, video"); awaitState { GarageAidRuntime.state.value.activity == InteractionActivity.RECORDING }
            delay(1800)
            prefs.cameraUsed("camera:1", System.currentTimeMillis() - 120_001)
            val activeBeforeSwitch = storage.getString("active_camera", null)
            val pendingBeforeSwitch = storage.getBoolean("camera_pending", false)
            command("use the rear camera")
            awaitState { GarageAidRuntime.state.value.status == "Finish the current action before switching cameras" }
            assertEquals(activeBeforeSwitch, storage.getString("active_camera", null))
            assertEquals(pendingBeforeSwitch, storage.getBoolean("camera_pending", false))
            assertEquals("camera:1", prefs.source)
            val (third, recordingRequest) = begin("Which camera is recording?")
            assertEquals("camera:1", recordingRequest.getJSONObject("device_context").getJSONObject("cameras").getString("selected"))
            val recordingContext = recordingRequest.getJSONObject("device_context")
            for (key in listOf("source", "photo_source", "video_source")) assertEquals("camera:1", recordingContext.getJSONObject("settings").getString(key))
            val recordingRows = recordingContext.getJSONObject("cameras").getJSONArray("cameras")
            assertEquals(listOf("camera:1"), (0 until recordingRows.length()).map { recordingRows.getJSONObject(it) }.filter { it.getBoolean("selected") }.map { it.getString("id") })
            assertTrue(recordingRequest.getJSONObject("device_context").getBoolean("recording"))
            finish(third, recordingRequest)
            command("Sam, stop video")
            awaitState(45_000) { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.media.any { it.type == "video" && it.status == "ready" } }
            val movie = GarageAidRuntime.state.value.media.single { it.type == "video" && it.id !in originalMedia }
            assertEquals("camera:1", movie.source)
            val extractor = android.media.MediaExtractor()
            try {
                extractor.setDataSource(movie.path)
                val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) }
                assertTrue(tracks.any { it?.startsWith("video/") == true }); assertTrue(tracks.any { it?.startsWith("audio/") == true })
            } finally { extractor.release() }
            assertEquals("camera:1", GarageAidPreferences(context).source)
            assertEquals("camera:0", prefs.configuredCamera)
            prefs.cameraUsed("camera:1", System.currentTimeMillis() - 120_001)
            val (fourth, expiredRequest) = begin("What camera would you use now?")
            assertEquals("camera:0", expiredRequest.getJSONObject("device_context").getJSONObject("cameras").getString("selected"))
            finish(fourth, expiredRequest)
            for (failure in listOf(
                MockResponse().setBody("{\"gemini_live\":{\"available\":false}}"),
                MockResponse().setResponseCode(501).setBody("{\"error\":{\"code\":\"unsupported\"}}"),
                MockResponse().setResponseCode(429).setBody("{\"error\":{\"code\":\"quota\"}}"),
                MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST),
                MockResponse().setBody("{\"gemini_live\":{\"available\":true}}").setBodyDelay(4, java.util.concurrent.TimeUnit.SECONDS),
            )) {
                voiceFailure.set(failure)
                val (fallbackSocket, fallbackRequest) = begin("Explain the current view")
                assertFalse(fallbackRequest.has("voice_provider"))
                assertEquals(VoiceProvider.GEMINI_LIVE, prefs.voiceProvider)
                assertTrue(GarageAidRuntime.state.value.voiceFallback)
                finish(fallbackSocket, fallbackRequest)
            }
            available.set(true)
            val (failedSocket, failedRequest) = begin("Use the other camera for the next task")
            assertEquals(VoiceProvider.GEMINI_LIVE.name, failedRequest.getString("voice_provider"))
            tool(failedSocket, failedRequest, action(failedRequest, "cameras.select", JSONObject().put("id", "camera:1")))
            val mediaBeforeOutage = GarageAidRuntime.state.value.media.map { it.id }
            failedSocket.send(JSONObject().put("type", "error").put("request_id", failedRequest.getString("id"))
                .put("error", JSONObject().put("code", "quota").put("message", "Quota unavailable")).toString())
            awaitState { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.voiceFallback }
            assertEquals("camera:1", prefs.source); assertEquals("camera:0", prefs.configuredCamera)
            assertTrue(GarageAidRuntime.state.value.history.any { it.id == failedRequest.getString("id") && it.status == "draft" })
            delay(500)
            while (true) {
                val event = incoming.tryReceive().getOrNull()?.second ?: break
                assertEquals("Only cancellation is allowed after failure, never a replayed turn or device effect", "cancel", event.getString("type"))
            }
            assertEquals(mediaBeforeOutage, GarageAidRuntime.state.value.media.map { it.id })
            val (localSocket, localRequest) = begin("Keep my selected camera")
            assertFalse(localRequest.has("voice_provider")); finish(localSocket, localRequest)
            delay(30_100) // Availability is rechecked only for a new user turn after the outage cooldown.
            val (recoveredSocket, recoveredRequest) = begin("Explain the selected camera")
            assertEquals(VoiceProvider.GEMINI_LIVE.name, recoveredRequest.getString("voice_provider"))
            assertFalse(GarageAidRuntime.state.value.voiceFallback)
            assertEquals("camera:1", recoveredRequest.getJSONObject("device_context").getJSONObject("cameras").getString("selected"))
            finish(recoveredSocket, recoveredRequest)
            available.set(false)
            prefs.selectCamera("screen")
            val (unsupportedSocket, unsupportedRequest) = begin("Record using this selected source")
            assertFalse(unsupportedRequest.getJSONObject("device_context").getJSONObject("capabilities").getBoolean("video_start"))
            val unsupported = tool(unsupportedSocket, unsupportedRequest, action(unsupportedRequest, "capture.video_start"))
            assertTrue(unsupported.getString("error").contains("does not support video"))
            assertEquals("screen", prefs.source); assertEquals(mediaBeforeOutage, GarageAidRuntime.state.value.media.map { it.id })
            finish(unsupportedSocket, unsupportedRequest)
        } finally {
            context.stopService(Intent(context, GarageAidService::class.java))
            try { withTimeout(10_000) { while (GarageAidRuntime.state.value.running) delay(100) } } finally {
                activity?.let { instrumentation.runOnMainSync { it.finish() } }
                if (fixtureAccountOpened) LocalLibrary(context, prefs).use { local ->
                    local.index.media().filter { it.id !in originalMedia }.forEach { local.deleteMedia(it.id) }
                    local.index.sessions().filter { it.id !in originalSessions }.forEach { local.deleteSession(it.id) }
                }
                val edit = storage.edit().clear()
                before.forEach { (key, value) -> when (value) {
                    is String -> edit.putString(key, value); is Boolean -> edit.putBoolean(key, value); is Long -> edit.putLong(key, value)
                    is Int -> edit.putInt(key, value); is Float -> edit.putFloat(key, value)
                    is Set<*> -> { @Suppress("UNCHECKED_CAST") edit.putStringSet(key, value as Set<String>) }
                } }; edit.commit()
                GarageAidRuntime.state.value = previousRuntime; incoming.close(); server.shutdown()
            }
        }
    }
}
