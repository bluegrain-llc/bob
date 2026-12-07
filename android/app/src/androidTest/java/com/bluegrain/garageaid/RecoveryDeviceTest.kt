package com.bluegrain.garageaid

import android.content.Intent
import android.media.AudioManager
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Run only on a disposable emulator whose TTS package is temporarily disabled. */
class RecoveryDeviceTest {
    @Test fun missingEnglishVoiceStopsBeforeMicrophoneAndShowsSetup() = runBlocking<Unit> {
        assumeTrue("Requires a disposable emulator with no TTS engine", InstrumentationRegistry.getArguments().getString("garageaidNoTts") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val previousSource = prefs.source; val previousWanted = prefs.wanted
        try {
            prefs.source = "camera:0"; prefs.wanted = true
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            withTimeout(20_000) { while (!GarageAidRuntime.state.value.voiceMissing || GarageAidRuntime.state.value.running) delay(100) }
            val state = GarageAidRuntime.state.value
            assertTrue(state.needsResume)
            assertTrue(state.status.any { it in 'A'..'Z' || it in 'a'..'z' })
            assertNull(state.preview)
            assertTrue(context.getSystemService(AudioManager::class.java).activeRecordingConfigurations.isEmpty())
            assertEquals("camera:0", GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.source)
        } finally {
            context.stopService(Intent(context, GarageAidService::class.java))
            prefs.source = previousSource; prefs.wanted = previousWanted
        }
    }
}
