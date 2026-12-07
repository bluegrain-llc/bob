package com.bluegrain.garageaid

import android.content.Intent
import android.media.AudioManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.regex.Pattern

/** Another consented projection makes Android revoke GarageAid's current sharing session.
 * Exercises the real onStop callback and GarageAid's fresh-consent UI without hidden APIs.
 */
class ScreenRecoveryDeviceTest {
    @Test fun androidEndingSharingRetainsSourceAndRequestsFreshConsent() = runBlocking<Unit> {
        assumeTrue("Opt-in physical screen recovery test", InstrumentationRegistry.getArguments().getString("garageaidScreenRecovery") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val originalSource = prefs.source
        val originalWanted = prefs.wanted
        var replacement: android.app.Activity? = null
        fun consent() {
            val button = device.wait(Until.findObject(By.res("android", "button1")), 10_000)
                ?: device.wait(Until.findObject(By.text(Pattern.compile("Start now|Start|Начать|Разрешить"))), 5000)
            checkNotNull(button) { "Android screen-sharing consent was not shown" }.click()
        }
        suspend fun listening() {
            withTimeout(30_000) {
                while (!GarageAidRuntime.state.value.running || !GarageAidRuntime.state.value.status.let { it.startsWith("Asleep") || it.startsWith("Listening") }) delay(100)
            }
        }
        try {
            context.stopService(Intent(context, GarageAidService::class.java))
            withTimeout(5000) { while (GarageAidRuntime.state.value.running) delay(100) }
            prefs.source = "screen"; prefs.wanted = true
            GarageAidRuntime.state.value = GarageAidState()
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            checkNotNull(device.wait(Until.findObject(By.text("Continue")), 10_000)).click()
            consent()
            listening()
            assertEquals("screen", prefs.source)

            // Android permits one active projection. A second consented session revokes the first.
            replacement = instrumentation.startActivitySync(Intent(context, CaptureHarnessActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            consent()
            withTimeout(15_000) {
                while (GarageAidRuntime.state.value.running || CaptureHarness.source == null) delay(100)
            }
            assertTrue(GarageAidRuntime.state.value.needsResume)
            assertTrue(GarageAidRuntime.state.value.status.startsWith("Screen sharing ended"))
            assertEquals("screen", prefs.source)
            assertTrue(prefs.wanted)
            withTimeout(5000) {
                while (context.getSystemService(AudioManager::class.java).activeRecordingConfigurations.isNotEmpty()) delay(100)
            }
            context.stopService(Intent(context, CaptureHarnessService::class.java))
            withTimeout(5000) { while (CaptureHarness.source != null) delay(100) }
            instrumentation.runOnMainSync { replacement?.finish() }
            replacement = null

            checkNotNull(device.wait(Until.findObject(By.text("Continue")), 10_000)).click()
            consent() // A new Android consent prompt is required; no retained token can be reused.
            listening()
            assertEquals("screen", prefs.source)
            assertFalse(GarageAidRuntime.state.value.needsResume)
        } finally {
            context.stopService(Intent(context, CaptureHarnessService::class.java))
            context.stopService(Intent(context, GarageAidService::class.java))
            withTimeout(5000) { while (GarageAidRuntime.state.value.running) delay(100) }
            instrumentation.runOnMainSync { replacement?.let { if (!it.isDestroyed) it.finish() } }
            prefs.source = originalSource; prefs.wanted = originalWanted
        }
    }
}
