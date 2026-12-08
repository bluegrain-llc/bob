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
        val oldState = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        var activity: android.app.Activity? = null
        try {
            storage.edit().remove("helper_name").putBoolean("setup_complete", false).putInt("setup_step", 1).commit()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertNotNull(device.wait(Until.findObject(By.text("What should I answer to?")), 10_000))
            device.findObject(By.text("Sam")).click()
            device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.4f)
            assertNotNull(device.wait(Until.findObject(By.textContains("Say: Sam, wake up")), 5000))
            device.findObject(By.text("Continue")).click()
            assertTrue(GarageAidPreferences(context).helperNameConfigured)
            assertFalse(GarageAidPreferences(context).setupComplete)
            assertEquals("Sam", GarageAidPreferences(context).helperName)
            instrumentation.runOnMainSync { activity.recreate() }
            device.waitForIdle()
            assertNull(device.findObject(By.text("What should I answer to?")))
            assertEquals("Sam", GarageAidPreferences(context).helperName)
            assertFalse(GarageAidRuntime.state.value.running)
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            storage.edit().putBoolean("setup_complete", oldSetup).putInt("setup_step", oldStep).apply { if (oldName == null) remove("helper_name") else putString("helper_name", oldName) }.commit()
            GarageAidRuntime.state.value = oldState
        }
    }
}
