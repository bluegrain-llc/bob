package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Direction
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ReadinessDeviceTest {
    @Test fun voiceCheckObservesInputOnlyAfterStartAndReportsSoundLevel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap()
        val runtime = GarageAidRuntime.state.value
        try {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.RECORD_AUDIO)
            GarageAidPreferences(context).apply {
                saveServer("http://127.0.0.1:19891", "voice-check-fixture-000000000000000000000000")
                finishSetup()
                appView = AppView.PERSONAL
            }
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("voice-check"))
            assertNotNull(freshSetupNode(device, By.text("Not tested")))
            assertFalse(GarageAidRuntime.state.value.running)

            // Supply an existing service stream so the result is independent of emulator audio hardware.
            GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(running = true, audioLevel = 0.4f)
            clickSetupText(device, "Test microphone")
            assertNotNull(freshSetupNode(device, By.text("Listening for input…")))
            clickSetupText(device, "Stop test")
            assertNotNull(freshSetupNode(device, By.text("Test stopped")))
            assertNotNull(freshSetupNode(device, By.text(java.util.regex.Pattern.compile("Play test voice|Open sound settings"))))

            clickSetupText(device, "Test again")
            assertNotNull(freshSetupNode(device, By.text("Input detected"), 8000))
            assertNotNull(freshSetupNode(device, By.text("This test only measures sound level.")))
            device.takeScreenshot(File(context.getExternalFilesDir(null), "check-voice-detected.png"))
            GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(audioLevel = 0f)
            clickSetupText(device, "Test again")
            assertNotNull(freshSetupNode(device, By.text("No input detected"), 8000))
        } finally {
            finishSetupTestActivities()
            val edit = storage.edit().clear()
            before.forEach { (key, value) -> when (value) {
                is String -> edit.putString(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                is Set<*> -> { @Suppress("UNCHECKED_CAST") edit.putStringSet(key, value as Set<String>) }
            } }
            edit.commit()
            GarageAidRuntime.state.value = runtime
        }
    }

    @Test fun recoveryReceiptsPersistWithDialogIdentityAndUploadsKeepTheirOperation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = GarageAidPreferences(context)
        val before = prefs.recoveries(); val runtime = GarageAidRuntime.state.value
        try {
            val request = RecoveryRequest(RecoveryTask.CAMERA, "camera:0", session = "dialog-a", message = "message-a")
            prefs.saveRecoveries(listOf(request))
            assertEquals(listOf(request), GarageAidPreferences(context).recoveries())
            prefs.reviewRecoveries(RecoveryTask.CAMERA, "dialog-b")
            assertFalse(prefs.recoveries().single().reviewed)
            prefs.reviewRecoveries(RecoveryTask.CAMERA, "dialog-a")
            assertTrue(prefs.recoveries().single().reviewed)
            val account = "readiness-test-" + java.util.UUID.randomUUID()
            val store = ObdCaptureStore(context, account)
            val capture = org.json.JSONObject().put("fixture", account)
            val operation = store.beginUpload(capture)
            assertEquals("unknown", ObdCaptureStore(context, account).uploadState(capture)!!.getString("status"))
            assertTrue(runCatching { store.beginUpload(capture) }.isFailure)
            store.uploadMissing(capture, operation)
            val resumed = store.resumeUpload(capture, store.uploadState(capture)!!)
            assertEquals(operation.getString("id"), resumed.getString("id"))
            assertEquals("unknown", store.uploadState(capture)!!.getString("status"))
            store.uploadAccepted(capture, resumed, org.json.JSONObject().put("capture_id", "receipt"))
            assertEquals("complete", store.uploadState(capture)!!.getString("status"))
        } finally { prefs.saveRecoveries(before); GarageAidRuntime.state.value = runtime }
    }
    @Test fun typingWorksFromSleepingVoiceAndStoppedAppWithoutMicrophone() {
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = okhttp3.mockwebserver.MockResponse().setBody(when (request.path) {
                "/v1/access" -> """{"ai":false}"""
                "/v1/ui" -> """{"protocol":1,"tool":"app.ui","operations":["list","read","search","open","point","act"]}"""
                else -> "{}"
            })
        }
        server.start()
        try {
            val prefs = GarageAidPreferences(context); prefs.finishSetup(); prefs.setConfiguredCamera("camera:0")
            prefs.saveServer(server.url("/").toString().trimEnd('/'), "readiness-typed-fixture-0000000000000000000000")
            prefs.appView = AppView.PERSONAL
            GarageAidRuntime.state.value = GarageAidState(needsResume = true, running = true, mode = ListeningMode.ASLEEP)
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            fun typeInstead(): androidx.test.uiautomator.UiObject2 {
                GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("voice-check"))
                repeat(10) {
                    if (freshSetupNode(device, By.text("Type instead"), 200) == null) device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.5f)
                }
                clickSetupText(device, "Type instead")
                return checkNotNull(freshSetupNode(device, By.clazz("android.widget.EditText")))
            }
            typeInstead().text = "check storage" // The sleeping helper still offers a composer.
            assertTrue(checkNotNull(freshSetupNode(device, By.desc("Send question"))).isEnabled)
            device.pressBack()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            assertEquals("check storage", typeInstead().text)
            val allowedBefore = TaskReadiness.microphoneAllowed(context)
            checkNotNull(freshSetupNode(device, By.desc("Send question"))).click()
            assertNotNull(freshSetupNode(device, By.text("App storage"), 15_000))
            assertTrue(GarageAidRuntime.state.value.textOnly)
            assertTrue(GarageAidRuntime.state.value.running)
            assertEquals(allowedBefore, TaskReadiness.microphoneAllowed(context))
            assertEquals("Typing · Microphone off", GarageAidRuntime.state.value.status)
        } finally {
            context.stopService(Intent(context, GarageAidService::class.java))
            val until = android.os.SystemClock.elapsedRealtime() + 5000
            while (GarageAidRuntime.state.value.running && android.os.SystemClock.elapsedRealtime() < until) android.os.SystemClock.sleep(50)
            finishSetupTestActivities(); server.shutdown()
            val edit = storage.edit().clear()
            before.forEach { (k,v) -> when(v) {
                is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v)
                is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v)
                is Set<*> -> { @Suppress("UNCHECKED_CAST") edit.putStringSet(k,v as Set<String>) }
            } }
            edit.commit(); GarageAidRuntime.state.value = runtime
        }
    }
    @Test fun recoveryScreensRetainChoicesAndNeverStartDependentWork() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        val variant = InstrumentationRegistry.getArguments().getString("readinessVariant") ?: "phone"
        var fixtureSession: String? = null
        fun find(text: String): androidx.test.uiautomator.UiObject2 {
            repeat(12) {
                freshSetupNode(device, By.text(text), 300)?.let { return it }
                device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.5f)
            }
            error("Recovery control not reachable: $text")
        }
        fun shot(name: String) {
            device.waitForIdle()
            device.takeScreenshot(File(context.getExternalFilesDir(null), "readiness-$variant-$name.png"))
            device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "readiness-layout-$name.xml"))
            instrumentation.runOnMainSync {
                File(context.getExternalFilesDir(null), "readiness-windows-$name.txt").writeText(android.view.inspector.WindowInspector.getGlobalWindowViews().joinToString("\n") { v ->
                    val xy = IntArray(2); v.getLocationOnScreen(xy)
                    "${v.javaClass.name} ${v.width}x${v.height} at ${xy.toList()} insets=${v.rootWindowInsets}"
                })
            }
        }
        try {
            val prefs = GarageAidPreferences(context)
            prefs.finishSetup(); prefs.helperName = "Sam"; prefs.setConfiguredCamera("camera:0"); prefs.obdTransport = "classic"
            prefs.obdSetupDraft = DongleDraft(transport = "classic").json().toString(); prefs.obdPairingPending = ""
            LocalLibrary(context, prefs).use { library ->
                val session = library.newSession("Dongle recovery fixture"); fixtureSession = session.id; prefs.selectedDialog = session.id
                val message = LibraryDatabase.Message().apply { id = java.util.UUID.randomUUID().toString(); this.session = session.id; role = "user"; text = "Help me connect my dongle."; created = System.currentTimeMillis(); status = "sent" }
                library.index.save(message)
                prefs.saveRecoveries(listOf(RecoveryRequest(RecoveryTask.OBD, session = session.id, message = message.id)))
            }
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertNotNull(freshSetupNode(device, By.text("Allow Bluetooth access")))
            shot("conversation")
            val conversation = GarageAidRuntime.state.value
            GarageAidRuntime.state.value = conversation.copy(selectedDialog = "unrelated-dialog", history = emptyList())
            device.waitForIdle()
            assertTrue("Recovery belongs only to its originating dialog", device.wait(androidx.test.uiautomator.Until.gone(By.text("Allow Bluetooth access")), 5000))
            GarageAidRuntime.state.value = conversation
            for ((destination, title, last) in listOf(
                Triple("voice-check", "Check voice", "Type instead"),
                Triple("camera-recovery", "Shared camera", "Use selected camera"),
                Triple("storage", "App storage", "Free on this phone"),
                Triple("connections", "Connection status", "Review Wi-Fi connection"),
                Triple("obd", "OBD dongle", "USB cable")
            ).filter { InstrumentationRegistry.getArguments().getString("readinessFocus") != "insets" || it.first in setOf("camera-recovery", "storage") }) {
                GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest(destination))
                assertNotNull(freshSetupNode(device, By.text(title)))
                shot(destination)
                find(last)
                repeat(5) { device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5, device.displayWidth / 2, device.displayHeight / 4, 24) }
                shot("$destination-scrolled")
                if (destination == "storage") {
                    assertNull(freshSetupNode(device, By.desc("Start recording"), 300))
                    find("Recording limits").click()
                    assertNotNull(freshSetupNode(device, By.textStartsWith("Estimated space needed")))
                    device.pressBack()
                    assertNotNull(freshSetupNode(device, By.text("App storage")))
                }
                if (destination == "voice-check") {
                    instrumentation.runOnMainSync { activity.recreate() }
                    assertNotNull("Child screen survives recreation", freshSetupNode(device, By.text(title)))
                    assertNotNull(freshSetupNode(device, By.text("Microphone test")))
                    if (TaskReadiness.microphoneAllowed(context)) {
                        assertNotNull(freshSetupNode(device, By.text("Not tested")))
                    } else {
                        assertNotNull(freshSetupNode(device, By.text("Access needed")))
                    }
                }
                assertFalse("Opening recovery never starts listening or capture", GarageAidRuntime.state.value.running)
                assertEquals("camera:0", prefs.configuredCamera)
                assertEquals("", prefs.obdPairingPending)
                device.pressBack()
            }
        } finally {
            finishSetupTestActivities()
            fixtureSession?.let { id -> LocalLibrary(context, GarageAidPreferences(context)).use { it.deleteSession(id) } }
            val edit = storage.edit().clear()
            before.forEach { (k,v) -> when(v) {
                is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v)
                is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v)
                is Set<*> -> { @Suppress("UNCHECKED_CAST") edit.putStringSet(k,v as Set<String>) }
            } }
            edit.commit(); GarageAidRuntime.state.value = runtime
        }
    }
}
