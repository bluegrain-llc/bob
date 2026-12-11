package com.bluegrain.garageaid

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Account-isolated local capture against an access-only server: no AI, speech or turn endpoint. */
@RunWith(AndroidJUnit4::class)
class LocalMediaCaptureDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun node(selector: BySelector): UiObject2 {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        do {
            device.wait(Until.findObject(selector), 300)?.let { return it }
            device.findObjects(By.scrollable(true)).firstOrNull()?.scroll(Direction.DOWN, .6f)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Missing capture control: $selector")
    }
    private fun tap(label: String) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        do {
            try {
                // A task title can have the same text as a button during navigation.
                val target = (device.findObjects(By.text(label)) + device.findObjects(By.desc(label))).asSequence().mapNotNull { item ->
                    generateSequence(item) { it.parent }.firstOrNull { it.isClickable }
                }.firstOrNull()
                if (target != null && target.isEnabled) {
                    target.click(); device.waitForIdle()
                    return
                }
                if (target == null) device.findObjects(By.scrollable(true)).firstOrNull()?.scroll(Direction.DOWN, .6f)
            } catch (_: StaleObjectException) { /* Reacquire nodes after a page transition. */ }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Missing enabled capture button: $label")
    }
    private fun waitFor(check: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!check() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertTrue("Capture state did not settle", check())
    }
    private fun shot(name: String) {
        val variant = InstrumentationRegistry.getArguments().getString("captureVariant") ?: "phone"
        val directory = File(context.getExternalFilesDir(null), "capture-review").apply { mkdirs() }
        device.waitForIdle()
        assertTrue(device.takeScreenshot(File(directory, "$variant-$name.png")))
    }
    private fun back() { device.pressBack(); device.waitForIdle() }
    private fun videoSaved(prefs: GarageAidPreferences) {
        if (context.usesPhoneActivities()) {
            node(By.desc("Video"))
            waitFor { PhoneActivities.snapshot(context, prefs.accountKey)
                .any { it.kind == PhoneActivity.VIDEO && it.phase == ActivityPhase.SAVED } }
        } else node(By.text("Video saved on this phone"))
    }
    private fun fixture(grantPermissions: Boolean = true, block: (GarageAidPreferences, LocalLibrary, MockWebServer) -> Unit) {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidLocalCaptureE2E") == "true")
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val old = storage.all.toMap()
        val runtime = GarageAidRuntime.state.value
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = MockResponse().setHeader("Content-Type", "application/json").setBody(
                if(request.path == "/v1/ui") "{\"protocol\":1,\"tool\":\"app.ui\",\"enabled\":true,\"operations\":[\"list\",\"read\",\"search\",\"open\",\"point\",\"act\"]}"
                else "{\"ai\":true,\"plan\":\"test\"}")
        }
        server.start()
        var activity: android.app.Activity? = null
        var library: LocalLibrary? = null
        try {
            context.stopService(Intent(context, GarageAidService::class.java))
            storage.edit().clear().commit()
            val prefs = GarageAidPreferences(context)
            prefs.saveServer(server.url("/").toString().trimEnd('/'), "capture-test-${UUID.randomUUID()}")
            prefs.appView = AppView.PERSONAL; prefs.finishSetup(); prefs.helperName = "Sam"
            prefs.aiAccess = true; prefs.recordingSeconds = 15
            val camera = kotlinx.coroutines.runBlocking { CameraSource.cameras(context).first().first }
            prefs.setConfiguredCamera(camera)
            library = LocalLibrary(context, prefs)
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            if (grantPermissions) {
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
            }
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            block(prefs, library, server)
            assertFalse("Capture must not start the assistant service", GarageAidRuntime.state.value.running)
            repeat(server.requestCount) {
                val request = server.takeRequest()
                assertTrue("Only capability lookups are allowed; capture stays local: ${request.path}", request.path in setOf("/v1/access", "/v1/ui"))
            }
        } catch (e: Throwable) { shot("failure"); throw e }
        finally {
            instrumentation.runOnMainSync {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).toList().forEach { it.finish() }
                activity?.finish()
            }
            SystemClock.sleep(1500)
            library?.let { local -> local.index.media().forEach { local.deleteMedia(it.id) }; local.close() }
            val edit = storage.edit().clear()
            old.forEach { (key, value) -> when(value) {
                is String -> edit.putString(key,value); is Boolean -> edit.putBoolean(key,value); is Int -> edit.putInt(key,value)
                is Long -> edit.putLong(key,value); is Float -> edit.putFloat(key,value); is Set<*> -> edit.putStringSet(key,value.filterIsInstance<String>().toSet())
            } }
            edit.commit(); GarageAidRuntime.state.value = runtime; server.shutdown()
        }
    }
    @Test fun previewPhotoAndVideoSaveWithoutAssistantRequests() = fixture { prefs, library, _ ->
        tap("Capture media")
        val photoAction = node(By.text("Take photo")).visibleBounds
        val videoAction = node(By.text("Record video")).visibleBounds
        val camera = node(By.text("Camera")).visibleBounds
        assertTrue(
            "Both labeled actions appear above camera settings",
            photoAction.bottom <= videoAction.top && videoAction.bottom <= camera.top,
        )
        assertFalse(device.hasObject(By.textStartsWith("Photo and video camera:")))
        assertFalse(device.hasObject(By.text("Record narrated video")))
        assertFalse("File browsing belongs in Library", device.hasObject(By.text("Browse saved files")))
        shot("capture")
        tap("Take photo")
        node(By.desc("Live camera preview")); node(By.text("Ready")); shot("photo-preview")
        assertTrue(library.index.media().isEmpty())
        tap("Capture photo")
        node(By.text("Photo saved on this phone"))
        assertEquals(1, library.index.media().size)
        val photo = library.index.media().single()
        assertEquals("photo", photo.type); assertEquals(prefs.configuredCamera, photo.source)
        assertNotNull(BitmapFactory.decodeFile(photo.path))
        assertEquals(prefs.configuredCamera, prefs.source)
        back(); tap("Record video")
        node(By.desc("Live camera preview")); shot("video-preview")
        tap("Start recording")
        node(By.desc("Stop recording")); SystemClock.sleep(2200); shot("recording")
        if (context.usesPhoneActivities()) {
            node(By.desc("Video"))
            assertFalse(device.hasObject(By.text("Recording video with audio")))
            assertFalse(device.hasObject(By.desc("Pin UI")))
        }
        tap("Stop recording")
        videoSaved(prefs); shot("video-saved")
        val video = library.index.media().single { it.type == "video" }
        assertTrue(video.durationMs >= 1500)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(video.path)
            assertEquals(2, extractor.trackCount)
            val types = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString("mime") }
            assertTrue(types.any { it?.startsWith("video/") == true }); assertTrue(types.any { it?.startsWith("audio/") == true })
        } finally { extractor.release() }
        assertTrue(library.index.sessions().isEmpty())
        back(); back(); tap("Library"); tap("Files")
        waitFor { device.currentPackageName != context.packageName }
        back()
    }
    @Test fun leavingVideoSavesOnceAndLimitStopsLocally() = fixture { prefs, library, _ ->
        prefs.recordingSeconds = 5
        tap("Capture media"); tap("Record video"); shot("opening-video")
        node(By.desc("Live camera preview")); tap("Start recording")
        node(By.desc("Stop recording")); SystemClock.sleep(1500)
        back()
        waitFor { library.index.media().count { it.type == "video" } == 1 }
        tap("Record video"); node(By.desc("Live camera preview"))
        assertFalse(device.hasObject(By.desc("Stop recording")))
        tap("Start recording")
        videoSaved(prefs)
        assertEquals(2, library.index.media().count { it.type == "video" })
        assertTrue(library.index.sessions().isEmpty())
    }
    @Test fun recreationSavesRecordingOnceAndReturnsToPreview() = fixture { _, library, _ ->
        tap("Capture media"); tap("Record video")
        node(By.desc("Live camera preview")); tap("Start recording")
        node(By.desc("Stop recording")); SystemClock.sleep(1500)
        instrumentation.runOnMainSync {
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single().recreate()
        }
        node(By.desc("Live camera preview"))
        assertFalse(device.hasObject(By.desc("Stop recording")))
        waitFor { library.index.media().count { it.type == "video" } == 1 }
        SystemClock.sleep(500)
        assertEquals(1, library.index.media().size)
        assertTrue(library.index.sessions().isEmpty())
    }

    @Test fun cameraPermissionDenialAndRecoveryKeepCaptureExplicit() = fixture(grantPermissions = false) { _, library, _ ->
        tap("Capture media"); tap("Take photo")
        val access = node(By.descStartsWith("Camera:"))
        assertTrue(library.index.media().isEmpty())
        shot("camera-denied")
        access.click()
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings")), 5000))
        // Android owns consent. Changing it does not accept a photo action.
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        back()
        node(By.text("Ready")); node(By.desc("Live camera preview"))
        assertTrue("Granting access must not take a photo", library.index.media().isEmpty())
        tap("Capture photo"); node(By.text("Photo saved on this phone"))
        assertEquals(1, library.index.media().size)
    }

}
