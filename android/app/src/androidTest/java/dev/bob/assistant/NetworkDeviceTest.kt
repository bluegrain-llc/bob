package dev.bob.assistant

import android.content.Intent
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in paid network test: actual CameraX frame -> OpenAI -> Codex -> installed Russian TTS. */
class NetworkDeviceTest {
    @Test fun phoneCameraAndRussianClipReachLiveBackendAndSpeak() = runBlocking<Unit> {
        assumeTrue("Requires configured live backend", InstrumentationRegistry.getArguments().getString("bobLiveNetwork") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = BobPreferences(context)
        val oldSource = prefs.source
        val oldWanted = prefs.wanted
        val client = BackendClient(prefs)
        val speaker = RussianSpeaker(context)
        try {
            check(BuildConfig.DEFAULT_SERVER_URL.startsWith("http://100.") || BuildConfig.DEFAULT_SERVER_URL.startsWith("https://")) { "Build with a live backend URL in bob.properties" }
            // This opt-in live test also replaces any retained localhost fixture settings.
            prefs.serverUrl = BuildConfig.DEFAULT_SERVER_URL
            prefs.token = BuildConfig.DEFAULT_BEARER_TOKEN
            prefs.source = "camera:0"; prefs.wanted = true
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            withTimeout(30_000) {
                while (BobRuntime.state.value.preview == null || !BobRuntime.state.value.status.startsWith("Скажите:")) {
                    check(!BobRuntime.state.value.needsResume) { BobRuntime.state.value.status }
                    delay(100)
                }
            }
            val frame = withContext(Dispatchers.Default) { PreviewFrame(checkNotNull(BobRuntime.state.value.preview)).jpeg(prefs.source) }
            context.stopService(Intent(context, BobService::class.java))
            withTimeout(5000) { while (BobRuntime.state.value.running) delay(100) }
            BobRuntime.status("Проверка связи и русского ответа…")
            val audio = instrumentation.context.assets.open("question-ru.wav").use { it.readBytes() }
            val answer = withTimeout(160_000) { client.ask(audio, frame) }
            assertTrue(answer.transcript.contains("Боб", ignoreCase = true))
            assertTrue(answer.answer.any { it in 'А'..'я' })
            Log.i("BobNetworkTest", "Transcript: ${answer.transcript}; answer: ${answer.answer}")
            withContext(Dispatchers.Main) { speaker.initialize(); speaker.speak(answer.answer) }
            Log.i("BobNetworkTest", "Russian playback completed")
        } finally {
            withContext(Dispatchers.Main) { speaker.close() }
            client.close()
            context.stopService(Intent(context, BobService::class.java))
            prefs.source = oldSource; prefs.wanted = oldWanted
        }
    }
}
