package dev.bob.assistant

import android.content.Intent
import android.media.AudioManager
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Run only on a disposable emulator whose TTS package is temporarily disabled. */
class RecoveryDeviceTest {
    @Test fun missingRussianVoiceStopsBeforeMicrophoneAndShowsSetup() = runBlocking<Unit> {
        assumeTrue("Requires a disposable emulator with no TTS engine", InstrumentationRegistry.getArguments().getString("bobNoTts") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = BobPreferences(context)
        val previousSource = prefs.source; val previousWanted = prefs.wanted
        try {
            prefs.source = "camera:0"; prefs.wanted = true
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            withTimeout(20_000) { while (!BobRuntime.state.value.voiceMissing || BobRuntime.state.value.running) delay(100) }
            val state = BobRuntime.state.value
            assertTrue(state.needsResume)
            assertTrue(state.status.any { it in 'А'..'я' })
            assertNull(state.preview)
            assertTrue(context.getSystemService(AudioManager::class.java).activeRecordingConfigurations.isEmpty())
            assertEquals("camera:0", BobPreferences(context).source)
        } finally {
            context.stopService(Intent(context, BobService::class.java))
            prefs.source = previousSource; prefs.wanted = previousWanted
        }
    }
}
