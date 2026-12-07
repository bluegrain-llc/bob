package dev.bob.assistant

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
        val prefs = BobPreferences(wrapped)
        assertEquals("camera:0", prefs.photoSource)
        assertEquals("camera:0", prefs.videoSource)
        prefs.photoSource = "screen"
        val reopened = BobPreferences(wrapped)
        assertEquals("screen", reopened.photoSource)
        assertEquals("camera:0", reopened.videoSource)
        reopened.videoSource = ""
        reopened.photoSource = "camera:1"
        assertEquals("", BobPreferences(wrapped).videoSource)
    }

    @Test fun previousHeadsetAndScreenSelectionsKeepVideoDisabled() {
        for (oldSource in listOf("headset:AA:BB:CC:DD:EE:FF", "screen")) isolated { wrapped, storage ->
            storage.edit().putString("source", oldSource).commit()
            val prefs = BobPreferences(wrapped)
            assertEquals(if (oldSource.startsWith("headset:") && !BuildConfig.HEADSET_ENABLED) "camera:0" else oldSource, prefs.photoSource)
            assertEquals("", prefs.videoSource)
        }
    }

    @Test fun unsupportedVideoSelectionDoesNotPartiallyOverwriteSources() = isolated { wrapped, _ ->
        val prefs = BobPreferences(wrapped)
        prefs.setCaptureSources("screen", "camera:0")
        for (invalid in listOf("screen", "headset:AA:BB:CC:DD:EE:FF", "camera:")) {
            assertThrows(IllegalArgumentException::class.java) { prefs.setCaptureSources("camera:1", invalid) }
            assertEquals("screen", BobPreferences(wrapped).photoSource)
            assertEquals("camera:0", BobPreferences(wrapped).videoSource)
        }
    }

    @Test fun parkedHeadsetMigratesToPhoneCameraAndCannotBeReselected() = isolated { wrapped, storage ->
        assertFalse(BuildConfig.HEADSET_ENABLED)
        val headset = "headset:AA:BB:CC:DD:EE:FF"
        storage.edit().putString("source", headset).putString("video_source", "").commit()
        val prefs = BobPreferences(wrapped)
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
        assumeTrue(InstrumentationRegistry.getArguments().getString("bobCaptureSourcesE2E") == "true")
        val device = UiDevice.getInstance(instrumentation)
        suspend fun waitFor(timeout: Long = 30_000, predicate: () -> Boolean) {
            try { withTimeout(timeout) { while (!predicate()) delay(100) } }
            catch (e: TimeoutCancellationException) { throw AssertionError("${BobRuntime.state.value.status}; activity=${BobRuntime.state.value.activity}", e) }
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
        fun command(text: String) { context.startService(Intent(context, BobService::class.java).setAction(BobService.COMMAND).putExtra(BobService.TEXT, text)) }
        context.stopService(Intent(context, BobService::class.java))
        waitFor { !BobRuntime.state.value.running }; delay(500)
        val prefs = BobPreferences(context)
        val oldPhoto = prefs.photoSource; val oldVideo = prefs.videoSource
        val oldUrl = prefs.serverUrl; val oldToken = prefs.token; val oldEngine = prefs.transcriptionEngine
        val oldWanted = prefs.wanted; val oldSelected = prefs.selectedDialog
        val cameras = withContext(Dispatchers.Main) { CameraSource.cameras(context) }
        assumeTrue("Two cameras are needed to verify independent routing", cameras.size >= 2)
        val photo = cameras.first { it.first != cameras.first().first }
        val video = cameras.first()
        android.util.Log.i("BobCaptureSources", "Expected photo=${photo.first}, video=${video.first}")
        val beforeMedia = LocalLibrary(context, prefs).use { it.index.media().map { row -> row.id }.toSet() }
        val beforeSessions = LocalLibrary(context, prefs).use { it.index.sessions().map { row -> row.id }.toSet() }
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            prefs.serverUrl = "http://127.0.0.1:9"; prefs.token = "capture-source-local-fixture-no-backend-token"
            prefs.transcriptionEngine = TranscriptionEngine.VOSK; prefs.selectedDialog = null; prefs.wanted = true
            prefs.setCaptureSources(video.first, "")
            BobRuntime.state.value = BobState()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            waitFor(45_000) { BobRuntime.state.value.running && BobRuntime.state.value.status.startsWith("Спит") }
            device.findObject(UiSelector().description("Открыть меню навигации")).click()
            click("Конфигурация"); click("Камеры и устройства")
            click("Источник фото"); click(photo.second); click("Сохранить источники")
            waitFor { prefs.photoSource == photo.first && prefs.videoSource.isEmpty() }
            click("Источник видео")
            assertTrue(device.findObject(UiSelector().text("Экран — видео недоступно")).exists())
            click(video.second); click("Сохранить источники")
            waitFor { prefs.photoSource == photo.first && prefs.videoSource == video.first }
            assertEquals(photo.first, BobRuntime.state.value.photoSource)
            assertEquals(video.first, BobRuntime.state.value.videoSource)
            scenario.recreate()
            scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            instrumentation.waitForIdleSync()
            assertTrue(device.findObject(UiSelector().text("Источник фото")).exists())
            assertTrue(device.findObject(UiSelector().text("Источник видео")).exists())
            assertEquals(photo.first, prefs.photoSource)
            assertEquals(video.first, prefs.videoSource)
            command("Боб, проснись")
            waitFor { BobRuntime.state.value.mode == ListeningMode.AWAKE && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            command("Боб, фото")
            waitFor { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.media.any { it.id !in beforeMedia && it.type == "photo" } }
            val picture = BobRuntime.state.value.media.first { it.id !in beforeMedia && it.type == "photo" }
            assertEquals(photo.first, picture.source)
            assertTrue(File(picture.path).length() > 0)
            command("Боб, видео")
            waitFor { BobRuntime.state.value.activity == InteractionActivity.RECORDING }
            context.startService(Intent(context, BobService::class.java).setAction(BobService.CAPTURE_SOURCES)
                .putExtra(BobService.PHOTO_SOURCE, video.first).putExtra(BobService.VIDEO_SOURCE, ""))
            waitFor { BobRuntime.state.value.status.contains("Дождитесь завершения") }
            assertEquals(photo.first, prefs.photoSource); assertEquals(video.first, prefs.videoSource)
            delay(2200)
            command("Боб, стоп видео")
            waitFor(45_000) { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.media.any { it.id !in beforeMedia && it.type == "video" } }
            val movie = BobRuntime.state.value.media.first { it.id !in beforeMedia && it.type == "video" }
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
            click("Источник видео"); click("Отключено"); click("Сохранить источники")
            waitFor { prefs.videoSource.isEmpty() }
            assertEquals(photo.first, prefs.photoSource)
            val videos = BobRuntime.state.value.media.count { it.type == "video" }
            command("Боб, видео")
            waitFor { BobRuntime.state.value.status.contains("Видео отключено") }
            assertEquals(InteractionActivity.IDLE, BobRuntime.state.value.activity)
            assertEquals(videos, BobRuntime.state.value.media.count { it.type == "video" })
            File(context.filesDir, "capture-source-settings-test.json").writeText(JSONObject()
                .put("status", "passed").put("photo_source", picture.source).put("video_source", movie.source)
                .put("photo_width", picture.width).put("photo_height", picture.height)
                .put("video_has_audio", true).put("settings_survive_recreation", true)
                .put("changes_rejected_while_recording", true).put("disabled_video_rejected", true).toString())
        } finally {
            context.stopService(Intent(context, BobService::class.java))
            waitFor { !BobRuntime.state.value.running }; delay(1000)
            LocalLibrary(context, prefs).use { local ->
                local.index.media().filter { it.id !in beforeMedia }.forEach { local.deleteMedia(it.id) }
                local.index.sessions().filter { it.id !in beforeSessions }.forEach { local.deleteSession(it.id) }
            }
            prefs.source = oldPhoto; prefs.videoSource = oldVideo; prefs.serverUrl = oldUrl; prefs.token = oldToken
            prefs.transcriptionEngine = oldEngine; prefs.wanted = oldWanted; prefs.selectedDialog = oldSelected
            scenario?.close()
            BobRuntime.state.value = BobState(needsResume = true)
        }
    }
}
