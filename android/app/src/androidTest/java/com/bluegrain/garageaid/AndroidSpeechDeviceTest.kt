package com.bluegrain.garageaid

import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class AndroidSpeechDeviceTest {
    @Test fun downloadEnglishAndDecodeTheExistingClipWithoutOpeningAMicrophone() = runBlocking<Unit> {
        assumeTrue("Opt-in Android model download and native recognition test", InstrumentationRegistry.getArguments().getString("garageaidAndroidSpeech") == "true")
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val previousWanted = prefs.wanted
        var activity: android.app.Activity? = null
        try {
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            prefs.wanted = false
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            instrumentation.runOnMainSync { activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            var available = AndroidSpeechTranscriber.availability(context)
            Log.i("GarageAidAndroidTest", "Before: $available")
            if (!available.ready) {
                assertTrue(available.message, available.canDownload)
                val finished = AndroidSpeechTranscriber.downloadEnglish(context) { Log.i("GarageAidAndroidTest", "English model download: $it%") }
                Log.i("GarageAidAndroidTest", "Download finished immediately: $finished")
                withTimeout(180_000) {
                    while (!available.ready) { delay(2000); available = AndroidSpeechTranscriber.availability(context) }
                }
            }
            assertTrue(available.message, available.ready)
            val wav = wav(pcmBytes(resampleTestWav(instrumentation.context.assets.open("question-en.wav").use { it.readBytes() })))
            val audio = context.getSystemService(AudioManager::class.java)
            val baseline = audio.activeRecordingConfigurations.size
            var peak = baseline
            val recordings = launch { while (isActive) { peak = maxOf(peak, audio.activeRecordingConfigurations.size); delay(20) } }
            try {
                repeat(2) {
                    val result = AndroidSpeechTranscriber.transcribe(context, wav)
                    Log.i("GarageAidAndroidTest", "Native fixture transcript: $result")
                    assertTrue("Question was lost: $result", result.lowercase().contains("part"))
                }
                val error = runCatching { AndroidSpeechTranscriber.transcribe(context, wav(ByteArray(32000))) }.exceptionOrNull()
                assertTrue("Silence must give English retry instructions: $error", error?.message.orEmpty().contains("could not hear"))
                val again = AndroidSpeechTranscriber.transcribe(context, wav)
                assertTrue("Recognition did not recover after silence", again.lowercase().contains("part"))
            } finally { recordings.cancelAndJoin() }
            assertEquals("Native service opened a microphone instead of using the supplied clip", baseline, peak)
        } finally {
            prefs.wanted = previousWanted
            instrumentation.runOnMainSync { activity?.let { if (!it.isDestroyed) it.finish() } }
        }
    }

    @Test fun upgradesPreserveTheChosenProviderAndUnknownValuesStayLocal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val data = context.getSharedPreferences("garageaid", android.content.Context.MODE_PRIVATE)
        val hadEngine = data.contains("transcription_engine"); val engine = data.getString("transcription_engine", null)
        val hadLegacy = data.contains("local_transcription"); val legacy = data.getBoolean("local_transcription", true)
        try {
            data.edit().remove("transcription_engine").putBoolean("local_transcription", false).commit()
            assertEquals(TranscriptionEngine.OPENAI, GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.transcriptionEngine)
            data.edit().putBoolean("local_transcription", true).commit()
            assertEquals(TranscriptionEngine.VOSK, GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.transcriptionEngine)
            GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.transcriptionEngine = TranscriptionEngine.ANDROID
            assertEquals(TranscriptionEngine.ANDROID, GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.transcriptionEngine)
            data.edit().putString("transcription_engine", "unknown").putBoolean("local_transcription", false).commit()
            assertEquals("Unknown providers must not cause paid fallback", TranscriptionEngine.VOSK, GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.transcriptionEngine)
        } finally {
            val edit = data.edit()
            if (hadEngine) edit.putString("transcription_engine", engine) else edit.remove("transcription_engine")
            if (hadLegacy) edit.putBoolean("local_transcription", legacy) else edit.remove("local_transcription")
            edit.commit()
        }
    }
}
