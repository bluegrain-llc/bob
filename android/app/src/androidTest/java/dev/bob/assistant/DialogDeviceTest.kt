package dev.bob.assistant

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
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobDialogE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val prefs = BobPreferences(context)
        val originalSource = prefs.source; val originalSelection = prefs.selectedDialog; val originalWanted = prefs.wanted; val originalRevision = prefs.selectionRevision
        val originalEngine = prefs.transcriptionEngine; val originalRate = prefs.ttsRate
        val originalUrl = prefs.serverUrl; val originalToken = prefs.token
        context.stopService(Intent(context, BobService::class.java)); delay(700)
        prefs.serverUrl = BuildConfig.DEFAULT_SERVER_URL; prefs.token = BuildConfig.DEFAULT_BEARER_TOKEN
        val before = LocalLibrary(context, prefs).use { it.index.sessions().map { session -> session.id }.toSet() }
        val beforeMedia = LocalLibrary(context, prefs).use { it.index.media().map { item -> item.id }.toSet() }
        val client = BackendClient(prefs)
        suspend fun waitFor(timeout: Long = 160_000, check: () -> Boolean) {
            try { withTimeout(timeout) { while (!check()) delay(100) } }
            catch (e: TimeoutCancellationException) { throw AssertionError("${BobRuntime.state.value.status}; answer=${BobRuntime.state.value.answer}", e) }
        }
        fun command(text: String) = context.startService(Intent(context, BobService::class.java).setAction(BobService.COMMAND).putExtra(BobService.TEXT, text))
        suspend fun answered(previous: Int) = waitFor { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.history.count { it.role == "assistant" } > previous }
        try {
            prefs.serverUrl = BuildConfig.DEFAULT_SERVER_URL; prefs.token = BuildConfig.DEFAULT_BEARER_TOKEN
            prefs.source = "camera:0"; prefs.selectedDialog = null; prefs.transcriptionEngine = TranscriptionEngine.VOSK
            BobRuntime.state.value = BobState()
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitFor(45_000) { BobRuntime.state.value.status.startsWith("Спит") }
            assertNull(BobRuntime.state.value.preview)
            command("Боб, проснись, запомни код детали МАЯК7316. Ответь только запомнил")
            answered(0)
            val first = BobRuntime.state.value.selectedDialog!!
            instrumentation.runOnMainSync { activity.recreate() }
            delay(500); assertEquals(first, BobRuntime.state.value.selectedDialog); assertTrue(BobRuntime.state.value.running)
            assertTrue(BobRuntime.state.value.history.any { it.role == "user" && it.text.contains("7316") })
            command("Какой код детали я назвал?"); answered(1)
            assertTrue(BobRuntime.state.value.answer.contains("7316"))
            command("Начни новый диалог про тормоза"); waitFor { BobRuntime.state.value.selectedDialog != first && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            assertTrue(BobRuntime.state.value.history.isEmpty())
            command("Какой код детали я назвал в этом диалоге? Если не называл, так и скажи."); answered(0)
            assertFalse(BobRuntime.state.value.answer.contains("7316"))
            command("Найди разговор про МАЯК7316"); waitFor { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.answer.contains("1.") }
            command("Переключись на первый"); waitFor { BobRuntime.state.value.selectedDialog == first && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            command("Заверши этот диалог"); waitFor { BobRuntime.state.value.selectedDialog == null && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            assertEquals(ListeningMode.AWAKE, BobRuntime.state.value.mode)
            command("Найди разговор про МАЯК7316"); waitFor { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.answer.contains("1.") }
            command("Переключись на первый"); waitFor { BobRuntime.state.value.selectedDialog == first && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            assertFalse(BobRuntime.state.value.sessions.first { it.id == first }.closed)
            command("Боб, настройка"); waitFor { BobRuntime.state.value.selectedDialog != first && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            val configuration = BobRuntime.state.value.selectedDialog!!
            assertTrue(BobRuntime.state.value.history.isEmpty())
            command("Предложи скорость речи 0.9. Не применяй пока."); answered(0)
            assertTrue(BobRuntime.state.value.answer, BobRuntime.state.value.answer.contains("Предложение настроек"))
            command("Применить настройки"); answered(1)
            assertEquals(0.9f, prefs.ttsRate)
            command("Заверши настройку"); waitFor { BobRuntime.state.value.selectedDialog == first && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            assertNotEquals(first, configuration)
            val oldCount = BobRuntime.state.value.media.size
            command("Боб, сделай фото"); waitFor(20_000) { BobRuntime.state.value.media.size > oldCount && BobRuntime.state.value.activity == InteractionActivity.IDLE }
            val replies = BobRuntime.state.value.history.count { it.role == "assistant" }
            command("Отправь последнее фото и опиши, что видно"); answered(replies)
            assertTrue(BobRuntime.state.value.answer.any { it in 'А'..'я' })
            assertTrue(BobRuntime.state.value.attachments.isEmpty())
            command("Боб, начни запись видео"); waitFor(20_000) { BobRuntime.state.value.activity == InteractionActivity.RECORDING }
            delay(1800); command("Боб, останови запись")
            waitFor(30_000) { BobRuntime.state.value.activity == InteractionActivity.IDLE && BobRuntime.state.value.media.any { it.type == "video" && it.id !in beforeMedia } }
            val videoReplies = BobRuntime.state.value.history.count { it.role == "assistant" }
            command("Отправь последнее видео и опиши, что видно на кадрах"); answered(videoReplies)
            assertTrue(BobRuntime.state.value.answer.any { it in 'А'..'я' })
            command("Боб, спи"); waitFor { BobRuntime.state.value.mode == ListeningMode.ASLEEP }
            assertEquals(first, prefs.selectedDialog)
        } finally {
            context.stopService(Intent(context, BobService::class.java))
            withTimeout(10_000) { while (BobRuntime.state.value.running) delay(20) }
            val selected = prefs.selectedDialog
            val revision = prefs.selectionRevision + 1; prefs.selectionRevision = revision
            val created = LocalLibrary(context, prefs).use { it.index.sessions().map { session -> session.id }.filter { it !in before } }
            if (created.isNotEmpty() && selected != null) {
                fun body(name: String, args: JSONObject, text: String) = JSONObject().put("id", UUID.randomUUID().toString()).put("device_id", prefs.deviceId).put("session_id", selected).put("revision", revision).put("name", name).put("arguments", args).put("text", text).put("expires_at", System.currentTimeMillis() / 1000 + 30)
                runCatching {
                    client.event("sleep", selected, revision)
                    val preview = JSONObject(client.json("/v1/tools", body("sessions.delete_preview", JSONObject().put("ids", JSONArray(created)), "Удали тестовые диалоги")))
                    client.json("/v1/tools", body("sessions.delete_confirm", JSONObject().put("confirmation_id", preview.getString("confirmation_id")), "Подтверждаю удаление"))
                }
            }
            LocalLibrary(context, prefs).use { local -> created.forEach { local.deleteSession(it) }; local.index.media().filter { it.id !in beforeMedia }.forEach { local.deleteMedia(it.id) } }
            client.close(); prefs.serverUrl = originalUrl; prefs.token = originalToken; prefs.source = originalSource; prefs.selectedDialog = originalSelection; prefs.wanted = originalWanted; prefs.selectionRevision = maxOf(originalRevision, revision + 1); prefs.transcriptionEngine = originalEngine; prefs.ttsRate = originalRate
            BobRuntime.state.value = BobState(needsResume = true)
        }
    }
    @Test fun restorePackagedConnection() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("bobRestoreConnection") == "true")
        val prefs = BobPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
        assertTrue(BuildConfig.DEFAULT_SERVER_URL.isNotBlank())
        assertTrue(BuildConfig.DEFAULT_BEARER_TOKEN.length >= 32)
        prefs.serverUrl = BuildConfig.DEFAULT_SERVER_URL; prefs.token = BuildConfig.DEFAULT_BEARER_TOKEN; prefs.wanted = true
    }
}
