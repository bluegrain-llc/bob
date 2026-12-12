package com.bluegrain.garageaid
import com.bluegrain.garageaid.ui.phone.GarageAidTheme

import com.bluegrain.garageaid.ui.phone.ActionRail
import com.bluegrain.garageaid.ui.phone.Conversation
import com.bluegrain.garageaid.ui.phone.PageBar

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Synthetic retained history only: no microphone, server calls or changes to saved conversations. */
class ConversationHistoryDeviceTest {
    private fun message(id: String, text: String = "", status: String = "draft", role: String = "user", attachments: String = "[]") =
        LibraryDatabase.Message().apply {
            this.id = id; session = "history-fixture"; this.text = text; this.status = status
            this.role = role; this.attachments = attachments; created = 1_791_000_000_000L
        }

    private fun fixture(initial: GarageAidState, test: (UiDevice, (GarageAidState) -> Unit) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidConversationHistory") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val prefs = GarageAidPreferences(instrumentation.targetContext)
        assumeTrue("Run on an idle test device", !GarageAidRuntime.state.value.running)
        val before = GarageAidRuntime.state.value
        val wanted = prefs.wanted
        prefs.wanted = false
        GarageAidRuntime.state.value = GarageAidState(needsResume = true)
        val current = mutableStateOf(initial)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    GarageAidTheme { Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.systemBarsPadding()) {
                            PageBar("Conversation")
                            Box(Modifier.weight(1f)) { Conversation(current.value) { Text("Connection recovery") } }
                            ActionRail(current.value, {})
                        }
                    } }
                } }
                val device = UiDevice.getInstance(instrumentation)
                test(device, { next -> scenario.onActivity { current.value = next } })
            }
        } finally { prefs.wanted = wanted; GarageAidRuntime.state.value = before }
    }

    private fun assertNoRequestChrome(device: UiDevice) {
        assertFalse(device.hasObject(By.textContains("Draft saved")))
        assertFalse(device.hasObject(By.text("Check request status")))
        assertFalse(device.hasObject(By.text("Retry question")))
        assertFalse(device.hasObject(By.textStartsWith("Review voice requests")))
        assertFalse(device.hasObject(By.text("Saved questions")))
        assertFalse(device.hasObject(By.textStartsWith("Voice question")))
    }

    private fun shot(device: UiDevice, name: String) {
        device.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.getExternalFilesDir(null), "conversation-history").apply { mkdirs() }
        val variant = InstrumentationRegistry.getArguments().getString("garageaidConversationHistoryVariant") ?: "phone"
        assertTrue(device.takeScreenshot(File(folder, "$variant-$name.png")))
    }

    @Test fun blankHistoryAndItsRecoveryChromeStayHiddenWithoutReplayingRequests() {
        val history = (0 until 40).map { message("empty-$it", if (it % 2 == 0) "" else " \n ", listOf("draft", "interrupted", "retryable", "sending", "sent")[it % 5]) } +
            message("empty-answer", status = "sent", role = "assistant")
        val state = GarageAidState(selectedDialog = "history-fixture", history = history,
            recoveryHistory = listOf(RecoveryRequest(RecoveryTask.NETWORK, session = "history-fixture", message = "empty-1")))
        fixture(state) { device, update ->
            assertNotNull(device.wait(Until.findObject(By.text("GarageAid nearby")), 5000))
            assertNoRequestChrome(device)
            assertFalse(device.hasObject(By.text("Connection recovery")))
            assertFalse(GarageAidRuntime.state.value.running)
            shot(device, "empty-history")
            val answered = listOf(message("question", "Which fuse should I check?", "sent"), message("answer", "Check the fuse label first.", "sent", "assistant"))
            update(state.copy(history = history + answered, answer = "Check the fuse label first."))
            assertNotNull(device.wait(Until.findObject(By.text("Check the fuse label first.")), 5000))
            assertFalse(device.hasObject(By.text("GarageAid nearby")))
            assertEquals(1, device.findObjects(By.text("Check the fuse label first.")).size)
            assertNoRequestChrome(device)
            assertFalse(GarageAidRuntime.state.value.running)
            assertTrue(history.all { it.text.isBlank() })
            shot(device, "conversation")
        }
    }

    @Test fun unfinishedRequestsWithTextAreJustMessages() {
        val state = GarageAidState(selectedDialog = "history-fixture", history = listOf(
            message("draft", "Explain this connector", "draft"),
            message("interrupted", "Which pin is ground?", "interrupted"),
            message("retryable", "Show the fuse label", "retryable")))
        fixture(state) { device, update ->
            assertNotNull(device.wait(Until.findObject(By.text("Show the fuse label")), 5000))
            state.history.forEach { assertTrue(device.hasObject(By.text(it.text))) }
            assertNoRequestChrome(device)
            assertFalse(GarageAidRuntime.state.value.running)
            shot(device, "unfinished-text")
            update(state.copy(selectedDialog = "another-dialog", history = listOf(message("other", "Another question"))))
            assertNotNull(device.wait(Until.findObject(By.text("Another question")), 5000))
            assertFalse(device.hasObject(By.text("Explain this connector")))
            assertNoRequestChrome(device)
            assertFalse(GarageAidRuntime.state.value.running)
        }
    }

    @Test fun attachmentsRemainVisibleAndAudioAppearsOnlyAfterItHasText() {
        fixture(GarageAidState(selectedDialog = "history-fixture", history = listOf(message("attachment", attachments = "[\"photo-id\"]")))) { device, update ->
            assertNotNull(device.wait(Until.findObject(By.text("Dialog attachments")), 5000))
            assertNoRequestChrome(device)
            shot(device, "attachment")
            update(GarageAidState(selectedDialog = "history-fixture", activity = InteractionActivity.THINKING,
                history = listOf(message("live-audio", status = "sending"))))
            assertNotNull(device.wait(Until.findObject(By.text("GarageAid nearby")), 5000))
            assertNoRequestChrome(device)
            update(GarageAidState(selectedDialog = "history-fixture", history = listOf(
                message("live-audio", "Read the part number", "sent"), message("answer", "The label says ABC123.", "sent", "assistant"))))
            assertNotNull(device.wait(Until.findObject(By.text("The label says ABC123.")), 5000))
            assertTrue(device.hasObject(By.text("Read the part number")))
            assertNoRequestChrome(device)
            assertFalse(GarageAidRuntime.state.value.running)
        }
    }
}
