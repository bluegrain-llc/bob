package com.bluegrain.garageaid

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Test
import org.vosk.Model
import org.vosk.Recognizer

class NativeModelDeviceTest {
    @Test fun bundledNativeModelLoadsAndSilenceDoesNotWake() = runBlocking {
        val path = VoiceEngine.unpackModel(InstrumentationRegistry.getInstrumentation().targetContext)
        Model(path).use { model ->
            Recognizer(model, 16000f, WakePhrases.GRAMMAR).use { recognizer ->
                repeat(40) {
                    val audio = ShortArray(1600)
                    val ended = recognizer.acceptWaveForm(audio, audio.size)
                    val text = JSONObject(if (ended) recognizer.result else recognizer.partialResult).optString(if (ended) "text" else "partial")
                    assertFalse(WakePhrases.matches(text))
                }
            }
        }
    }
}
