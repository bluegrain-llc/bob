package com.bluegrain.garageaid

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.vosk.Model

class LocalTranscriptionDeviceTest {
    @Test fun fullEnglishQuestionAndSegmentsAreDecodedWithoutWakeGrammar() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val pcm = pcmBytes(resampleTestWav(instrumentation.context.assets.open("question-en.wav").use { it.readBytes() }))
        Model(VoiceEngine.unpackModel(instrumentation.targetContext)).use { model ->
            val text = transcribePcm(model, pcm)
            assertTrue("Question missing from local result: $text", text.contains("part"))
            assertTrue("Local result must contain English", text.any { it in 'A'..'Z' || it in 'a'..'z' })
            val silence = runCatching { transcribePcm(model, ByteArray(32000)) }.exceptionOrNull()
            assertTrue(silence?.message.orEmpty().contains("Could not hear your question"))
            val joined = transcribePcm(model, pcm + ByteArray(3 * 32000) + pcm)
            assertTrue("Finalized segments were lost: $joined", Regex("part").findAll(joined).count() >= 2)
            assertEquals("An earlier request leaked into the next decoder", text, transcribePcm(model, pcm))
        }
    }

    @Test fun localAndCloudChoicesPersistAndCancelDoesNotChangeMode() = runBlocking<Unit> {
        assumeTrue("Opt-in settings UI test", InstrumentationRegistry.getArguments().getString("garageaidSettingsE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val originalMode = prefs.transcriptionEngine; val originalWanted = prefs.wanted; val originalSource = prefs.source
        var activity: android.app.Activity? = null
        val device = UiDevice.getInstance(instrumentation)
        fun tap(label: String) = checkNotNull(device.wait(Until.findObject(By.text(label)), 5000)) { "Missing control: $label" }.click()
        try {
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            prefs.wanted = false; prefs.source = "camera:0"
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            tap("Settings"); tap("OpenAI (paid)"); tap("Save")
            assertEquals(TranscriptionEngine.OPENAI, GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.transcriptionEngine)
            instrumentation.runOnMainSync { activity.recreate() }
            checkNotNull(device.wait(Until.findObject(By.text("Recognition: via OpenAI")), 5000))
            tap("Settings"); tap("On phone (Vosk)"); tap("Cancel")
            assertEquals("Cancel saved the draft mode", TranscriptionEngine.OPENAI, GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.transcriptionEngine)
            tap("Settings"); tap("On phone (Vosk)"); tap("Save")
            assertEquals(TranscriptionEngine.VOSK, GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.transcriptionEngine)
            checkNotNull(device.wait(Until.findObject(By.text("Recognition: on phone (Vosk)")), 5000))
            if (AndroidSpeechTranscriber.availability(context).ready) {
                tap("Settings")
                checkNotNull(device.wait(Until.findObject(By.text("Android (on device)").enabled(true)), 5000)).click()
                tap("Save")
                assertEquals(TranscriptionEngine.ANDROID, GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.transcriptionEngine)
                instrumentation.runOnMainSync { activity.recreate() }
                checkNotNull(device.wait(Until.findObject(By.text("Recognition: Android (on device)")), 5000))
            }
        } finally {
            context.stopService(Intent(context, GarageAidService::class.java))
            prefs.transcriptionEngine = originalMode; prefs.wanted = originalWanted; prefs.source = originalSource
            instrumentation.runOnMainSync { activity?.let { if (!it.isDestroyed) it.finish() } }
        }
    }
}
