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
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.vosk.Model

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
        val wakeCount = AtomicInteger()
        val clips = Channel<VoiceClip>(Channel.UNLIMITED)
        val errors = Collections.synchronizedList(mutableListOf<String>())
        val reply = RussianSpeaker(context)
        var peak = 0f
        val captureFixture = AtomicBoolean(false)
        val fixturePcm = ByteArrayOutputStream()
        val lastClip = AtomicReference<VoiceClip?>()
        try {
            context.stopService(Intent(context, BobService::class.java))
            withTimeout(5000) { while (BobRuntime.state.value.running) delay(50) }
            BobRuntime.state.value = BobState(needsResume = true)
            prefs.wanted = false
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            instrumentation.runOnMainSync { activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            voice = VoiceEngine(context, scope, {}, { lastClip.set(it); if (it.command?.command == LocalCommand.WAKE) { wakeCount.incrementAndGet(); clips.trySend(it) } }, { errors += it }, { peak = maxOf(peak, it) }, { if (it.isNotBlank()) hypotheses += it }, onPcm = { pcm, length, _ ->
                if (captureFixture.get()) synchronized(fixturePcm) { if (fixturePcm.size() < 640_000) fixturePcm.write(pcmBytes(pcm, length)) }
            })
            voice.start()
            withTimeout(5000) { while (context.getSystemService(AudioManager::class.java).activeRecordingConfigurations.isEmpty()) delay(50) }
            assertEquals("Standalone probe must own the only microphone", 1, context.getSystemService(AudioManager::class.java).activeRecordingConfigurations.size)
            if (InstrumentationRegistry.getArguments().getString("bobHumanWake") == "true") {
                Log.i("BobMicTest", "Human wake probe ready; no audio saved or sent")
                withTimeout(240_000) { while (wakeCount.get() == 0) delay(100) }
                assertEquals(LocalCommand.WAKE, clips.receive().command?.command)
                Log.i("BobMicTest", "Human wake confirmed")
                return@runBlocking
            }
            withContext(Dispatchers.Main) { tts = TextToSpeech(context) { ready.complete(it) } }
            assertEquals(TextToSpeech.SUCCESS, withTimeout(15000) { ready.await() })
            tts!!.setLanguage(Locale.forLanguageTag("ru-RU"))
            val requestedVoice = InstrumentationRegistry.getArguments().getString("bobFixtureVoice")
            tts!!.voice = if (requestedVoice == null) checkNotNull(preferredRussianVoice(tts!!.voices)) else tts!!.voices.first { it.name == requestedVoice }
            tts!!.setSpeechRate(1f)
            Log.i("BobMicTest", "Acoustic fixture voice: ${tts!!.voice.name}")
            val cases = listOf(
                "Боб, проснись, что это за деталь?" to true,
                "Боб, проснись" to true,
                "Боб не проснись" to false,
                "Проснись" to false,
                "Боб, смотри, что это за деталь?" to false,
                "Смотри, что это за деталь?" to false,
                "Вот смотри, что это за деталь?" to false,
                "Посмотри на эту деталь" to false,
                "Боб не смотри сюда" to false,
                "Боб, посмотри, что это за деталь?" to false,
            )
            for ((index, case) in cases.withIndex()) {
                val (sentence, expected) = case
                voice.resume()
                delay(300)
                hypotheses.clear(); peak = 0f; lastClip.set(null)
                val before = wakeCount.get()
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
                    synchronized(fixturePcm) { fixturePcm.reset() }; captureFixture.set(true)
                    player.start()
                    delay(player.duration.toLong() + 1500)
                } finally { captureFixture.set(false); player.release(); sample.delete() }
                val observed = wakeCount.get() - before
                val full = if (observed != if (expected) 1 else 0) Model(VoiceEngine.unpackModel(context)).use { model ->
                    val raw = runCatching { transcribePcm(model, synchronized(fixturePcm) { fixturePcm.toByteArray() }) }.getOrDefault("<no speech>")
                    val clip = lastClip.get()
                    val replay = clip?.let { runCatching { transcribePcm(model, it.wav.copyOfRange(44, it.wav.size)) }.getOrDefault("<no speech>") }
                    "raw=$raw; clip=$replay; streaming=${clip?.localTranscript?.getOrNull()}"
                } else ""
                Log.i("BobMicTest", "$sentence => confirmedWakes=$observed peak=$peak hypotheses=${hypotheses.distinct()} errors=$errors")
                assertEquals("$sentence; ${hypotheses.distinct()}; full=$full", if (expected) 1 else 0, observed)
                assertTrue(errors.toString(), errors.isEmpty())
                if (expected) {
                    val clip = withTimeout(3000) { clips.receive() }
                    assertEquals(LocalCommand.WAKE, clip.command?.command)
                    if (index == 0) assertTrue(clip.command!!.remainder.contains("деталь"))
                    assertTrue("Clip must include the immediately following question", clip.wav.size > 44 + 16000)
                    voice.pause()
                }
                if (index == 0) {
                    // Pause explicitly, as BobService does before processing/playback.
                    val prior = wakeCount.get()
                    withContext(Dispatchers.Main) { reply.initialize(); reply.speak("Боб, проснись. Боб, проснись.") }
                    delay(700)
                    assertEquals("Bob's own voice activated the paused detector", prior, wakeCount.get())
                }
            }
        } finally {
            voice?.close(); scope.cancel(); tts?.shutdown(); reply.close(); clips.close(); prefs.wanted = wanted
        }
    }
}
