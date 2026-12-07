package com.bluegrain.garageaid

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class CaptureSourceSettingsDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun isolated(block: (Context, SharedPreferences) -> Unit) {
        val name = "capture-source-test-${UUID.randomUUID()}"
        val storage = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val wrapped = object : ContextWrapper(context) {
            override fun getSharedPreferences(ignored: String, mode: Int): SharedPreferences = storage
        }
        try { block(wrapped, storage) } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun previousCameraSelectionMigratesOnceAndThenStaysIndependent() = isolated { wrapped, storage ->
        storage.edit().putString("source", "camera:0").commit()
        val prefs = GarageAidPreferences(wrapped)
        assertEquals("camera:0", prefs.photoSource)
        assertEquals("camera:0", prefs.videoSource)
        prefs.photoSource = "screen"
        val reopened = GarageAidPreferences(wrapped)
        assertEquals("screen", reopened.photoSource)
        assertEquals("camera:0", reopened.videoSource)
        reopened.videoSource = ""
        reopened.photoSource = "camera:1"
        assertEquals("", GarageAidPreferences(wrapped).videoSource)
    }

    @Test fun previousHeadsetAndScreenSelectionsKeepVideoDisabled() {
        for (oldSource in listOf("headset:AA:BB:CC:DD:EE:FF", "screen")) isolated { wrapped, storage ->
            storage.edit().putString("source", oldSource).commit()
            val prefs = GarageAidPreferences(wrapped)
            assertEquals(if (oldSource.startsWith("headset:") && !BuildConfig.HEADSET_ENABLED) "camera:0" else oldSource, prefs.photoSource)
            assertEquals("", prefs.videoSource)
        }
    }

    @Test fun unsupportedVideoSelectionDoesNotPartiallyOverwriteSources() = isolated { wrapped, _ ->
        val prefs = GarageAidPreferences(wrapped)
        prefs.setCaptureSources("screen", "camera:0")
        for (invalid in listOf("screen", "headset:AA:BB:CC:DD:EE:FF", "camera:")) {
            assertThrows(IllegalArgumentException::class.java) { prefs.setCaptureSources("camera:1", invalid) }
            assertEquals("screen", GarageAidPreferences(wrapped).photoSource)
            assertEquals("camera:0", GarageAidPreferences(wrapped).videoSource)
        }
    }

    @Test fun parkedHeadsetMigratesToPhoneCameraAndCannotBeReselected() = isolated { wrapped, storage ->
        assertFalse(BuildConfig.HEADSET_ENABLED)
        val headset = "headset:AA:BB:CC:DD:EE:FF"
        storage.edit().putString("source", headset).putString("video_source", "").commit()
        val prefs = GarageAidPreferences(wrapped)
        assertEquals("camera:0", prefs.photoSource)
        assertEquals("", prefs.videoSource)
        assertEquals(headset, storage.getString("parked_headset_source", null))
        assertThrows(IllegalArgumentException::class.java) { prefs.photoSource = headset }
        assertThrows(IllegalArgumentException::class.java) { prefs.setCaptureSources(headset, "camera:1") }
        assertEquals("camera:0", prefs.photoSource)
        assertEquals("", prefs.videoSource)
    }

    /** Opt-in: exercises the actual selectors and records local phone-camera fixtures only. */
    @Test fun selectorsPersistAndRoutePhotoAndVideoToDifferentCameras() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidCaptureSourcesE2E") == "true")
        val device = UiDevice.getInstance(instrumentation)
        suspend fun waitFor(timeout: Long = 30_000, predicate: () -> Boolean) {
            try { withTimeout(timeout) { while (!predicate()) delay(100) } }
            catch (e: TimeoutCancellationException) { throw AssertionError("${GarageAidRuntime.state.value.status}; activity=${GarageAidRuntime.state.value.activity}", e) }
        }
        fun click(text: String) {
            device.wakeUp()
            val selector = UiSelector().text(text)
            if (!device.findObject(selector).exists()) {
                val scroll = UiScrollable(UiSelector().scrollable(true))
                if (scroll.exists()) { scroll.scrollToBeginning(10); scroll.scrollIntoView(selector) }
            }
            val exists = device.findObject(selector).waitForExists(5000)
            if (!exists) {
                device.dumpWindowHierarchy(File(context.filesDir, "capture-source-test-failure.xml"))
                device.takeScreenshot(File(context.filesDir, "capture-source-test-failure.png"))
            }
            assertTrue("Missing control: $text", exists)
            device.findObject(selector).click()
            instrumentation.waitForIdleSync()
        }
        fun command(text: String) { context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text)) }
        context.stopService(Intent(context, GarageAidService::class.java))
        waitFor { !GarageAidRuntime.state.value.running }; delay(500)
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val oldPhoto = prefs.photoSource; val oldVideo = prefs.videoSource
        val oldUrl = prefs.serverUrl; val oldToken = prefs.token; val oldEngine = prefs.transcriptionEngine
        val oldWanted = prefs.wanted; val oldSelected = prefs.selectedDialog
        val cameras = withContext(Dispatchers.Main) { CameraSource.cameras(context) }
        assumeTrue("Two cameras are needed to verify independent routing", cameras.size >= 2)
        val photo = cameras.first { it.first != cameras.first().first }
        val video = cameras.first()
        android.util.Log.i("GarageAidCaptureSources", "Expected photo=${photo.first}, video=${video.first}")
        val beforeMedia = LocalLibrary(context, prefs).use { it.index.media().map { row -> row.id }.toSet() }
        val beforeSessions = LocalLibrary(context, prefs).use { it.index.sessions().map { row -> row.id }.toSet() }
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            prefs.serverUrl = "http://127.0.0.1:9"; prefs.token = "capture-source-local-fixture-no-backend-token"
            prefs.transcriptionEngine = TranscriptionEngine.VOSK; prefs.selectedDialog = null; prefs.wanted = true
            prefs.setCaptureSources(video.first, "")
            GarageAidRuntime.state.value = GarageAidState()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            waitFor(45_000) { GarageAidRuntime.state.value.running && GarageAidRuntime.state.value.status.startsWith("Asleep") }
            device.findObject(UiSelector().description("Open navigation menu")).click()
            click("Settings"); click("Cameras and devices")
            click("Photo source"); click(photo.second); click("Save sources")
            waitFor { prefs.photoSource == photo.first && prefs.videoSource.isEmpty() }
            click("Video source")
            assertTrue(device.findObject(UiSelector().text("Screen video is unavailable")).exists())
            click(video.second); click("Save sources")
            waitFor { prefs.photoSource == photo.first && prefs.videoSource == video.first }
            assertEquals(photo.first, GarageAidRuntime.state.value.photoSource)
            assertEquals(video.first, GarageAidRuntime.state.value.videoSource)
            scenario.recreate()
            scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            instrumentation.waitForIdleSync()
            assertTrue(device.findObject(UiSelector().text("Photo source")).exists())
            assertTrue(device.findObject(UiSelector().text("Video source")).exists())
            assertEquals(photo.first, prefs.photoSource)
            assertEquals(video.first, prefs.videoSource)
            command("Garage Aid, wake up")
            waitFor { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            command("Garage Aid, photo")
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.media.any { it.id !in beforeMedia && it.type == "photo" } }
            val picture = GarageAidRuntime.state.value.media.first { it.id !in beforeMedia && it.type == "photo" }
            assertEquals(photo.first, picture.source)
            assertTrue(File(picture.path).length() > 0)
            command("Garage Aid, video")
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.RECORDING }
            context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.CAPTURE_SOURCES)
                .putExtra(GarageAidService.PHOTO_SOURCE, video.first).putExtra(GarageAidService.VIDEO_SOURCE, ""))
            waitFor { GarageAidRuntime.state.value.status.contains("Wait for the current action") }
            assertEquals(photo.first, prefs.photoSource); assertEquals(video.first, prefs.videoSource)
            delay(2200)
            command("Garage Aid, stop video")
            waitFor(45_000) { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.media.any { it.id !in beforeMedia && it.type == "video" } }
            val movie = GarageAidRuntime.state.value.media.first { it.id !in beforeMedia && it.type == "video" }
            assertEquals(video.first, movie.source)
            assertEquals("ready", movie.status)
            assertTrue(File(movie.path).length() > 0)
            val extractor = android.media.MediaExtractor()
            try {
                extractor.setDataSource(movie.path)
                val mime = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) }
                assertTrue(mime.any { it?.startsWith("video/") == true })
                assertTrue(mime.any { it?.startsWith("audio/") == true })
            } finally { extractor.release() }
            click("Video source"); click("Disabled"); click("Save sources")
            waitFor { prefs.videoSource.isEmpty() }
            assertEquals(photo.first, prefs.photoSource)
            val videos = GarageAidRuntime.state.value.media.count { it.type == "video" }
            command("Garage Aid, video")
            waitFor { GarageAidRuntime.state.value.status.contains("Video is disabled") }
            assertEquals(InteractionActivity.IDLE, GarageAidRuntime.state.value.activity)
            assertEquals(videos, GarageAidRuntime.state.value.media.count { it.type == "video" })
            File(context.filesDir, "capture-source-settings-test.json").writeText(JSONObject()
                .put("status", "passed").put("photo_source", picture.source).put("video_source", movie.source)
                .put("photo_width", picture.width).put("photo_height", picture.height)
                .put("video_has_audio", true).put("settings_survive_recreation", true)
                .put("changes_rejected_while_recording", true).put("disabled_video_rejected", true).toString())
        } finally {
            context.stopService(Intent(context, GarageAidService::class.java))
            waitFor { !GarageAidRuntime.state.value.running }; delay(1000)
            LocalLibrary(context, prefs).use { local ->
                local.index.media().filter { it.id !in beforeMedia }.forEach { local.deleteMedia(it.id) }
                local.index.sessions().filter { it.id !in beforeSessions }.forEach { local.deleteSession(it.id) }
            }
            prefs.source = oldPhoto; prefs.videoSource = oldVideo; prefs.serverUrl = oldUrl; prefs.token = oldToken
            prefs.transcriptionEngine = oldEngine; prefs.wanted = oldWanted; prefs.selectedDialog = oldSelected
            scenario?.close()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
        }
    }
}
