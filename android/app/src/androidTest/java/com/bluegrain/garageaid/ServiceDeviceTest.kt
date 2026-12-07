package com.bluegrain.garageaid

import android.content.Intent
import android.speech.tts.TextToSpeech
import android.util.Log
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioDeviceInfo
import android.media.MediaPlayer
import android.speech.tts.UtteranceProgressListener
import java.io.File
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

/** Opt-in acoustic E2E test: phone speaker -> microphone -> Vosk -> visual source -> host -> TTS.
 * Uses the live backend with garageaidLiveE2E, otherwise the loopback transcription fixture.
 */
class ServiceDeviceTest {
    @Test fun androidQuestionsReachLiveCodexWithoutCloudTranscription() {
        assumeTrue("Opt-in native Android dictation E2E", InstrumentationRegistry.getArguments().getString("garageaidAndroidE2E") == "true")
        withAudibleFixture { exercise("camera:0", local = true, engineChoice = TranscriptionEngine.ANDROID) }
    }
    @Test fun localQuestionsReachLiveCodexWithoutCloudTranscription() {
        assumeTrue("Opt-in local dictation E2E", InstrumentationRegistry.getArguments().getString("garageaidLocalE2E") == "true")
        withAudibleFixture { exercise("camera:0", local = true) }
    }
    @Test fun handsFreeCameraRoundTripAndRecreation() {
        assumeTrue("Opt-in acoustic camera test", InstrumentationRegistry.getArguments().getString("garageaidServiceE2E") == "true")
        exercise("camera:0")
    }
    @Test fun screenSharingRoundTripsAndRotation() {
        assumeTrue("Opt-in screen consent test", InstrumentationRegistry.getArguments().getString("garageaidScreenE2E") == "true")
        exercise("screen")
    }
    @Test fun failedRequestReturnsToHandsFreeListening() {
        assumeTrue("Opt-in acoustic recovery test", InstrumentationRegistry.getArguments().getString("garageaidNetworkRecovery") == "true")
        exercise("camera:0", recoverFirst = true)
    }
    @Test fun stopDuringAnswerReleasesCaptureAndPlayback() {
        assumeTrue("Opt-in audible Stop test", InstrumentationRegistry.getArguments().getString("garageaidStopE2E") == "true")
        withAudibleFixture { exercise("camera:0", stopDuringReply = true) }
    }
    private fun withAudibleFixture(test: () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val manager = instrumentation.targetContext.getSystemService(AudioManager::class.java)
        val originalVolumes = listOf(AudioManager.STREAM_MUSIC, GarageAidSpeechAudio.volumeStream).distinct().associateWith { manager.getStreamVolume(it) }
        fun volume(stream: Int, value: Int) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd media_session volume --stream $stream --set $value")).use { it.readBytes() }
        }
        try { originalVolumes.keys.forEach { volume(it, 10) }; test() }
        finally { originalVolumes.forEach { (stream, value) -> volume(stream, value) } }
    }
    private fun exercise(sourceChoice: String, recoverFirst: Boolean = false, stopDuringReply: Boolean = false, local: Boolean = false, engineChoice: TranscriptionEngine? = null) = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val previousSource = prefs.source; val previousUrl = prefs.serverUrl; val previousToken = prefs.token; val previousWanted = prefs.wanted
        val previousEngine = prefs.transcriptionEngine
        var engine: TextToSpeech? = null
        var fixture: android.app.Activity? = null
        try {
            context.stopService(Intent(context, GarageAidService::class.java))
            withTimeout(5000) { while (GarageAidRuntime.state.value.running) delay(100) }
            GarageAidRuntime.state.value = GarageAidState()
            prefs.source = sourceChoice; prefs.wanted = true
            prefs.transcriptionEngine = engineChoice ?: if (local) TranscriptionEngine.VOSK else TranscriptionEngine.OPENAI
            val live = InstrumentationRegistry.getArguments().getString("garageaidLiveE2E") == "true"
            prefs.serverUrl = if (live) BuildConfig.DEFAULT_SERVER_URL else "http://127.0.0.1:18788"
            val workingUrl = prefs.serverUrl
            prefs.token = if (live) BuildConfig.DEFAULT_BEARER_TOKEN else "garageaid-local-device-test-token-00000000"
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            if (sourceChoice == "screen") {
                val device = UiDevice.getInstance(instrumentation)
                checkNotNull(device.wait(Until.findObject(By.text("Continue")), 10_000)).click()
                val consent = device.wait(Until.findObject(By.res("android", "button1")), 10_000)
                    ?: device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile("Start now|Start|Начать|Разрешить"))), 5000)
                checkNotNull(consent) { "Screen-sharing consent button was not found" }.click()
            }
            withTimeout(30_000) { while (!GarageAidRuntime.state.value.running || !GarageAidRuntime.state.value.status.let { it.startsWith("Asleep") || it.startsWith("Listening") }) { delay(100) } }
            assertTrue(GarageAidRuntime.state.value.running)
            if (sourceChoice.startsWith("camera:")) assertNotNull(GarageAidRuntime.state.value.preview)
            val ready = CompletableDeferred<Int>()
            withContext(Dispatchers.Main) { engine = TextToSpeech(context) { ready.complete(it) } }
            assertEquals(TextToSpeech.SUCCESS, withTimeout(15_000) { ready.await() })
            assertTrue(engine!!.setLanguage(Locale.forLanguageTag("en-US")) >= TextToSpeech.LANG_AVAILABLE)
            val requestedVoice = InstrumentationRegistry.getArguments().getString("garageaidFixtureVoice")
            engine!!.voice = if (requestedVoice == null) checkNotNull(preferredEnglishVoice(engine!!.voices)) else engine!!.voices.first { it.name == requestedVoice }
            Log.i("GarageAidServiceTest", "Acoustic fixture voice: ${engine!!.voice.name}")
            engine!!.setSpeechRate(InstrumentationRegistry.getArguments().getString("garageaidFixtureRate")?.toFloat() ?: 1f)
            // Activity recreation must leave the source and service alive.
            withContext(Dispatchers.Main) { activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); activity.recreate() }
            delay(1000)
            assertTrue(GarageAidRuntime.state.value.running)
            assertEquals(sourceChoice, prefs.source)
            if (sourceChoice == "screen") {
                CaptureHarness.color.intValue = android.graphics.Color.RED
                fixture = instrumentation.startActivitySync(Intent(context, CaptureHarnessActivity::class.java).putExtra("visualOnly", true).putExtra("fixtureLabel", "TEST SCREEN: RED PANEL").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                delay(1000)
            }
            val partQuestion = recoverFirst || stopDuringReply || local
            val question = if (partQuestion) "what part is this?" else "what is visible in the image?"
            listOf("Garage Aid, look, $question", "Garage Aid, look, $question").forEachIndexed { index, phrase ->
                if (recoverFirst && index == 0) prefs.serverUrl = "http://127.0.0.1:1"
                if (index == 1 && sourceChoice == "screen") {
                    instrumentation.runOnMainSync {
                        androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).firstOrNull()?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    }
                    delay(1500)
                }
                var peak = 0f
                val levels = launch { GarageAidRuntime.state.collect { peak = maxOf(peak, it.audioLevel) } }
                val initialStatus = GarageAidRuntime.state.value.status
                val manual = InstrumentationRegistry.getArguments().getString("garageaidManualInput") == "true"
                Log.i("GarageAidServiceTest", "Waiting for wake phrase $index; manual=$manual")
                if (!manual) {
                val synthesized = CompletableDeferred<Unit>()
                val sample = File(context.cacheDir, "external-$index.wav")
                engine!!.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { synthesized.complete(Unit) }
                    @Deprecated("Android callback") override fun onError(id: String?) { synthesized.completeExceptionally(IllegalStateException("TTS sample failed")) }
                })
                assertEquals(TextToSpeech.SUCCESS, engine!!.synthesizeToFile(phrase, null, sample, "external-$index"))
                withTimeout(30_000) { synthesized.await() }
                sample.writeBytes(wav(pcmBytes(ShortArray(16000) + resampleTestWav(sample.readBytes()) + ShortArray(24000))))
                val player = MediaPlayer()
                try {
                    player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    val speaker = context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    player.setDataSource(sample.absolutePath); player.setVolume(1f, 1f); player.prepare()
                    if (speaker != null) Log.i("GarageAidServiceTest", "Speaker route accepted: ${player.setPreferredDevice(speaker)}")
                    player.start()
                    delay(player.duration.toLong() + 100)
                } finally { player.release(); sample.delete() }
                }
                try { withTimeout(if (manual) 180_000 else 30_000) { while (GarageAidRuntime.state.value.status == initialStatus) { delay(100) } } } finally { levels.cancel(); Log.i("GarageAidServiceTest", "Microphone peak: $peak, status: ${GarageAidRuntime.state.value.status}") }
                Log.i("GarageAidServiceTest", "Activated: ${GarageAidRuntime.state.value.status}")
                if (recoverFirst && index == 0) {
                    withTimeout(30_000) { while (!GarageAidRuntime.state.value.status.startsWith("The server is unavailable")) delay(100) }
                    assertTrue(GarageAidRuntime.state.value.status.contains("Repeat your question"))
                    assertTrue(GarageAidRuntime.state.value.running)
                    assertFalse(GarageAidRuntime.state.value.needsResume)
                    assertEquals(sourceChoice, prefs.source)
                    delay(1500) // The next wake phrase must work after the failure without a tap.
                    prefs.serverUrl = workingUrl
                    return@forEachIndexed
                }
                if (stopDuringReply) {
                    val manager = context.getSystemService(AudioManager::class.java)
                    fun speechActive() = manager.activePlaybackConfigurations.any { it.audioAttributes.usage == GarageAidSpeechAudio.attributes.usage }
                    withTimeout(160_000) { while (GarageAidRuntime.state.value.status != "Speaking" || !speechActive()) delay(20) }
                    assertTrue("No live answer before Stop", GarageAidRuntime.state.value.answer.isNotBlank())
                    checkNotNull(UiDevice.getInstance(instrumentation).findObject(By.text("Stop"))).click()
                    withTimeout(5000) {
                        while (GarageAidRuntime.state.value.running || GarageAidRuntime.state.value.preview != null || speechActive() || manager.activeRecordingConfigurations.isNotEmpty()) delay(50)
                    }
                    assertFalse(prefs.wanted)
                    assertEquals("GarageAid stopped", GarageAidRuntime.state.value.status)
                    delay(1500)
                    assertFalse("GarageAid restarted after Stop", GarageAidRuntime.state.value.running)
                    return@runBlocking
                }
                withTimeout(160_000) { while (!GarageAidRuntime.state.value.status.let { it.startsWith("Asleep") || it.startsWith("Listening") }) { delay(200) } }
                Log.i("GarageAidServiceTest", "Answer: ${GarageAidRuntime.state.value.answer}; state=${GarageAidRuntime.state.value.status}")
                if (!local) assertTrue(GarageAidRuntime.state.value.transcript.contains("Garage Aid"))
                assertTrue("The immediately following question was lost: ${GarageAidRuntime.state.value.transcript}", GarageAidRuntime.state.value.transcript.lowercase().contains(if (partQuestion) "part" else "image"))
                if (sourceChoice == "screen") assertTrue("Answer did not describe the captured red screen in English", GarageAidRuntime.state.value.answer.lowercase().contains("red"))
                assertTrue("No Cyrillic answer", GarageAidRuntime.state.value.answer.any { it in 'A'..'Z' || it in 'a'..'z' })
                assertTrue(GarageAidRuntime.state.value.running)
                delay(1500)
                assertTrue("GarageAid reactivated himself", GarageAidRuntime.state.value.status.let { it.startsWith("Asleep") || it.startsWith("Listening") })
            }
            withContext(Dispatchers.Main) { context.stopService(Intent(context, GarageAidService::class.java)) }
            withTimeout(5000) { while (GarageAidRuntime.state.value.running) delay(100) }
            assertNull(GarageAidRuntime.state.value.preview)
        } finally {
            engine?.shutdown()
            withContext(Dispatchers.Main) { fixture?.let { if (!it.isDestroyed) it.finish() } }
            withContext(Dispatchers.Main) { context.stopService(Intent(context, GarageAidService::class.java)) }
            prefs.source = previousSource; prefs.serverUrl = previousUrl; prefs.token = previousToken; prefs.wanted = previousWanted
            prefs.transcriptionEngine = previousEngine
        }
    }
}
