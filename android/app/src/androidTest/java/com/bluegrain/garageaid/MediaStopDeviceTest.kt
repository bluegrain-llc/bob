package com.bluegrain.garageaid
import com.bluegrain.garageaid.ui.phone.GarageAidTheme

import com.bluegrain.garageaid.ui.phone.Dialogs

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiSelector
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class MediaStopDeviceTest {
    private class Fixture(val context: Context, val prefs: GarageAidPreferences, val server: MockWebServer) {
        val owners = mutableSetOf(prefs.accountKey.take(24))
        var activity: ActivityScenario<MainActivity>? = null
        fun launch() { activity = ActivityScenario.launch(MainActivity::class.java) }
        fun invokeActivity(name: String, types: Array<Class<*>>, vararg args: Any?) {
            activity!!.onActivity { instance ->
                MainActivity::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(instance, *args)
            }
        }
        suspend fun startTyped() {
            ContextCompat.startForegroundService(context, Intent(context, GarageAidService::class.java).putExtra(GarageAidService.TYPED_ONLY, true))
            withTimeout(5000) { while (!GarageAidRuntime.state.value.running || !GarageAidRuntime.state.value.textOnly) delay(20) }
        }
    }
    private fun fixture(block: suspend Fixture.() -> Unit) = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("garageaidMediaE2E") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val original = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        assertFalse("Stop the helper before running this fixture", runtime.running)
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = MockResponse().setBody("{}")
        }
        var fixture: Fixture? = null
        try {
            server.start()
            val prefs = GarageAidPreferences(context)
            prefs.saveServer(server.url("/").toString(), "media-stop-${UUID.randomUUID()}")
            fixture = Fixture(context, prefs, server)
            prefs.helperName = AssistantName.DEFAULT; prefs.source = "camera:0"; prefs.finishSetup(); prefs.wanted = false
            prefs.voiceProvider = VoiceProvider.GEMINI_LIVE
            for (permission in listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)) {
                if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                    instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
                }
            }
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            withTimeout(45_000) { fixture.block() }
        } finally { withContext(NonCancellable) {
            try {
                context.stopService(Intent(context, GarageAidService::class.java))
                withTimeout(5000) { while (GarageAidRuntime.state.value.running) delay(20) }
            } finally { try { fixture?.activity?.close() }
                finally { try {
                    fixture?.let { current ->
                        current.owners += current.prefs.accountKey.take(24)
                        current.owners.forEach { owner ->
                            File(context.filesDir, "library/$owner").deleteRecursively()
                            context.deleteDatabase("library-$owner.db")
                        }
                    }
                } finally { try { server.close() }
                    finally {
                        val editor = storage.edit().clear()
                        original.forEach { (key, value) -> when (value) {
                            is String -> editor.putString(key, value); is Boolean -> editor.putBoolean(key, value)
                            is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
                            is Float -> editor.putFloat(key, value); is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                        } }
                        try { assertTrue(editor.commit()) } finally { GarageAidRuntime.state.value = runtime }
                    }
                } }
            }
        } }
    }

    @Test fun enablingVoiceRestartsOnlyAfterTheTypedServiceHasStopped() = fixture {
        launch(); startTyped()
        invokeActivity("railAction", arrayOf(String::class.java), "voice")
        withTimeout(10_000) { while (!GarageAidRuntime.state.value.running || GarageAidRuntime.state.value.textOnly) delay(20) }
        assertTrue(prefs.wanted)
    }

    @Test fun serverSettingsWaitForShutdownBeforeChangingTheAccountAndContent() = fixture {
        val old = LocalLibrary(context, prefs).use { it.newSession("Old private dialog") }
        prefs.selectedDialog = old.id
        launch(); startTyped()
        val newToken = "changed-${UUID.randomUUID()}"
        val previousAccount = prefs.accountKey
        activity!!.onActivity { instance ->
            MainActivity::class.java.getDeclaredMethod("saveSettings", String::class.java, String::class.java, String::class.java,
                TranscriptionEngine::class.java).apply { isAccessible = true }
                .invoke(instance, "server", server.url("/").toString(), newToken, TranscriptionEngine.VOSK)
            assertTrue(GarageAidRuntime.state.value.running)
            assertEquals(previousAccount, prefs.accountKey)
        }
        withTimeout(5000) { while (prefs.accountKey == previousAccount || GarageAidRuntime.state.value.running) delay(20) }
        owners += prefs.accountKey.take(24)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertTrue(GarageAidRuntime.state.value.sessions.isEmpty())
        assertTrue(GarageAidRuntime.state.value.history.isEmpty())
        assertTrue(GarageAidRuntime.state.value.dialogPreviews.isEmpty())
        assertNull(GarageAidRuntime.state.value.selectedDialog)
    }

    @Test fun pendingSettingsResumeAfterActivityRecreationAndOnlyAfterServiceShutdown() = fixture {
        launch(); startTyped()
        val oldAccount = prefs.accountKey
        val action = PendingStopAction(oldAccount, "server", server.url("/").toString(), "recreated-${UUID.randomUUID()}")
        prefs.pendingStopAction = action
        invokeActivity("resumeAfterStop", emptyArray())
        activity!!.recreate()
        assertEquals(oldAccount, prefs.accountKey)
        assertEquals(action.id, GarageAidPreferences(context).pendingStopAction?.id)
        context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.STOP).putExtra(GarageAidService.HANDOFF_STOP, true))
        withTimeout(5000) { while (prefs.accountKey == oldAccount || GarageAidRuntime.state.value.running) delay(20) }
        owners += prefs.accountKey.take(24)
        assertNull(prefs.pendingStopAction)
        assertFalse(prefs.completeStopAction(action))
    }

    @Test fun pendingVoiceRestartResumesAfterActivityRecreation() = fixture {
        launch(); startTyped()
        prefs.pendingStopAction = PendingStopAction(prefs.accountKey, "voice")
        invokeActivity("resumeAfterStop", emptyArray())
        activity!!.recreate()
        assertTrue(GarageAidRuntime.state.value.textOnly)
        context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.STOP).putExtra(GarageAidService.HANDOFF_STOP, true))
        withTimeout(10_000) { while (!GarageAidRuntime.state.value.running || GarageAidRuntime.state.value.textOnly) delay(20) }
        assertTrue(prefs.wanted)
        assertNull(prefs.pendingStopAction)
    }

    @Test fun pendingStopActionsApplyOnceAndRejectCancelledOrStaleAccounts() = fixture {
        prefs.transcriptionEngine = TranscriptionEngine.OPENAI
        val recognition = PendingStopAction(prefs.accountKey, "recognition", recognition = TranscriptionEngine.VOSK)
        prefs.pendingStopAction = recognition
        val restored = GarageAidPreferences(context)
        assertEquals(recognition.id, restored.pendingStopAction?.id)
        assertTrue(restored.completeStopAction(restored.pendingStopAction!!))
        assertEquals(TranscriptionEngine.VOSK, prefs.transcriptionEngine)
        assertFalse(prefs.completeStopAction(recognition))
        val cancelled = PendingStopAction(prefs.accountKey, "voice")
        prefs.pendingStopAction = cancelled; restored.pendingStopAction = null
        assertFalse(prefs.completeStopAction(cancelled))
        val stale = PendingStopAction(prefs.accountKey, "server", server.url("/").toString(), "stale-token")
        prefs.pendingStopAction = stale
        prefs.saveServer(server.url("/").toString(), "current-${UUID.randomUUID()}")
        owners += prefs.accountKey.take(24)
        val current = prefs.accountKey
        assertFalse(restored.completeStopAction(stale))
        assertEquals(current, prefs.accountKey)
        assertNull(prefs.pendingStopAction)
    }

    @Test fun newDialogButtonAndCreationStayAvailableInEveryListeningAndActivityState() = fixture {
        launch()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        var created = 0
        val screenshots = File(context.filesDir, "dialog-availability").apply { mkdirs() }
        val states = listOf(false, true).flatMap { running -> ListeningMode.entries.flatMap { mode ->
            InteractionActivity.entries.map { busy -> GarageAidState(running = running, mode = mode, activity = busy) }
        } }
        val state = androidx.compose.runtime.mutableStateOf(states.first())
        activity!!.onActivity { instance -> instance.setContent {
                GarageAidTheme { Surface(Modifier.fillMaxSize().systemBarsPadding()) {
                    Dialogs(state.value, {}, { created++ }, {}, {}, {}, {})
                } }
        } }
        for (value in states) {
            activity!!.onActivity { state.value = value }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val button = checkNotNull(freshSetupNode(device, By.text("New dialog")))
            assertTrue("New dialog must be enabled: $value", button.isEnabled)
            if (value == states.first()) {
                assertTrue(device.takeScreenshot(File(screenshots, "stopped-dialogs.png")))
            }
        }
        checkNotNull(freshSetupNode(device, By.text("New dialog"))).click()
        assertTrue(device.findObject(UiSelector().className("android.widget.EditText")).setText("Next task"))
        for (value in states) {
            activity!!.onActivity { state.value = value }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertNotNull("Create must stay enabled: $value", freshSetupNode(device, By.text("Create").enabled(true)))
        }
        checkNotNull(freshSetupNode(device, By.text("Create"))).click()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertEquals(1, created)
        assertFalse(GarageAidRuntime.state.value.running)
    }

    @Test fun creatingDialogWhileStoppedKeepsHistoryAndDraftsWithoutStartingVoice() = fixture {
        val old = LocalLibrary(context, prefs).use { library ->
            library.newSession("Previous task").also { session ->
                library.index.save(LibraryDatabase.Message().apply {
                    id = UUID.randomUUID().toString(); this.session = session.id; role = "user"; text = "Keep my question"; status = "sent"
                })
            }
        }
        prefs.selectedDialog = old.id
        prefs.draft(old.id, "Unsent old question")
        GarageAidRuntime.state.value = GarageAidState(answer = "Old status", transcript = "Old transcript", needsResume = true)
        launch()
        invokeActivity("createDialog", arrayOf(String::class.java), "Next task")
        val selected = checkNotNull(prefs.selectedDialog)
        assertNotEquals(old.id, selected)
        assertEquals(selected, GarageAidRuntime.state.value.selectedDialog)
        assertFalse(GarageAidRuntime.state.value.running)
        assertFalse(prefs.wanted)
        assertTrue(GarageAidRuntime.state.value.history.isEmpty())
        assertEquals("", GarageAidRuntime.state.value.answer)
        assertEquals("", GarageAidRuntime.state.value.transcript)
        assertEquals("Unsent old question", prefs.draft(old.id))
        LocalLibrary(context, prefs).use { library ->
            assertEquals("Next task", library.index.session(selected)?.title)
            assertEquals("Keep my question", library.index.messages(old.id).single().text)
        }
        activity!!.recreate()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertEquals(selected, GarageAidRuntime.state.value.selectedDialog)
        assertTrue(GarageAidRuntime.state.value.history.isEmpty())
    }

    @Test fun localDialogSelectionWorksAsleepAndPreservesPendingVideoFinalization() = fixture {
        for (finalizing in listOf(false, true)) {
            val completed = CompletableDeferred<Unit>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            var service: GarageAidService? = null
            val next = LocalLibrary(context, prefs).use { it.newSession("Next task") }
            try {
                withContext(Dispatchers.Main) {
                    val current = newService(); service = current
                    val interaction = GarageAidService::class.java.getDeclaredField("interaction").apply { isAccessible = true }.get(current) as InteractionCoordinator
                    assertEquals(ListeningMode.ASLEEP, interaction.mode)
                    val save = scope.launch(start = CoroutineStart.UNDISPATCHED) { completed.await() }
                    current.job("turn", save)
                    if (finalizing) interaction.activity(InteractionActivity.FINALIZING)
                    current.onStartCommand(Intent(context, GarageAidService::class.java).setAction(GarageAidService.OPEN_DIALOG).putExtra("session", next.id), 0, 1)
                    assertEquals(next.id, prefs.selectedDialog)
                    assertEquals(next.id, interaction.selected)
                    assertEquals(ListeningMode.ASLEEP, interaction.mode)
                    assertEquals(if (finalizing) InteractionActivity.FINALIZING else InteractionActivity.IDLE, interaction.activity)
                    assertEquals(!finalizing, save.isCancelled)
                    assertFalse(GarageAidRuntime.state.value.running)
                    assertTrue(GarageAidRuntime.state.value.history.isEmpty())
                    assertEquals("", GarageAidRuntime.state.value.answer)
                }
            } finally {
                completed.complete(Unit)
                try { service?.dispose() } finally { scope.cancel() }
            }
        }
    }

    @Test fun creatingDialogWithSleepingServiceDoesNotWakeOrEnableTheMicrophone() = fixture {
        launch(); startTyped()
        context.startService(Intent(context, GarageAidService::class.java).setAction(GarageAidService.COMMAND)
            .putExtra(GarageAidService.TEXT, "${prefs.helperName}, sleep"))
        withTimeout(5000) { while (GarageAidRuntime.state.value.mode != ListeningMode.ASLEEP) delay(20) }
        val old = GarageAidRuntime.state.value.selectedDialog
        invokeActivity("createDialog", arrayOf(String::class.java), "Sleeping service task")
        val next = LocalLibrary(context, prefs).use { it.index.sessions().single { it.title == "Sleeping service task" }.id }
        withTimeout(5000) { while (GarageAidRuntime.state.value.selectedDialog != next) delay(20) }
        assertNotEquals(old, next)
        assertTrue(GarageAidRuntime.state.value.running)
        assertTrue(GarageAidRuntime.state.value.textOnly)
        assertEquals(ListeningMode.ASLEEP, GarageAidRuntime.state.value.mode)
        assertEquals("Sleeping service task", LocalLibrary(context, prefs).use { it.index.session(prefs.selectedDialog!!)?.title })
        assertTrue(GarageAidRuntime.state.value.history.isEmpty())
        assertEquals("", GarageAidRuntime.state.value.answer)
    }

    private fun Fixture.newService(): GarageAidService = GarageAidService().also { service ->
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }.invoke(service, context)
        service.onCreate()
    }
    private suspend fun GarageAidService.dispose() = withContext(NonCancellable + Dispatchers.Main) {
        val type = GarageAidService::class.java
        val work = type.getDeclaredField("scope").apply { isAccessible = true }.get(this@dispose) as CoroutineScope
        val pending = type.getDeclaredField("turn").apply { isAccessible = true }.get(this@dispose) as Job?
        work.cancel()
        try { withTimeout(5000) { pending?.join() } }
        finally {
            (type.getDeclaredField("backend").apply { isAccessible = true }.get(this@dispose) as BackendClient?)?.close()
            (type.getDeclaredField("library").apply { isAccessible = true }.get(this@dispose) as LocalLibrary).close()
        }
    }
    private fun GarageAidService.job(name: String, value: Job) {
        GarageAidService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    @Test fun notificationStopCancelsPendingActionsWhileAcceptedCleanupWaits() = fixture {
        for (kind in listOf("voice", "recognition")) {
            val cleanup = CompletableDeferred<Unit>(); val entered = CompletableDeferred<Unit>(); val stopped = CompletableDeferred<Unit>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            var service: GarageAidService? = null
            var stopCount = 0
            val recognition = prefs.transcriptionEngine
            val action = PendingStopAction(prefs.accountKey, kind, recognition = TranscriptionEngine.OPENAI)
            try {
                withContext(Dispatchers.Main) {
                    val current = newService(); service = current
                    val previous = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        try { awaitCancellation() }
                        finally { withContext(NonCancellable) { entered.complete(Unit); cleanup.await() } }
                    }
                    current.job("turn", previous)
                    prefs.pendingStopAction = action
                    current.stopGracefully { stopCount++; stopped.complete(Unit) }
                    current.onStartCommand(Intent(context, GarageAidService::class.java).setAction(GarageAidService.STOP)
                        .putExtra(GarageAidService.HANDOFF_STOP, true), 0, 1)
                    assertEquals(action.id, prefs.pendingStopAction?.id)
                    current.onStartCommand(Intent(context, GarageAidService::class.java).setAction(GarageAidService.STOP), 0, 2)
                    assertNull(prefs.pendingStopAction)
                    assertFalse(prefs.wanted)
                    assertFalse(prefs.completeStopAction(action))
                    assertEquals(recognition, prefs.transcriptionEngine)
                }
                withTimeout(5000) { entered.await() }
                assertFalse(stopped.isCompleted)
                cleanup.complete(Unit)
                withTimeout(5000) { stopped.await() }
                assertEquals(1, stopCount)
            } finally {
                cleanup.complete(Unit)
                try { service?.dispose() } finally { scope.cancel() }
            }
        }
    }

    @Test fun stoppingCancelsPendingStartupWhileAcceptedMediaCleanupStillWaits() = fixture {
        val cleanup = CompletableDeferred<Unit>(); val started = CompletableDeferred<Unit>()
        val resumeStartup = CompletableDeferred<Unit>(); val microphoneStarted = AtomicBoolean(false)
        var service: GarageAidService? = null
        val stopped = CompletableDeferred<Unit>()
        var startup: Job? = null; var previous: Job? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            withContext(Dispatchers.Main) {
                val current = newService(); service = current
                startup = scope.launch(start = CoroutineStart.UNDISPATCHED) { resumeStartup.await(); microphoneStarted.set(true) }
                previous = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() }
                    finally { withContext(NonCancellable) { started.complete(Unit); cleanup.await() } }
                }
                current.job("startup", startup!!); current.job("turn", previous!!)
                current.stopGracefully { stopped.complete(Unit) }
            }
            withTimeout(5000) { started.await() }
            assertTrue(startup!!.isCancelled)
            assertFalse(previous!!.isCompleted)
            assertFalse(stopped.isCompleted)
            resumeStartup.complete(Unit)
            withTimeout(5000) { startup!!.join() }
            assertFalse(microphoneStarted.get())
            assertEquals(InteractionActivity.FINALIZING, GarageAidRuntime.state.value.activity)
            val next = LocalLibrary(context, prefs).use { it.newSession("Next task during shutdown") }
            withContext(Dispatchers.Main) {
                service!!.onStartCommand(Intent(context, GarageAidService::class.java).setAction(GarageAidService.OPEN_DIALOG)
                    .putExtra("session", next.id), 0, 1)
            }
            assertEquals(next.id, prefs.selectedDialog)
            assertEquals(InteractionActivity.FINALIZING, GarageAidRuntime.state.value.activity)
            assertFalse(previous!!.isCompleted)
            assertFalse(stopped.isCompleted)
        } finally {
            cleanup.complete(Unit); resumeStartup.complete(Unit)
            withContext(NonCancellable + Dispatchers.Main) {
                try { service?.dispose(); withTimeout(5000) { previous?.join(); startup?.join() } }
                finally { scope.cancel() }
            }
        }
    }

    @Test fun stoppingAnOldAccountCannotRepublishItsLibraryIntoTheNewAccount() = fixture {
        val old = LocalLibrary(context, prefs).use { it.newSession("Old private dialog") }
        prefs.selectedDialog = old.id
        var service: GarageAidService? = null
        try {
            withContext(Dispatchers.Main) {
                val current = newService(); service = current
                prefs.saveServer(server.url("/").toString(), "new-${UUID.randomUUID()}")
                owners += prefs.accountKey.take(24)
                prefs.selectedDialog = null
                GarageAidRuntime.state.value = GarageAidState()
                current.stopGracefully {}
                assertTrue(GarageAidRuntime.state.value.sessions.isEmpty())
                assertTrue(GarageAidRuntime.state.value.history.isEmpty())
                assertTrue(GarageAidRuntime.state.value.media.isEmpty())
                assertTrue(GarageAidRuntime.state.value.dialogPreviews.isEmpty())
                assertNull(prefs.selectedDialog)
            }
        } finally { service?.dispose() }
    }
}
