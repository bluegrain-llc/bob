package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Full native task UI, using only account-isolated fixtures; never calls a model. */
@RunWith(AndroidJUnit4::class)
class WorkbenchDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun node(vararg selectors: BySelector): UiObject2 {
        val end = SystemClock.elapsedRealtime() + 8000
        do {
            for(selector in selectors) device.wait(Until.findObject(selector), 250)?.let { return it }
            try {
                device.findObjects(By.scrollable(true)).firstOrNull()?.scroll(Direction.DOWN, .7f)
            } catch (_: StaleObjectException) {
                // The screen can finish composing while the accessibility tree is being queried.
            }
        } while(SystemClock.elapsedRealtime() < end)
        error("Missing native workbench control: ${selectors.toList()}")
    }
    private fun tap(text: String) {
        val item = node(By.text(text), By.desc(text))
        val target = generateSequence(item) { it.parent }.firstOrNull { it.isClickable } ?: item
        assertTrue("Control must be enabled: $text", target.wait(Until.enabled(true), 8000))
        target.click(); device.waitForIdle()
    }
    private fun tapChatMenuItem(label: String) {
        tap("Chat menu")
        tap(label)
    }
    private fun field(label: String, value: String) {
        val control = node(By.clazz("android.widget.EditText").hasDescendant(By.desc(label)))
        control.click(); control.text = value
        instrumentation.runOnMainSync {
            val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single()
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(activity.window.decorView.windowToken,0)
        }
        device.waitForIdle()
    }
    private fun navigate(destination: String, explicit: Boolean = true) {
        instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest(destination, explicit)) }
        device.waitForIdle()
    }
    private fun shot(name: String) {
        val variant = InstrumentationRegistry.getArguments().getString("workbenchVariant") ?: "phone"
        val dir = File(context.getExternalFilesDir(null), "workbench-review").apply { mkdirs() }
        instrumentation.waitForIdleSync(); device.waitForIdle(); SystemClock.sleep(300)
        val file = File(dir, "$variant-$name.png")
        var captured = device.takeScreenshot(file)
        if(!captured) { device.waitForIdle(); SystemClock.sleep(300); captured = device.takeScreenshot(file) }
        assertTrue(captured)
        device.dumpWindowHierarchy(File(dir, "$variant-$name.xml"))
    }
    private fun fixture(
        paid: Boolean = false,
        view: AppView? = null,
        serverUrl: String = "http://127.0.0.1:19891",
        block: (GarageAidPreferences) -> Unit,
    ) {
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val previous = storage.all.toMap()
        val runtime = GarageAidRuntime.state.value
        var activity: android.app.Activity? = null
        var account = ""
        try {
            storage.edit().clear().commit()
            val prefs = GarageAidPreferences(context)
            prefs.saveServer(serverUrl, "workbench-test-${UUID.randomUUID()}")
            account = prefs.accountKey
            prefs.aiAccess = paid
            prefs.finishSetup(); prefs.helperName = "Sam"; prefs.setConfiguredCamera("camera:0")
            if (view != null) prefs.appView = view
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            block(prefs)
        } catch(e: Throwable) { shot("failure"); throw e }
        finally {
            instrumentation.runOnMainSync {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).toList().forEach { it.finish() }
                activity?.finish()
            }
            val editor = storage.edit().clear()
            previous.forEach { (key,value) -> when(value) {
                is String -> editor.putString(key,value); is Boolean -> editor.putBoolean(key,value); is Int -> editor.putInt(key,value); is Long -> editor.putLong(key,value); is Float -> editor.putFloat(key,value); is Set<*> -> editor.putStringSet(key,value.filterIsInstance<String>().toSet())
            } }
            editor.commit(); GarageAidRuntime.state.value = runtime
            if(account.isNotEmpty()) {
                AppView.entries.forEach { VinEntryStore(context, account, it).clear() }
                File(context.filesDir,"workshop/${CarKnowledgeStore.sha(account.toByteArray())}.json").delete()
            }
        }
    }
    private fun assertSharedToolbar(back: Boolean) {
        val pin = device.findObject(By.desc("Pin UI")) ?: node(By.desc("Unpin UI"))
        assertTrue("Pin belongs on the right", pin.visibleBounds.centerX() > device.displayWidth / 2)
        assertTrue("Settings is a Home section, with no toolbar shortcut", device.findObjects(By.desc("Settings").pkg(context.packageName)).none {
            kotlin.math.abs(it.visibleBounds.centerY() - pin.visibleBounds.centerY()) < 12
        })
        val buttons = device.findObjects(By.desc("Back").pkg(context.packageName))
        assertEquals("Back appears only in the shared top bar", if(back) 1 else 0, buttons.size)
        if(back) {
            assertTrue(buttons.single().visibleBounds.centerX() < device.displayWidth / 2)
            assertEquals(pin.visibleBounds.centerY(), buttons.single().visibleBounds.centerY())
        }
    }

    @Test fun clientFiltersApplyCancelClearAndShareTheToolbar() = fixture(paid = true) { prefs ->
        tap("Workshop")
        val clients = listOf(
            WorkshopClient(UUID.randomUUID().toString(), "Avery Example", phone = "555 0100", email = "avery@example.com"),
            WorkshopClient(UUID.randomUUID().toString(), "Jordan Example", phone = "555 0200", email = "jordan@workshop.com"),
            WorkshopClient(UUID.randomUUID().toString(), "Morgan Sample", phone = "555 0300", email = "morgan@example.com"),
        )
        WorkshopStore(context, prefs.accountKey).update { it.copy(clients = clients) }
        fun action(label: String) {
            val selector = By.desc(label).pkg(context.packageName)
            if (!device.hasObject(selector) &&
                device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")
            ) {
                // The landscape keyboard can cover the buttons in this dialog.
                device.pressBack()
            }
            val item = node(selector)
            val target = generateSequence(item) { it.parent }.firstOrNull { it.isClickable } ?: item
            target.click(); device.waitForIdle()
        }
        navigate("clients"); node(By.text("Avery Example"))
        assertFalse(device.hasObject(By.text("Search clients")))
        val add = node(By.desc("Add client")).visibleBounds
        val filters = node(By.desc("Filter clients")).visibleBounds
        val mic = node(By.desc("Talk").pkg(context.packageName)).visibleBounds
        val back = node(By.desc("Back").pkg(context.packageName)).visibleBounds
        assertEquals(back.centerY(), filters.centerY())
        assertEquals(mic.centerY(), filters.centerY())
        assertTrue("Filter immediately precedes the microphone", filters.right <= mic.left)
        assertTrue("Add sits below the toolbar", add.top > filters.bottom)
        shot("clients-filters-clear")
        action("Filter clients")
        field("Name contains", "EXAMPLE")
        field("Phone contains", "0100")
        field("Email contains", "EXAMPLE.COM")
        shot("clients-filter-dialog")
        action("Apply filters"); node(By.text("Avery Example"))
        assertFalse(device.hasObject(By.text("Jordan Example")))
        assertFalse(device.hasObject(By.text("Morgan Sample")))
        shot("clients-filtered")
        tap("Avery Example"); node(By.text("Linked cars")); device.pressBack(); device.waitForIdle()
        node(By.text("Avery Example")); assertFalse(device.hasObject(By.text("Jordan Example")))
        action("Filter clients"); field("Name contains", "missing"); action("Cancel")
        node(By.text("Avery Example"))
        action("Filter clients"); field("Name contains", "missing"); action("Apply filters")
        node(By.textStartsWith("No clients match these filters.")); shot("clients-filter-empty")
        action("Filter clients"); action("Clear filters")
        clients.forEach { node(By.text(it.name)) }
        action("Add client"); node(By.desc("Save client")); device.pressBack(); device.waitForIdle()
        navigate("vehicles"); node(By.text("Add car"), By.desc("Add car"))
        assertFalse(device.hasObject(By.desc("Car actions")))
        assertFalse(device.hasObject(By.text("Sync cars"))); shot("cars-without-sync")
        navigate("diagnostics"); node(By.text("Metrics"))
        assertFalse(device.hasObject(By.desc("Choose a car (recommended)")))
        assertFalse(device.hasObject(By.desc("Change car for next session"))); shot("diagnostics-without-car-picker")
    }

    @Test fun createAndDeleteStayInsideWorkshopRecords() = fixture { prefs ->
        tap("Workshop")
        val store = WorkshopStore(context, prefs.accountKey)
        val client = WorkshopClient(UUID.randomUUID().toString(), "Morgan Sample")
        val car = ObdVehicle.profile(UUID.randomUUID().toString(), "Toyota", "Camry", 2020, "", "")
        val entry = WorkEntry(UUID.randomUUID().toString(), "Inspection", "Checked the battery.")
        val job = WorkshopJob(UUID.randomUUID().toString(), "Annual service", client.id, car.id, entries = listOf(entry))
        VehicleStore(context, prefs.accountKey).saveVehicles(listOf(car))
        store.update { it.copy(clients = listOf(client), carClients = mapOf(car.id to client.id), jobs = listOf(job)) }

        navigate("clients")
        assertFalse(device.hasObject(By.desc("Delete client")))
        tap("Add client"); field("Name", "Unsaved client")
        node(By.desc("Back").pkg(context.packageName)).click()
        node(By.text("Morgan Sample"), By.desc("Morgan Sample"))
        assertEquals(listOf(client), store.load().clients)
        assertFalse(device.hasObject(By.text("Unsaved client")))

        tap("Morgan Sample")
        tap("Delete client"); tap("Cancel")
        assertEquals(listOf(client), store.load().clients)
        tap("Delete client"); tap("Delete"); node(By.desc("Add client"))
        val remaining = store.load()
        assertTrue(remaining.clients.isEmpty())
        assertTrue(remaining.carClients.isEmpty())
        assertEquals(job.copy(clientId = ""), remaining.jobs.single())
        assertEquals(listOf(car), VehicleStore(context, prefs.accountKey).vehicles())

        navigate("worklog")
        assertFalse(device.hasObject(By.desc("Delete job")))
        tap("Annual service")
        tap("Checked the battery.")
        tap("Delete work entry"); tap("Delete"); node(By.text("Annual service"))
        assertTrue(store.load().jobs.single().entries.isEmpty())
        tap("Delete job"); tap("Delete"); node(By.desc("New job"))
        assertTrue(store.load().jobs.isEmpty())
    }

    @Test fun adapterDeletionRequiresConfirmationAndKeepsOtherRegistrations() = fixture { prefs ->
        tap("Workshop")
        node(By.text("Worklog"))
        val retained = prefs.registerWorkshopAdapter("Spare adapter")
        val selected = prefs.registerWorkshopAdapter("Lift adapter")
        prefs.applyObdConnection(DongleDraft(adapter = "Fixture adapter", address = "AA:BB:CC:DD:EE:FF"))
        navigate("obd-connection")
        tap("Lift adapter")
        val deleteBounds = node(By.desc("Delete registration for Lift adapter")).visibleBounds
        assertTrue("The adapter Delete button must show a text label", deleteBounds.width() > deleteBounds.height())
        tap("Delete registration for Lift adapter")
        node(By.text("Delete Lift adapter?"))
        tap("Cancel")
        assertEquals(selected, prefs.selectedWorkshopAdapter)
        assertEquals(setOf(retained, selected), prefs.workshopAdapters.map { it.id }.toSet())

        tap("Delete registration for Lift adapter")
        tap("Delete")
        node(By.desc("Register adapter"))
        assertEquals(listOf(retained), prefs.workshopAdapters.map { it.id })
    }

    @Test fun personalShowsAgentProgressBelowTheToolbar() = verifyAgentProgress(AppView.PERSONAL)
    @Test fun workshopShowsAgentProgressBelowTheToolbar() = verifyAgentProgress(AppView.WORKSHOP)

    private fun verifyAgentProgress(view: AppView) = fixture(paid = true, view = view) { prefs ->
        tapChatMenuItem("Garage")
        node(By.text(if (view == AppView.PERSONAL) "Cars" else "Clients"))
        val tablet = context.resources.configuration.smallestScreenWidthDp >= 600
        val short = "Checking your service history"
        val detail = "Checking the service history for this car"
        val mode = view.name.lowercase()
        for ((phase, label) in listOf(
            VoiceInputPhase.LISTENING to "Listening",
            VoiceInputPhase.HEARING_AUDIO to "Capturing audio",
            VoiceInputPhase.TRANSCRIBING to "Transcribing…",
        )) {
            instrumentation.runOnMainSync {
                GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(
                    running = true, mode = ListeningMode.AWAKE, voiceInput = phase,
                )
            }
            node(By.text(label))
            shot("voice-$mode-${phase.name.lowercase()}")
        }
        instrumentation.runOnMainSync {
            GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(
                running = true,
                mode = ListeningMode.AWAKE,
                voiceInput = VoiceInputPhase.LISTENING,
                activity = InteractionActivity.THINKING,
                agentStatus = AgentStatus("fixture", prefs.appViewRevision, short, detail)
            )
        }
        val status = node(By.text(if (tablet) detail else short))
        val pin = node(By.desc("Pin UI"), By.desc("Unpin UI"))
        assertTrue(status.visibleBounds.top >= pin.visibleBounds.bottom)
        node(By.desc("Stop"))
        shot("voice-progress-$mode")
    }

    @Test fun personalAndWorkshopUseRealFormsAndKeepDataAcrossViewSwitches() = fixture { prefs ->
        node(By.text("How will you use GarageAid?")); shot("choose-view")
        tap("Personal"); tapChatMenuItem("Garage"); node(By.text("Cars")); shot("personal-home")
        assertFalse(device.hasObject(By.text("Talk")))
        navigate("vehicles"); tap("Add car")
        field("Make", "Honda"); field("Model", "Civic"); field("Year", "2020")
        assertFalse(device.hasObject(By.text("Paste"))); assertFalse(device.hasObject(By.text("Dictate")))
        node(By.text("Read VIN from image")); shot("car-form")
        navigate("configuration"); tap("App view"); tap("Workshop")
        node(By.text("Clients")); shot("workshop-home")
        navigate("vehicles"); node(By.text("Add car"), By.desc("Add car")); tap("Save car")
        assertEquals("Civic", VehicleStore(context,prefs.accountKey).vehicles().single().model)
        navigate("clients"); tap("Add client"); field("Name", "Avery"); tap("Save client")
        node(By.text("Avery")); shot("client")
        navigate("worklog"); tap("New job"); field("Title / concern", "Annual service")
        tap("Client (optional)"); tap("Avery"); tap("Save job")
        val store = WorkshopStore(context,prefs.accountKey)
        assertEquals(store.load().clients.single().id,store.load().jobs.single().clientId)
        tap("Add work entry"); field("What happened?", "Oil and filter replaced"); field("Time spent, hours (optional)", "0.5"); tap("Save entry")
        assertEquals("Oil and filter replaced",store.load().jobs.single().entries.single().text)
        shot("job")
        navigate("configuration"); tap("App view"); tap("Personal")
        navigate("home"); node(By.text("Cars")); navigate("worklog")
        assertFalse(device.hasObject(By.text("Annual service"))); assertEquals(1,store.load().clients.size)
        navigate("diagnostics"); node(By.text("Metrics")); shot("diagnostics")
        navigate("library"); node(By.text("Conversations")); shot("library")
    }
    @Test fun assistantUsesTheSameFormAndRespectsProtectedReadingAndDraftRevisions() = fixture(true) { prefs ->
        tap("Personal"); node(By.desc("Talk")); prefs.aiAccess = true
        navigate("diagnostics"); node(By.text("Metrics"))
        val draftStore = VinEntryStore(context, prefs)
        val initial = draftStore.assistantRevision(prefs.appViewRevision)
        val result = WorkbenchActions.execute(context,prefs,"vehicles.draft",JSONObject().put("id", "").put("draft_revision",initial).put("fields", "{\"make\":\"Toyota\",\"model\":\"Camry\",\"year\":\"2021\"}"),"Add a Toyota Camry car")
        device.waitForIdle()
        assertTrue(device.hasObject(By.text("Metrics")))
        assertFalse(device.hasObject(By.text("Add car")))
        assertEquals(1,WorkbenchActions.execute(context,prefs,"vehicles.list",JSONObject(),"List my cars").getLong("draft_revision") - initial)
        assertThrows(IllegalStateException::class.java) { WorkbenchActions.execute(context,prefs,"vehicles.save",JSONObject().put("draft_revision",initial),"Save car") }
        WorkbenchActions.execute(context,prefs,"app.navigate",JSONObject().put("destination","vehicles"),"Open Cars")
        node(By.text("Add car"), By.desc("Add car"))
        repeat(4) { device.findObjects(By.scrollable(true)).firstOrNull()?.scroll(Direction.UP,.8f) }
        node(By.text("Toyota")); shot("assisted-car-form")
        assertFalse(device.hasObject(By.text("Assistant"))); assertFalse(device.hasObject(By.text("Paste")))
        val revision = draftStore.assistantRevision(prefs.appViewRevision)
        assertEquals(result.getLong("draft_revision"), revision)
        val saved = WorkbenchActions.execute(context,prefs,"vehicles.save",JSONObject().put("draft_revision",revision),"2021")
        assertTrue(saved.getBoolean("saved")); node(By.text("Toyota Camry"))
        assertThrows(IllegalStateException::class.java) { WorkbenchActions.execute(context,prefs,"vehicles.save",JSONObject().put("draft_revision",revision),"Save car") }
        assertEquals(1,VehicleStore(context,prefs.accountKey).vehicles().size)
        val history = LocalLibrary(context,prefs).use { library ->
            val session = library.newSession("Saved service discussion")
            library.index.save(LibraryDatabase.Message().apply { id = UUID.randomUUID().toString(); this.session = session.id; role = "assistant"; text = "The inspection notes are saved."; created = System.currentTimeMillis(); status = "sent" })
            library.index.sessions()
        }
        instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(sessions = history) }
        navigate("sessions"); tap("Saved service discussion")
        node(By.text("The inspection notes are saved.")); assertFalse(GarageAidRuntime.state.value.running)
        tap("Type a question"); node(By.clazz("android.widget.EditText")); shot("continue-conversation")
        device.pressBack()
        prefs.aiAccess = false
        assertThrows(IllegalStateException::class.java) { WorkbenchActions.execute(context,prefs,"vehicles.list",JSONObject(),"List cars") }
    }
    @Test fun freeUsersCanReadAndSearchSavedHistoryWithoutStartingVoice() = fixture { prefs ->
        tap("Personal")
        val sessions = LocalLibrary(context,prefs).use { library ->
            val session = library.newSession("Earlier inspection")
            library.index.save(LibraryDatabase.Message().apply { id = UUID.randomUUID().toString(); this.session = session.id; role = "assistant"; text = "Retained inspection evidence."; created = System.currentTimeMillis(); status = "sent" })
            library.index.sessions()
        }
        instrumentation.runOnMainSync { GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(sessions = sessions) }
        navigate("sessions"); tap("Earlier inspection"); node(By.text("Retained inspection evidence."))
        assertFalse(GarageAidRuntime.state.value.running); assertFalse(device.hasObject(By.text("Talk"))); assertFalse(device.hasObject(By.text("Type a question")))
        shot("free-conversation")
        val store = WorkshopStore(context,prefs.accountKey)
        val client = WorkshopClient(UUID.randomUUID().toString(), "Retained client")
        store.update { it.copy(clients = listOf(client)) }
        val file = File(context.filesDir,"workshop/${CarKnowledgeStore.sha(prefs.accountKey.toByteArray())}.json")
        assertTrue(file.renameTo(File(file.path + ".bak")))
        assertEquals(listOf(client),store.load().clients)
        assertTrue(WorkshopStore(context,"different-account-${UUID.randomUUID()}").load().clients.isEmpty())
    }

    @Test fun focusedHomeKeepsEveryTaskReachableWithoutBottomNavigation() = fixture { prefs ->
        tap("Workshop"); tapChatMenuItem("Garage")
        node(By.text("Clients"))
        node(By.text("GarageAid"))
        assertFalse(device.hasObject(By.text("Home")))
        assertFalse(device.hasObject(By.text("Your workshop.")))
        assertFalse(device.hasObject(By.text("New job")))
        assertFalse(device.hasObject(By.text("Tools")))
        assertSharedToolbar(back = true)
        shot("focused-workshop-home")
        listOf("Clients", "Cars", "Diagnostics", "Capture media", "Worklog", "Library", "Settings").forEach { title ->
            tap(title)
            node(By.desc("Back").pkg(context.packageName))
            assertSharedToolbar(back = true)
            assertFalse(device.hasObject(By.text("Home")))
            if(title == "Diagnostics") {
                tap("Saved readings"); node(By.text("Saved readings"))
                node(By.desc("Back").pkg(context.packageName)).click(); device.waitForIdle()
                node(By.desc("Metrics"))
            }
            if(title == "Capture media") {
                tap("Camera"); node(By.text("Default camera"))
                device.pressBack(); device.waitForIdle()
                node(By.desc("Take photo"))
            }
            if(title == "Library") {
                node(By.text("Files")); assertFalse(device.hasObject(By.text("Saved scans")))
                assertFalse(device.hasObject(By.text("Saved readings")))
                tap("Conversations"); node(By.desc("New dialog"))
                node(By.desc("Back").pkg(context.packageName)).click(); device.waitForIdle()
                node(By.text("Library"))
            }
            shot("focused-${title.lowercase().replace(' ', '-')}")
            node(By.desc("Back").pkg(context.packageName)).click(); device.waitForIdle()
            node(By.text("GarageAid"))
            assertSharedToolbar(back = true)
        }
        tap("Settings")
        node(By.text("Settings")); node(By.text("App view"))
        shot("focused-configuration")
        tap("App view"); node(By.desc("Back").pkg(context.packageName)).click(); device.waitForIdle()
        node(By.text("Settings")); assertEquals(AppView.WORKSHOP, prefs.appView)
        tap("App view"); tap("Personal")
        node(By.desc("Save changes")).click(); device.waitForIdle()
        node(By.text("Settings")); assertEquals(AppView.PERSONAL, prefs.appView)
        node(By.desc("Back").pkg(context.packageName)).click(); device.waitForIdle()
        node(By.text("Cars")); assertFalse(device.hasObject(By.text("Clients")))
        tap("Settings"); node(By.text("Search settings")); assertSharedToolbar(back = true)
        node(By.desc("Back").pkg(context.packageName)).click(); device.waitForIdle()
        assertFalse(device.hasObject(By.text("Ready for the next job.")))
        shot("focused-personal-home")
        navigate("tools")
        node(By.text("Settings"))
    }

    @Test fun sharedPinControlsBackgroundNavigationOnEveryWorkspace() = fixture { prefs ->
        tap("Personal"); tapChatMenuItem("Garage")
        node(By.desc("Pin UI")).click(); device.waitForIdle()
        node(By.desc("Unpin UI")); assertTrue(WorkbenchFocus.context(prefs.accountKey).getBoolean("protected"))
        navigate("library", explicit = false)
        node(By.text("Cars")); assertEquals("home", WorkbenchFocus.context(prefs.accountKey).getString("page"))
        shot("pinned-home")
        node(By.desc("Unpin UI")).click(); device.waitForIdle()
        assertFalse(WorkbenchFocus.context(prefs.accountKey).getBoolean("protected"))
        navigate("library", explicit = false)
        node(By.text("Library")); node(By.desc("Pin UI")).click(); device.waitForIdle()
        navigate("vehicles")
        node(By.text("Add car"), By.desc("Add car")); node(By.desc("Pin UI"))
        assertFalse(device.hasObject(By.text("Stay here")))
        assertFalse(device.hasObject(By.text("Staying here")))
        navigate("home"); tap("Settings"); node(By.text("Settings")); node(By.desc("Pin UI"))
    }

    @Test fun sharedToolbarBackPreservesNestedFormsAndReturnsFromRecovery() = fixture { prefs ->
        tap("Personal"); tapChatMenuItem("Garage"); assertSharedToolbar(back = true)
        tap("Cars"); tap("Add car"); field("Make", "Honda")
        assertSharedToolbar(back = true); shot("toolbar-car-editor")
        node(By.desc("Back").pkg(context.packageName)).click(); device.waitForIdle()
        node(By.text("Cars")); assertSharedToolbar(back = true)
        tap("Resume car draft"); node(By.text("Honda")); assertSharedToolbar(back = true)
        device.pressBack(); node(By.desc("Resume car draft"))
        device.pressBack(); node(By.text("Diagnostics")); assertSharedToolbar(back = true)
        prefs.appView = AppView.WORKSHOP; navigate("worklog"); tap("New job")
        field("Title / concern", "Retained toolbar draft")
        assertSharedToolbar(back = true)
        node(By.desc("Back").pkg(context.packageName)).click(); device.waitForIdle()
        node(By.text("Worklog"))
        assertEquals("Retained toolbar draft", WorkshopStore(context,prefs.accountKey).load().draft("job:new").getString("title"))
        navigate("home"); tap("Settings"); tap("Voice & helper"); tap("Check voice")
        node(By.text("Check voice")); assertSharedToolbar(back = true); shot("toolbar-voice-check")
        node(By.desc("Back").pkg(context.packageName)).click(); device.waitForIdle()
        node(By.text("Voice & helper")); assertSharedToolbar(back = true)
    }

    @Test fun setupGuideBackUsesTheSharedTopBarAndKeepsProgress() = fixture { prefs ->
        tap("Personal")
        context.getSharedPreferences("garageaid", Context.MODE_PRIVATE).edit()
            .putBoolean("setup_complete", false).putInt("setup_step", 2).commit()
        instrumentation.runOnMainSync {
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single().recreate()
        }
        node(By.text("Show me your point of view."))
        val backs = device.findObjects(By.desc("Back").pkg(context.packageName))
        assertEquals(1, backs.size)
        assertTrue(backs.single().visibleBounds.centerY() < node(By.desc("Read this step aloud")).visibleBounds.centerY())
        shot("toolbar-setup-guide")
        backs.single().click(); device.waitForIdle()
        node(By.text("What should I answer to?")); assertEquals(1, prefs.setupStep)
    }

    @Test fun worklogJobFormProtectsFocusAndPreservesItsDraft() = fixture(true) { prefs ->
        tap("Workshop"); tapChatMenuItem("Garage"); tap("Worklog"); tap("New job")
        field("Title / concern", "Protected worklog draft")
        val focus = WorkbenchFocus.context(prefs.accountKey)
        assertEquals("worklog",focus.getString("page")); assertEquals("job-form",focus.getString("task")); assertTrue(focus.getBoolean("protected"))
        val kept = WorkbenchActions.execute(context,prefs,"app.navigate",JSONObject().put("destination","vehicles"),"List my cars in the background")
        assertFalse(kept.getBoolean("opened")); node(By.text("Protected worklog draft"))
        WorkbenchActions.execute(context,prefs,"app.navigate",JSONObject().put("destination","vehicles"),"Open Cars")
        node(By.text("Add car"), By.desc("Add car"))
        assertEquals("Protected worklog draft",WorkshopStore(context,prefs.accountKey).load().draft("job:new").getString("title"))
    }

    @Test fun worklogCardsOpenEditPreserveEntriesAndApplyStatusFilters() = fixture { prefs ->
        tap("Workshop")
        val store = WorkshopStore(context, prefs.accountKey)
        val client = WorkshopClient(UUID.randomUUID().toString(), "Avery Example")
        val entry = WorkEntry(UUID.randomUUID().toString(), "Inspection", "Pressure test completed")
        val job = WorkshopJob(UUID.randomUUID().toString(), "Cooling system inspection", client.id, "", "In progress", entries = listOf(entry))
        val other = WorkshopJob(UUID.randomUUID().toString(), "Investigate intermittent starting after overnight parking", "", "", "Open")
        store.update { it.copy(clients = listOf(client), jobs = listOf(job, other)) }
        navigate("worklog"); node(By.text(job.title))
        val add = node(By.desc("New job")).visibleBounds
        val filters = node(By.desc("Filter worklog")).visibleBounds
        assertTrue("New job belongs at the far right", add.centerX() > device.displayWidth * .8)
        assertTrue("Filter precedes New job", filters.right <= add.left)
        node(By.text("In progress · 1 entry")); node(By.text("Open · 0 entries"))
        SystemClock.sleep(4500); shot("worklog-cards")
        tap(job.title); node(By.text(entry.text)); device.pressBack(); device.waitForIdle()
        tap("Edit ${job.title}"); node(By.desc("Save job"))
        field("Title / concern", "Cooling system service"); tap("Save job")
        assertEquals(listOf(entry), store.load().jobs.first { it.id == job.id }.entries)
        node(By.text(entry.text)); device.pressBack(); device.waitForIdle()
        tap("Filter worklog"); tap("In progress"); shot("worklog-filter-dialog"); tap("Cancel")
        node(By.text(other.title))
        tap("Filter worklog"); tap("In progress"); tap("Apply filters")
        node(By.text("Status: In progress")); assertFalse(device.hasObject(By.text(other.title)))
        shot("worklog-filtered")
        instrumentation.runOnMainSync {
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single().recreate()
        }
        node(By.text("Status: In progress")); assertFalse(device.hasObject(By.text(other.title)))
        tap("Filter worklog"); tap("Completed"); tap("Apply filters")
        node(By.text("No jobs with this status")); shot("worklog-filter-empty")
        tap("Filter worklog"); tap("All"); tap("Apply filters"); node(By.text(other.title))
        tap("New job"); field("Title / concern", "Brake inspection"); tap("Save job")
        assertEquals(3, store.load().jobs.size)
        assertEquals(client.id, store.load().jobs.first { it.id == job.id }.clientId)
    }

    @Test fun personalHidesWorkshopTasksWithoutDeletingWorkshopRecords() = fixture { prefs ->
        tap("Personal")
        val store = WorkshopStore(context, prefs.accountKey)
        val client = WorkshopClient(UUID.randomUUID().toString(), "Avery Example")
        val job = WorkshopJob(UUID.randomUUID().toString(), "Annual service", client.id, "", "Completed")
        store.update { it.copy(clients = listOf(client), jobs = listOf(job)) }
        navigate("home"); node(By.text("Cars"))
        for (label in listOf("Clients", "Worklog", "Maintenance history", "Adapters")) assertFalse(device.hasObject(By.text(label)))
        assertFalse(UiCatalog.available(AppView.PERSONAL).any { it.route in setOf("clients", "worklog", "adapters") })
        navigate("worklog"); node(By.text("Cars")); assertFalse(device.hasObject(By.text(job.title)))
        assertEquals(client.id, store.load().jobs.single().clientId)
        prefs.aiAccess = true
        assertTrue(runCatching { WorkbenchActions.execute(context, prefs, "workshop.query", JSONObject().put("kind", "jobs"), "Show jobs") }.isFailure)
        prefs.appView = AppView.WORKSHOP; navigate("worklog"); node(By.text(job.title))
        assertEquals(1, store.load().clients.size); assertEquals(1, store.load().jobs.size)
        shot("workshop-retained-after-personal")
    }

    @Test fun chatOpensGarageAndKeepsTheConversationInBothViews() {
        fun await(check: () -> Boolean) = runBlocking {
            withTimeout(30_000) { while (!check()) delay(100) }
        }
        fun keyboardVisible(): Boolean {
            var visible = false
            instrumentation.runOnMainSync {
                val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
                visible = ViewCompat.getRootWindowInsets(activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            return visible
        }
        okhttp3.mockwebserver.MockWebServer().use { server ->
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                    okhttp3.mockwebserver.MockResponse().setBody(when (request.path) {
                        "/v1/access" -> """{"ai":true}"""
                        "/v1/ui" -> """{"tool":"app.ui","protocol":1,"enabled":true,"operations":["list","read","search","open","point","act"]}"""
                        else -> "{}"
                    })
            }
            server.start()
            for (view in AppView.entries) fixture(paid = true, view = view, serverUrl = server.url("/").toString()) { prefs ->
                val mode = view.name.lowercase()
                val field = By.clazz("android.widget.EditText")
                val empty = By.text("What are we working on?")
                node(empty)
                val attach = node(By.desc("Attach files")).visibleBounds
                val menuButton = node(By.desc("Chat menu")).visibleBounds
                val voice = node(By.desc("Talk")).visibleBounds
                val collapsed = node(field).visibleBounds.height()
                assertTrue(voice.centerX() > device.displayWidth / 2)
                assertEquals(menuButton.centerY(), voice.centerY())
                assertEquals(attach.centerY(), node(By.desc("Send question")).visibleBounds.centerY())
                assertFalse(device.hasObject(By.text("New chat")))
                assertFalse(device.hasObject(By.text("Garage")))

                val title = "Idle vibration at a stop"
                val question = "My car shakes at a stop, but smooths out in Neutral. What should I check first?"
                val reply = "Start by checking what changes between Drive and Neutral. " +
                    "A rough idle in both gears points toward the engine. A steady idle with more vibration in Drive makes the engine mounts worth inspecting.\n\n" +
                    "Does it also shake in Reverse?"
                val session = LocalLibrary(context, prefs).use { library ->
                    library.newSession("Brakes squeak in reverse")
                    library.newSession("Battery drain overnight")
                    library.newSession("Engine fan after shutdown").apply {
                        closed = true
                        library.index.save(this)
                    }
                    library.newSession("Setup notes fixture", configuration = true)
                    val item = library.newSession(title)
                    listOf("user" to question, "assistant" to reply).forEachIndexed { index, (author, body) ->
                        library.index.save(LibraryDatabase.Message().apply {
                            id = UUID.randomUUID().toString()
                            session = item.id
                            role = author
                            text = body
                            created = item.created + index
                            status = "sent"
                        })
                    }
                    instrumentation.runOnMainSync {
                        GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(sessions = library.index.sessions())
                    }
                    item
                }
                tap("Chat menu")
                val listTop = node(By.text(title)).visibleBounds.top
                for (action in listOf("New chat", "Garage", "Conversation history")) {
                    assertTrue(node(By.text(action)).visibleBounds.bottom <= listTop)
                }
                node(By.text("Battery drain overnight"))
                node(By.text("Brakes squeak in reverse"))
                node(By.text("Engine fan after shutdown"))
                assertFalse(device.hasObject(By.text("Setup notes fixture")))
                tap(title)
                node(By.text(question)); node(By.text(reply))
                assertEquals("/chat", UiFilesystem.summary(prefs).getString("current_path"))
                node(field).text = "It also shakes in Reverse."
                val send = node(By.desc("Send question"))
                assertTrue(generateSequence(send) { it.parent }.any { it.isClickable && it.isEnabled })

                val multiline = "It also shakes in Reverse.\nIt starts after warming up.\nThe idle stays steady."
                node(field).click()
                await { keyboardVisible() }
                node(field).text = multiline
                await { (device.findObject(field)?.visibleBounds?.height() ?: 0) > collapsed }
                device.pressBack()
                await { !keyboardVisible() && device.findObject(field)?.visibleBounds?.height() == collapsed }
                assertEquals(multiline, prefs.draft(session.id))
                node(field).text = "It also shakes in Reverse."

                tap("Chat menu")
                node(By.text(title))
                shot("chat-$mode-menu")
                tap("Garage")
                await { UiFilesystem.summary(prefs).getString("current_path") == "/home" }
                node(By.text("Cars"))
                assertEquals(view == AppView.WORKSHOP, device.hasObject(By.text("Clients")))
                assertEquals(view == AppView.WORKSHOP, device.hasObject(By.text("Worklog")))
                device.pressBack()
                await { UiFilesystem.summary(prefs).getString("current_path") == "/chat" }
                assertEquals("It also shakes in Reverse.", node(field).text)
                tapChatMenuItem("New chat")
                node(empty)
                assertFalse(device.hasObject(By.text(question)))
                assertEquals("It also shakes in Reverse.", prefs.draft(session.id))
                assertFalse(GarageAidRuntime.state.value.running)
            }
        }
    }

}
