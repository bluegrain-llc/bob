package com.bluegrain.garageaid

import android.content.Intent
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.Locale

/** Coordinator and real Android sockets, isolated from the production account. */
class WakePreparationDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun command(text: String) {
        context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text))
    }
    private suspend fun waitFor(check: () -> Boolean) = withTimeout(30_000) { while (!check()) delay(20) }
    private suspend fun stopped() {
        context.stopService(Intent(context, GarageAidService::class.java))
        waitFor { !GarageAidRuntime.state.value.running }; delay(500)
    }
    private suspend fun fixture(holdSession: Boolean = false, failFirstSession: Boolean = false, deleteAfterFirstTurn: Boolean = false, deleteOnFirstSelection: Boolean = false,
        block: suspend (MockWebServer, Channel<Long>, CopyOnWriteArrayList<JSONObject>, CountDownLatch) -> Unit) {
        stopped()
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val oldUrl = prefs.serverUrl; val oldToken = prefs.token; val oldWanted = prefs.wanted
        val oldSelected = prefs.selectedDialog; val oldRevision = prefs.selectionRevision
        val oldEngine = prefs.transcriptionEngine
        val server = MockWebServer()
        val turns = Channel<Long>(8)
        val events = CopyOnWriteArrayList<JSONObject>()
        val sessionGate = CountDownLatch(1)
        val sessions = AtomicInteger()
        val deletedSession = AtomicReference<String?>(null)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/socket" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = JSONObject(text)
                        if (frame.getString("type") != "turn") return
                        check(turns.trySend(SystemClock.elapsedRealtimeNanos()).isSuccess)
                        val payload = frame.getJSONObject("request")
                        if (payload.getString("session_id") == deletedSession.get()) {
                            webSocket.send(JSONObject().put("type", "error").put("request_id", payload.getString("id"))
                                .put("error", JSONObject().put("code", "session_not_found").put("message", "Dialog deleted on the server")).toString())
                            return
                        }
                        webSocket.send(JSONObject().put("type", "result").put("request_id", payload.getString("id"))
                            .put("response", JSONObject().put("request_id", payload.getString("id"))
                                .put("session_id", payload.getString("session_id")).put("revision", payload.getLong("revision"))
                                .put("transcript", payload.getString("text")).put("answer", "Four")).toString())
                        if (deleteAfterFirstTurn) deletedSession.compareAndSet(null, payload.getString("session_id"))
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                })
                "/v1/sessions" -> {
                    if (holdSession) check(sessionGate.await(15, TimeUnit.SECONDS))
                    val failed = failFirstSession && sessions.incrementAndGet() == 1
                    MockResponse().setResponseCode(if (failed) 503 else 200).setBody("{}").setBodyDelay(250, TimeUnit.MILLISECONDS)
                }
                "/v1/device-events" -> {
                    val event = JSONObject(request.body.readUtf8()); events.add(event)
                    if (deleteOnFirstSelection && event.getString("kind") == "select") deletedSession.compareAndSet(null, event.getString("selected_session_id"))
                    if (event.optString("selected_session_id") == deletedSession.get()) MockResponse().setResponseCode(404)
                        .setBody("""{"error":{"code":"session_not_found","message":"Dialog deleted on the server"}}""")
                    else MockResponse().setBody("{}").setBodyDelay(250, TimeUnit.MILLISECONDS)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            prefs.serverUrl = server.url("/").toString(); prefs.token = "wake-preparation-fixture-only"
            prefs.wanted = true; prefs.selectedDialog = null; prefs.transcriptionEngine = TranscriptionEngine.VOSK
            GarageAidRuntime.state.value = GarageAidState()
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            waitFor { GarageAidRuntime.state.value.running && GarageAidRuntime.state.value.status.startsWith("Asleep") }
            assertEquals("Asleep startup must not connect", 0, server.requestCount)
            block(server, turns, events, sessionGate)
        } finally {
            sessionGate.countDown(); stopped()
            LocalLibrary(context, prefs).use { local -> local.index.sessions().forEach { local.deleteSession(it.id) } }
            prefs.serverUrl = oldUrl; prefs.token = oldToken; prefs.wanted = oldWanted; prefs.selectedDialog = oldSelected
            prefs.selectionRevision = maxOf(oldRevision, prefs.selectionRevision + 1); prefs.transcriptionEngine = oldEngine
            turns.close(); server.close()
        }
    }
    @Test fun deletedSelectionDuringWakeCanRecoverWithoutRestart() = runBlocking {
        fixture(deleteOnFirstSelection = true) { _, turns, events, _ ->
            command("Garage Aid, wake up")
            waitFor { events.isNotEmpty() && GarageAidRuntime.state.value.selectedDialog == null }
            assertTrue(GarageAidRuntime.state.value.status.contains("deleted"))
            assertEquals(ListeningMode.AWAKE, GarageAidRuntime.state.value.mode)
            assertTrue(turns.tryReceive().isFailure)
            command("What is two plus two?")
            turns.receive()
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.history.any { it.role == "assistant" } }
        }
    }
    /** Explicit repair check: preserves the owner's archived dialog and recovered selection. */
    @Test fun installedDeletedDialogRecoversAndAnswersLiveQuestion() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidSelectionRecoveryLive") == "true")
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val deleted = checkNotNull(prefs.selectedDialog)
        val expectDeleted = InstrumentationRegistry.getArguments().getString("garageaidExpectDeletedSelection", "true") == "true"
        val before = LocalLibrary(context, prefs).use { it.index.messages(deleted).size }
        assertTrue(before > 0)
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor { GarageAidRuntime.state.value.running && GarageAidRuntime.state.value.status.startsWith("Asleep") }
        command("Garage Aid, wake up")
        if (expectDeleted) {
            waitFor { GarageAidRuntime.state.value.selectedDialog == null && GarageAidRuntime.state.value.status.contains("deleted") }
            LocalLibrary(context, prefs).use { local ->
                assertEquals(before, local.index.messages(deleted).size)
                assertTrue(local.index.session(deleted)!!.closed)
            }
        } else {
            waitFor { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE }
        }
        val replies = GarageAidRuntime.state.value.history.count { it.role == "assistant" }
        command("What is two plus two? Answer with one number.")
        withTimeout(150_000) { while (GarageAidRuntime.state.value.activity != InteractionActivity.IDLE || GarageAidRuntime.state.value.history.count { it.role == "assistant" } <= replies) delay(100) }
        if (expectDeleted) assertNotEquals(deleted, GarageAidRuntime.state.value.selectedDialog)
        else assertEquals(deleted, GarageAidRuntime.state.value.selectedDialog)
        assertTrue(GarageAidRuntime.state.value.answer.contains("4") || GarageAidRuntime.state.value.answer.contains("Four", true))
        command("Garage Aid, sleep")
        waitFor { GarageAidRuntime.state.value.mode == ListeningMode.ASLEEP }
    }
    @Test fun deletedCachedSelectionPreservesDraftAndNextQuestionStartsNewDialog() = runBlocking {
        fixture(deleteAfterFirstTurn = true) { _, turns, events, _ ->
            command("Garage Aid, wake up")
            waitFor { events.any { it.getString("kind") == "select" } }
            command("What is two plus two?")
            turns.receive()
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.history.any { it.role == "assistant" } }
            val deleted = GarageAidRuntime.state.value.selectedDialog!!
            command("Repeat the answer")
            turns.receive()
            waitFor { GarageAidRuntime.state.value.selectedDialog == null && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            assertTrue(GarageAidRuntime.state.value.status.contains("deleted"))
            LocalLibrary(context, GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }).use { local ->
                assertTrue(local.index.session(deleted)!!.closed)
                assertTrue(local.index.messages(deleted).any { it.text == "Repeat the answer" && it.status == "draft" })
                assertTrue(local.index.messages(deleted).any { it.role == "assistant" })
            }
            // The failed question was not replayed; only this explicit question sends.
            assertTrue(turns.tryReceive().isFailure)
            command("What is two plus two?")
            turns.receive()
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.history.any { it.role == "assistant" } }
            assertNotEquals(deleted, GarageAidRuntime.state.value.selectedDialog)
        }
    }
    @Test fun prepareWhileSpeakingRemovesFirstTurnSyncWait() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidWakePreparation") == "true")
        val expectPrepared = InstrumentationRegistry.getArguments().getString("garageaidExpectPrepared", "true") == "true"
        repeat(3) { sample -> fixture { _, turns, events, _ ->
            command("Garage Aid, wake up")
            waitFor { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE }
            // Fixed speaking interval, identical before/after; no model or camera is involved.
            delay(1500)
            assertEquals(expectPrepared, events.any { it.getString("kind") == "select" })
            val started = SystemClock.elapsedRealtimeNanos()
            command("What is two plus two?")
            val received = withTimeout(10_000) { turns.receive() }
            android.util.Log.i("GarageAidWakePreparation", "prepared=$expectPrepared sample=$sample submit_to_model_ms=${(received - started) / 1_000_000}")
            waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.history.any { it.role == "assistant" } }
            assertEquals(1, events.count { it.getString("kind") == "select" })
            assertNull(GarageAidRuntime.state.value.preview)
        } }
    }
    @Test fun sleepInvalidatesPreparationDuringSessionCreation() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidWakePreparation") == "true")
        fixture(holdSession = true) { server, turns, events, sessionGate ->
            command("Garage Aid, wake up")
            waitFor { server.requestCount >= 2 } // socket + held session request
            command("Garage Aid, sleep")
            waitFor { GarageAidRuntime.state.value.mode == ListeningMode.ASLEEP }
            val revision = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.selectionRevision
            sessionGate.countDown()
            waitFor { events.any { it.getString("kind") == "sleep" } }
            delay(500)
            assertFalse("Stale preparation must not select after sleep", events.any { it.getString("kind") == "select" })
            assertTrue(events.all { it.getLong("revision") == revision })
            assertTrue(turns.tryReceive().isFailure)
            assertEquals(ListeningMode.ASLEEP, GarageAidRuntime.state.value.mode)
        }
    }
    @Test fun wakePlusQuestionJoinsPreparationWithoutDuplicateSelection() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidWakePreparation") == "true")
        fixture(holdSession = true) { server, turns, events, sessionGate ->
            command("Garage Aid, wake up, what is two plus two?")
            waitFor { server.requestCount >= 2 && GarageAidRuntime.state.value.activity == InteractionActivity.THINKING }
            assertTrue(turns.tryReceive().isFailure)
            sessionGate.countDown()
            withTimeout(10_000) { turns.receive() }
            waitFor { GarageAidRuntime.state.value.history.any { it.role == "assistant" } }
            assertEquals(1, events.count { it.getString("kind") == "select" })
            assertTrue(GarageAidRuntime.state.value.history.first { it.role == "user" }.text.contains("two plus two"))
        }
    }
    @Test fun failedPreparationCanSynchronizeOnExplicitQuestion() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidWakePreparation") == "true")
        fixture(failFirstSession = true) { server, turns, events, _ ->
            command("Garage Aid, wake up")
            waitFor { server.requestCount >= 2 }
            delay(500)
            assertTrue(events.isEmpty()); assertTrue(turns.tryReceive().isFailure)
            assertEquals(InteractionActivity.IDLE, GarageAidRuntime.state.value.activity)
            command("What is two plus two?")
            withTimeout(10_000) { turns.receive() }
            waitFor { GarageAidRuntime.state.value.history.any { it.role == "assistant" } }
            assertEquals(1, events.count { it.getString("kind") == "select" })
        }
    }
    @Test fun preparationTimeoutReleasesSynchronizationForNextQuestion() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidWakePreparation") == "true")
        fixture(holdSession = true) { server, turns, events, sessionGate ->
            command("Garage Aid, wake up")
            waitFor { server.requestCount >= 2 }
            delay(5500)
            command("What is two plus two?")
            // The original response is still held. A new request proves that
            // preparation released the mutex instead of keeping the turn queued.
            waitFor { server.requestCount >= 3 }
            assertTrue(events.isEmpty()); assertTrue(turns.tryReceive().isFailure)
            sessionGate.countDown()
            withTimeout(10_000) { turns.receive() }
            waitFor { GarageAidRuntime.state.value.history.any { it.role == "assistant" } }
            assertEquals(1, events.count { it.getString("kind") == "select" })
        }
    }
    @Test fun switchingDialogsCancelsHeldPreparation() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidWakePreparation") == "true")
        fixture(holdSession = true) { server, turns, events, sessionGate ->
            command("Garage Aid, wake up")
            waitFor { server.requestCount >= 2 }
            val previous = GarageAidRuntime.state.value.selectedDialog
            command("Start a new dialog about brakes")
            waitFor { GarageAidRuntime.state.value.selectedDialog != previous && server.requestCount >= 3 }
            val selected = GarageAidRuntime.state.value.selectedDialog
            val revision = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }.selectionRevision
            sessionGate.countDown()
            waitFor { events.any { it.getString("kind") == "select" } }
            delay(500)
            assertTrue(events.all { it.getLong("revision") == revision && it.getString("selected_session_id") == selected })
            assertTrue(turns.tryReceive().isFailure)
            assertEquals(selected, GarageAidRuntime.state.value.selectedDialog)
        }
    }
    @Test fun newDialogResumesOrdinaryMicrophoneInput() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidWakePreparation") == "true")
        fixture { _, turns, _, _ ->
            val manager = context.getSystemService(android.media.AudioManager::class.java)
            val oldVolume = manager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            fun volume(value: Int) {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd media_session volume --stream 3 --set $value")).use { it.readBytes() }
            }
            var speaker: TextToSpeech? = null
            try {
                command("Garage Aid, wake up"); waitFor { GarageAidRuntime.state.value.mode == ListeningMode.AWAKE }
                val previous = GarageAidRuntime.state.value.selectedDialog
                command("Start a new dialog about brakes")
                waitFor { GarageAidRuntime.state.value.selectedDialog != previous && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
                val ready = CompletableDeferred<Int>()
                withContext(Dispatchers.Main) { speaker = TextToSpeech(context) { ready.complete(it) } }
                assertEquals(TextToSpeech.SUCCESS, withTimeout(15_000) { ready.await() })
                speaker!!.language = Locale.forLanguageTag("en-US")
                speaker!!.voices.firstOrNull { it.locale.language == "en" && !it.isNetworkConnectionRequired }?.let { speaker!!.voice = it }
                speaker!!.setSpeechRate(0.85f)
                speaker!!.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                volume(12)
                val done = CompletableDeferred<Unit>()
                speaker!!.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { done.complete(Unit) }
                    @Deprecated("Android callback") override fun onError(id: String?) { done.completeExceptionally(IllegalStateException("TTS failed")) }
                })
                assertEquals(TextToSpeech.SUCCESS, speaker!!.speak("What is two plus two?", TextToSpeech.QUEUE_FLUSH, null, "resume-fixture"))
                withTimeout(20_000) { done.await(); turns.receive() }
                waitFor { GarageAidRuntime.state.value.history.any { it.role == "assistant" } }
                assertTrue(GarageAidRuntime.state.value.history.first { it.role == "user" }.text.contains("two plus two"))
            } finally { speaker?.shutdown(); volume(oldVolume) }
        }
    }
}
