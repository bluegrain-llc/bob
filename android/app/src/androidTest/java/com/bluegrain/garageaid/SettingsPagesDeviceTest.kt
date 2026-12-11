package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.update
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in integration check; never uses the owner's server, microphone, camera or vehicle. */
class SettingsPagesDeviceTest {
    @Test fun ordinarySettingsKeepDraftsAcrossRecreationAndCancelDiscardsThem() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidSettingsPages") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val original = storage.all.toMap()
        context.stopService(Intent(context, GarageAidService::class.java))
        var scenario: ActivityScenario<MainActivity>? = null
        fun idle() { instrumentation.waitForIdleSync(); device.waitForIdle(600); Thread.sleep(200) }
        fun tap(label: String) {
            repeat(5) {
                val deadline = android.os.SystemClock.uptimeMillis() + 5000
                var node = device.findObject(By.text(label)) ?: device.findObject(By.desc(label))
                while (node == null && android.os.SystemClock.uptimeMillis() < deadline) {
                    Thread.sleep(100)
                    node = device.findObject(By.text(label)) ?: device.findObject(By.desc(label))
                }
                assertNotNull("Missing $label", node)
                try {
                    val bounds = node!!.visibleBounds
                    device.click(bounds.centerX(), bounds.centerY()); idle(); return
                } catch (_: androidx.test.uiautomator.StaleObjectException) { idle() }
            }
            fail("Could not settle control: $label")
        }
        fun navigate(page: String) { instrumentation.runOnMainSync { GarageAidRuntime.state.update { it.copy(navigationRequest = NavigationRequest(page, explicit = true)) } }; idle() }
        fun assertToolbarTitle(title: String) {
            val headings = device.findObjects(By.text(title))
            val barY = (device.findObject(By.desc("Pin UI")) ?: device.findObject(By.desc("Unpin UI"))).visibleBounds.centerY()
            assertEquals("Screen title must appear once in the top bar", 1, headings.count { kotlin.math.abs(it.visibleBounds.centerY() - barY) < 12 })
        }
        fun scrollTo(label: String) {
            repeat(8) { if(device.hasObject(By.text(label)) || device.hasObject(By.desc(label))) return; device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 3, 20); idle() }
            fail("Could not reach $label")
        }
        try {
            val prefs = GarageAidPreferences(context)
            prefs.serverUrl = "http://127.0.0.1:9"; prefs.token = "settings-fixture-no-real-credentials-0000"
            prefs.appView = AppView.PERSONAL; prefs.helperName = "Bob"; prefs.finishSetup(); prefs.wanted = false
            prefs.voiceProvider = VoiceProvider.GEMINI_LIVE; prefs.appearance = "system"
            prefs.aiAccess = true
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            scenario = ActivityScenario.launch(MainActivity::class.java)
            if(InstrumentationRegistry.getArguments().getString("garageaidSettingsCapture") == "true") {
                val output = java.io.File(context.filesDir, "settings-review").apply { mkdirs() }
                val prefix = InstrumentationRegistry.getArguments().getString("garageaidSettingsPrefix").orEmpty()
                val targets = listOf("configuration", "voice-settings", "helper-name", "tts", "devices", "limits", "permissions", "advanced", "recognition", "appearance", "connections", "settings-help", "storage", "camera-recovery", "voice-check", "app-view", "obd-connection")
                for(route in targets) {
                    navigate(route); Thread.sleep(700)
                    assertTrue("Capture failed: $route", device.takeScreenshot(java.io.File(output, "$prefix$route.png")))
                    if(route in setOf("helper-name", "tts", "limits", "recognition")) { device.pressBack(); idle() }
                }
                return
            }
            navigate("configuration")
            assertToolbarTitle("Settings")
            assertEquals("Screen title must not repeat in the body", 1, device.findObjects(By.text("Settings")).size)
            assertNotNull("Icon-only microphone needs an accessible label", device.wait(Until.findObject(By.desc("Talk")), 5000))
            assertFalse("Microphone must not show Talk text", device.hasObject(By.text("Talk")))
            assertTrue(device.hasObject(By.text("Search settings")))
            assertTrue(device.hasObject(By.text("Automatic voice assistance")))
            tap("Voice & helper"); tap("Helper name")
            val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000)
            assertNotNull(field); field!!.click(); field.text = "Sam"; idle()
            scenario.recreate(); idle()
            assertToolbarTitle("Helper name")
            assertEquals("Sam", device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000)!!.text)
            scrollTo("Cancel"); tap("Cancel")
            assertEquals("Bob", prefs.helperName)
            assertToolbarTitle("Voice & helper")
            tap("Helper name")
            assertEquals("Cancel must discard the name draft", "Bob", device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000)!!.text)
            device.pressBack(); idle()
            navigate("configuration"); tap("Voice & helper"); tap("Voice assistance")
            scrollTo("Local commands only"); tap("Local commands only")
            instrumentation.runOnMainSync { GarageAidRuntime.state.update { it.copy(voiceFallback = true) } }; idle()
            assertEquals("Draft selection changed accepted provider", VoiceProvider.GEMINI_LIVE, prefs.voiceProvider)
            scrollTo("Cancel"); tap("Cancel")
            tap("Voice assistance")
            assertNotNull(device.wait(Until.findObject(By.text("Automatic · Recommended")), 5000))
            scrollTo("Cancel"); tap("Cancel")
            navigate("appearance"); tap("Dark"); scrollTo("Save changes"); tap("Save changes")
            assertEquals("dark", prefs.appearance)
            scenario.recreate(); idle(); assertEquals("dark", GarageAidPreferences(context).appearance)
            assertFalse("Opening settings must not start voice", GarageAidRuntime.state.value.running)
            navigate("permissions")
            assertNotNull(device.wait(Until.findObject(By.text("Microphone")), 5000))
            assertFalse("Viewing access must not start capture", GarageAidRuntime.state.value.running)
            navigate("devices")
            assertNotNull(device.wait(Until.findObject(By.text("Default camera")), 5000))
            assertFalse("Viewing camera settings must not record", GarageAidRuntime.state.value.activity == InteractionActivity.RECORDING)
        } finally {
            scenario?.close()
            context.stopService(Intent(context, GarageAidService::class.java))
            val editor = storage.edit().clear()
            original.forEach { (key, value) -> when(value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> @Suppress("UNCHECKED_CAST") editor.putStringSet(key, value as Set<String>)
            } }
            check(editor.commit())
            GarageAidRuntime.state.value = GarageAidState()
        }
    }
}
