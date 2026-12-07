package com.bluegrain.garageaid

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Exercises installed English TTS and the actual bundled native model on hardware. */
class DeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun englishTtsAndWakeOnlyGrammar() = runBlocking {
        val ready = CompletableDeferred<Int>()
        lateinit var engine: TextToSpeech
        withContext(Dispatchers.Main) { engine = TextToSpeech(context) { ready.complete(it) } }
        try {
            assertEquals(TextToSpeech.SUCCESS, withTimeout(15_000) { ready.await() })
            assertTrue("Install English voice data on device", engine.setLanguage(Locale.forLanguageTag("en-US")) >= TextToSpeech.LANG_AVAILABLE)
            val modelPath = VoiceEngine.unpackModel(context)
            Model(modelPath).use { model ->
                listOf("Garage Aid, wake up, what part is this?" to true, "Garage Aid, wake up" to true, "Garage Aid, look, what part is this?" to false, "Garage Aid, look, what part is this?" to false, "Look, what part is this?" to false, "Look here, what part is this?" to false, "Look at this part" to false, "Garage Aid do not look here" to false).forEachIndexed { index, (sentence, expected) ->
                    val file = File(context.cacheDir, "speech-$index.wav")
                    val done = CompletableDeferred<Unit>()
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) { done.complete(Unit) }
                        @Deprecated("Android callback") override fun onError(id: String?) { done.completeExceptionally(IllegalStateException("TTS failed")) }
                    })
                    assertEquals(TextToSpeech.SUCCESS, engine.synthesizeToFile(sentence, null, file, "fixture-$index"))
                    withTimeout(30_000) { done.await() }
                    val audio = resampleTestWav(file.readBytes())
                    if (index == 0 && InstrumentationRegistry.getArguments().getString("saveFixtures") == "true") File(context.cacheDir, "sample-en-16k.wav").writeBytes(wav(pcmBytes(audio)))
                    var triggered = false
                    val heard = mutableListOf<String>()
                    Recognizer(model, 16000f, WakePhrases.GRAMMAR).use { recognizer ->
                        for (chunk in audio.toList().chunked(1600)) {
                            val array = chunk.toShortArray()
                            val ended = recognizer.acceptWaveForm(array, array.size)
                            val text = JSONObject(if (ended) recognizer.result else recognizer.partialResult).optString(if (ended) "text" else "partial")
                            if (text.isNotBlank()) heard += text
                            if (WakePhrases.matches(text)) triggered = true
                        }
                        val final = JSONObject(recognizer.finalResult).optString("text")
                        heard += final
                        triggered = triggered || WakePhrases.matches(final)
                    }
                    val full = transcribePcm(model, pcmBytes(audio))
                    val confirmed = recognizeGrammar(model, pcmBytes(audio), WakePhrases.GRAMMAR)
                    triggered = WakePhrases.confirm(full, confirmed)
                    Log.i("GarageAidDeviceTest", "Full=$full, confirmed=$confirmed")
                    Log.i("GarageAidDeviceTest", "$sentence => ${heard.distinct()} / triggered=$triggered")
                    assertEquals("$sentence recognized as ${heard.distinct()}", expected, triggered)
                    file.delete()
                }
            }
        } finally { engine.shutdown() }
    }
    @Test fun sourceAndSettingsSurviveNewPreferencesInstance() {
        val preferences = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val previous = preferences.source
        try { preferences.source = "camera:0"; assertEquals("camera:0", GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.source) }
        finally { preferences.source = previous }
    }
}
