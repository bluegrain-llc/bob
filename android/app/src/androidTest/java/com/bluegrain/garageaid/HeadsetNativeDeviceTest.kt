package com.bluegrain.garageaid

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Explicit opt-in: takes a native photo, retains the resulting media for the owner. */
class HeadsetNativeDeviceTest {
    @Test fun importsNativePhotoWithoutDeletingHeadsetFiles() = runBlocking<Unit> {
        assumeTrue("Headset support is parked", BuildConfig.HEADSET_ENABLED)
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidHeadsetNativeE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        context.stopService(Intent(context, GarageAidService::class.java)); delay(700)
        GarageAidRuntime.state.value = GarageAidState(needsResume = true)
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        delay(1000)
        val evidence = org.json.JSONObject()
        fun report(stage: String) { evidence.put("stage", stage); File(context.filesDir, "headset-native.json").writeText(evidence.toString()) }
        report("started")
        try {
        val source = HeadsetConnection.devices(context).single().first
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        LocalLibrary(context, prefs).use { library ->
            val before = HeadsetCamera(context, source).use { camera -> camera.connection.connect(); camera.inventory() }
            evidence.put("before_count", before.size); report("photo_capture")
            val photo = HeadsetSource(context, source, nativePhoto = true).use { it.capture() }
            assertTrue("Must import native image, not BLE thumbnail", photo.width > 320 && photo.height > 180)
            val saved = library.savePhoto(photo, prefs.selectedDialog)
            assertEquals("ready", saved.status); assertTrue(File(saved.path).length() > 0)
            evidence.put("photo", org.json.JSONObject().put("width", saved.width).put("height", saved.height).put("bytes", File(saved.path).length())); report("photo_saved")
            android.util.Log.i("GarageAidHeadsetNative", "Native photo saved: ${saved.width}x${saved.height}, ${File(saved.path).length()} bytes")
            val after = HeadsetCamera(context, source).use { camera -> camera.connection.connect(); camera.inventory() }
            assertTrue("Existing headset files must survive every import", after.containsAll(before))
            assertEquals("Exactly one original photo", before.size + 1, after.size)
            evidence.put("after_count", after.size); report("passed")
            android.util.Log.i("GarageAidHeadsetNative", "Originals preserved: ${before.size} before, ${after.size} after")
        }
        } catch (e: Throwable) { evidence.put("failed_at", evidence.optString("stage")).put("error", e.toString()); report("failed"); throw e }
    }
}
