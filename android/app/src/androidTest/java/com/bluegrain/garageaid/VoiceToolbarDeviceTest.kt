package com.bluegrain.garageaid
import com.bluegrain.garageaid.ui.phone.GarageAidTheme

import com.bluegrain.garageaid.ui.phone.VoiceToolbarButton
import com.bluegrain.garageaid.ui.phone.WorkspaceTopBar

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Runtime-state fixtures only: never starts the microphone or contacts a provider. */
class VoiceToolbarDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun voiceControlShowsActiveOffWakeAndUnavailableStates() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val appearance = InstrumentationRegistry.getArguments().getString("voiceAppearance") ?: "light"
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "voice-toolbar-review").apply { mkdirs() }
        var state by mutableStateOf(GarageAidState())
        var enabled by mutableStateOf(true)
        var clicks = 0
        compose.setContent {
            GarageAidTheme(appearance) { Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    WorkspaceTopBar(title = "Diagnostics", pinned = false) {
                        VoiceToolbarButton(state, { clicks++ }, enabled)
                    }
                }
            } }
        }
        fun button(label: String, status: String, checked: Boolean) = compose.onNodeWithContentDescription(label)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, status))
            .also { if(checked) it.assertIsOn() else it.assertIsOff() }
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        fun capture(name: String) {
            compose.waitForIdle()
            instrumentation.waitForIdleSync()
            device.takeScreenshot(File(directory, "$appearance-$name.png"))
        }
        button("Talk", "Voice input off", false)
        capture("off")
        compose.onNodeWithContentDescription("Talk").performClick()
        compose.runOnIdle { assertEquals(1, clicks) }
        compose.runOnIdle { state = GarageAidState(running = true, mode = ListeningMode.AWAKE) }
        button("Stop", "Voice control active", true)
        capture("active")
        compose.onNodeWithContentDescription("Stop").performClick()
        compose.runOnIdle { assertEquals(2, clicks) }
        compose.runOnIdle { state = state.copy(mode = ListeningMode.ASLEEP) }
        button("Talk", "Listening for wake phrase", false)
        capture("wake-phrase")
        compose.runOnIdle { state = state.copy(mode = ListeningMode.AWAKE, textOnly = true) }
        button("Talk", "Voice input off", false)
        compose.runOnIdle { state = state.copy(textOnly = false, voiceMissing = true) }
        button("Stop", "Voice input unavailable", false)
        compose.runOnIdle { state = state.copy(voiceMissing = false); enabled = false }
        button("Stop", "Voice control paused for capture", false).assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals("Disabled control must not dispatch", 2, clicks) }
    }
}
