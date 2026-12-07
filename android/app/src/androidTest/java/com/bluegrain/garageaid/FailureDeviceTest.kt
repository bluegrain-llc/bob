package com.bluegrain.garageaid

import android.graphics.Bitmap
import android.graphics.Color
import android.content.Intent
import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant

class FailureDeviceTest {
    @Test fun hardwareVolumeKeysControlTheSpokenAnswer() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidVolumeKeys") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val wanted = prefs.wanted
        val manager = context.getSystemService(AudioManager::class.java)
        val stream = GarageAidSpeechAudio.volumeStream
        val original = manager.getStreamVolume(stream)
        var activity: android.app.Activity? = null
        fun volume(value: Int) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd media_session volume --stream $stream --set $value")).use { it.readBytes() }
        }
        try {
            prefs.wanted = false
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val start = minOf(8, manager.getStreamMaxVolume(stream))
            volume(start)
            UiDevice.getInstance(instrumentation).pressKeyCode(KeyEvent.KEYCODE_VOLUME_DOWN)
            withTimeout(5000) { while (manager.getStreamVolume(stream) >= start) delay(50) }
            assertTrue("Hardware keys did not adjust speech playback volume", manager.getStreamVolume(stream) < start)
        } finally {
            volume(original); prefs.wanted = wanted
            instrumentation.runOnMainSync { activity?.let { if (!it.isDestroyed) it.finish() } }
        }
    }

    @Test fun mediaMuteDoesNotBlockSeparateAssistantPlayback() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidVolumeKeys") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val stream = GarageAidSpeechAudio.volumeStream
        assumeTrue("This device aliases speech to media", stream != AudioManager.STREAM_MUSIC)
        val manager = context.getSystemService(AudioManager::class.java)
        val originalSpeech = manager.getStreamVolume(stream)
        val originalMedia = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val speaker = EnglishSpeaker(context)
        var playback: Deferred<Unit>? = null
        fun volume(target: Int, value: Int) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd media_session volume --stream $target --set $value")).use { it.readBytes() }
        }
        try {
            volume(AudioManager.STREAM_MUSIC, 0); volume(stream, minOf(8, manager.getStreamMaxVolume(stream)))
            withContext(Dispatchers.Main) { speaker.initialize() }
            playback = async(Dispatchers.Main) { speaker.speak("This tests English answer volume. Music is muted, but GarageAid should still speak.") }
            withTimeout(10_000) { while (manager.activePlaybackConfigurations.none { it.audioAttributes.usage == GarageAidSpeechAudio.attributes.usage }) delay(20) }
            assertEquals(0, manager.getStreamVolume(AudioManager.STREAM_MUSIC))
            withTimeout(30_000) { playback.await() }
        } finally {
            playback?.cancelAndJoin()
            withContext(Dispatchers.Main) { speaker.close() }
            volume(AudioManager.STREAM_MUSIC, originalMedia); volume(stream, originalSpeech)
        }
    }

    @Test fun unavailableBackendGivesEnglishRetryInstructions() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val previous = prefs.serverUrl
        val client = BackendClient(prefs)
        try {
            prefs.serverUrl = "http://127.0.0.1:1"
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            val jpeg = ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it); it.toByteArray() }
            bitmap.recycle()
            val audio = wav(ByteArray(32000))
            val error = runCatching { client.ask(audio, VisualFrame(jpeg, Instant.now().toString(), "camera:test", 8, 8)) }.exceptionOrNull()
            assertTrue(error is IOException)
            assertTrue(error!!.message.orEmpty().contains("The server is unavailable"))
            assertTrue(error.message.orEmpty().contains("Repeat your question"))
        } finally { client.close(); prefs.serverUrl = previous }
    }

    @Test fun mutedPlaybackGivesEnglishVolumeInstructions() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidMutedTts") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val manager = context.getSystemService(AudioManager::class.java)
        val stream = GarageAidSpeechAudio.volumeStream
        val previous = manager.getStreamVolume(stream)
        val speaker = EnglishSpeaker(context)
        fun volume(value: Int) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd media_session volume --stream $stream --set $value")).use { it.readBytes() }
        }
        try {
            withContext(Dispatchers.Main) { speaker.initialize() }
            volume(0)
            assertEquals(0, manager.getStreamVolume(stream))
            val error = runCatching { withContext(Dispatchers.Main) { speaker.speak("English answer test") } }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertTrue(error!!.message.orEmpty().contains("Speech volume is muted"))
        } finally { withContext(Dispatchers.Main) { speaker.close() }; volume(previous) }
    }
}
