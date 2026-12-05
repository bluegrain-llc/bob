package dev.bob.assistant

import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class MicrophoneDeviceTest {
    @Test fun microphoneRecognizesAcousticRussianWakePhrase() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bobAcousticMic") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = BobPreferences(context)
        val wanted = prefs.wanted
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val ready = CompletableDeferred<Int>()
        var tts: TextToSpeech? = null
        var voice: VoiceEngine? = null
        val hypotheses = Collections.synchronizedList(mutableListOf<String>())
        val triggerCount = AtomicInteger()
        val clips = Channel<VoiceClip>(Channel.UNLIMITED)
        val errors = Collections.synchronizedList(mutableListOf<String>())
        val reply = RussianSpeaker(context)
        var peak = 0f
        try {
            prefs.wanted = false
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            voice = VoiceEngine(context, scope, { triggerCount.incrementAndGet() }, { clips.trySend(it) }, { errors += it }, { peak = maxOf(peak, it) }, { if (it.isNotBlank()) hypotheses += it })
            voice.start()
            withContext(Dispatchers.Main) { tts = TextToSpeech(context) { ready.complete(it) } }
            assertEquals(TextToSpeech.SUCCESS, withTimeout(15000) { ready.await() })
            tts!!.setLanguage(Locale.forLanguageTag("ru-RU"))
            val requestedVoice = InstrumentationRegistry.getArguments().getString("bobFixtureVoice")
            tts!!.voice = if (requestedVoice == null) checkNotNull(preferredRussianVoice(tts!!.voices)) else tts!!.voices.first { it.name == requestedVoice }
            tts!!.setSpeechRate(1f)
            Log.i("BobMicTest", "Acoustic fixture voice: ${tts!!.voice.name}")
            val cases = listOf(
                "Боб, смотри, что это за деталь?" to true,
                "Смотри, что это за деталь?" to false,
                "Вот смотри, что это за деталь?" to false,
                "Посмотри на эту деталь" to false,
                "Боб не смотри сюда" to false,
                "Боб, посмотри, что это за деталь?" to true,
            )
            for ((index, case) in cases.withIndex()) {
                val (sentence, expected) = case
                voice.resume()
                delay(300)
                hypotheses.clear(); peak = 0f
                val before = triggerCount.get()
                val synthesized = CompletableDeferred<Unit>()
                val sample = File(context.cacheDir, "mic-fixture.wav")
                tts!!.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { synthesized.complete(Unit) }
                    @Deprecated("Android callback") override fun onError(id: String?) { synthesized.completeExceptionally(IllegalStateException("TTS sample failed")) }
                })
                tts!!.synthesizeToFile(sentence, null, sample, "mic-$index")
                withTimeout(30000) { synthesized.await() }
                // Let the speaker route settle before the first consonant; keep real microphone input.
                sample.writeBytes(wav(pcmBytes(ShortArray(16000) + resampleTestWav(sample.readBytes()) + ShortArray(24000))))
                val player = MediaPlayer()
                try {
                    player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    player.setDataSource(sample.absolutePath); player.prepare()
                    val device = context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).first { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    check(player.setPreferredDevice(device))
                    player.start()
                    delay(player.duration.toLong() + 1500)
                } finally { player.release(); sample.delete() }
                val observed = triggerCount.get() - before
                Log.i("BobMicTest", "$sentence => triggers=$observed peak=$peak hypotheses=${hypotheses.distinct()} errors=$errors")
                assertEquals("$sentence; ${hypotheses.distinct()}", if (expected) 1 else 0, observed)
                assertTrue(errors.toString(), errors.isEmpty())
                if (expected) {
                    val clip = withTimeout(3000) { clips.receive() }
                    assertTrue("Clip must include the immediately following question", clip.wav.size > 44 + 16000)
                }
                if (index == 0) {
                    // VoiceEngine is paused after a clip, exactly as it is for Bob's processing/reply.
                    val prior = triggerCount.get()
                    withContext(Dispatchers.Main) { reply.initialize(); reply.speak("Боб, смотри. Боб, посмотри.") }
                    delay(700)
                    assertEquals("Bob's own voice activated the paused detector", prior, triggerCount.get())
                }
            }
        } finally {
            voice?.close(); scope.cancel(); tts?.shutdown(); reply.close(); clips.close(); prefs.wanted = wanted
        }
    }
}
