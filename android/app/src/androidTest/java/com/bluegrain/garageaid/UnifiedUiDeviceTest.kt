package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Actual native UI with an isolated offline account; no capture, pairing or vehicle read. */
class UnifiedUiDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun idle() { instrumentation.waitForIdleSync(); device.waitForIdle(300); SystemClock.sleep(250) }
    private fun navigate(route: String) {
        instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest(route, explicit = true)) }; idle()
    }
    private fun tap(selector: BySelector) {
        repeat(4) {
            try {
                val node = device.wait(Until.findObject(selector), 5000) ?: error("Missing $selector")
                val bounds = node.visibleBounds
                device.click(bounds.centerX(), bounds.centerY()); idle(); return
            } catch (_: StaleObjectException) { idle() }
        }
        error("Control did not settle: $selector")
    }
    private fun shot(name: String) {
        val variant = InstrumentationRegistry.getArguments().getString("unifiedVariant") ?: "phone"
        val dir = File(context.getExternalFilesDir(null), "unified-ui-review").apply { mkdirs() }
        assertTrue(device.takeScreenshot(File(dir, "$variant-$name.png")))
    }
    @Test fun unifiedActionsAccessAndSeparateOnboarding() {
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val original = storage.all.toMap()
        val runtime = GarageAidRuntime.state.value
        var activity: android.app.Activity? = null
        try {
            device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard")
            storage.edit().clear().commit()
            val prefs = GarageAidPreferences(context)
            prefs.saveServer("http://127.0.0.1:9", "unified-ui-fixture-${UUID.randomUUID()}")
            prefs.appView = AppView.WORKSHOP; prefs.helperName = "Sam"; prefs.finishSetup(); prefs.wanted = false
            prefs.aiAccess = true; prefs.setConfiguredCamera("camera:0")
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            idle(); SystemClock.sleep(6500) // Let the fixture-only offline notice finish before captures.
            navigate("permissions")
            listOf("Microphone", "Camera", "USB", "Bluetooth").forEach { title ->
                val selector = By.descStartsWith("$title:")
                if(!device.hasObject(selector)) device.findObjects(By.scrollable(true)).firstOrNull()?.scroll(Direction.DOWN, .7f)
                val nodes = device.findObjects(selector)
                assertEquals("One access action for $title", 1, nodes.size)
            }
            assertFalse(device.hasObject(By.text("Allow Camera")))
            assertEquals(InteractionActivity.IDLE, GarageAidRuntime.state.value.activity)
            assertFalse(GarageAidRuntime.state.value.running)
            navigate("permissions"); shot("permissions")
            navigate("devices"); shot("camera")
            assertEquals(1, device.findObjects(By.descStartsWith("Camera:")).size)
            assertFalse(device.hasObject(By.text("Check cameras and access")))
            navigate("helper-name")
            val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000)!!
            field.text = "Jack"; idle(); device.pressBack(); idle()
            tap(By.desc("Cancel")); assertEquals("Sam", prefs.helperName)
            navigate("appearance")
            tap(By.text("Dark")); shot("appearance-draft")
            val save = device.findObject(By.desc("Save changes"))!!
            val target = generateSequence(save) { it.parent }.firstOrNull { it.isClickable } ?: save
            val dp = target.visibleBounds.width() / context.resources.displayMetrics.density
            assertTrue("48dp action target, observed $dp", dp in 47f..49f)
            assertFalse(device.hasObject(By.text("Save changes")))
            target.longClick(); idle()
            assertEquals("A long press explains without saving", "system", prefs.appearance)
            device.pressBack(); idle()
            tap(By.desc("Save changes")); assertEquals("dark", prefs.appearance)
            navigate("tts"); shot("voice")
            assertFalse(device.hasObject(By.textStartsWith("Speech rate:")))
            navigate("playback"); assertNotNull(device.wait(Until.findObject(By.textStartsWith("Speech rate:")), 5000)); shot("playback")
            val store = WorkshopStore(context, prefs.accountKey)
            val client = WorkshopClient(UUID.randomUUID().toString(), "Avery Example", phone = "555 0100")
            val job = WorkshopJob(UUID.randomUUID().toString(), "Service inspection", clientId = client.id)
            store.update { it.copy(clients = listOf(client), jobs = listOf(job)) }
            navigate("clients"); tap(By.text("Avery Example")); shot("client")
            assertFalse(device.hasObject(By.desc("New job")))
            tap(By.text("Linked cars")); shot("client-cars"); device.pressBack(); idle()
            tap(By.text("Work history")); shot("client-history")
            tap(By.text("Service inspection")); shot("job")
            tap(By.text("Status")); shot("job-status")
            tap(By.text("Completed")); tap(By.desc("Save job status"))
            assertEquals("Completed", store.load().jobs.single().status)
            navigate("about"); assertNotNull(device.wait(Until.findObject(By.text("GarageAid ${BuildConfig.VERSION_NAME}")), 5000)); shot("about")
            assertFalse(device.hasObject(By.text("Open onboarding guide")))
            navigate("settings-help"); shot("help")
            prefs.setupStep = 3
            tap(By.text("Open onboarding guide"))
            assertNotNull(device.wait(Until.findObject(By.text("4 of 6")), 5000))
            assertEquals("/setup", UiFilesystem.summary(prefs).getString("current_path"))
            assertFalse(device.hasObject(By.desc("Settings")))
            assertFalse(device.hasObject(By.desc("Pin UI")))
            shot("onboarding")
            assertFalse(GarageAidRuntime.state.value.running)
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            val edit = storage.edit().clear()
            original.forEach { (k,v) -> when(v) { is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v); is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v); is Set<*> -> edit.putStringSet(k,v.filterIsInstance<String>().toSet()) } }
            edit.commit(); GarageAidRuntime.state.value = runtime
        }
    }
}
