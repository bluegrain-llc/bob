package com.bluegrain.garageaid

import android.os.SystemClock
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Opt-in geometry check against the real window and IME; never sends a question. */
class KeyboardDialogDeviceTest {
    @Test fun composerStaysDockedToKeyboardAcrossReopenAndRecreation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidKeyboardE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun enterTyping() {
                scenario.onActivity {
                    GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("typing"))
                }
                assertNotNull(freshSetupNode(device, By.clazz("android.widget.EditText")))
            }
            fun assertDocked(label: String) {
                var imeTop = 0
                var density = 1f
                var imeVisible = false
                val until = SystemClock.elapsedRealtime() + 5000
                do {
                    scenario.onActivity { activity ->
                        val view = activity.window.decorView
                        val insets = checkNotNull(ViewCompat.getRootWindowInsets(view))
                        density = activity.resources.displayMetrics.density
                        imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime()) && insets.getInsets(WindowInsetsCompat.Type.ime()).bottom > 0
                        imeTop = view.height - insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                    }
                    if (imeVisible) break
                    SystemClock.sleep(100)
                } while (SystemClock.elapsedRealtime() < until)
                assertTrue("Keyboard must be visible", imeVisible)
                device.waitForIdle()
                // Let both the system's IME animation and Compose's inset layout settle.
                SystemClock.sleep(500)
                val send = checkNotNull(freshSetupNode(device, By.desc("Send question"))).parent.visibleBounds
                val screenshots = File(context.filesDir, "keyboard-review").apply { mkdirs() }
                device.takeScreenshot(File(screenshots, "$label.png"))
                assertTrue("Composer must sit 16dp above the IME, not leave a keyboard-sized gap: bottom=${send.bottom}, IME top=$imeTop",
                    abs((imeTop - send.bottom) - 16 * density) <= 8 * density)
                val editor = checkNotNull(freshSetupNode(device, By.clazz("android.widget.EditText")))
                assertTrue("Text entry stays above the IME", editor.visibleBounds.bottom <= imeTop)
                assertNull(device.findObject(By.desc("Return to voice actions")))
                assertNull(device.findObject(By.desc("Attach files")))
            }
            enterTyping()
            assertDocked("opened")
            device.pressBack()
            assertNotNull("Hiding the keyboard retains the composer", freshSetupNode(device, By.clazz("android.widget.EditText")))
            device.pressBack()
            assertNotNull(freshSetupNode(device, By.desc("Type a question")))
            enterTyping()
            assertDocked("reopened")
            scenario.recreate()
            assertNotNull(freshSetupNode(device, By.clazz("android.widget.EditText")))
            assertDocked("recreated")
        }
    }
}
