package com.bluegrain.garageaid

import android.content.Intent
import android.graphics.BitmapFactory
import android.hardware.usb.UsbManager
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class UsbCameraDeviceTest {
    /** Opt-in: real UVC camera, GarageAid service, shared phone microphone and local media only. */
    @Test fun usbPhotosAndVideoUseTheConnectedCamera() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidUsbE2E") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val usbId = UsbCameraSource.cameras(context).firstOrNull()?.first
        assumeTrue("Connect a UVC camera", usbId != null)
        val id = checkNotNull(usbId)
        val manager = context.getSystemService(UsbManager::class.java)
        assumeTrue("Grant GarageAid USB access in Configuration first", manager.deviceList.values.any { manager.hasPermission(it) })
        suspend fun waitFor(timeout: Long = 45_000, predicate: () -> Boolean) {
            try { withTimeout(timeout) { while (!predicate()) delay(100) } }
            catch (e: TimeoutCancellationException) { throw AssertionError("${GarageAidRuntime.state.value.status}; activity=${GarageAidRuntime.state.value.activity}", e) }
        }
        fun command(text: String) { context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text)) }
        context.stopService(Intent(context, GarageAidService::class.java))
        waitFor { !GarageAidRuntime.state.value.running }; delay(800)
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val oldPhoto = prefs.photoSource; val oldVideo = prefs.videoSource
        val oldWanted = prefs.wanted; val oldDialog = prefs.selectedDialog
        val oldUrl = prefs.serverUrl; val oldToken = prefs.token
        val oldEngine = prefs.transcriptionEngine
        var scenario: ActivityScenario<MainActivity>? = null
        val states = mutableListOf<String>()
        val observer = launch {
            GarageAidRuntime.state.map { "${it.activity}: ${it.status}" }.distinctUntilChanged().collect {
                synchronized(states) { states += it }
                android.util.Log.i("GarageAidUsbTest", it)
            }
        }
        try {
            prefs.serverUrl = "http://127.0.0.1:9"; prefs.token = "usb-local-capture-fixture"
            prefs.transcriptionEngine = TranscriptionEngine.VOSK
            prefs.selectedDialog = null; prefs.wanted = true
            prefs.setCaptureSources(id, id)
            assertEquals(id, GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.videoSource)
            GarageAidRuntime.state.value = GarageAidState()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            waitFor { GarageAidRuntime.state.value.running && GarageAidRuntime.state.value.status.startsWith("Asleep") }
            val before = GarageAidRuntime.state.value.media.map { it.id }.toSet()
            command("Garage Aid, wake up")
            waitFor { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            repeat(2) { index ->
                android.util.Log.i("GarageAidUsbTest", "Taking photo ${index + 1}")
                command("Garage Aid, photo")
                waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.media.count { it.id !in before && it.type == "photo" } == index + 1 }
            }
            val photos = GarageAidRuntime.state.value.media.filter { it.id !in before && it.type == "photo" }
            for (photo in photos) {
                assertEquals(id, photo.source)
                val bitmap = checkNotNull(BitmapFactory.decodeFile(photo.path))
                assertTrue(bitmap.width > 0 && bitmap.height > 0); bitmap.recycle()
            }
            command("Garage Aid, video")
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.RECORDING }
            val audio = context.getSystemService(android.media.AudioManager::class.java)
            assertEquals("UVC must share GarageAid's single microphone", 1, audio.activeRecordingConfigurations.size)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            delay(2000)
            assertEquals(InteractionActivity.RECORDING, GarageAidRuntime.state.value.activity)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            delay(1200)
            command("Garage Aid, stop video")
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.media.any { it.id !in before && it.type == "video" } }
            val movie = GarageAidRuntime.state.value.media.first { it.id !in before && it.type == "video" }
            assertEquals(id, movie.source); assertEquals("ready", movie.status)
            assertTrue(movie.durationMs >= 2500)
            val extractor = MediaExtractor()
            val mime: List<String?>
            var videoFrames = 0
            try {
                extractor.setDataSource(movie.path)
                mime = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
                assertTrue(mime.contains("video/avc")); assertTrue(mime.contains("audio/mp4a-latm"))
                extractor.selectTrack(mime.indexOf("video/avc"))
                while (extractor.sampleTime >= 0) { videoFrames++; if (!extractor.advance()) break }
                assertTrue("Video must contain moving frames", videoFrames > 15)
            } finally { extractor.release() }
            // Closing video must release the camera so the next still capture works.
            command("Garage Aid, photo")
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.media.count { it.id !in before && it.type == "photo" } == 3 }
            File(context.filesDir, "usb-camera-test.json").writeText(JSONObject()
                .put("status", "passed").put("source", id).put("photos", 3)
                .put("width", movie.width).put("height", movie.height).put("duration_ms", movie.durationMs)
                .put("video_frames", videoFrames).put("tracks", org.json.JSONArray(mime))
                .put("background_recording", true).put("single_microphone", true).toString())
        } finally {
            observer.cancel()
            File(context.filesDir, "usb-camera-test-states.json").writeText(synchronized(states) { org.json.JSONArray(states).toString() })
            // This fixture account is isolated from the owner's library.
            context.stopService(Intent(context, GarageAidService::class.java))
            waitFor { !GarageAidRuntime.state.value.running }; delay(1000)
            LocalLibrary(context, prefs).use { local ->
                local.index.media().forEach { local.deleteMedia(it.id) }
                local.index.sessions().forEach { local.deleteSession(it.id) }
            }
            prefs.serverUrl = oldUrl; prefs.token = oldToken
            prefs.setCaptureSources(oldPhoto, oldVideo)
            prefs.wanted = oldWanted; prefs.selectedDialog = oldDialog; prefs.transcriptionEngine = oldEngine
            scenario?.close()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
        }
    }
}
