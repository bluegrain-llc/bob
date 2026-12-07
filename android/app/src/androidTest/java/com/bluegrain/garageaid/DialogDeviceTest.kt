package com.bluegrain.garageaid

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Live text turns through the same service coordinator; creates and removes only fixture dialogs. */
class DialogDeviceTest {
    @Test fun liveDialogsConfigurationAndExplicitAttachment() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidDialogE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val prefs = GarageAidPreferences(context).apply { if (!helperNameConfigured) helperName = AssistantName.DEFAULT }
        val originalSource = prefs.source; val originalSelection = prefs.selectedDialog; val originalWanted = prefs.wanted; val originalRevision = prefs.selectionRevision
        val originalEngine = prefs.transcriptionEngine; val originalRate = prefs.ttsRate
        val originalUrl = prefs.serverUrl; val originalToken = prefs.token
        context.stopService(Intent(context, GarageAidService::class.java)); delay(700)
        prefs.serverUrl = BuildConfig.DEFAULT_SERVER_URL; prefs.token = BuildConfig.DEFAULT_BEARER_TOKEN
        val before = LocalLibrary(context, prefs).use { it.index.sessions().map { session -> session.id }.toSet() }
        val beforeMedia = LocalLibrary(context, prefs).use { it.index.media().map { item -> item.id }.toSet() }
        val client = BackendClient(prefs)
        suspend fun waitFor(timeout: Long = 160_000, check: () -> Boolean) {
            try { withTimeout(timeout) { while (!check()) delay(100) } }
            catch (e: TimeoutCancellationException) { throw AssertionError("${GarageAidRuntime.state.value.status}; answer=${GarageAidRuntime.state.value.answer}", e) }
        }
        fun command(text: String) = context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND).putExtra(GarageAidService.TEXT, text))
        suspend fun answered(previous: Int) = waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.history.count { it.role == "assistant" } > previous }
        try {
            prefs.serverUrl = BuildConfig.DEFAULT_SERVER_URL; prefs.token = BuildConfig.DEFAULT_BEARER_TOKEN
            prefs.source = "camera:0"; prefs.selectedDialog = null; prefs.transcriptionEngine = TranscriptionEngine.VOSK
            GarageAidRuntime.state.value = GarageAidState()
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitFor(45_000) { GarageAidRuntime.state.value.status.startsWith("Asleep") }
            assertNull(GarageAidRuntime.state.value.preview)
            command("Garage Aid, wake up, remember part code BEACON7316. Reply only remembered")
            answered(0)
            val first = GarageAidRuntime.state.value.selectedDialog!!
            instrumentation.runOnMainSync { activity.recreate() }
            delay(500); assertEquals(first, GarageAidRuntime.state.value.selectedDialog); assertTrue(GarageAidRuntime.state.value.running)
            assertTrue(GarageAidRuntime.state.value.history.any { it.role == "user" && it.text.contains("7316") })
            command("What part code did I mention?"); answered(1)
            assertTrue(GarageAidRuntime.state.value.answer.contains("7316"))
            command("Start a new dialog about brakes"); waitFor { GarageAidRuntime.state.value.selectedDialog != first && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            assertTrue(GarageAidRuntime.state.value.history.isEmpty())
            command("What part code did I mention in this dialog? If I did not, say so."); answered(0)
            assertFalse(GarageAidRuntime.state.value.answer.contains("7316"))
            command("Find a dialog about BEACON7316"); waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.answer.contains("1.") }
            command("Switch to the first"); waitFor { GarageAidRuntime.state.value.selectedDialog == first && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            command("Finish this dialog"); waitFor { GarageAidRuntime.state.value.selectedDialog == null && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            assertEquals(ListeningMode.AWAKE, GarageAidRuntime.state.value.mode)
            command("Find a dialog about BEACON7316"); waitFor { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.answer.contains("1.") }
            command("Switch to the first"); waitFor { GarageAidRuntime.state.value.selectedDialog == first && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            assertFalse(GarageAidRuntime.state.value.sessions.first { it.id == first }.closed)
            command("Garage Aid, setup"); waitFor { GarageAidRuntime.state.value.selectedDialog != first && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            val configuration = GarageAidRuntime.state.value.selectedDialog!!
            assertTrue(GarageAidRuntime.state.value.history.isEmpty())
            command("Propose speech rate 0.9. Do not apply it yet."); answered(0)
            assertTrue(GarageAidRuntime.state.value.answer, GarageAidRuntime.state.value.answer.contains("Proposed settings"))
            command("Apply settings"); answered(1)
            assertEquals(0.9f, prefs.ttsRate)
            command("Finish setup"); waitFor { GarageAidRuntime.state.value.selectedDialog == first && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            assertNotEquals(first, configuration)
            val oldCount = GarageAidRuntime.state.value.media.size
            command("Garage Aid, take a photo"); waitFor(20_000) { GarageAidRuntime.state.value.media.size > oldCount && GarageAidRuntime.state.value.activity == InteractionActivity.IDLE }
            val replies = GarageAidRuntime.state.value.history.count { it.role == "assistant" }
            command("Send the last photo and describe what is visible"); answered(replies)
            assertTrue(GarageAidRuntime.state.value.answer.any { it in 'A'..'Z' || it in 'a'..'z' })
            assertTrue(GarageAidRuntime.state.value.attachments.isEmpty())
            command("Garage Aid, start recording"); waitFor(20_000) { GarageAidRuntime.state.value.activity == InteractionActivity.RECORDING }
            delay(1800); command("Garage Aid, stop recording")
            waitFor(30_000) { GarageAidRuntime.state.value.activity == InteractionActivity.IDLE && GarageAidRuntime.state.value.media.any { it.type == "video" && it.id !in beforeMedia } }
            val videoReplies = GarageAidRuntime.state.value.history.count { it.role == "assistant" }
            command("Send the last video and describe what is visible in the frames"); answered(videoReplies)
            assertTrue(GarageAidRuntime.state.value.answer.any { it in 'A'..'Z' || it in 'a'..'z' })
            command("Garage Aid, sleep"); waitFor { GarageAidRuntime.state.value.mode == ListeningMode.ASLEEP }
            assertEquals(first, prefs.selectedDialog)
        } finally {
            context.stopService(Intent(context, GarageAidService::class.java))
            withTimeout(10_000) { while (GarageAidRuntime.state.value.running) delay(20) }
            val selected = prefs.selectedDialog
            val revision = prefs.selectionRevision + 1; prefs.selectionRevision = revision
            val created = LocalLibrary(context, prefs).use { it.index.sessions().map { session -> session.id }.filter { it !in before } }
            if (created.isNotEmpty() && selected != null) {
                fun body(name: String, args: JSONObject, text: String) = JSONObject().put("id", UUID.randomUUID().toString()).put("device_id", prefs.deviceId).put("session_id", selected).put("revision", revision).put("name", name).put("arguments", args).put("text", text).put("expires_at", System.currentTimeMillis() / 1000 + 30)
                runCatching {
                    client.event("sleep", selected, revision)
                    val preview = JSONObject(client.json("/v1/tools", body("sessions.delete_preview", JSONObject().put("ids", JSONArray(created)), "Delete test dialogs")))
                    client.json("/v1/tools", body("sessions.delete_confirm", JSONObject().put("confirmation_id", preview.getString("confirmation_id")), "Confirm deletion"))
                }
            }
            LocalLibrary(context, prefs).use { local -> created.forEach { local.deleteSession(it) }; local.index.media().filter { it.id !in beforeMedia }.forEach { local.deleteMedia(it.id) } }
            client.close(); prefs.serverUrl = originalUrl; prefs.token = originalToken; prefs.source = originalSource; prefs.selectedDialog = originalSelection; prefs.wanted = originalWanted; prefs.selectionRevision = maxOf(originalRevision, revision + 1); prefs.transcriptionEngine = originalEngine; prefs.ttsRate = originalRate
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
        }
    }
    @Test fun restorePackagedConnection() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidRestoreConnection") == "true")
        val prefs = GarageAidPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
        assertTrue(BuildConfig.DEFAULT_SERVER_URL.isNotBlank())
        assertTrue(BuildConfig.DEFAULT_BEARER_TOKEN.length >= 32)
        prefs.serverUrl = BuildConfig.DEFAULT_SERVER_URL; prefs.token = BuildConfig.DEFAULT_BEARER_TOKEN; prefs.wanted = true
    }
}
