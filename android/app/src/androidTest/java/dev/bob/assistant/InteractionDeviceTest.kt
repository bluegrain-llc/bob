package dev.bob.assistant

import android.content.Context
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.vosk.Model
import java.io.File
import java.util.Locale

/** Opt-in real microphone, CameraX surface encoder, Room, AAC and process-recovery checks. */
class InteractionDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private suspend fun waitFor(timeout: Long = 30_000, predicate: () -> Boolean) {
        try { withTimeout(timeout) { while (!predicate()) delay(100) } }
        catch (e: TimeoutCancellationException) { throw AssertionError("State: ${BobRuntime.state.value.status}; heard=${BobRuntime.state.value.transcript}; activity=${BobRuntime.state.value.activity}", e) }
    }
    private fun command(text: String) { context.startService(Intent(context, BobService::class.java).setAction(BobService.COMMAND).putExtra(BobService.TEXT, text)) }
    private fun stop() { context.stopService(Intent(context, BobService::class.java)) }
    @Test fun offlineCaptureSharedMicrophoneCleanVideoAndRecovery() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobInteractionE2E") == "true")
        stop(); delay(1000)
        val prefs = BobPreferences(context)
        val oldUrl = prefs.serverUrl; val oldToken = prefs.token; val oldSource = prefs.source; val oldVideoSource = prefs.videoSource; val oldWanted = prefs.wanted; val oldSelected = prefs.selectedDialog; val oldRevision = prefs.selectionRevision; val oldEngine = prefs.transcriptionEngine
        val manager = context.getSystemService(android.media.AudioManager::class.java)
        val oldVolume = manager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        fun volume(value: Int) { android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd media_session volume --stream 3 --set $value")).use { it.readBytes() } }
        var fixture: TextToSpeech? = null
        try {
            BobRuntime.voiceDiagnostics = { android.util.Log.i("BobInteractionVoice", it) }
            volume(12)
            android.util.Log.i("BobInteractionTest", "fixture volume=${manager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)}")
            prefs.serverUrl = "http://127.0.0.1:9"; prefs.token = "offline-interaction-test-no-backend-token"; prefs.wanted = true; prefs.selectedDialog = null
            prefs.transcriptionEngine = TranscriptionEngine.OPENAI
            LocalLibrary(context, prefs).use { local -> local.recover(); local.index.media().forEach { local.deleteMedia(it.id) }; local.index.sessions().forEach { local.deleteSession(it.id) } }
            prefs.source = withContext(Dispatchers.Main) { CameraSource.cameras(context).first().first }; prefs.videoSource = prefs.source
            BobRuntime.state.value = BobState()
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitFor(60_000) { BobRuntime.state.value.running && BobRuntime.state.value.status.startsWith("Спит") }
            assertEquals(ListeningMode.ASLEEP, BobRuntime.state.value.mode); assertNull(BobRuntime.state.value.preview)
            val ready = CompletableDeferred<Int>()
            withContext(Dispatchers.Main) { fixture = TextToSpeech(context) { ready.complete(it) } }
            assertEquals(TextToSpeech.SUCCESS, withTimeout(15_000) { ready.await() })
            fixture!!.language = Locale.forLanguageTag("ru-RU")
            fixture!!.voices.firstOrNull { it.name == "ru-ru-x-ruf-local" }?.let { fixture!!.voice = it }
            fixture!!.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            fixture!!.setSpeechRate(0.85f)
            suspend fun say(text: String) {
                val done = CompletableDeferred<Unit>()
                fixture!!.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { done.complete(Unit) }
                    @Deprecated("Android callback") override fun onError(id: String?) { done.completeExceptionally(IllegalStateException("Fixture TTS failed")) }
                })
                assertEquals(TextToSpeech.SUCCESS, fixture!!.speak(text, TextToSpeech.QUEUE_FLUSH, null, "fixture"))
                withTimeout(30_000) { done.await() }
            }
            say("Смотри, что это за деталь?"); delay(2000)
            assertEquals(ListeningMode.ASLEEP, BobRuntime.state.value.mode); assertTrue(BobRuntime.state.value.history.isEmpty()); assertTrue(BobRuntime.state.value.media.isEmpty())
            say("Боб, проснись")
            waitFor(20_000) { BobRuntime.state.value.mode == ListeningMode.AWAKE && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            android.util.Log.i("BobInteractionTest", "Wake passed")
            val selected = BobRuntime.state.value.selectedDialog; assertNotNull(selected)
            say("Боб, сделай фото")
            waitFor(30_000) { BobRuntime.state.value.media.any { it.type == "photo" } }
            android.util.Log.i("BobInteractionTest", "Photo passed")
            val photo = BobRuntime.state.value.media.first { it.type == "photo" }; assertTrue(File(photo.path).length() > 0)
            say("Боб, начни запись видео")
            waitFor(30_000) { BobRuntime.state.value.activity == InteractionActivity.RECORDING }
            android.util.Log.i("BobInteractionTest", "Video recording started")
            val recording = context.getSystemService(android.media.AudioManager::class.java).activeRecordingConfigurations.filter { it.clientAudioSessionId > 0 }
            assertEquals("Bob must own one microphone", 1, recording.size)
            say("Проверяем генератор. Здесь красный провод.")
            delay(2000); fixture!!.setSpeechRate(0.65f); say("Боб, останови запись")
            waitFor(45_000) { BobRuntime.state.value.media.any { it.type == "video" } }
            val video = BobRuntime.state.value.media.first { it.type == "video" }
            assertEquals("ready", video.status); assertTrue(video.mutedFrom >= 0); assertTrue(video.durationMs > 4000)
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(video.path)
                val formats = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
                assertTrue(formats.contains("video/avc")); assertTrue(formats.contains("audio/mp4a-latm"))
            } finally { extractor.release() }
            val pcm = MediaAttachments.decodeAudio(video.path)
            val shorts = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { buffer -> ShortArray(buffer.remaining()).also { buffer.get(it) } }
            assertTrue("Earlier narration must survive", rms(shorts.copyOfRange(0, (video.mutedFrom.toInt() - 1600).coerceIn(1, shorts.size)), (video.mutedFrom.toInt() - 1600).coerceIn(1, shorts.size)) > 30)
            val tail = shorts.takeLast(16000).toShortArray(); assertTrue("Control tail must be silent", rms(tail, tail.size) < 5)
            val cleanedWords = Model(VoiceEngine.unpackModel(context)).use { transcribePcm(it, pcm) }
            assertFalse("No part of the control may remain: $cleanedWords", Regex("(?:боб|бог|останови|запись)").containsMatchIn(cleanedWords))
            val preparationClient = BackendClient(prefs)
            try {
                prefs.transcriptionEngine = TranscriptionEngine.VOSK
                val prepared = MediaAttachments.prepare(context, video, prefs, preparationClient)
                assertTrue(prepared.getJSONArray("frames").length() in 1..12)
                assertTrue(prepared.getString("transcript").contains("генератор"))
                assertFalse(prepared.getString("transcript").contains("останови"))
            } finally { prefs.transcriptionEngine = TranscriptionEngine.OPENAI; preparationClient.close() }
            assertFalse(File(File(video.path).parentFile, "microphone.pcm").exists()); assertFalse(File(File(video.path).parentFile, "video.mp4").exists())
            // A second clip deliberately separates Bob from the rest of the command.
            fixture!!.setSpeechRate(0.85f)
            say("Боб, начни запись видео")
            waitFor { BobRuntime.state.value.activity == InteractionActivity.RECORDING }
            say("Проверяем красный провод генератора")
            delay(2000); say("Боб"); delay(2400); say("останови запись")
            waitFor(45_000) { BobRuntime.state.value.media.count { it.type == "video" } == 2 }
            val slowVideo = BobRuntime.state.value.media.first { it.type == "video" }
            val slowPcm = MediaAttachments.decodeAudio(slowVideo.path)
            val slowWords = Model(VoiceEngine.unpackModel(context)).use { transcribePcm(it, slowPcm) }
            assertFalse("Slow command, including Bob, must be removed: $slowWords", Regex("(?:боб|бог|останови|запись)").containsMatchIn(slowWords))
            command("Боб, спи"); waitFor { BobRuntime.state.value.mode == ListeningMode.ASLEEP }; assertEquals(selected, BobRuntime.state.value.selectedDialog)
            stop(); waitFor { !BobRuntime.state.value.running }; delay(500)
            LocalLibrary(context, prefs).use { local ->
                assertEquals(3, local.index.media().size)
                val pending = LibraryDatabase.Media().apply { id = java.util.UUID.randomUUID().toString(); path = File(local.root, "$id/raw.mp4").absolutePath; status = "processing" }
                File(pending.path).parentFile!!.mkdirs(); File(pending.path).writeText("raw secret"); local.index.save(pending)
                local.recover(); assertNull(local.index.media(pending.id)); assertFalse(File(pending.path).exists())
                local.index.media().forEach { local.deleteMedia(it.id) }; local.index.sessions().forEach { local.deleteSession(it.id) }
            }
        } finally {
            fixture?.shutdown(); stop(); delay(1000); volume(oldVolume); BobRuntime.voiceDiagnostics = null
            prefs.serverUrl = oldUrl; prefs.token = oldToken; prefs.source = oldSource; prefs.videoSource = oldVideoSource; prefs.wanted = oldWanted; prefs.selectedDialog = oldSelected; prefs.selectionRevision = maxOf(oldRevision, prefs.selectionRevision + 1); prefs.transcriptionEngine = oldEngine
            BobRuntime.state.value = BobState(needsResume = true, status = "Проверка завершена. Нажмите «Продолжить»")
        }
    }
}
