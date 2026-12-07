package dev.bob.assistant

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
        context.startService(Intent(context, BobService::class.java).setAction(BobService.COMMAND).putExtra(BobService.TEXT, text))
    }
    private suspend fun waitFor(check: () -> Boolean) = withTimeout(30_000) { while (!check()) delay(20) }
    private suspend fun stopped() {
        context.stopService(Intent(context, BobService::class.java))
        waitFor { !BobRuntime.state.value.running }; delay(500)
    }
    private suspend fun fixture(holdSession: Boolean = false, failFirstSession: Boolean = false, deleteAfterFirstTurn: Boolean = false, deleteOnFirstSelection: Boolean = false,
        block: suspend (MockWebServer, Channel<Long>, CopyOnWriteArrayList<JSONObject>, CountDownLatch) -> Unit) {
        stopped()
        val prefs = BobPreferences(context)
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
                                .put("error", JSONObject().put("code", "session_not_found").put("message", "Диалог удалён на сервере")).toString())
                            return
                        }
                        webSocket.send(JSONObject().put("type", "result").put("request_id", payload.getString("id"))
                            .put("response", JSONObject().put("request_id", payload.getString("id"))
                                .put("session_id", payload.getString("session_id")).put("revision", payload.getLong("revision"))
                                .put("transcript", payload.getString("text")).put("answer", "Четыре")).toString())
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
                        .setBody("""{"error":{"code":"session_not_found","message":"Диалог удалён на сервере"}}""")
                    else MockResponse().setBody("{}").setBodyDelay(250, TimeUnit.MILLISECONDS)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            prefs.serverUrl = server.url("/").toString(); prefs.token = "wake-preparation-fixture-only"
            prefs.wanted = true; prefs.selectedDialog = null; prefs.transcriptionEngine = TranscriptionEngine.VOSK
            BobRuntime.state.value = BobState()
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            waitFor { BobRuntime.state.value.running && BobRuntime.state.value.status.startsWith("Спит") }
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
            command("Боб, проснись")
            waitFor { events.isNotEmpty() && BobRuntime.state.value.selectedDialog == null }
            assertTrue(BobRuntime.state.value.status.contains("удалён"))
            assertEquals(ListeningMode.AWAKE, BobRuntime.state.value.mode)
            assertTrue(turns.tryReceive().isFailure)
            command("Сколько будет два плюс два?")
            turns.receive()
            waitFor { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.history.any { it.role == "assistant" } }
        }
    }
    /** Explicit repair check: preserves the owner's archived dialog and recovered selection. */
    @Test fun installedDeletedDialogRecoversAndAnswersLiveQuestion() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobSelectionRecoveryLive") == "true")
        val prefs = BobPreferences(context)
        val deleted = checkNotNull(prefs.selectedDialog)
        val expectDeleted = InstrumentationRegistry.getArguments().getString("bobExpectDeletedSelection", "true") == "true"
        val before = LocalLibrary(context, prefs).use { it.index.messages(deleted).size }
        assertTrue(before > 0)
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor { BobRuntime.state.value.running && BobRuntime.state.value.status.startsWith("Спит") }
        command("Боб, проснись")
        if (expectDeleted) {
            waitFor { BobRuntime.state.value.selectedDialog == null && BobRuntime.state.value.status.contains("удалён") }
            LocalLibrary(context, prefs).use { local ->
                assertEquals(before, local.index.messages(deleted).size)
                assertTrue(local.index.session(deleted)!!.closed)
            }
        } else {
            waitFor { BobRuntime.state.value.mode == ListeningMode.AWAKE }
        }
        val replies = BobRuntime.state.value.history.count { it.role == "assistant" }
        command("Сколько будет два плюс два? Ответь одним числом.")
        withTimeout(150_000) { while (BobRuntime.state.value.activity != InteractionActivity.IDLE || BobRuntime.state.value.history.count { it.role == "assistant" } <= replies) delay(100) }
        if (expectDeleted) assertNotEquals(deleted, BobRuntime.state.value.selectedDialog)
        else assertEquals(deleted, BobRuntime.state.value.selectedDialog)
        assertTrue(BobRuntime.state.value.answer.contains("4") || BobRuntime.state.value.answer.contains("Четыре", true))
        command("Боб, спи")
        waitFor { BobRuntime.state.value.mode == ListeningMode.ASLEEP }
    }
    @Test fun deletedCachedSelectionPreservesDraftAndNextQuestionStartsNewDialog() = runBlocking {
        fixture(deleteAfterFirstTurn = true) { _, turns, events, _ ->
            command("Боб, проснись")
            waitFor { events.any { it.getString("kind") == "select" } }
            command("Сколько будет два плюс два?")
            turns.receive()
            waitFor { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.history.any { it.role == "assistant" } }
            val deleted = BobRuntime.state.value.selectedDialog!!
            command("Повтори ответ")
            turns.receive()
            waitFor { BobRuntime.state.value.selectedDialog == null && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            assertTrue(BobRuntime.state.value.status.contains("удалён"))
            LocalLibrary(context, BobPreferences(context)).use { local ->
                assertTrue(local.index.session(deleted)!!.closed)
                assertTrue(local.index.messages(deleted).any { it.text == "Повтори ответ" && it.status == "draft" })
                assertTrue(local.index.messages(deleted).any { it.role == "assistant" })
            }
            // The failed question was not replayed; only this explicit question sends.
            assertTrue(turns.tryReceive().isFailure)
            command("Сколько будет два плюс два?")
            turns.receive()
            waitFor { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.history.any { it.role == "assistant" } }
            assertNotEquals(deleted, BobRuntime.state.value.selectedDialog)
        }
    }
    @Test fun prepareWhileSpeakingRemovesFirstTurnSyncWait() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobWakePreparation") == "true")
        val expectPrepared = InstrumentationRegistry.getArguments().getString("bobExpectPrepared", "true") == "true"
        repeat(3) { sample -> fixture { _, turns, events, _ ->
            command("Боб, проснись")
            waitFor { BobRuntime.state.value.mode == ListeningMode.AWAKE }
            // Fixed speaking interval, identical before/after; no model or camera is involved.
            delay(1500)
            assertEquals(expectPrepared, events.any { it.getString("kind") == "select" })
            val started = SystemClock.elapsedRealtimeNanos()
            command("Сколько будет два плюс два?")
            val received = withTimeout(10_000) { turns.receive() }
            android.util.Log.i("BobWakePreparation", "prepared=$expectPrepared sample=$sample submit_to_model_ms=${(received - started) / 1_000_000}")
            waitFor { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.history.any { it.role == "assistant" } }
            assertEquals(1, events.count { it.getString("kind") == "select" })
            assertNull(BobRuntime.state.value.preview)
        } }
    }
    @Test fun sleepInvalidatesPreparationDuringSessionCreation() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobWakePreparation") == "true")
        fixture(holdSession = true) { server, turns, events, sessionGate ->
            command("Боб, проснись")
            waitFor { server.requestCount >= 2 } // socket + held session request
            command("Боб, спи")
            waitFor { BobRuntime.state.value.mode == ListeningMode.ASLEEP }
            val revision = BobPreferences(context).selectionRevision
            sessionGate.countDown()
            waitFor { events.any { it.getString("kind") == "sleep" } }
            delay(500)
            assertFalse("Stale preparation must not select after sleep", events.any { it.getString("kind") == "select" })
            assertTrue(events.all { it.getLong("revision") == revision })
            assertTrue(turns.tryReceive().isFailure)
            assertEquals(ListeningMode.ASLEEP, BobRuntime.state.value.mode)
        }
    }
    @Test fun wakePlusQuestionJoinsPreparationWithoutDuplicateSelection() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobWakePreparation") == "true")
        fixture(holdSession = true) { server, turns, events, sessionGate ->
            command("Боб, проснись, сколько будет два плюс два?")
            waitFor { server.requestCount >= 2 && BobRuntime.state.value.activity == InteractionActivity.THINKING }
            assertTrue(turns.tryReceive().isFailure)
            sessionGate.countDown()
            withTimeout(10_000) { turns.receive() }
            waitFor { BobRuntime.state.value.history.any { it.role == "assistant" } }
            assertEquals(1, events.count { it.getString("kind") == "select" })
            assertTrue(BobRuntime.state.value.history.first { it.role == "user" }.text.contains("два плюс два"))
        }
    }
    @Test fun failedPreparationCanSynchronizeOnExplicitQuestion() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobWakePreparation") == "true")
        fixture(failFirstSession = true) { server, turns, events, _ ->
            command("Боб, проснись")
            waitFor { server.requestCount >= 2 }
            delay(500)
            assertTrue(events.isEmpty()); assertTrue(turns.tryReceive().isFailure)
            assertEquals(InteractionActivity.IDLE, BobRuntime.state.value.activity)
            command("Сколько будет два плюс два?")
            withTimeout(10_000) { turns.receive() }
            waitFor { BobRuntime.state.value.history.any { it.role == "assistant" } }
            assertEquals(1, events.count { it.getString("kind") == "select" })
        }
    }
    @Test fun preparationTimeoutReleasesSynchronizationForNextQuestion() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobWakePreparation") == "true")
        fixture(holdSession = true) { server, turns, events, sessionGate ->
            command("Боб, проснись")
            waitFor { server.requestCount >= 2 }
            delay(5500)
            command("Сколько будет два плюс два?")
            // The original response is still held. A new request proves that
            // preparation released the mutex instead of keeping the turn queued.
            waitFor { server.requestCount >= 3 }
            assertTrue(events.isEmpty()); assertTrue(turns.tryReceive().isFailure)
            sessionGate.countDown()
            withTimeout(10_000) { turns.receive() }
            waitFor { BobRuntime.state.value.history.any { it.role == "assistant" } }
            assertEquals(1, events.count { it.getString("kind") == "select" })
        }
    }
    @Test fun switchingDialogsCancelsHeldPreparation() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobWakePreparation") == "true")
        fixture(holdSession = true) { server, turns, events, sessionGate ->
            command("Боб, проснись")
            waitFor { server.requestCount >= 2 }
            val previous = BobRuntime.state.value.selectedDialog
            command("Начни новый диалог про тормоза")
            waitFor { BobRuntime.state.value.selectedDialog != previous && server.requestCount >= 3 }
            val selected = BobRuntime.state.value.selectedDialog
            val revision = BobPreferences(context).selectionRevision
            sessionGate.countDown()
            waitFor { events.any { it.getString("kind") == "select" } }
            delay(500)
            assertTrue(events.all { it.getLong("revision") == revision && it.getString("selected_session_id") == selected })
            assertTrue(turns.tryReceive().isFailure)
            assertEquals(selected, BobRuntime.state.value.selectedDialog)
        }
    }
    @Test fun newDialogResumesOrdinaryMicrophoneInput() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobWakePreparation") == "true")
        fixture { _, turns, _, _ ->
            val manager = context.getSystemService(android.media.AudioManager::class.java)
            val oldVolume = manager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            fun volume(value: Int) {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd media_session volume --stream 3 --set $value")).use { it.readBytes() }
            }
            var speaker: TextToSpeech? = null
            try {
                command("Боб, проснись"); waitFor { BobRuntime.state.value.mode == ListeningMode.AWAKE }
                val previous = BobRuntime.state.value.selectedDialog
                command("Начни новый диалог про тормоза")
                waitFor { BobRuntime.state.value.selectedDialog != previous && BobRuntime.state.value.activity == InteractionActivity.IDLE }
                val ready = CompletableDeferred<Int>()
                withContext(Dispatchers.Main) { speaker = TextToSpeech(context) { ready.complete(it) } }
                assertEquals(TextToSpeech.SUCCESS, withTimeout(15_000) { ready.await() })
                speaker!!.language = Locale.forLanguageTag("ru-RU")
                speaker!!.voices.firstOrNull { it.name == "ru-ru-x-ruf-local" }?.let { speaker!!.voice = it }
                speaker!!.setSpeechRate(0.85f)
                speaker!!.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                volume(12)
                val done = CompletableDeferred<Unit>()
                speaker!!.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { done.complete(Unit) }
                    @Deprecated("Android callback") override fun onError(id: String?) { done.completeExceptionally(IllegalStateException("TTS failed")) }
                })
                assertEquals(TextToSpeech.SUCCESS, speaker!!.speak("Сколько будет два плюс два?", TextToSpeech.QUEUE_FLUSH, null, "resume-fixture"))
                withTimeout(20_000) { done.await(); turns.receive() }
                waitFor { BobRuntime.state.value.history.any { it.role == "assistant" } }
                assertTrue(BobRuntime.state.value.history.first { it.role == "user" }.text.contains("два плюс два"))
            } finally { speaker?.shutdown(); volume(oldVolume) }
        }
    }
}
