package com.bluegrain.garageaid

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Run the phases as separate instrumentation processes with force-stop between them. */
class CameraRestartDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun wrapped(name: String) = object : ContextWrapper(context) {
        override fun getSharedPreferences(ignored: String, mode: Int) = context.getSharedPreferences(name, mode)
    }
    @Test fun writeBeforeProcessExit() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidCameraRestartPhase") == "before")
        for (name in listOf("camera-restart-pending", "camera-restart-used", "camera-restart-recording")) {
            context.deleteSharedPreferences(name)
            val prefs = GarageAidPreferences(wrapped(name))
            prefs.setConfiguredCamera("camera:0")
            prefs.cameraUsed("camera:1", System.currentTimeMillis())
            if (name.endsWith("pending")) prefs.selectCamera("camera:1")
            prefs.setupQuestionDraft = "Unsent question survives normal process exit"
            prefs.beginSetupQuestion("accepted", "Already accepted question", 2)
            prefs.answerSetupQuestion("accepted", "Saved answer")
            prefs.setupQuestionDraft = "Latest unsent question"
            if (name.endsWith("recording")) {
                prefs.cameraUsed("camera:1", System.currentTimeMillis() - 120_001)
                prefs.pinRecordingCamera("camera:1")
                assertEquals("camera:1", GarageAidPreferences(wrapped(name)).source)
            }
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putInt("writer_pid", android.os.Process.myPid()).commit()
        }
    }
    @Test fun readAfterProcessRestart() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidCameraRestartPhase") == "after")
        try {
            for (name in listOf("camera-restart-pending", "camera-restart-used", "camera-restart-recording")) {
                val storage = context.getSharedPreferences(name, Context.MODE_PRIVATE)
                assertTrue("The fixture must actually restart the Android process", storage.getInt("writer_pid", 0) > 0 && storage.getInt("writer_pid", 0) != android.os.Process.myPid())
                val prefs = GarageAidPreferences(wrapped(name))
                assertEquals("camera:0", prefs.configuredCamera)
                assertEquals("Latest unsent question", prefs.setupQuestionDraft)
                val history = org.json.JSONArray(prefs.setupConversation)
                assertEquals(1, history.length())
                assertEquals("Already accepted question", history.getJSONObject(0).getString("question"))
                assertEquals("Saved answer", history.getJSONObject(0).getString("answer"))
                // The separate after process may start after the real retention window.
                val lastUse = storage.getLong("camera_last_use", 0)
                // Avoid sampling two getters on opposite sides of the expiry boundary.
                if (name.endsWith("used") && System.currentTimeMillis() - lastUse in 119_000 until 120_001L) android.os.SystemClock.sleep(1100)
                val recentUse = System.currentTimeMillis() - lastUse in 0 until 120_000L
                val expected = if (name.endsWith("pending") || name.endsWith("used") && recentUse) "camera:1" else "camera:0"
                assertEquals(expected, prefs.photoSource); assertEquals(expected, prefs.videoSource)
                assertEquals(name.endsWith("pending"), storage.getBoolean("camera_pending", false))
                assertTrue(storage.getLong("camera_last_use", 0) > 0)
            }
        } finally { listOf("camera-restart-pending", "camera-restart-used", "camera-restart-recording").forEach { context.deleteSharedPreferences(it) } }
    }
}
