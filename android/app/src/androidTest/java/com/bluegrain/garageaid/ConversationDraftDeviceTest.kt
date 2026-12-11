package com.bluegrain.garageaid
import com.bluegrain.garageaid.ui.phone.GarageAidTheme

import com.bluegrain.garageaid.ui.phone.Composer

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class ConversationDraftDeviceTest {
    private fun preferences(): GarageAidPreferences {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "conversation-draft-${UUID.randomUUID()}"
        return GarageAidPreferences(object : ContextWrapper(context) {
            override fun getSharedPreferences(ignored: String, mode: Int) = super.getSharedPreferences(name, mode)
        })
    }
    @Test fun attachmentDialogKeepsUnsentQuestionAndAcceptanceKeepsNewerEdits() {
        val prefs = preferences()
        prefs.draft(null, "Explain -0.5 V")
        prefs.moveNewDraft("attachment-dialog")
        assertEquals("", prefs.draft(null))
        assertEquals("Explain -0.5 V", prefs.draft("attachment-dialog"))
        prefs.draft("attachment-dialog", "Explain -0.7 V")
        prefs.consumeDraft("attachment-dialog", "Explain -0.5 V")
        assertEquals("Explain -0.7 V", prefs.draft("attachment-dialog"))
        prefs.consumeDraft("attachment-dialog", "Explain -0.7 V")
        assertEquals("", prefs.draft("attachment-dialog"))
        prefs.draft(null, "another question")
        prefs.draft("existing", "existing draft")
        prefs.moveNewDraft("existing")
        assertEquals("another question", prefs.draft(null))
        assertEquals("existing draft", prefs.draft("existing"))
    }
    @Test fun acceptedDraftConsumptionStaysInItsOriginalAccountAfterPreferencesSwitch() {
        val prefs = preferences()
        val session = "same-dialog"
        val question = "Explain -0.5 V"
        prefs.saveServer("http://127.0.0.1:18080", "original-account")
        val acceptedAccount = prefs.accountKey
        prefs.draft(session, question)
        prefs.saveServer("http://127.0.0.1:18080", "second-account")
        assertNotEquals(acceptedAccount, prefs.accountKey)
        prefs.draft(session, question)
        prefs.consumeDraft(session, question, acceptedAccount)
        assertEquals(question, prefs.draft(session))
        prefs.saveServer("http://127.0.0.1:18080", "original-account")
        assertEquals("", prefs.draft(session))
    }
    @Test fun composerDispatchKeepsDraftUntilDurableAcceptance() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidConversationRecovery") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(!GarageAidRuntime.state.value.running)
        val oldState = GarageAidRuntime.state.value
        val prefs = preferences()
        val question = "Explain -0.5 V"
        val submitted = java.util.concurrent.atomic.AtomicReference<String?>()
        val acknowledged = java.util.concurrent.CountDownLatch(1)
        prefs.draft("dialog", question)
        GarageAidRuntime.state.value = GarageAidState(needsResume = true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    GarageAidTheme {
                        Box(Modifier.fillMaxSize().systemBarsPadding().imePadding(), contentAlignment = Alignment.BottomCenter) {
                            Composer(GarageAidState(selectedDialog = "dialog"), prefs, { submitted.set(it); acknowledged.countDown() })
                        }
                    }
                } }
                val device = UiDevice.getInstance(instrumentation)
                val send = device.wait(Until.findObject(By.desc("Send question")), 5000)
                assertNotNull(send); assertTrue(send.isEnabled); send.click()
                assertTrue("Composer callback must acknowledge dispatch", acknowledged.await(5, java.util.concurrent.TimeUnit.SECONDS))
                assertEquals(question, submitted.get())
                // Only the Composer callback ran; it did not save a service message.
                assertEquals(question, prefs.draft("dialog"))
                scenario.recreate()
                scenario.onActivity { activity -> activity.setContent {
                    GarageAidTheme {
                        Box(Modifier.fillMaxSize().systemBarsPadding().imePadding(), contentAlignment = Alignment.BottomCenter) {
                            Composer(GarageAidState(selectedDialog = "dialog"), prefs, { submitted.set(it); acknowledged.countDown() })
                        }
                    }
                } }
                val restored = device.wait(Until.findObject(By.clazz("android.widget.EditText").text(question)), 5000)
                assertNotNull("Recreated Composer must restore the unsent question", restored)
                assertEquals(question, restored.text)
            }
        } finally { GarageAidRuntime.state.value = oldState }
    }
    @Test fun transformedLocalSendConsumesOnlyItsOriginalDraftAfterMessagePersistence() = kotlinx.coroutines.runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidConversationRecovery") == "true")
        val question = "Explain -0.5 V, pin 1.2: 25%?"
        for (prefix in listOf("", "Garage Aid, ", "Garage Aid, wake up! ", "Garage_Aid—wake_up ")) {
            for (delimiter in listOf(" and ", "—AND ", "_and ")) for (newerEdit in listOf(false, true)) {
                typedQuestion("${prefix}send the last photo$delimiter$question", question, sendPhoto = true, preserveNewerEdit = newerEdit)
            }
        }
    }
    @Test fun wakeQuestionConsumesOnlyItsOriginalDraftAfterMessagePersistence() = kotlinx.coroutines.runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidConversationRecovery") == "true")
        val question = "Explain -0.5 V, pin 1.2: 25%?"
        for (prefix in listOf("Garage Aid, wake up! ", "Garage_Aid—wake_up ")) for (newerEdit in listOf(false, true)) {
            typedQuestion(prefix + question, question, preserveNewerEdit = newerEdit)
        }
    }
    @Test fun plainQuestionConsumesOnlyItsOriginalDraftAfterMessagePersistence() = kotlinx.coroutines.runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidConversationRecovery") == "true")
        val question = "Explain -0.5 V, pin 1.2: 25%?"
        for (prefix in listOf("", "Garage Aid, ")) for (newerEdit in listOf(false, true)) {
            typedQuestion(prefix + question, prefix + question, preserveNewerEdit = newerEdit)
        }
    }
    @Test fun generatedAttachmentQuestionDoesNotConsumeMatchingComposerDraft() = kotlinx.coroutines.runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidConversationRecovery") == "true")
        typedQuestion("Describe what is visible in the photo", "Describe what is visible in the photo", sendPhoto = true, generated = true)
    }
    @Test fun punctuatedAndHelperForwardsOnlyTheQuestionAndRetainsDraftOwnership() = kotlinx.coroutines.runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidConversationRecovery") == "true")
        val question = "Explain -0.5 V, pin 1.2: 25%?"
        for (prefix in listOf("\"And, ", "—And, ")) for (newerEdit in listOf(false, true)) {
            typedQuestion("${prefix}send the last photo—and $question", question, sendPhoto = true, preserveNewerEdit = newerEdit, helperName = "And")
        }
    }
    @Test fun deferredShutdownClientKeepsItsCapturedFixtureConnection() = kotlinx.coroutines.runBlocking {
        kotlinx.coroutines.withTimeout(15_000) {
            val prefs = preferences()
            val fixture = okhttp3.mockwebserver.MockWebServer()
            val restored = okhttp3.mockwebserver.MockWebServer()
            try {
                fixture.start(); restored.start()
                fixture.enqueue(okhttp3.mockwebserver.MockResponse().setBody("{}"))
                restored.enqueue(okhttp3.mockwebserver.MockResponse().setBody("{}"))
                prefs.saveServer(fixture.url("/").toString(), "fixture-token")
                val shutdownConnection = prefs.connection
                prefs.saveServer(restored.url("/").toString(), "restored-token")
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val client = BackendClient(prefs, shutdownConnection)
                    try { client.event("sleep", "fixture-session", 1) } finally { client.close() }
                }
                val request = checkNotNull(fixture.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)) { "Shutdown must use its captured fixture" }
                assertEquals("/v1/device-events", request.path)
                assertEquals("Bearer fixture-token", request.getHeader("Authorization"))
                assertEquals("sleep", org.json.JSONObject(request.body.readUtf8()).getString("kind"))
                assertEquals(0, restored.requestCount)
            } finally { try { fixture.close() } finally { restored.close() } }
        }
    }
    private suspend fun typedQuestion(originalQuestion: String, expectedQuestion: String, sendPhoto: Boolean = false,
        preserveNewerEdit: Boolean = false, generated: Boolean = false, helperName: String = "Garage Aid") = kotlinx.coroutines.withTimeout(30_000) {
        assumeTrue(!GarageAidRuntime.state.value.running)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val original = storage.all.toMap()
        val oldState = GarageAidRuntime.state.value
        val prefs = GarageAidPreferences(context)
        val voiceSeen = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseVoice = java.util.concurrent.CountDownLatch(1)
        val submitted = kotlinx.coroutines.CompletableDeferred<org.json.JSONObject>()
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse = when (request.path) {
                "/v1/voice" -> {
                    voiceSeen.complete(Unit)
                    check(releaseVoice.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    okhttp3.mockwebserver.MockResponse().setBody("{\"gemini_live\":{\"available\":true}}")
                }
                "/v1/socket" -> okhttp3.mockwebserver.MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
                    override fun onMessage(socket: okhttp3.WebSocket, text: String) {
                        val frame = org.json.JSONObject(text)
                        if (frame.optString("type") != "turn") return
                        val payload = frame.getJSONObject("request")
                        submitted.complete(payload)
                        val response = org.json.JSONObject().put("request_id", payload.getString("id"))
                            .put("session_id", payload.getString("session_id")).put("revision", payload.getLong("revision"))
                            .put("transcript", payload.getString("text")).put("answer", "Done")
                        check(socket.send(org.json.JSONObject().put("type", "result").put("request_id", payload.getString("id")).put("response", response).toString()))
                    }
                    override fun onClosing(socket: okhttp3.WebSocket, code: Int, reason: String) { socket.close(code, null) }
                })
                else -> okhttp3.mockwebserver.MockResponse().setBody("{}")
            }
        }
        var library: LocalLibrary? = null
        var activity: ActivityScenario<MainActivity>? = null
        try {
            server.start()
            prefs.serverUrl = server.url("/").toString(); prefs.token = "composer-local-send-${UUID.randomUUID()}"
            prefs.voiceProvider = VoiceProvider.GEMINI_LIVE; prefs.wanted = false; prefs.helperName = helperName
            check(storage.edit().putBoolean("setup_complete", true).commit())
            val local = LocalLibrary(context, prefs); library = local
            val session = local.newSession("Composer local send"); prefs.selectedDialog = session.id
            val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
            val bytes = java.io.ByteArrayOutputStream()
            try { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, bytes)) }
            finally { bitmap.recycle() }
            val photo = local.savePhoto(VisualFrame(bytes.toByteArray(), "2026-12-09T00:00:00Z", "file:picker", 4, 4), session.id)
            val newerQuestion = "a newer unsent question"
            prefs.draft(session.id, originalQuestion)
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            activity = ActivityScenario.launch(MainActivity::class.java)
            androidx.core.content.ContextCompat.startForegroundService(context, android.content.Intent(context, GarageAidService::class.java)
                .putExtra(GarageAidService.TYPED_ONLY, true).putExtra(GarageAidService.TEXT, if (generated) "@send:${photo.id}:${session.id}" else originalQuestion))
            voiceSeen.await()
            // Dispatch and the availability probe have not durably accepted the transformed question.
            assertTrue(local.index.messages(session.id).isEmpty())
            assertEquals(originalQuestion, prefs.draft(session.id))
            if (preserveNewerEdit) prefs.draft(session.id, newerQuestion)
            releaseVoice.countDown()
            val payload = submitted.await()
            assertEquals(expectedQuestion, payload.getString("text"))
            if (sendPhoto) assertEquals(photo.id, payload.getJSONArray("attachments").getJSONObject(0).getString("id"))
            else assertEquals(0, payload.getJSONArray("attachments").length())
            while (GarageAidRuntime.state.value.activity != InteractionActivity.IDLE || local.index.messages(session.id).none { it.role == "assistant" }) kotlinx.coroutines.delay(20)
            assertEquals(expectedQuestion, local.index.messages(session.id).first { it.role == "user" }.text)
            val expected = if (preserveNewerEdit) newerQuestion else if (generated) originalQuestion else ""
            assertEquals(expected, prefs.draft(session.id))
            assertEquals(expected, GarageAidPreferences(context).draft(session.id))
        } finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            releaseVoice.countDown()
            try {
                context.stopService(android.content.Intent(context, GarageAidService::class.java))
                kotlinx.coroutines.withTimeout(5000) { while (GarageAidRuntime.state.value.running) kotlinx.coroutines.delay(20) }
            } finally { try { activity?.close() }
                finally { try { library?.let { local ->
                    try { local.index.media().forEach { local.deleteMedia(it.id) }; local.index.sessions().forEach { local.deleteSession(it.id) } }
                    finally { local.close() }
                } } finally { try { server.close() }
                    finally {
                        val editor = storage.edit().clear()
                        original.forEach { (key, value) -> when (value) {
                            is String -> editor.putString(key, value); is Boolean -> editor.putBoolean(key, value)
                            is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
                            is Float -> editor.putFloat(key, value); is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                        } }
                        try { assertTrue(editor.commit()) } finally { GarageAidRuntime.state.value = oldState }
                    }
                } }
            }
        } }
    }

}
