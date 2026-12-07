package com.bluegrain.garageaid

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CaptureDeviceTest {
    @Test fun screenCaptureRepeatsResizesAndObservesProjectionRevocation() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        CaptureHarness.ended = false
        CaptureHarness.color.intValue = Color.RED
        val activity = instrumentation.startActivitySync(Intent(context, CaptureHarnessActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            val device = UiDevice.getInstance(instrumentation)
            val consent = device.wait(Until.findObject(By.res("android", "button1")), 10_000)
                ?: device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile("Start now|Start|Начать|Разрешить"))), 5000)
            checkNotNull(consent) { "Screen-sharing consent button was not found" }.click()
            withTimeout(10_000) { while (CaptureHarness.source == null) delay(100) }
            val source = checkNotNull(CaptureHarness.source)
            suspend fun waitForFrame(predicate: (VisualFrame) -> Boolean): VisualFrame = withTimeout(10_000) {
                var result: VisualFrame? = null
                while (result == null) {
                    val frame = runCatching { source.capture() }.getOrNull()
                    if (frame != null && predicate(frame)) result = frame else delay(100)
                }
                result
            }
            fun dominant(frame: VisualFrame, red: Boolean): Boolean {
                val bitmap = BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size)
                val pixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                bitmap.recycle()
                return if (red) Color.red(pixel) > 200 && Color.blue(pixel) < 50 else Color.blue(pixel) > 200 && Color.red(pixel) < 50
            }
            val first = waitForFrame { dominant(it, true) }
            assertEquals("screen", first.sourceId)
            instrumentation.runOnMainSync { CaptureHarness.color.intValue = Color.BLUE }
            val second = waitForFrame { dominant(it, false) }
            assertNotEquals(first.capturedAt, second.capturedAt)
            assertSame("Projection session was replaced between captures", source, CaptureHarness.source)
            instrumentation.runOnMainSync { activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            val landscape = waitForFrame { it.width > it.height && dominant(it, false) }
            assertTrue(landscape.width <= 1280)
            assertSame(source, CaptureHarness.source)
            CaptureHarness.projection!!.stop()
            withTimeout(5000) { while (!CaptureHarness.ended || CaptureHarness.source != null) delay(100) }
        } finally {
            context.stopService(Intent(context, CaptureHarnessService::class.java))
            instrumentation.runOnMainSync { if (!activity.isDestroyed) activity.finish() }
        }
    }
}
