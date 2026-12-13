package com.bluegrain.garageaid

import com.bluegrain.garageaid.ui.phone.GarageAidTheme
import com.bluegrain.garageaid.ui.phone.VoiceChatStatus
import com.bluegrain.garageaid.ui.phone.VoiceToolbarButton
import com.bluegrain.garageaid.ui.phone.WorkspaceTopBar
import com.bluegrain.garageaid.ui.tablet.GarageAidTheme as TabletTheme
import com.bluegrain.garageaid.ui.tablet.VoiceChatStatus as TabletVoiceChatStatus
import com.bluegrain.garageaid.ui.tablet.VoiceToolbarButton as TabletVoiceToolbarButton
import com.bluegrain.garageaid.ui.tablet.WorkspaceTopBar as TabletTopBar

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        val tablet = instrumentation.targetContext.resources.configuration.smallestScreenWidthDp >= 600
        val family = if (tablet) "tablet" else "phone"
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "voice-toolbar-review").apply { mkdirs() }
        var state by mutableStateOf(GarageAidState())
        var enabled by mutableStateOf(true)
        var clicks = 0
        compose.setContent {
            if (tablet) {
                TabletTheme(appearance) { Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        TabletTopBar(title = "Diagnostics", pinned = false) {
                            TabletVoiceToolbarButton(state, { clicks++ }, enabled)
                        }
                        TabletVoiceChatStatus(state, 7, capturePaused = !enabled)
                    }
                } }
            } else {
                GarageAidTheme(appearance) { Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        WorkspaceTopBar(title = "Diagnostics", pinned = false) {
                            VoiceToolbarButton(state, { clicks++ }, enabled)
                        }
                        VoiceChatStatus(state, 7, capturePaused = !enabled)
                    }
                } }
            }
        }
        fun button(label: String, status: String, checked: Boolean) = compose.onNodeWithContentDescription(label)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, status))
            .also { if(checked) it.assertIsOn() else it.assertIsOff() }
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        fun capture(name: String) {
            compose.waitForIdle()
            instrumentation.waitForIdleSync()
            assertTrue(device.takeScreenshot(File(directory, "$family-$appearance-$name.png")))
        }
        button("Talk", "Tap mic to talk", false)
        compose.onNodeWithText("Tap mic to talk").assertIsDisplayed()
        compose.onNodeWithContentDescription("Talk").performClick()
        compose.runOnIdle { assertEquals(1, clicks) }
        compose.runOnIdle { state = state.copy(running = true, voiceInput = VoiceInputPhase.STARTING) }
        button("Talk", "Starting microphone…", false).assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(voiceInput = VoiceInputPhase.LISTENING) }
        button("Talk", "Say “${state.helperName}, wake up”", false)
        compose.onNodeWithText("Say “${state.helperName}, wake up”").assertIsDisplayed()
        capture("wake")
        compose.runOnIdle { state = state.copy(mode = ListeningMode.AWAKE) }
        button("Stop", "Listening", true)
        compose.onNodeWithText("Listening").assertIsDisplayed()
        capture("listening")
        compose.runOnIdle { state = state.copy(voiceInput = VoiceInputPhase.HEARING_AUDIO) }
        button("Stop", "Capturing audio", true)
        compose.onNodeWithText("Capturing audio").assertIsDisplayed()
        capture("hearing")
        compose.runOnIdle { state = state.copy(voiceInput = VoiceInputPhase.TRANSCRIBING) }
        button("Stop", "Transcribing…", true)
        compose.onNodeWithText("Transcribing…").assertIsDisplayed()
        capture("transcribing")
        val short = "Checking your service history"
        val detail = "Checking the service history for this car"
        val report = AgentStatus("turn", 7, short, detail)
        compose.runOnIdle { state = state.copy(activity = InteractionActivity.THINKING, agentStatus = report.copy(viewRevision = 6)) }
        button("Stop", "Thinking", true)
        compose.onNodeWithText("Thinking").assertIsDisplayed()
        compose.runOnIdle { state = state.copy(agentStatus = report) }
        compose.onNodeWithText(if (tablet) detail else short).assertIsDisplayed()
        capture("thinking")
        val longReport = report.copy(short = "W".repeat(32), detail = "W".repeat(72))
        compose.runOnIdle { state = state.copy(agentStatus = longReport) }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(if (tablet) longReport.detail!! else longReport.short)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        compose.runOnIdle { state = state.copy(activity = InteractionActivity.SPEAKING) }
        button("Stop", "Replying", true)
        compose.onNodeWithText("Replying").assertIsDisplayed()
        compose.onNodeWithText(if (tablet) longReport.detail!! else longReport.short).assertDoesNotExist()
        capture("replying")
        compose.onNodeWithContentDescription("Stop").performClick()
        compose.runOnIdle { assertEquals(2, clicks) }
        compose.runOnIdle { state = state.copy(activity = InteractionActivity.IDLE, voiceInput = VoiceInputPhase.LISTENING, voiceInputUnclear = true) }
        button("Stop", "Say it again or type", true)
        compose.onNodeWithText("Say it again or type").assertIsDisplayed()
        capture("retry")
        compose.runOnIdle { state = state.copy(textOnly = true, voiceInput = VoiceInputPhase.OFF) }
        button("Talk", "Tap mic to talk", false)
        compose.runOnIdle { state = state.copy(running = false, textOnly = false, voiceInput = VoiceInputPhase.UNAVAILABLE) }
        button("Talk", "Mic unavailable. Tap to retry", false).assertIsEnabled()
        compose.onNodeWithText("Mic unavailable. Tap to retry").assertIsDisplayed()
        compose.runOnIdle {
            state = state.copy(running = true, voiceInput = VoiceInputPhase.LISTENING, voiceInputUnclear = false)
            enabled = false
        }
        button("Stop", "Voice paused for capture", false).assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals("Disabled control must not dispatch", 2, clicks) }
    }
}
