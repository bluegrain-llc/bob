package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test

class HelperNameDeviceTest {
    @Test fun firstRunRequiresANameAndKeepsItAfterRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeFalse("Do not interrupt an active helper", GarageAidRuntime.state.value.running)
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val oldName = storage.getString("helper_name", null)
        val oldSetup = storage.getBoolean("setup_complete", true)
        val oldStep = storage.getInt("setup_step", 0)
        val oldDraft = storage.getString("setup_name_draft", null)
        val oldState = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        var activity: android.app.Activity? = null
        try {
            storage.edit().remove("helper_name").remove("setup_name_draft").putBoolean("setup_complete", false).putInt("setup_step", 1).commit()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertNotNull(freshSetupNode(device, By.text("What should I answer to?"), 10_000))
            clickSetupText(device, "Continue")
            assertEquals(1, GarageAidPreferences(context).setupStep)
            assertFalse(GarageAidPreferences(context).helperNameConfigured)
            device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.35f)
            val field = device.findObjects(By.clazz("android.widget.EditText")).first()
            field.click()
            field.text = "No"
            clickSetupText(device, "Continue")
            assertEquals(1, GarageAidPreferences(context).setupStep)
            field.text = "Robin"
            device.pressBack() // Close the keyboard without accepting a name.
            instrumentation.runOnMainSync { activity.recreate() }
            assertNotNull(freshSetupNode(device, By.text("What should I answer to?"), 5000))
            device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.35f)
            assertNotNull(freshSetupNode(device, By.text("Robin"), 5000))
            assertFalse(GarageAidPreferences(context).helperNameConfigured)
            assertNotNull(freshSetupNode(device, By.textContains("Say: Robin, wake up"), 5000))
            device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "custom-helper-name.png"))
            clickSetupText(device, "Continue")
            assertTrue(GarageAidPreferences(context).helperNameConfigured)
            assertFalse(GarageAidPreferences(context).setupComplete)
            assertEquals("Robin", GarageAidPreferences(context).helperName)
            instrumentation.runOnMainSync { activity.recreate() }
            device.waitForIdle()
            assertNull(device.findObject(By.text("What should I answer to?")))
            assertEquals("Robin", GarageAidPreferences(context).helperName)
            assertFalse(GarageAidRuntime.state.value.running)
        } finally {
            finishSetupTestActivities()
            storage.edit().putBoolean("setup_complete", oldSetup).putInt("setup_step", oldStep).apply {
                if (oldName == null) remove("helper_name") else putString("helper_name", oldName)
                if (oldDraft == null) remove("setup_name_draft") else putString("setup_name_draft", oldDraft)
            }.commit()
            GarageAidRuntime.state.value = oldState
        }
    }
    @Test fun settingsSavesACustomNameAndUpdatesDialogHints() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val original = storage.all.toMap(); val state = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        try {
            val prefs = GarageAidPreferences(context)
            prefs.finishSetup(); prefs.helperName = "Robin"
            GarageAidRuntime.state.value = GarageAidState(helperName = "Robin", needsResume = true)
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            checkNotNull(freshSetupNode(device, By.desc("Open navigation menu"))).click()
            clickSetupText(device, "Settings"); clickSetupText(device, "Helper name")
            val field = checkNotNull(freshSetupNode(device, By.clazz("android.widget.EditText")))
            field.click()
            field.text = "Nova"
            device.pressBack()
            clickSetupText(device, "Save")
            assertEquals("Nova", prefs.helperName)
            assertEquals("Nova", GarageAidRuntime.state.value.helperName)
            device.pressBack()
            instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(running = true, mode = ListeningMode.ASLEEP) }
            assertNotNull(freshSetupNode(device, By.text("«Nova, wake up»")))
            android.os.SystemClock.sleep(4000)
            assertNotNull(freshSetupNode(device, By.text("«Nova, wake up»")))
            device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "custom-helper-hint.png"))
        } finally {
            finishSetupTestActivities()
            val editor = storage.edit().clear()
            original.forEach { (key, value) -> when (value) {
                is String -> editor.putString(key, value); is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value); is Float -> editor.putFloat(key, value)
                is Set<*> -> { @Suppress("UNCHECKED_CAST") editor.putStringSet(key, value as Set<String>) }
            } }
            editor.commit(); GarageAidRuntime.state.value = state
        }
    }
}
