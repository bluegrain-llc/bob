package com.bluegrain.garageaid

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class ConversationDraftDeviceTest {
    private fun preferences(): GarageAidPreferences {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "conversation-draft-${UUID.randomUUID()}"
        return GarageAidPreferences(object : ContextWrapper(context) {
            override fun getSharedPreferences(ignored: String, mode: Int) = super.getSharedPreferences(name, mode)
        })
    }
    @Test fun attachmentDialogKeepsUnsentQuestionAndAcceptanceKeepsNewerEdits() {
        val prefs = preferences()
        prefs.draft(null, "Explain -0.5 V")
        prefs.moveNewDraft("attachment-dialog")
        assertEquals("", prefs.draft(null))
        assertEquals("Explain -0.5 V", prefs.draft("attachment-dialog"))
        prefs.draft("attachment-dialog", "Explain -0.7 V")
        prefs.consumeDraft("attachment-dialog", "Explain -0.5 V")
        assertEquals("Explain -0.7 V", prefs.draft("attachment-dialog"))
        prefs.consumeDraft("attachment-dialog", "Explain -0.7 V")
        assertEquals("", prefs.draft("attachment-dialog"))
        prefs.draft(null, "another question")
        prefs.draft("existing", "existing draft")
        prefs.moveNewDraft("existing")
        assertEquals("another question", prefs.draft(null))
        assertEquals("existing draft", prefs.draft("existing"))
    }
    @Test fun composerDispatchKeepsDraftUntilDurableAcceptance() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidConversationRecovery") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(!GarageAidRuntime.state.value.running)
        val oldState = GarageAidRuntime.state.value
        val prefs = preferences()
        val question = "Explain -0.5 V"
        val submitted = java.util.concurrent.atomic.AtomicReference<String?>()
        prefs.draft("dialog", question)
        GarageAidRuntime.state.value = GarageAidState(needsResume = true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    MaterialTheme { Composer(GarageAidState(selectedDialog = "dialog"), prefs, {}, { submitted.set(it) }) }
                } }
                val device = UiDevice.getInstance(instrumentation)
                val send = device.wait(Until.findObject(By.desc("Send question")), 5000)
                assertNotNull(send); assertTrue(send.isEnabled); send.click()
                instrumentation.waitForIdleSync()
                assertEquals(question, submitted.get())
                // The service has only been dispatched: no durable acceptance occurred.
                assertEquals(question, prefs.draft("dialog"))
                scenario.recreate()
                assertEquals(question, prefs.draft("dialog"))
            }
        } finally { GarageAidRuntime.state.value = oldState }
    }
}
