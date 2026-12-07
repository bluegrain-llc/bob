package com.bluegrain.garageaid

import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.vosk.Model
import java.util.Locale
import java.util.UUID

/** Live model-selected tools, actual acoustic input, CameraX and shared microphone. */
class ModelCaptureDeviceTest {
    @Test fun modelTakesPhotoAndControlsVideo() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidModelCaptureE2E") == "true")
        // Isolate camera/model compatibility when speaker-loop acoustic input fails.
        // This explicit mode makes no claim about wake/dictation or voice-stop cleanup.
        val typedInput = InstrumentationRegistry.getArguments().getString("garageaidModelCaptureTyped") == "true"
        val humanInput = InstrumentationRegistry.getArguments().getString("garageaidModelCaptureHuman") == "true"
        require(!typedInput || !humanInput) { "Choose typed or human input, not both" }
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val testSource = InstrumentationRegistry.getArguments().getString("garageaidTestSource") ?: "camera:0"
        if (testSource.startsWith("headset:")) {
            org.junit.Assume.assumeTrue("Headset support is parked", BuildConfig.HEADSET_ENABLED)
            org.junit.Assume.assumeTrue("Headset fixture requires Bluetooth enabled",
                context.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter?.isEnabled == true)
        }
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val oldUrl = prefs.serverUrl; val oldToken = prefs.token; val oldSource = prefs.source; val oldVideoSource = prefs.videoSource
        val oldSelection = prefs.selectedDialog; val oldRevision = prefs.selectionRevision
        val oldWanted = prefs.wanted; val oldEngine = prefs.transcriptionEngine
        val manager = context.getSystemService(AudioManager::class.java)
        val photoReuseOnly = InstrumentationRegistry.getArguments().getString("garageaidPhotoReuseOnly") == "true"
        val oldMicrophoneMute = manager.isMicrophoneMute
        var fixtureMuted = false
        fun microphoneMute(value: Boolean) {
            instrumentation.uiAutomation.adoptShellPermissionIdentity(android.Manifest.permission.MODIFY_AUDIO_SETTINGS)
            try { manager.isMicrophoneMute = value } finally { instrumentation.uiAutomation.dropShellPermissionIdentity() }
        }
        val networkManager = context.getSystemService(android.net.ConnectivityManager::class.java)
        val initialNetwork = networkManager.activeNetwork
        val oldVolume = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        fun volume(value: Int) { android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd media_session volume --stream 3 --set $value")).use { it.readBytes() } }
        fun command(text: String) { context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text)) }
        suspend fun waitFor(timeout: Long = 160_000, predicate: () -> Boolean) {
            try { withTimeout(timeout) { while (!predicate()) delay(100) } }
            catch (e: TimeoutCancellationException) { throw AssertionError("${GarageAidRuntime.state.value.status}; heard=${GarageAidRuntime.state.value.transcript}; answer=${GarageAidRuntime.state.value.answer}", e) }
        }
        context.stopService(Intent(context, GarageAidService::class.java)); delay(1000)
        // USB-connected replacement phones can use adb reverse before Tailscale setup.
        prefs.serverUrl = InstrumentationRegistry.getArguments().getString("garageaidTestServerUrl") ?: BuildConfig.DEFAULT_SERVER_URL
        prefs.token = BuildConfig.DEFAULT_BEARER_TOKEN
        val before = LocalLibrary(context, prefs).use { it.index.sessions().map { s -> s.id }.toSet() }
        val beforeMedia = LocalLibrary(context, prefs).use { it.index.media().map { m -> m.id }.toSet() }
        val client = BackendClient(prefs)
        var fixture: TextToSpeech? = null
        try {
            // This variant tests typed model/image behavior. Ambient speech must
            // not create unrelated turns or interrupt its capture commands.
            if (typedInput && photoReuseOnly) {
                fixtureMuted = true; microphoneMute(true)
                assertTrue("Typed photo fixture requires a muted microphone", manager.isMicrophoneMute)
            }
            prefs.source = testSource; prefs.videoSource = prefs.source.takeIf { it.startsWith("camera:") }.orEmpty(); prefs.selectedDialog = null; prefs.wanted = true; prefs.transcriptionEngine = TranscriptionEngine.VOSK
            GarageAidRuntime.voiceDiagnostics = { android.util.Log.i("GarageAidModelCaptureVoice", it) }
            GarageAidRuntime.state.value = GarageAidState()
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitFor(45_000) { GarageAidRuntime.state.value.status.startsWith("Asleep") }
            volume(12)
            val ready = CompletableDeferred<Int>()
            withContext(Dispatchers.Main) { fixture = TextToSpeech(context) { ready.complete(it) } }
            assertEquals(TextToSpeech.SUCCESS, withTimeout(15_000) { ready.await() })
            fixture!!.language = Locale.forLanguageTag("en-US")
            fixture!!.voices.firstOrNull { it.locale.language == "en" && !it.isNetworkConnectionRequired }?.let { fixture!!.voice = it }
            fixture!!.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            fixture!!.setSpeechRate(0.85f)
            suspend fun say(text: String) {
                val done = CompletableDeferred<Unit>()
                fixture!!.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { done.complete(Unit) }
                    @Deprecated("Android callback") override fun onError(id: String?) { done.completeExceptionally(IllegalStateException("Fixture TTS failed")) }
                })
                assertEquals(TextToSpeech.SUCCESS, fixture!!.speak(text, TextToSpeech.QUEUE_FLUSH, null, "model-capture-fixture"))
                withTimeout(30_000) { done.await() }
            }
            // Warm the fixture's audio output without waking or capturing.
            if (!typedInput && !humanInput) { say("Look at what is in front of the camera"); delay(2000) }
            assertEquals(ListeningMode.ASLEEP, GarageAidRuntime.state.value.mode)
            assertTrue(GarageAidRuntime.state.value.media.none { it.id !in beforeMedia })
            if (humanInput) android.util.Log.i("GarageAidModelCaptureVoice", "HUMAN READY: say wake phrase followed by a visual question; no audio saved")
            else if (typedInput) command("Garage Aid, wake up") else say("Garage Aid, wake up")
            waitFor(if (humanInput) 180_000 else 20_000) { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE }
            if (photoReuseOnly) {
                command("Garage Aid, take a photo")
                waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.media.any { it.id !in beforeMedia && it.type == "photo" } }
                val existing = GarageAidRuntime.state.value.media.single { it.id !in beforeMedia && it.type == "photo" }
                val originalHash = java.security.MessageDigest.getInstance("SHA-256").digest(java.io.File(existing.path).readBytes()).toList()
                var replies = GarageAidRuntime.state.value.history.count { it.role == "assistant" }
                for (followup in listOf("What is in the photo you just took?", "Describe the visible colors and shapes in more detail", "Garage Aid, look at this photo again and describe it")) {
                    assertNull("Photo questions must reach the model", CommandRouter.route(followup, true))
                    command(followup)
                    waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.history.count { it.role == "assistant" } > replies }
                    replies = GarageAidRuntime.state.value.history.count { it.role == "assistant" }
                    val photos = GarageAidRuntime.state.value.media.filter { it.id !in beforeMedia && it.type == "photo" }
                    assertEquals("Follow-up must not trigger another shutter: $followup", listOf(existing.id), photos.map { it.id })
                    val questionRow = GarageAidRuntime.state.value.history.last { it.role == "user" }
                    assertTrue("The model must receive the existing image", JSONArray(questionRow.attachments).strings().contains(existing.id))
                    assertEquals(originalHash, java.security.MessageDigest.getInstance("SHA-256").digest(java.io.File(existing.path).readBytes()).toList())
                }
                command("Take a new photo of what is in front of the camera and describe it")
                waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.history.count { it.role == "assistant" } > replies && GarageAidRuntime.state.value.media.count { it.id !in beforeMedia && it.type == "photo" } == 2 }
                val fresh = GarageAidRuntime.state.value.media.first { it.id !in beforeMedia && it.type == "photo" && it.id != existing.id }
                assertTrue(JSONArray(GarageAidRuntime.state.value.history.last { it.role == "user" }.attachments).strings().contains(fresh.id))
                assertEquals(initialNetwork, networkManager.activeNetwork)
                java.io.File(context.filesDir, "photo-reuse-model.json").writeText(JSONObject()
                    .put("status", "passed").put("local_photos", 1).put("followup_questions", 3)
                    .put("extra_photos_during_followups", 0).put("same_photo_attached_to_all_questions", true)
                    .put("original_photo_unchanged", true).put("explicit_fresh_request_captures_new_photo", true)
                    .put("active_network_unchanged", true).toString())
                command("Garage Aid, sleep"); waitFor { GarageAidRuntime.state.value.mode == ListeningMode.ASLEEP }
                return@runBlocking
            }
            val question = "Look at what I am pointing to. What is in front of the camera?"
            assertNull("This must reach the model, not the local shortcut", CommandRouter.route(question, true))
            if (!humanInput) { if (typedInput) command(question) else say(question) }
            waitFor { GarageAidRuntime.state.value.media.any { it.id !in beforeMedia && it.type == "photo" } && GarageAidRuntime.state.value.history.any { it.role == "assistant" } && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            val photo = GarageAidRuntime.state.value.media.first { it.id !in beforeMedia && it.type == "photo" }
            assertEquals("ready", photo.status)
            assertTrue(GarageAidRuntime.state.value.history.first { it.role == "user" }.attachments.contains(photo.id))
            assertTrue(GarageAidRuntime.state.value.answer.isNotBlank())
            // This follow-up used to replay the old receipt without any image.
            // It must reach the model and acquire a distinct, attached photo.
            val again = "Look again"
            assertNull(CommandRouter.route(again, true))
            var replies = GarageAidRuntime.state.value.history.count { it.role == "assistant" }
            command(again)
            waitFor { GarageAidRuntime.state.value.media.any { it.id !in beforeMedia && it.type == "photo" && it.id != photo.id }
                && GarageAidRuntime.state.value.history.count { it.role == "assistant" } > replies && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            val secondPhoto = GarageAidRuntime.state.value.media.first { it.id !in beforeMedia && it.type == "photo" && it.id != photo.id }
            assertTrue(secondPhoto.created > photo.created)
            assertTrue(GarageAidRuntime.state.value.history.last { it.role == "user" }.attachments.contains(secondPhoto.id))
            assertTrue(GarageAidRuntime.state.value.answer.isNotBlank())
            if (prefs.source.startsWith("headset:")) {
                assertEquals(320, photo.width); assertEquals(180, photo.height)
                assertEquals(320, secondPhoto.width); assertEquals(180, secondPhoto.height)
                val videosBefore = GarageAidRuntime.state.value.media.count { it.type == "video" }
                command("Garage Aid, start recording")
                waitFor(10_000) { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.status.contains("Video is disabled") }
                assertEquals(videosBefore, GarageAidRuntime.state.value.media.count { it.type == "video" })
                val photosBefore = GarageAidRuntime.state.value.media.filter { it.type == "photo" }.map { it.id }.toSet()
                command("Garage Aid, take a photo")
                waitFor(30_000) { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.media.any { it.type == "photo" && it.id !in photosBefore } }
                val localPhoto = GarageAidRuntime.state.value.media.single { it.type == "photo" && it.id !in photosBefore }
                assertEquals(320, localPhoto.width); assertEquals(180, localPhoto.height)
                assertNotNull("Wi-Fi must be connected before this live test", initialNetwork)
                assertEquals("Bluetooth photo capture must leave the phone's network alone", initialNetwork, networkManager.activeNetwork)
                java.io.File(context.filesDir, "headset-model.json").writeText(JSONObject()
                    .put("model_photos", 2).put("local_photos", 1).put("width", photo.width).put("height", photo.height)
                    .put("distinct_model_photos", true).put("headset_video_rejected", true).put("active_network_unchanged", true).toString())
                command("Garage Aid, sleep"); waitFor { GarageAidRuntime.state.value.mode == ListeningMode.ASLEEP }
                return@runBlocking
            }
            val start = "Record a video with audio so I can show the engine running"
            assertNull(CommandRouter.route(start, true))
            replies = GarageAidRuntime.state.value.history.count { it.role == "assistant" }
            command(start)
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.RECORDING && GarageAidRuntime.state.value.history.count { it.role == "assistant" } > replies }
            assertEquals("GarageAid must retain exactly one phone microphone owner", 1, manager.activeRecordingConfigurations.count { it.clientAudioSessionId > 0 })
            delay(1500)
            val stop = "Stop recording and save the video"
            assertNull(CommandRouter.route(stop, true))
            replies = GarageAidRuntime.state.value.history.count { it.role == "assistant" }
            command(stop)
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.history.count { it.role == "assistant" } > replies && GarageAidRuntime.state.value.media.any { it.id !in beforeMedia && it.type == "video" } }
            val video = GarageAidRuntime.state.value.media.first { it.id !in beforeMedia && it.type == "video" }
            assertEquals("ready", video.status)
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(video.path)
                val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
                assertTrue(tracks.contains("video/avc")); assertTrue(tracks.contains("audio/mp4a-latm"))
            } finally { extractor.release() }
            if (typedInput || humanInput) {
                // The human variant verifies acoustic wake/question and normal
                // post-answer capture controls, not an acoustic stop command.
                command("Garage Aid, sleep"); waitFor { GarageAidRuntime.state.value.mode == ListeningMode.ASLEEP }
                return@runBlocking
            }
            // Model-started recording still accepts the existing offline voice stop.
            command(start)
            waitFor { GarageAidRuntime.state.value.status.startsWith("Recording video with audio") }
            say("Checking the alternator here is a red wire"); delay(2000); say("Garage Aid, stop recording")
            waitFor(45_000) { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.media.count { it.id !in beforeMedia && it.type == "video" } == 2 }
            val spokenStopVideo = GarageAidRuntime.state.value.media.first { it.id !in beforeMedia && it.type == "video" }
            assertTrue(spokenStopVideo.mutedFrom >= 0)
            val cleaned = Model(VoiceEngine.unpackModel(context)).use { transcribePcm(it, MediaAttachments.decodeAudio(spokenStopVideo.path)) }
            assertTrue("Earlier narration must remain: $cleaned", cleaned.contains("alternator"))
            assertFalse(cleaned, Regex("(?:garage aid|garage aid|stop|recording)").containsMatchIn(cleaned))
            command("Garage Aid, sleep"); waitFor { GarageAidRuntime.state.value.mode == ListeningMode.ASLEEP }
        } finally {
            try {
                fixture?.shutdown(); GarageAidRuntime.voiceDiagnostics = null
                // Stop the real service before deleting its fixture dialog. Otherwise
                // listening/preparation can still save or select that deleted dialog.
                context.stopService(Intent(context, GarageAidService::class.java))
                withTimeout(10_000) { while (GarageAidRuntime.state.value.running) delay(20) }
                val selected = prefs.selectedDialog
                val revision = prefs.selectionRevision + 1; prefs.selectionRevision = revision
                val created = LocalLibrary(context, prefs).use { it.index.sessions().map { s -> s.id }.filter { it !in before } }
                if (selected != null && created.isNotEmpty()) runCatching {
                    client.event("sleep", selected, revision)
                    fun body(name: String, args: JSONObject, text: String) = JSONObject().put("id", UUID.randomUUID().toString()).put("device_id", prefs.deviceId).put("session_id", selected).put("revision", revision).put("name", name).put("arguments", args).put("text", text).put("expires_at", System.currentTimeMillis() / 1000 + 30)
                    val preview = JSONObject(client.json("/v1/tools", body("sessions.delete_preview", JSONObject().put("ids", JSONArray(created)), "Delete test dialogs")))
                    client.json("/v1/tools", body("sessions.delete_confirm", JSONObject().put("confirmation_id", preview.getString("confirmation_id")), "Confirm deletion"))
                }
                LocalLibrary(context, prefs).use { local -> created.forEach { local.deleteSession(it) }; local.index.media().filter { it.id !in beforeMedia }.forEach { local.deleteMedia(it.id) } }
                client.close(); volume(oldVolume)
                prefs.serverUrl = oldUrl; prefs.token = oldToken; prefs.source = oldSource; prefs.videoSource = oldVideoSource
                prefs.selectedDialog = LocalLibrary(context, prefs).use { local -> oldSelection?.takeIf { local.index.session(it) != null && it !in created } }
                prefs.selectionRevision = maxOf(oldRevision, revision + 1); prefs.wanted = oldWanted; prefs.transcriptionEngine = oldEngine
                GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            } finally {
                if (fixtureMuted) microphoneMute(oldMicrophoneMute)
            }
        }
    }
}
