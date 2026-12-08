package com.bluegrain.garageaid

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Shared photo/video selection supersedes the former independent-source contract. */
class CaptureSourceSettingsDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun isolated(block: (Context, SharedPreferences) -> Unit) {
        val name = "capture-source-test-${UUID.randomUUID()}"
        val storage = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val wrapped = object : ContextWrapper(context) {
            override fun getSharedPreferences(ignored: String, mode: Int): SharedPreferences = storage
        }
        try { block(wrapped, storage) } finally { context.deleteSharedPreferences(name) }
    }
    @Test fun oldIndependentVideoPreferenceCannotSilentlySelectAnotherCamera() = isolated { wrapped, storage ->
        storage.edit().putString("source", "camera:0").putString("video_source", "camera:1").commit()
        val prefs = GarageAidPreferences(wrapped)
        assertEquals("camera:0", prefs.photoSource); assertEquals("camera:0", prefs.videoSource)
        prefs.setConfiguredCamera("screen")
        assertEquals("screen", GarageAidPreferences(wrapped).photoSource)
        assertEquals("", GarageAidPreferences(wrapped).videoSource)
        prefs.setConfiguredCamera("camera:1")
        assertEquals("camera:1", GarageAidPreferences(wrapped).photoSource)
        assertEquals("camera:1", GarageAidPreferences(wrapped).videoSource)
    }
    @Test fun explicitSelectionSurvivesRestartUntilFirstUseThenUsesLastSuccessfulUse() = isolated { wrapped, storage ->
        val prefs = GarageAidPreferences(wrapped)
        prefs.setConfiguredCamera("camera:0"); prefs.cameraUsed("usb:1:2", System.currentTimeMillis() - 900_000)
        prefs.selectCamera("camera:1")
        val restarted = GarageAidPreferences(wrapped)
        assertEquals("camera:1", restarted.photoSource); assertEquals("camera:1", restarted.videoSource)
        assertTrue(storage.getBoolean("camera_pending", false))
        val used = System.currentTimeMillis()
        restarted.cameraUsed("camera:1", used)
        assertEquals(used, storage.getLong("camera_last_use", 0)); assertFalse(storage.getBoolean("camera_pending", true))
        assertEquals("camera:1", GarageAidPreferences(wrapped).source)
        restarted.cameraUsed("camera:1", System.currentTimeMillis() - 120_001)
        assertEquals("camera:0", GarageAidPreferences(wrapped).source)
        assertEquals("camera:0", restarted.configuredCamera)
    }
    @Test fun setupSuggestionsAndConversationSurviveInterruptionWithoutApplyingOrReplaying() = isolated { wrapped, _ ->
        val prefs = GarageAidPreferences(wrapped)
        assertFalse(prefs.setupComplete)
        prefs.setupCameraDraft = "camera:1"; prefs.setupQuestionDraft = "Why this view?"
        prefs.helperName = "Sam"; prefs.setupStep = 2
        var reopened = GarageAidPreferences(wrapped)
        assertFalse(reopened.setupComplete); assertEquals(2, reopened.setupStep)
        assertEquals("", reopened.configuredCamera); assertEquals("camera:1", reopened.setupCameraDraft)
        assertEquals("Why this view?", reopened.setupQuestionDraft)
        reopened.beginSetupQuestion("first", reopened.setupQuestionDraft, 2)
        reopened.answerSetupQuestion("first", "Use one camera for photos and video.")
        reopened.beginSetupQuestion("second", "Does it upload automatically?", 2)
        reopened = GarageAidPreferences(wrapped)
        val history = JSONArray(reopened.setupConversation)
        assertEquals(2, history.length()); assertEquals("", reopened.setupQuestionDraft)
        assertEquals("Why this view?", history.getJSONObject(0).getString("question"))
        assertEquals("Use one camera for photos and video.", history.getJSONObject(0).getString("answer"))
        assertTrue(history.getJSONObject(1).getString("answer").contains("not be sent again automatically"))
        assertEquals("", reopened.configuredCamera)
        reopened.finishSetup()
        assertEquals(2, JSONArray(GarageAidPreferences(wrapped).setupConversation).length())
    }
    @Test fun legacyCompletedInstallAndParkedHeadsetMigrateWithoutNewTransportClaims() = isolated { wrapped, storage ->
        storage.edit().putString("helper_name", "Sam").putString("source", "headset:AA:BB:CC:DD:EE:FF").commit()
        val prefs = GarageAidPreferences(wrapped)
        assertTrue(prefs.setupComplete)
        assertFalse(BuildConfig.HEADSET_ENABLED)
        assertEquals("camera:0", prefs.photoSource); assertEquals("camera:0", prefs.videoSource)
        assertEquals("headset:AA:BB:CC:DD:EE:FF", storage.getString("parked_headset_source", null))
        assertThrows(IllegalArgumentException::class.java) { prefs.setConfiguredCamera("headset:AA:BB:CC:DD:EE:FF") }
    }
}
