package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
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
        val oldState = GarageAidRuntime.state.value
        val device = UiDevice.getInstance(instrumentation)
        var activity: android.app.Activity? = null
        try {
            storage.edit().remove("helper_name").commit()
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertNotNull(device.wait(Until.findObject(By.text("Welcome to GarageAid")), 10_000))
            device.findObject(By.text("Sam")).click()
            assertNotNull(device.wait(Until.findObject(By.textContains("Say: Sam, wake up")), 5000))
            device.findObject(By.text("Continue")).click()
            assertTrue(GarageAidPreferences(context).helperNameConfigured)
            assertEquals("Sam", GarageAidPreferences(context).helperName)
            instrumentation.runOnMainSync { activity.recreate() }
            device.waitForIdle()
            assertNull(device.findObject(By.text("Welcome to GarageAid")))
            assertEquals("Sam", GarageAidPreferences(context).helperName)
            assertFalse(GarageAidRuntime.state.value.running)
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            storage.edit().apply { if (oldName == null) remove("helper_name") else putString("helper_name", oldName) }.commit()
            GarageAidRuntime.state.value = oldState
        }
    }
}
