package com.bluegrain.garageaid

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
        catch (e: TimeoutCancellationException) { throw AssertionError("State: ${GarageAidRuntime.state.value.status}; heard=${GarageAidRuntime.state.value.transcript}; activity=${GarageAidRuntime.state.value.activity}", e) }
    }
    private fun command(text: String) { context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text)) }
    private fun stop() { context.stopService(Intent(context, GarageAidService::class.java)) }
    @Test fun offlineCaptureSharedMicrophoneCleanVideoAndRecovery() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidInteractionE2E") == "true")
        stop(); delay(1000)
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val oldUrl = prefs.serverUrl; val oldToken = prefs.token; val oldSource = prefs.source; val oldVideoSource = prefs.videoSource; val oldWanted = prefs.wanted; val oldSelected = prefs.selectedDialog; val oldRevision = prefs.selectionRevision; val oldEngine = prefs.transcriptionEngine
        val manager = context.getSystemService(android.media.AudioManager::class.java)
        val oldVolume = manager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        fun volume(value: Int) { android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd media_session volume --stream 3 --set $value")).use { it.readBytes() } }
        var fixture: TextToSpeech? = null
        try {
            GarageAidRuntime.voiceDiagnostics = { android.util.Log.i("GarageAidInteractionVoice", it) }
            volume(12)
            android.util.Log.i("GarageAidInteractionTest", "fixture volume=${manager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)}")
            prefs.serverUrl = "http://127.0.0.1:9"; prefs.token = "offline-interaction-test-no-backend-token"; prefs.wanted = true; prefs.selectedDialog = null
            prefs.transcriptionEngine = TranscriptionEngine.OPENAI
            LocalLibrary(context, prefs).use { local -> local.recover(); local.index.media().forEach { local.deleteMedia(it.id) }; local.index.sessions().forEach { local.deleteSession(it.id) } }
            prefs.source = withContext(Dispatchers.Main) { CameraSource.cameras(context).first().first }; prefs.videoSource = prefs.source
            GarageAidRuntime.state.value = GarageAidState()
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitFor(60_000) { GarageAidRuntime.state.value.running && GarageAidRuntime.state.value.status.startsWith("Asleep") }
            assertEquals(ListeningMode.ASLEEP, GarageAidRuntime.state.value.mode); assertNull(GarageAidRuntime.state.value.preview)
            val ready = CompletableDeferred<Int>()
            withContext(Dispatchers.Main) { fixture = TextToSpeech(context) { ready.complete(it) } }
            assertEquals(TextToSpeech.SUCCESS, withTimeout(15_000) { ready.await() })
            fixture!!.language = Locale.forLanguageTag("en-US")
            fixture!!.voices.firstOrNull { it.locale.language == "en" && !it.isNetworkConnectionRequired }?.let { fixture!!.voice = it }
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
            say("Look, what part is this?"); delay(2000)
            assertEquals(ListeningMode.ASLEEP, GarageAidRuntime.state.value.mode); assertTrue(GarageAidRuntime.state.value.history.isEmpty()); assertTrue(GarageAidRuntime.state.value.media.isEmpty())
            say("Garage Aid, wake up")
            waitFor(20_000) { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            android.util.Log.i("GarageAidInteractionTest", "Wake passed")
            val selected = GarageAidRuntime.state.value.selectedDialog; assertNotNull(selected)
            say("Garage Aid, take a photo")
            waitFor(30_000) { GarageAidRuntime.state.value.media.any { it.type == "photo" } }
            android.util.Log.i("GarageAidInteractionTest", "Photo passed")
            val photo = GarageAidRuntime.state.value.media.first { it.type == "photo" }; assertTrue(File(photo.path).length() > 0)
            say("Garage Aid, start recording")
            waitFor(30_000) { GarageAidRuntime.state.value.activity == InteractionActivity.RECORDING }
            android.util.Log.i("GarageAidInteractionTest", "Video recording started")
            val recording = context.getSystemService(android.media.AudioManager::class.java).activeRecordingConfigurations.filter { it.clientAudioSessionId > 0 }
            assertEquals("GarageAid must own one microphone", 1, recording.size)
            say("Checking the alternator. Here is a red wire.")
            delay(2000); fixture!!.setSpeechRate(0.65f); say("Garage Aid, stop recording")
            waitFor(45_000) { GarageAidRuntime.state.value.media.any { it.type == "video" } }
            val video = GarageAidRuntime.state.value.media.first { it.type == "video" }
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
            assertFalse("No part of the control may remain: $cleanedWords", Regex("(?:garage aid|garage aid|stop|recording)").containsMatchIn(cleanedWords))
            val preparationClient = BackendClient(prefs)
            try {
                prefs.transcriptionEngine = TranscriptionEngine.VOSK
                val prepared = MediaAttachments.prepare(context, video, prefs, preparationClient)
                assertTrue(prepared.getJSONArray("frames").length() in 1..12)
                assertTrue(prepared.getString("transcript").contains("alternator"))
                assertFalse(prepared.getString("transcript").contains("stop"))
            } finally { prefs.transcriptionEngine = TranscriptionEngine.OPENAI; preparationClient.close() }
            assertFalse(File(File(video.path).parentFile, "microphone.pcm").exists()); assertFalse(File(File(video.path).parentFile, "video.mp4").exists())
            // A second clip deliberately separates GarageAid from the rest of the command.
            fixture!!.setSpeechRate(0.85f)
            say("Garage Aid, start recording")
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.RECORDING }
            say("Checking the red alternator wire")
            delay(2000); say("Garage Aid"); delay(2400); say("stop recording")
            waitFor(45_000) { GarageAidRuntime.state.value.media.count { it.type == "video" } == 2 }
            val slowVideo = GarageAidRuntime.state.value.media.first { it.type == "video" }
            val slowPcm = MediaAttachments.decodeAudio(slowVideo.path)
            val slowWords = Model(VoiceEngine.unpackModel(context)).use { transcribePcm(it, slowPcm) }
            assertFalse("Slow command, including GarageAid, must be removed: $slowWords", Regex("(?:garage aid|garage aid|stop|recording)").containsMatchIn(slowWords))
            command("Garage Aid, sleep"); waitFor { GarageAidRuntime.state.value.mode == ListeningMode.ASLEEP }; assertEquals(selected, GarageAidRuntime.state.value.selectedDialog)
            stop(); waitFor { !GarageAidRuntime.state.value.running }; delay(500)
            LocalLibrary(context, prefs).use { local ->
                assertEquals(3, local.index.media().size)
                val pending = LibraryDatabase.Media().apply { id = java.util.UUID.randomUUID().toString(); path = File(local.root, "$id/raw.mp4").absolutePath; status = "processing" }
                File(pending.path).parentFile!!.mkdirs(); File(pending.path).writeText("raw secret"); local.index.save(pending)
                local.recover(); assertNull(local.index.media(pending.id)); assertFalse(File(pending.path).exists())
                local.index.media().forEach { local.deleteMedia(it.id) }; local.index.sessions().forEach { local.deleteSession(it.id) }
            }
        } finally {
            fixture?.shutdown(); stop(); delay(1000); volume(oldVolume); GarageAidRuntime.voiceDiagnostics = null
            prefs.serverUrl = oldUrl; prefs.token = oldToken; prefs.source = oldSource; prefs.videoSource = oldVideoSource; prefs.wanted = oldWanted; prefs.selectedDialog = oldSelected; prefs.selectionRevision = maxOf(oldRevision, prefs.selectionRevision + 1); prefs.transcriptionEngine = oldEngine
            GarageAidRuntime.state.value = GarageAidState(needsResume = true, status = "Test finished. Tap Continue")
        }
    }
}
