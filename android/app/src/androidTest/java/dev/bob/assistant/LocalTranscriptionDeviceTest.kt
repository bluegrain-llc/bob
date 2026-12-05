package dev.bob.assistant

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
    @Test fun fullRussianQuestionAndSegmentsAreDecodedWithoutWakeGrammar() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val pcm = pcmBytes(resampleTestWav(instrumentation.context.assets.open("question-ru.wav").use { it.readBytes() }))
        Model(VoiceEngine.unpackModel(instrumentation.targetContext)).use { model ->
            val text = transcribePcm(model, pcm)
            assertTrue("Question missing from local result: $text", text.contains("деталь"))
            assertTrue("Local result must contain Russian", text.any { it in 'А'..'я' })
            val silence = runCatching { transcribePcm(model, ByteArray(32000)) }.exceptionOrNull()
            assertTrue(silence?.message.orEmpty().contains("Не расслышал вопрос"))
            val joined = transcribePcm(model, pcm + ByteArray(3 * 32000) + pcm)
            assertTrue("Finalized segments were lost: $joined", Regex("деталь").findAll(joined).count() >= 2)
            assertEquals("An earlier request leaked into the next decoder", text, transcribePcm(model, pcm))
        }
    }

    @Test fun localAndCloudChoicesPersistAndCancelDoesNotChangeMode() = runBlocking<Unit> {
        assumeTrue("Opt-in settings UI test", InstrumentationRegistry.getArguments().getString("bobSettingsE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = BobPreferences(context)
        val originalMode = prefs.transcriptionEngine; val originalWanted = prefs.wanted; val originalSource = prefs.source
        var activity: android.app.Activity? = null
        val device = UiDevice.getInstance(instrumentation)
        fun tap(label: String) = checkNotNull(device.wait(Until.findObject(By.text(label)), 5000)) { "Missing control: $label" }.click()
        try {
            BobRuntime.state.value = BobState(needsResume = true)
            prefs.wanted = false; prefs.source = "camera:0"
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            tap("Настройки"); tap("Через OpenAI (платно)"); tap("Сохранить")
            assertEquals(TranscriptionEngine.OPENAI, BobPreferences(context).transcriptionEngine)
            instrumentation.runOnMainSync { activity.recreate() }
            checkNotNull(device.wait(Until.findObject(By.text("Распознавание: через OpenAI")), 5000))
            tap("Настройки"); tap("На телефоне (Vosk)"); tap("Отмена")
            assertEquals("Cancel saved the draft mode", TranscriptionEngine.OPENAI, BobPreferences(context).transcriptionEngine)
            tap("Настройки"); tap("На телефоне (Vosk)"); tap("Сохранить")
            assertEquals(TranscriptionEngine.VOSK, BobPreferences(context).transcriptionEngine)
            checkNotNull(device.wait(Until.findObject(By.text("Распознавание: на телефоне (Vosk)")), 5000))
            if (AndroidSpeechTranscriber.availability(context).ready) {
                tap("Настройки")
                checkNotNull(device.wait(Until.findObject(By.text("Android (на устройстве)").enabled(true)), 5000)).click()
                tap("Сохранить")
                assertEquals(TranscriptionEngine.ANDROID, BobPreferences(context).transcriptionEngine)
                instrumentation.runOnMainSync { activity.recreate() }
                checkNotNull(device.wait(Until.findObject(By.text("Распознавание: Android (на устройстве)")), 5000))
            }
        } finally {
            context.stopService(Intent(context, BobService::class.java))
            prefs.transcriptionEngine = originalMode; prefs.wanted = originalWanted; prefs.source = originalSource
            instrumentation.runOnMainSync { activity?.let { if (!it.isDestroyed) it.finish() } }
        }
    }
}
