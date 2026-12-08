package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SetupGuideDeviceTest {
    @Test fun questionTypingDoesNotWriteToDiskOnTheMainThread() {
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("setup-typing-fixture", Context.MODE_PRIVATE)
        val isolated = object : android.content.ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) = storage
        }
        try {
            val prefs = GarageAidPreferences(isolated)
            val violations = java.util.concurrent.CopyOnWriteArrayList<android.os.strictmode.Violation>()
            instrumentation.runOnMainSync {
                val previous = android.os.StrictMode.getThreadPolicy()
                try {
                    android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder().detectDiskWrites()
                        .penaltyListener(java.util.concurrent.Executor { it.run() }) { violations.add(it) }.build())
                    repeat(100) { prefs.setupQuestionDraft = "Question edit $it" }
                } finally { android.os.StrictMode.setThreadPolicy(previous) }
            }
            assertEquals("Question edit 99", prefs.setupQuestionDraft)
            assertTrue("Typing must not perform synchronous main-thread disk writes: $violations", violations.isEmpty())
        } finally { context.deleteSharedPreferences("setup-typing-fixture") }
    }
    @Test fun captureSetupAccessibilityLayouts() {
        val variant = InstrumentationRegistry.getArguments().getString("garageaidSetupVisualVariant")
        org.junit.Assume.assumeTrue(variant != null && Regex("[a-z0-9-]{1,50}").matches(variant))
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        try {
            val prefs = GarageAidPreferences(context); prefs.helperName = "Sam"; prefs.setupNameDraft = "Sam"; prefs.setupCameraDraft = "camera:0"
            storage.edit().putBoolean("setup_complete", false).remove("setup_conversation").putString("setup_question_draft", "").commit()
            for (step in listOf(2, 3, 5)) {
                prefs.setupStep = step; GarageAidRuntime.state.value = GarageAidState(needsResume = true)
                instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                assertNotNull(freshSetupNode(device, By.text(if (step == 5) "Finish setup" else "Continue")))
                screenshot(device, context, "setup-$variant-step-$step.png")
                val target = if (step == 2) "Manage camera access in Android settings" else if (step == 3) "Manage app permissions" else "Review recording limits"
                var found = false
                repeat(12) {
                    if (!found) {
                        found = freshSetupNode(device, By.text(target), 200) != null
                        if (!found) device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 0.6f)
                    }
                }
                assertTrue("Setup content must remain reachable at $variant: $target", found)
                screenshot(device, context, "setup-$variant-step-$step-scrolled.png")
                clickSetupText(device, target)
                if (step == 5) assertEquals(4, prefs.setupStep)
                else {
                    assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings")), 5000))
                    device.pressBack()
                    assertNotNull(freshSetupNode(device, By.text("Continue")))
                    assertEquals(step, prefs.setupStep)
                }
                assertFalse(GarageAidRuntime.state.value.running)
                finishSetupTestActivities()
            }
        } finally { finishSetupTestActivities(); restore(storage, before); GarageAidRuntime.state.value = runtime }
    }
    @Test fun newAnswersAndLocalFallbackBecomeVisibleWithoutManualScrolling() {
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        val turns = java.util.concurrent.atomic.AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                if (request.path == "/v1/voice") return MockResponse().setBody("{\"gemini_live\":{\"available\":false}}")
                if (request.getHeader("Upgrade") == "websocket") return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(socket: WebSocket, text: String) {
                        val message = JSONObject(text)
                        if (message.optString("type") != "turn") return
                        val id = message.getJSONObject("request").getString("id")
                        val event = JSONObject().put("request_id", id)
                        if (turns.incrementAndGet() == 1) event.put("type", "result").put("response", JSONObject().put("answer", "Your microphone starts only when you choose Start GarageAid."))
                        else event.put("type", "error").put("error", JSONObject().put("code", "unavailable").put("message", "Fixture service unavailable"))
                        socket.send(event.toString())
                    }
                })
                return MockResponse().setBody("{}")
            }
        }
        server.start()
        try {
            val prefs = GarageAidPreferences(context)
            prefs.saveServer(server.url("/").toString().trimEnd('/'), "setup-fixture-token-0000000000000000000000")
            prefs.helperName = "Sam"; prefs.setupNameDraft = "Sam"
            storage.edit().putBoolean("setup_complete", false).putInt("setup_step", 3).putString("setup_question_draft", "").remove("setup_conversation").commit()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            for ((question, answer) in listOf("Does access start listening?" to "Your microphone starts only when you choose Start GarageAid.", "What if AI is unavailable?" to "AI guidance is unavailable. Local guide:")) {
                device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.UP, 1f)
                checkNotNull(freshSetupNode(device, By.clazz("android.widget.EditText"))).text = question
                checkNotNull(freshSetupNode(device, By.desc("Ask guide"))).click()
                val node = checkNotNull(freshSetupNode(device, By.textStartsWith(answer), 15_000))
                device.waitForIdle()
                val viewport = checkNotNull(device.findObject(By.scrollable(true))).visibleBounds
                val visible = node.visibleBounds
                assertTrue("The new answer must appear in the scroll viewport without a gesture", visible.height() > 0 && visible.top >= viewport.top && visible.bottom <= viewport.bottom)
                screenshot(device, context, if (turns.get() == 1) "setup-answer-visible.png" else "setup-fallback-visible.png")
            }
            assertEquals("One transmission per explicit question", 2, turns.get())
            assertFalse(GarageAidRuntime.state.value.running)
        } finally { finishSetupTestActivities(); server.shutdown(); restore(storage, before); GarageAidRuntime.state.value = runtime }
    }
    @Test fun questionAndCameraDraftsSurviveRecreationWithoutApplyingDefaults() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        try {
            val prefs = GarageAidPreferences(context)
            prefs.setConfiguredCamera(""); prefs.helperName = "Sam"
            storage.edit().putBoolean("setup_complete", false).putInt("setup_step", 2).remove("setup_camera_draft").remove("setup_question_draft").remove("setup_conversation").commit()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertNotNull(freshSetupNode(device, By.text("Show me your point of view.")))
            checkNotNull(freshSetupNode(device, By.clazz("android.widget.EditText"))).text = "Will changing this camera upload anything?"
            assertEquals("Will changing this camera upload anything?", prefs.setupQuestionDraft)
            val draftCamera = prefs.setupCameraDraft
            assertTrue(draftCamera.isNotBlank()); assertEquals("", prefs.configuredCamera)
            instrumentation.runOnMainSync { activity.recreate() }
            assertEquals("Will changing this camera upload anything?", checkNotNull(freshSetupNode(device, By.clazz("android.widget.EditText"))).text)
            assertEquals(draftCamera, GarageAidPreferences(context).setupCameraDraft)
            assertEquals("", prefs.configuredCamera); assertFalse(GarageAidRuntime.state.value.running)
            screenshot(device, context, "setup-drafts-restored.png")
        } finally { finishSetupTestActivities(); restore(storage, before); GarageAidRuntime.state.value = runtime }
    }
    @Test fun deviceSectionsBackNavigationCameraChoicesAndCleanMedia() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                MockResponse().setBody("{\"vehicles\":[],\"models\":[]}")
        }
        server.start()
        fun navigate(destination: String) {
            GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest(destination))
            device.waitForIdle()
        }
        fun findText(text: String): androidx.test.uiautomator.UiObject2 {
            repeat(6) {
                freshSetupNode(device, By.text(text), 500)?.let { return it }
                device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 0.4f)
            }
            error("Missing text: $text")
        }
        try {
            val prefs = GarageAidPreferences(context)
            prefs.finishSetup(); prefs.helperName = "Sam"; prefs.setConfiguredCamera("camera:0")
            prefs.obdTransport = "tcp"
            prefs.serverUrl = server.url("/").toString().trimEnd('/'); prefs.token = "obd-ui-fixture-00000000000000000000000000"
            GarageAidRuntime.state.value = GarageAidState(running = true, mode = ListeningMode.ASLEEP, status = "Asleep")
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            navigate("devices")
            assertNotNull(freshSetupNode(device, By.text("Camera")))
            navigate("configuration")
            findText("Cameras and devices").click()
            assertNotNull(freshSetupNode(device, By.text("Camera")))
            findText("OBD")
            screenshot(device, context, "devices-camera-obd.png")
            instrumentation.runOnMainSync { activity.recreate() }
            checkNotNull(freshSetupNode(device, By.desc("Back"))).click()
            assertNotNull("Toolbar Back must return to Settings", freshSetupNode(device, By.text("Settings")))
            findText("Cameras and devices").click(); device.waitForIdle()
            device.pressBack()
            assertNotNull("System Back must return to Settings", freshSetupNode(device, By.text("Settings")))
            findText("Connect OBD dongle").click()
            assertNotNull(freshSetupNode(device, By.text("Connection")))
            assertNotNull(freshSetupNode(device, By.text("Open Android Wi-Fi settings")))
            screenshot(device, context, "obd-connect-wifi.png")
            clickSetupText(device, "Wi-Fi · ELM TCP")
            clickSetupText(device, "Bluetooth Classic · ELM SPP")
            screenshot(device, context, "obd-connect-bluetooth.png")
            device.pressBack()
            navigate("devices")
            findText("Photo and video camera").click()
            assertNull(device.findObject(By.text("Screen (photos only)")))
            assertTrue(runBlocking { withTimeout(10_000) { CameraInventory.list(context, prefs).toString().contains("\"id\":\"screen\"") } })
            screenshot(device, context, "camera-picker-without-screen.png")
            clickSetupText(device, "Cancel")
            navigate("media")
            assertNotNull(freshSetupNode(device, By.text("All")))
            assertNull(device.findObject(By.textContains("Wake GarageAid")))
            assertNull(device.findObject(By.text("Capture")))
            assertNull(device.findObject(By.textContains("Files stay on your phone")))
            screenshot(device, context, "media-clean.png")
        } finally {
            finishSetupTestActivities(); restore(storage, before); GarageAidRuntime.state.value = runtime; server.shutdown()
        }
    }

    /** Revoke microphone access before this opt-in test; restore the device permission afterward. */
    @Test fun microphoneDenialAndSettingsRecoveryKeepProgress() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidSetupMicrophoneE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED, context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO))
        try {
            storage.edit().putBoolean("setup_complete", false).putInt("setup_step", 3).putString("helper_name", "Sam").commit()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertNotNull(freshSetupNode(device, By.text("Microphone: Not allowed")))
            screenshot(device, context, "setup-microphone-denied.png")
            clickSetupText(device, "Allow microphone")
            val deny = freshSetupNode(device, By.res(java.util.regex.Pattern.compile(".*:id/permission_deny_button")))
            assertNotNull("Android must ask for microphone consent", deny)
            deny!!.click(); device.waitForIdle()
            assertNotNull(freshSetupNode(device, By.text("Continue without microphone")))
            assertFalse(GarageAidRuntime.state.value.running)
            instrumentation.runOnMainSync { activity.recreate() }
            assertNotNull(freshSetupNode(device, By.text("Microphone: Not allowed")))
            assertEquals(3, GarageAidPreferences(context).setupStep)
            assertEquals("Sam", GarageAidPreferences(context).helperName)
            device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 0.35f)
            clickSetupText(device, "Open Android settings")
            assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings")), 5000))
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.RECORD_AUDIO)
            device.pressBack()
            assertNotNull(freshSetupNode(device, By.text("Microphone: Allowed")))
            assertNotNull(freshSetupNode(device, By.text("Continue")))
            assertEquals(3, GarageAidPreferences(context).setupStep)
            assertFalse(GarageAidRuntime.state.value.running)
            screenshot(device, context, "setup-microphone-allowed.png")
        } finally {
            finishSetupTestActivities(); restore(storage, before); GarageAidRuntime.state.value = runtime
        }
    }
    @Test fun backCancelsBusyGuidanceAndIgnoresALateAnswer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        val received = java.util.concurrent.CountDownLatch(1)
        val turns = java.util.concurrent.atomic.AtomicInteger()
        var socket: WebSocket? = null; var requestId = ""
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.path) {
                "/v1/voice" -> MockResponse().setBody("{\"gemini_live\":{\"available\":true}}")
                "/v1/socket" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val event = JSONObject(text)
                        if (event.optString("type") == "turn") {
                            turns.incrementAndGet(); socket = webSocket; requestId = event.getJSONObject("request").getString("id"); received.countDown()
                        }
                    }
                })
                else -> MockResponse().setBody("{}")
            }
        }
        server.start()
        try {
            val prefs = GarageAidPreferences(context)
            prefs.serverUrl = server.url("/").toString().trimEnd('/'); prefs.token = "setup-cancel-fixture-0000000000000000000000"
            storage.edit().putBoolean("setup_complete", false).putInt("setup_step", 2).commit()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            checkNotNull(freshSetupNode(device, By.clazz("android.widget.EditText"), 5000)).text = "Why one camera?"
            device.findObject(By.desc("Ask guide")).click()
            assertTrue(received.await(10, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(device.findObject(By.text("Continue")).isEnabled)
            device.findObject(By.desc("Back").pkg(context.packageName)).click()
            assertEquals(1, prefs.setupStep)
            device.waitForIdle()
            if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            assertNotNull(freshSetupNode(device, By.text("What should I answer to?"), 5000))
            socket?.send(JSONObject().put("type", "result").put("request_id", requestId).put("response", JSONObject().put("answer", "Late answer")).toString())
            device.waitForIdle()
            assertNull(device.findObject(By.text("Late answer")))
            assertEquals(1, prefs.setupStep); assertEquals(1, turns.get())
            instrumentation.runOnMainSync { activity.recreate() }
            assertNotNull(freshSetupNode(device, By.text("What should I answer to?")))
            val history = org.json.JSONArray(prefs.setupConversation)
            assertEquals("Why one camera?", history.getJSONObject(history.length() - 1).getString("question"))
            assertTrue(history.getJSONObject(history.length() - 1).getString("answer").contains("not be sent again automatically"))
            assertEquals(1, turns.get())
        } finally {
            finishSetupTestActivities(); restore(storage, before); GarageAidRuntime.state.value = runtime; server.shutdown()
        }
    }
    @Test fun devicesShowsActiveCameraAndUpdatesAfterLastUseExpires() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap()
        val runtime = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        var activity: android.app.Activity? = null
        try {
            val prefs = GarageAidPreferences(context)
            prefs.finishSetup(); prefs.setConfiguredCamera("camera:0"); prefs.selectCamera("camera:1")
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            checkNotNull(freshSetupNode(device, By.desc("Open navigation menu"), 5000)).click()
            clickSetupText(device, "Devices")
            assertNotNull(freshSetupNode(device, By.textContains("Active camera: Front"), 5000))
            screenshot(device, context, "setup-devices.png")
            prefs.cameraUsed("camera:1", System.currentTimeMillis() - 120_001)
            assertEquals("camera:0", prefs.source)
            android.os.SystemClock.sleep(1500)
            device.waitForIdle()
            if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            val expired = freshSetupNode(device, By.textContains("Active camera: Rear"), 15_000)
            device.takeScreenshot(File(context.getExternalFilesDir(null), "setup-devices-expiry.png"))
            assertNotNull("Effective source is ${prefs.source}", expired)
            assertEquals("camera:0", prefs.configuredCamera)
            assertFalse(GarageAidRuntime.state.value.running)
        } finally {
            finishSetupTestActivities()
            restore(storage, before); GarageAidRuntime.state.value = runtime
        }
    }
    @Test fun contextualQuestionsUseReadOnlyAIAndNeverReplayAnAction() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = GarageAidPreferences(context)
        val url = prefs.serverUrl; val token = prefs.token
        val server = MockWebServer()
        val requests = java.util.concurrent.LinkedBlockingQueue<JSONObject>()
        server.enqueue(MockResponse().setBody("{\"gemini_live\":{\"available\":false}}"))
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = JSONObject(text)
                if (message.optString("type") != "turn") return
                val request = message.getJSONObject("request"); requests.put(request)
                val event = JSONObject().put("request_id", request.getString("id"))
                if (requests.size == 1) event.put("type", "result").put("response", JSONObject().put("answer", "Your shared camera is used for both photos and video."))
                else event.put("type", "action").put("action", JSONObject().put("id", "must-not-run").put("name", "capture.photo"))
                webSocket.send(event.toString())
            }
        }))
        server.start()
        prefs.serverUrl = server.url("/").toString().trimEnd('/'); prefs.token = "setup-fixture-token-0000000000000000000000"
        val client = SetupGuideClient(context, prefs)
        try {
            assertFalse(client.available())
            assertTrue(withTimeout(10_000) { client.ask("Why one camera?", 2, false, JSONObject().put("camera", "camera:0")) }.contains("both photos and video"))
            val request = checkNotNull(requests.peek())
            assertTrue(request.getJSONObject("device_context").getBoolean("setup_guide"))
            assertEquals(0, request.getJSONObject("device_context").getJSONObject("capabilities").length())
            assertFalse(request.has("voice_provider"))
            assertEquals(2, request.getJSONObject("device_context").getInt("step"))
            val cameras = request.getJSONObject("device_context").getJSONObject("cameras")
            assertEquals(prefs.source, cameras.getString("selected"))
            assertEquals(prefs.configuredCamera, cameras.getString("configured_default"))
            assertTrue(cameras.getJSONArray("cameras").length() > 0)
            assertEquals(cameras.getString("selected"), request.getJSONObject("device_context").getJSONObject("settings").getString("source"))
            val failure = runCatching { withTimeout(10_000) { client.askContext("Take a photo", true, JSONObject().put("step_title", "Connect and pair an OBD dongle").put("obd", JSONObject())) } }.exceptionOrNull()
            assertNotNull("Setup must reject device actions", failure)
            assertEquals("No failed question is automatically resubmitted", 2, requests.size)
            assertEquals(VoiceProvider.GEMINI_LIVE.name, requests.last().getString("voice_provider"))
            val obdContext = requests.last().getJSONObject("device_context")
            assertTrue(obdContext.has("obd")); assertEquals(0, obdContext.getJSONObject("capabilities").length())
            assertEquals(prefs.source, obdContext.getJSONObject("cameras").getString("selected"))
            assertEquals(prefs.configuredCamera, obdContext.getJSONObject("cameras").getString("configured_default"))
        } finally { client.close(); server.shutdown(); prefs.serverUrl = url; prefs.token = token }
    }
    @Test fun illustratedSetupPersistsAndFinishesWithoutStartingListening() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap()
        val runtime = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        var activity: android.app.Activity? = null
        try {
            storage.edit().putBoolean("setup_complete", false).putInt("setup_step", 0).remove("helper_name").remove("voice_provider").commit()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            assertEquals(VoiceProvider.GEMINI_LIVE, GarageAidPreferences(context).voiceProvider)
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertNotNull(freshSetupNode(device, By.text("Let’s get you ready."), 10_000))
            assertNotNull(device.findObject(By.text("Let’s set up")))
            screenshot(device, context, "setup-welcome.png")
            clickSetupText(device, "Let’s set up")
            assertNotNull(freshSetupNode(device, By.text("What should I answer to?"), 5000))
            device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 0.4f)
            clickSetupText(device, "Sam")
            clickSetupText(device, "Continue")
            assertNotNull(freshSetupNode(device, By.text("Show me your point of view."), 5000))
            screenshot(device, context, "setup-camera.png")
            instrumentation.runOnMainSync { activity.recreate() }
            assertNotNull(freshSetupNode(device, By.text("Show me your point of view."), 5000))
            assertFalse(GarageAidPreferences(context).setupComplete)
            assertEquals("Sam", GarageAidPreferences(context).helperName)
            clickSetupText(device, "Continue")
            assertNotNull(freshSetupNode(device, By.text("Let’s set up microphone access."), 5000))
            screenshot(device, context, "setup-permissions.png")
            device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 0.5f)
            val microphoneAllowed = context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            clickSetupText(device, if (microphoneAllowed) "Continue" else "Continue without microphone")
            assertNotNull(freshSetupNode(device, By.text("Keep the useful moments."), 5000))
            clickSetupText(device, "Continue")
            assertNotNull(freshSetupNode(device, By.text("All set. Let’s get to work."), 5000))
            screenshot(device, context, "setup-review.png")
            assertNotNull(freshSetupNode(device, By.text("Finish setup"), 5000))
            clickSetupText(device, "Finish setup")
            assertTrue(device.wait(Until.gone(By.text("All set. Let’s get to work.")), 5000))
            assertTrue(GarageAidPreferences(context).setupComplete)
            assertFalse(GarageAidRuntime.state.value.running)
            assertNull(device.findObject(By.text("All set. Let’s get to work.")))
            val hint = checkNotNull(freshSetupNode(device, By.text("Tap to enable the microphone")))
            val selector = checkNotNull(device.findObject(By.desc("Start GarageAid")))
            assertTrue("Voice hint must sit above the bottom selector", hint.visibleBounds.bottom < selector.visibleBounds.top)
            android.os.SystemClock.sleep(4000)
            assertNotNull("Voice guidance must remain visible after setup", freshSetupNode(device, By.text("Tap to enable the microphone")))
            screenshot(device, context, "setup-finished-voice-hint.png")
        } finally {
            finishSetupTestActivities()
            restore(storage, before); GarageAidRuntime.state.value = runtime
        }
    }
    @Test fun cameraRetentionAndSharedSelectionSurvivePreferencesRecreation() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val storage=context.getSharedPreferences("garageaid",Context.MODE_PRIVATE)
        val keys=listOf("source","video_source","active_camera","camera_last_use","camera_pending")
        val previous=storage.all.filterKeys { it in keys }
        try {
            val prefs=GarageAidPreferences(context)
            prefs.setConfiguredCamera("camera:0");prefs.selectCamera("camera:1")
            assertEquals("camera:1",GarageAidPreferences(context).videoSource)
            prefs.cameraUsed("camera:1",System.currentTimeMillis()-119_000)
            assertEquals("camera:1",GarageAidPreferences(context).photoSource)
            prefs.cameraUsed("camera:1",System.currentTimeMillis()-120_001)
            assertEquals("camera:0",GarageAidPreferences(context).videoSource)
            prefs.selectCamera("camera:1")
            assertEquals("camera:1",GarageAidPreferences(context).photoSource)
            assertEquals("camera:0",prefs.configuredCamera)
            val rows = runBlocking { CameraInventory.list(context, prefs, screenReady = true) }
            assertEquals("screen", CameraInventory.resolve(rows, "screen"))
        } finally {
            val edit=storage.edit();keys.forEach { edit.remove(it) }
            previous.forEach { (key,value)->when(value){ is String->edit.putString(key,value);is Long->edit.putLong(key,value);is Boolean->edit.putBoolean(key,value) } };edit.commit()
        }
    }
    private fun screenshot(device: UiDevice, context: Context, name: String) {
        device.waitForIdle()
        android.os.SystemClock.sleep(5500) // Let transient system notification banners leave the capture.
        device.takeScreenshot(File(context.getExternalFilesDir(null), name))
    }
    private fun restore(storage: android.content.SharedPreferences, before: Map<String, *>) {
        val editor = storage.edit().clear()
        before.forEach { (key,value) -> when (value) {
            is String -> editor.putString(key,value); is Boolean -> editor.putBoolean(key,value)
            is Int -> editor.putInt(key,value); is Long -> editor.putLong(key,value); is Float -> editor.putFloat(key,value)
            is Set<*> -> { @Suppress("UNCHECKED_CAST") editor.putStringSet(key,value as Set<String>) }
        } }
        editor.commit()
    }
}

internal fun finishSetupTestActivities() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
        val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
        androidx.test.runner.lifecycle.Stage.values().filter { it != androidx.test.runner.lifecycle.Stage.DESTROYED }
            .flatMap { monitor.getActivitiesInStage(it) }.filterIsInstance<MainActivity>().distinct().forEach { it.finish() }
    }
    instrumentation.waitForIdleSync()
}

internal fun freshSetupNode(device: UiDevice, selector: androidx.test.uiautomator.BySelector, timeout: Long = 5000): androidx.test.uiautomator.UiObject2? {
    val until = android.os.SystemClock.elapsedRealtime() + timeout
    do {
        if (android.os.Build.VERSION.SDK_INT >= 34) InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
        device.findObject(selector)?.let { return it }
        android.os.SystemClock.sleep(100)
    } while (android.os.SystemClock.elapsedRealtime() < until)
    return null
}

internal fun clickSetupText(device: UiDevice, text: String) {
    checkNotNull(freshSetupNode(device, By.text(text))).click()
    device.waitForIdle()
}
