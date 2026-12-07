package com.bluegrain.garageaid

import android.content.Intent
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in paid network test: actual CameraX frame -> OpenAI -> Codex -> installed English TTS. */
class NetworkDeviceTest {
    @Test fun phoneCameraAndEnglishClipReachLiveBackendAndSpeak() = runBlocking<Unit> {
        assumeTrue("Requires configured live backend", InstrumentationRegistry.getArguments().getString("garageaidLiveNetwork") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val oldSource = prefs.source
        val oldWanted = prefs.wanted
        val client = BackendClient(prefs)
        val speaker = EnglishSpeaker(context)
        try {
            check(BuildConfig.DEFAULT_SERVER_URL.startsWith("http://100.") || BuildConfig.DEFAULT_SERVER_URL.startsWith("https://")) { "Build with a live backend URL in garageaid.properties" }
            // This opt-in live test also replaces any retained localhost fixture settings.
            prefs.serverUrl = BuildConfig.DEFAULT_SERVER_URL
            prefs.token = BuildConfig.DEFAULT_BEARER_TOKEN
            prefs.source = "camera:0"; prefs.wanted = true
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            withTimeout(30_000) {
                while (GarageAidRuntime.state.value.preview == null || !GarageAidRuntime.state.value.status.let { it.startsWith("Asleep") || it.startsWith("Listening") }) {
                    check(!GarageAidRuntime.state.value.needsResume) { GarageAidRuntime.state.value.status }
                    delay(100)
                }
            }
            val frame = withContext(Dispatchers.Default) { PreviewFrame(checkNotNull(GarageAidRuntime.state.value.preview)).jpeg(prefs.source) }
            context.stopService(Intent(context, GarageAidService::class.java))
            withTimeout(5000) { while (GarageAidRuntime.state.value.running) delay(100) }
            GarageAidRuntime.status("Checking the connection and English answer…")
            val audio = instrumentation.context.assets.open("question-en.wav").use { it.readBytes() }
            val answer = withTimeout(160_000) { client.ask(audio, frame) }
            assertTrue(answer.transcript.contains("Garage Aid", ignoreCase = true))
            assertTrue(answer.answer.any { it in 'A'..'Z' || it in 'a'..'z' })
            Log.i("GarageAidNetworkTest", "Transcript: ${answer.transcript}; answer: ${answer.answer}")
            withContext(Dispatchers.Main) { speaker.initialize(); speaker.speak(answer.answer) }
            Log.i("GarageAidNetworkTest", "English playback completed")
        } finally {
            withContext(Dispatchers.Main) { speaker.close() }
            client.close()
            context.stopService(Intent(context, GarageAidService::class.java))
            prefs.source = oldSource; prefs.wanted = oldWanted
        }
    }
}
