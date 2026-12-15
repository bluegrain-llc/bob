package com.bluegrain.garageaid

import com.bluegrain.garageaid.ui.phone.preferenceGroups

import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.Executors

/** Native navigation and explicit-effect checks. No physical adapter is required or simulated in UI. */
class ObdSetupDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private fun scrollPage(direction: Direction) {
        val x = device.displayWidth / 2
        val upper = device.displayHeight * 2 / 5
        val lower = device.displayHeight * 2 / 3 // Stay above the three-action recovery footer.
        device.swipe(x, if (direction == Direction.DOWN) lower else upper,
            x, if (direction == Direction.DOWN) upper else lower, 18)
        android.os.SystemClock.sleep(80)
    }
    private fun find(text: String): UiObject2 {
        repeat(24) { attempt ->
            freshSetupNode(device, By.text(text), 100)?.let { return it }
            freshSetupNode(device, By.desc(text), 100)?.let { return it }
            scrollPage(if (attempt < 12) Direction.DOWN else Direction.UP)
        }
        freshSetupNode(device, By.text(text), 500)?.let { return it }
        error("Dongle control not reachable: $text")
    }
    private fun networkStep() = find(
        if (AdapterWifi.observe(context).connected == true) "Use the adapter’s Wi-Fi network"
        else if (AdapterWifi.observe(context).enabled == false) "Wi-Fi is off" else "Join the adapter’s Wi-Fi",
    )
    private fun bluetoothStep() = find(
        bluetoothAccessIssue(TaskReadiness.bluetooth(context, ""), bluetoothRestricted(context))?.title
            ?: "Choose a Bluetooth adapter",
    )
    private fun waitForDialog(title: String) {
        assertNotNull("Missing confirmation: $title", freshSetupNode(device, By.text(title), 5_000))
    }
    private fun recreate() {
        val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
        val resumed = androidx.test.runner.lifecycle.Stage.RESUMED
        lateinit var activity: android.app.Activity
        instrumentation.runOnMainSync {
            activity = monitor.getActivitiesInStage(resumed).single()
            activity.recreate()
        }
        val end = android.os.SystemClock.elapsedRealtime() + 30_000
        var recreated = false
        do {
            instrumentation.runOnMainSync {
                recreated = monitor.getActivitiesInStage(resumed).singleOrNull()?.let { it !== activity } == true
            }
            if (recreated) break
            android.os.SystemClock.sleep(100)
        } while (android.os.SystemClock.elapsedRealtime() < end)
        assertTrue("The recreated activity did not resume", recreated)
        device.waitForIdle()
    }
    private fun control(text: String): UiObject2 {
        repeat(24) {
            if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            (device.findObjects(By.text(text)) + device.findObjects(By.desc(text))).forEach { node ->
                var current: UiObject2? = node
                while (current != null) {
                    if (current.isClickable || current.isCheckable || current.className == "android.widget.Button") return current
                    current = current.parent
                }
            }
            scrollPage(if (it < 12) Direction.DOWN else Direction.UP)
        }
        error("Dongle action not reachable: $text")
    }
    private fun tap(text: String) {
        repeat(3) {
            try { control(text).click(); device.waitForIdle(); return }
            catch (_: androidx.test.uiautomator.StaleObjectException) { /* Refresh a changing native semantics tree. */ }
        }
        error("Dongle action remained stale: $text")
    }
    private fun shot(name: String) {
        val arguments = InstrumentationRegistry.getArguments()
        val variant = arguments.getString("dongleVariant") ?: "phone"
        val output = arguments.getString("additionalTestOutputDir")?.let(::File) ?: context.getExternalFilesDir(null)
        checkNotNull(output)
        check(output.isDirectory || output.mkdirs()) { "Could not create the screenshot directory." }
        device.waitForIdle()
        val helpVisible = freshSetupNode(device, By.text("A hand with this step"), 200) != null
        val scrolls = if (context.resources.configuration.fontScale >= 1.4f || name.endsWith("-scrolled")) 10 else 2
        if (!helpVisible || name.endsWith("-scrolled")) repeat(scrolls) { scrollPage(if (name.endsWith("-scrolled")) Direction.DOWN else Direction.UP) }
        android.os.SystemClock.sleep(400) // Let rendered frames catch up with the accessibility tree.
        device.waitForIdle()
        device.takeScreenshot(File(output, "dongle-$variant-$name.png"))
        device.dumpWindowHierarchy(File(output, "dongle-$variant-$name.xml"))
    }
    private fun fixture(
        openDefaultAdapter: Boolean = true,
        configure: (GarageAidPreferences) -> Unit = {},
        test: (GarageAidPreferences, android.app.Activity, okhttp3.mockwebserver.MockWebServer) -> Unit,
    ) {
        val storage = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val before = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val automation = androidx.test.uiautomator.Configurator.getInstance()
        val idleTimeout = automation.waitForIdleTimeout
        val scrollTimeout = automation.scrollAcknowledgmentTimeout
        automation.waitForIdleTimeout = 500
        automation.scrollAcknowledgmentTimeout = 150
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = okhttp3.mockwebserver.MockResponse().setBody(when (request.path) {
                "/v1/access" -> "{\"ai\":true}"
                "/v1/ui" -> "{\"protocol\":1,\"tool\":\"app.ui\",\"enabled\":true,\"operations\":[\"list\",\"read\",\"search\",\"open\",\"point\",\"act\"]}"
                else -> "{}"
            })
        }
        server.start()
        var fixtureAccount: String? = null
        try {
            storage.edit().clear().commit()
            val prefs = GarageAidPreferences(context)
            prefs.finishSetup(); prefs.helperName = "Sam"; prefs.setConfiguredCamera("camera:0")
            prefs.saveServer(server.url("/").toString().trimEnd('/'), "dongle-fixture-${java.util.UUID.randomUUID()}")
            prefs.appView = AppView.PERSONAL; prefs.aiAccess = true
            fixtureAccount = prefs.accountKey
            val car = ObdVehicle(java.util.UUID.randomUUID().toString(), "Workshop fixture", "Toyota-Camry", 2020)
            ObdCaptureStore(context, prefs.accountKey).saveVehicles(listOf(car)); prefs.workingVehicleId = car.id
            configure(prefs)
            GarageAidRuntime.state.value = GarageAidState(needsResume = true)
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                if (openDefaultAdapter) {
                    GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("obd"))
                    find("Adapter")
                }
                test(prefs, activity, server)
            } catch (e: Throwable) { shot("failure"); throw e }
            assertFalse("Setup must not start voice or camera", GarageAidRuntime.state.value.running)
            assertEquals("camera:0", prefs.configuredCamera)
        } finally {
            finishSetupTestActivities(); server.shutdown()
            fixtureAccount?.let { File(context.filesDir, "obd/" + java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) }).deleteRecursively() }
            val edit = storage.edit().clear()
            before.forEach { (k,v) -> when(v) {
                is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v)
                is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v)
                is Set<*> -> { @Suppress("UNCHECKED_CAST") edit.putStringSet(k,v as Set<String>) }
            } }
            edit.commit(); GarageAidRuntime.state.value = runtime
            automation.waitForIdleTimeout = idleTimeout
            automation.scrollAcknowledgmentTimeout = scrollTimeout
        }
    }
    private fun assertNoSideEffectRequests(server: okhttp3.mockwebserver.MockWebServer) {
        while (true) {
            val request = server.takeRequest(10, java.util.concurrent.TimeUnit.MILLISECONDS) ?: return
            assertTrue("Unexpected backend operation: ${request.method} ${request.path}",
                request.method == "GET" && request.path in setOf("/v1/access", "/v1/ui"))
        }
    }
    private fun guideStatus(prefs: GarageAidPreferences) = kotlinx.coroutines.runBlocking { checkNotNull(ObdGuide.snapshot(prefs)) }
    private fun guideCommand(prefs: GarageAidPreferences, operation: String, value: String = "", detail: String = "",
                             id: String = java.util.UUID.randomUUID().toString(), token: String = guideStatus(prefs).getJSONObject("guide").getString("token")) =
        kotlinx.coroutines.runBlocking { ObdGuide.execute(prefs, id, org.json.JSONObject().put("token", token).put("operation", operation).put("value", value).put("detail", detail)) }

    @Test fun aiGuidesAllProfilesWithDirectSettingsAndCannotReplayStaleSteps() = fixture { prefs, _, server ->
        for ((transport, heading) in listOf("classic" to "Plug in your adapter", "ble" to "Plug in your adapter", "usb" to "Plug in your adapter", "tcp" to "Plug in your adapter")) {
            guideCommand(prefs, "choose_transport", transport)
            find(heading)
            assertEquals("PHYSICAL", guideStatus(prefs).getJSONObject("guide").getString("page"))
            assertTrue(guideStatus(prefs).getJSONObject("guide").getString("explanation").isNotBlank())
            if (transport == "classic") shot("ai-classic-step")
            guideCommand(prefs, "back")
        }
        val oldToken = guideStatus(prefs).getJSONObject("guide").getString("token")
        val id = java.util.UUID.randomUUID().toString()
        guideCommand(prefs, "choose_transport", "tcp", id = id)
        assertTrue(runCatching { guideCommand(prefs, "next", token = oldToken) }.isFailure)
        assertTrue(runCatching { guideCommand(prefs, "next", id = id) }.isFailure)
        guideCommand(prefs, "next")
        networkStep()
        guideCommand(prefs, "request_action", "confirm_network")
        assertFalse(DongleDraft.from(prefs.obdSetupDraft).wifiAcknowledged)
        shot("ai-confirm-network")
        find("Dismiss suggestion"); shot("ai-confirm-network-scrolled")
        val beforeRecreation = guideStatus(prefs).getJSONObject("guide").getString("token")
        recreate()
        networkStep()
        assertTrue(guideStatus(prefs).getJSONObject("guide").isNull("pending_confirmation"))
        assertTrue(runCatching { guideCommand(prefs, "next", token = beforeRecreation) }.isFailure)
        guideCommand(prefs, "request_action", "confirm_network")
        tap("Confirm: I’ve selected the adapter network")
        find("Add its network address")
        guideCommand(prefs, "set_endpoint", "192.168.0.10", "35001")
        assertEquals("192.168.0.10", prefs.obdHost)
        assertEquals(35001, prefs.obdPort)
        guideCommand(prefs, "next")
        find("Wi-Fi OBD adapter")
        assertFalse(guideStatus(prefs).getJSONObject("guide").getJSONArray("requestable_controls").toString().contains("save"))
        assertNull(freshSetupNode(device, By.text("Read once"), 200))
        shot("configured")
        assertNoSideEffectRequests(server)
        // A new connect request opens configuration even from the vehicle workspace.
        tap("Test vehicle connection"); find("What the test does")
        assertNull(kotlinx.coroutines.runBlocking { ObdGuide.snapshot(prefs) })
        GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("obd-guide"))
        find("A hand with this step"); device.pressBack()
        find("Wi-Fi OBD adapter")
        assertNotNull(kotlinx.coroutines.runBlocking { ObdGuide.snapshot(prefs) })
        assertEquals("192.168.0.10", prefs.obdHost)
        // Leaving the guide revokes AI control; it cannot edit a hidden page.
        device.pressBack()
        assertNull(kotlinx.coroutines.runBlocking { ObdGuide.snapshot(prefs) })
    }

    @Test fun aiGuideSocketKeepsItsClientAcrossPagesAndDoesNotRetryAfterLostReply() = fixture { prefs, _, server ->
        val turns = java.util.concurrent.atomic.AtomicInteger()
        val receipts = java.util.concurrent.LinkedBlockingQueue<org.json.JSONObject>()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                if (request.path == "/v1/access") return okhttp3.mockwebserver.MockResponse().setBody("{\"ai\":true}")
                if (request.path == "/v1/voice") return okhttp3.mockwebserver.MockResponse().setBody("{\"gemini_live\":{\"available\":true}}")
                if (request.path == "/v1/socket") return okhttp3.mockwebserver.MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
                    var question = ""
                    var requestId = ""
                    override fun onMessage(socket: okhttp3.WebSocket, text: String) {
                        val message = org.json.JSONObject(text)
                        if (message.optString("type") == "turn") {
                            turns.incrementAndGet()
                            val payload = message.getJSONObject("request")
                            assertEquals("GEMINI_LIVE", payload.getString("voice_provider"))
                            assertTrue(payload.getJSONObject("device_context").getBoolean("obd_guide_only"))
                            question = payload.getString("text")
                            requestId = payload.getString("id")
                            val args = org.json.JSONObject().put("token", payload.getJSONObject("device_context").getJSONObject("obd").getJSONObject("guide").getString("token"))
                                .put("operation", if (question == "Use Wi-Fi") "choose_transport" else "next")
                                .put("value", if (question == "Use Wi-Fi") "tcp" else "").put("detail", "")
                            val action = org.json.JSONObject().put("id", java.util.UUID.randomUUID().toString()).put("name", "obd.guide")
                                .put("revision", 1).put("expires_at", System.currentTimeMillis() / 1000 + 30).put("arguments", args)
                            socket.send(org.json.JSONObject().put("type", "action").put("request_id", requestId).put("action", action).toString())
                        } else if (message.optString("type") == "tool_result") {
                            receipts.add(message.getJSONObject("request").getJSONObject("result"))
                            if (question == "Continue") socket.close(1011, "fixture disconnect after accepted action")
                            else socket.send(org.json.JSONObject().put("type", "result").put("request_id", requestId).put("response", org.json.JSONObject().put("answer", "Power your adapter. I am waiting on the physical connection page.")).toString())
                        }
                    }
                })
                return okhttp3.mockwebserver.MockResponse().setBody("{}")
            }
        }
        GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("obd-guide"))
        tap("Ask the assistant")
        find("Your setup assistant")
        control("Ask about this step").text = "Use Wi-Fi"
        tap("Ask AI to help me continue")
        val first = checkNotNull(receipts.poll(10, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("PHYSICAL", first.getJSONObject("guide").getString("page"))
        find("Power your adapter. I am waiting on the physical connection page.")
        shot("ai-reply-scrolled")
        control("Ask about this step").text = "Continue"
        tap("Ask AI to help me continue")
        val second = checkNotNull(receipts.poll(10, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("NETWORK", second.getJSONObject("guide").getString("page"))
        find("Adapter Wi-Fi")
        find("AI is unavailable. Your choices are kept; nothing was retried. Use this page’s local instructions and controls.")
        shot("ai-unavailable-scrolled")
        recreate(); networkStep()
        assertEquals(2, turns.get())
        assertFalse(DongleDraft.from(prefs.obdSetupDraft).wifiAcknowledged)
    }

    @Test fun pauseResumeRevokesGuideCommandsAndLegacyPairingCannotTargetSavedAdapter() = fixture { prefs, activity, backend ->
        val saved = "11:22:33:44:55:66"; val displayed = "AA:BB:CC:DD:EE:FF"
        prefs.obdTransport = "classic"; prefs.obdBluetoothAddress = saved
        guideCommand(prefs, "choose_transport", "classic")
        guideCommand(prefs, "back")
        guideCommand(prefs, "edit_settings", "address")
        guideCommand(prefs, "enter_address", displayed)
        assertEquals(displayed, guideStatus(prefs).getString("selected_address"))
        val blocked = runCatching { kotlinx.coroutines.runBlocking { ObdAssistant.pairSelected(context, prefs, "Pair selected adapter") } }
        assertTrue(blocked.exceptionOrNull()?.message.orEmpty().contains("visible dongle guide"))
        assertEquals(displayed, prefs.obdBluetoothAddress)
        assertEquals("", prefs.obdPairingPending) // No legacy intent was reserved or hardware request started.
        guideCommand(prefs, "back")
        guideCommand(prefs, "choose_transport", "tcp")
        guideCommand(prefs, "next")
        guideCommand(prefs, "request_action", "confirm_network")
        val before = guideStatus(prefs).getJSONObject("guide")
        assertFalse(before.isNull("pending_confirmation"))
        val token = before.getString("token")
        val draft = DongleDraft.from(prefs.obdSetupDraft)
        device.pressHome(); device.waitForIdle(500)
        assertNull(kotlinx.coroutines.runBlocking { ObdGuide.snapshot(prefs) })
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        var resumed: org.json.JSONObject? = null
        repeat(60) { if (resumed == null) { resumed = kotlinx.coroutines.runBlocking { ObdGuide.snapshot(prefs) }; android.os.SystemClock.sleep(50) } }
        val current = checkNotNull(resumed).getJSONObject("guide")
        instrumentation.runOnMainSync {
            assertSame(activity, androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single())
        }
        assertNotEquals(token, current.getString("token"))
        assertTrue(current.isNull("pending_confirmation"))
        assertEquals(draft, DongleDraft.from(prefs.obdSetupDraft))
        assertTrue(runCatching { guideCommand(prefs, "next", token = token) }.isFailure)
        assertEquals(draft, DongleDraft.from(prefs.obdSetupDraft))
        assertNoSideEffectRequests(backend)
    }

    @Test fun allFourConnectionsAndDirectSettingsAndUnknownPromptsSurviveRecreation() = fixture { prefs, _, server ->
        assertEquals("classic", DongleDraft.from(prefs.obdSetupDraft).transport)
        shot("entry")
        val positions = listOf("Bluetooth", "Wi-Fi", "USB cable").map { find(it).visibleBounds.top }
        if (context.resources.configuration.fontScale <= 1.3f) assertTrue(positions.zipWithNext().all { (a,b) -> a < b })
        assertNull(freshSetupNode(device, By.text("Bluetooth LE"), 300))
        repeat(4) { scrollPage(Direction.UP) }
        tap("Bluetooth"); tap("Adapter is plugged in")
        bluetoothStep()
        assertEquals(DonglePage.DEVICES, DongleDraft.from(prefs.obdSetupDraft).page)
        shot("phone-access")
        val beforeHelp = DongleDraft.from(prefs.obdSetupDraft)
        tap("Setup help"); find("A hand with this step"); tap("What do I do here?"); shot("local-help")
        assertEquals(beforeHelp, DongleDraft.from(prefs.obdSetupDraft))
        device.pressBack(); bluetoothStep()
        device.pressBack(); device.pressBack()
        tap("Connection"); tap("Connection type"); tap("USB cable"); tap("Adapter is plugged in")
        find("Choose a USB adapter"); shot("usb-empty")
        device.pressBack(); device.pressBack()
        find("Choose connection type"); tap("Wi-Fi"); tap("Adapter is plugged in")
        networkStep(); shot("wifi-network")
        tap("Use this network"); find("Add its network address")
        control("Adapter IPv4 address").text = "192.168.0.10"
        control("TCP port").text = "35001"
        instrumentation.runOnMainSync {
            val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single()
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        }
        assertEquals("192.168.0.10", prefs.obdHost)
        assertEquals(35001, prefs.obdPort)
        recreate(); find("Add its network address")
        assertNotNull(freshSetupNode(device, By.text("192.168.0.10")))
        assertNotNull(freshSetupNode(device, By.text("35001")))
        shot("wifi-endpoint")
        control("Adapter IPv4 address").text = "192."
        assertEquals("192.168.0.10", prefs.obdHost)
        guideCommand(prefs, "back")
        guideCommand(prefs, "request_action", "confirm_network"); tap("Confirm: I’ve selected the adapter network")
        find("Add its network address")
        assertNotNull(freshSetupNode(device, By.text("192.168.0.10")))
        tap("Continue to vehicle test"); find("Check what the car shares"); device.pressBack(); find("Wi-Fi OBD adapter")
        assertEquals("192.168.0.10", prefs.obdHost); assertEquals(35001, prefs.obdPort)
        shot("configured")
        prefs.obdPairingPending = "AA:BB:CC:DD:EE:FF"
        prefs.obdSetupDraft = DongleDraft(transport = "ble", address = "11:22:33:44:55:66", adapter = "Selected CX", page = DonglePage.PAIR).json().toString()
        recreate(); find("Pair selected adapter"); shot("pairing-unknown")
        assertEquals("AA:BB:CC:DD:EE:FF", prefs.obdPairingPending)
        assertNull(freshSetupNode(device, By.text("Connect selected CX"), 300))
        prefs.obdSetupDraft = DongleDraft(transport = "usb", page = DonglePage.USB_ACCESS,
            usbPending = ObdUsbIdentity("/dev/bus/usb/001/002", 2, 0x0403, 0x6001)).json().toString()
        recreate(); find("Selected USB access"); shot("usb-unknown")
        assertNotNull(DongleDraft.from(prefs.obdSetupDraft).usbPending)
        assertNull(freshSetupNode(device, By.text("Open Android USB prompt"), 300))
        prefs.obdSetupDraft = DongleDraft(transport = "usb", page = DonglePage.SERIAL).json().toString()
        recreate(); find("Check the serial speed"); shot("usb-speed")
        tap("Serial speed")
        clickSetupText(device, "38400 baud")
        find("38400 baud")
        assertEquals(38400, prefs.obdUsbBaud)
        tap("Done"); find("Adapter")
        assertNull(freshSetupNode(device, By.text("Save connection settings"), 300))
        prefs.obdPairingPending = ""
        for ((page, label) in listOf(DonglePage.TYPE to "connection-type", DonglePage.ADDRESS to "manual-address",
            DonglePage.DETAILS to "details", DonglePage.HELP to "help", DonglePage.PAIR to "classic-pair")) {
            prefs.obdSetupDraft = DongleDraft(transport = "classic", page = page, address = "AA:BB:CC:DD:EE:FF", adapter = "Manual adapter").json().toString()
            recreate(); find(if (page == DonglePage.TYPE) "Choose connection type" else page.title); shot(label)
        }
        prefs.obdSetupDraft = DongleDraft(transport = "ble", page = DonglePage.PAIR, address = "AA:BB:CC:DD:EE:FF", adapter = "Selected CX").json().toString()
        recreate(); find("Pair selected adapter"); shot("cx-connect")
        assertNoSideEffectRequests(server)
    }

    @Test fun voicePairingCannotOverwriteAnotherUnknownTargetOrForceCxBonding() = fixture { prefs, _, backend ->
        device.pressBack() // Exercise the legacy path outside the foreground guide.
        assertNull(kotlinx.coroutines.runBlocking { ObdGuide.snapshot(prefs) })
        prefs.obdTransport = "classic"; prefs.obdBluetoothAddress = "11:22:33:44:55:66"
        prefs.obdPairingPending = "AA:BB:CC:DD:EE:FF"
        val blocked = runCatching { kotlinx.coroutines.runBlocking { ObdAssistant.pairSelected(context, prefs, "Pair selected adapter") } }
        assertTrue(blocked.exceptionOrNull()?.message.orEmpty().contains("Check pairing status"))
        assertEquals("AA:BB:CC:DD:EE:FF", prefs.obdPairingPending)
        assertTrue(ObdAssistant.status(context, prefs).getBoolean("pairing_outcome_unknown"))
        prefs.obdTransport = "ble"; prefs.obdPairingPending = ""
        val cx = runCatching { kotlinx.coroutines.runBlocking { ObdAssistant.pairSelected(context, prefs, "Pair selected adapter") } }
        assertTrue(cx.exceptionOrNull()?.message.orEmpty().contains("Connect selected CX"))
        assertEquals("", prefs.obdPairingPending)
        assertNoSideEffectRequests(backend)
    }

    @Test fun workshopRegistersTwoAdaptersAndRestoresThemAfterRestart() =
        fixture(openDefaultAdapter = false, configure = { it.appView = AppView.WORKSHOP }) { prefs, _, backend ->
        fun returnToRegistry() {
            val add = By.desc("Add adapter").pkg(context.packageName)
            repeat(4) {
                if (freshSetupNode(device, add, 500) != null) return
                val entry = freshSetupNode(device, By.desc("Adapters").pkg(context.packageName), 300)
                if (entry != null && entry.isClickable) entry.click() else device.pressBack()
                device.waitForIdle()
            }
            find("Add adapter")
        }
        find("Talk")
        GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("home"))
        find("Diagnostics")
        assertNull(freshSetupNode(device, By.text("Adapters"), 300))
        assertTrue(preferenceGroups(prefs).flatMap { it.second }.none { it.key == "obd" })
        assertEquals(listOf("/diagnostics/adapter"), UiCatalog.available(AppView.WORKSHOP).filter { it.route == "obd-connection" }.map { it.path })
        assertFalse(UiCatalog.available(AppView.WORKSHOP).any { it.path == "/adapters" })
        tap("Diagnostics"); tap("Adapters"); find("Adapters"); shot("workshop-empty")
        tap("Add adapter"); find("Choose connection type")
        assertTrue(control("Talk").isEnabled)
        tap("Wi-Fi"); tap("Adapter is plugged in"); networkStep()
        val bench = prefs.selectedWorkshopAdapter
        guideCommand(prefs, "request_action", "confirm_network"); tap("Confirm: I’ve selected the adapter network")
        guideCommand(prefs, "set_endpoint", "192.168.0.10", "35001"); guideCommand(prefs, "next")
        find("Check what the car shares"); device.pressBack()
        find("Wi-Fi adapter"); shot("workshop-adapter")
        returnToRegistry()
        tap("Add adapter"); tap("Bluetooth"); tap("Adapter is plugged in"); bluetoothStep()
        assertTrue(control("Talk").isEnabled)
        assertTrue(control("Delete registration for Bluetooth adapter").isEnabled)
        tap("Delete registration for Bluetooth adapter"); waitForDialog("Delete Bluetooth adapter?"); tap("Cancel")
        bluetoothStep()
        returnToRegistry()
        recreate(); find("Adapters"); find("Wi-Fi adapter"); find("Bluetooth adapter")
        find("Filter adapters")
        assertTrue(control("Bluetooth adapter").isCheckable)
        assertTrue(control("Bluetooth adapter").isChecked)
        assertFalse(control("Wi-Fi adapter").isChecked)
        shot("workshop-list")
        tap("Wi-Fi adapter"); find("Wi-Fi adapter")
        assertEquals(bench, prefs.selectedWorkshopAdapter)
        assertEquals("192.168.0.10", prefs.obdHost); assertEquals(35001, prefs.obdPort)
        assertFalse(DongleDraft.from(prefs.obdSetupDraft).wifiAcknowledged)
        shot("workshop-selected")
        returnToRegistry()
        tap("Delete Bluetooth adapter")
        waitForDialog("Delete Bluetooth adapter?")
        shot("workshop-delete")
        tap("Delete")
        find("Wi-Fi adapter")
        assertEquals(listOf(bench), prefs.workshopAdapters.map { it.id })
        assertEquals(bench, prefs.selectedWorkshopAdapter)
        assertEquals(35001, prefs.obdPort)
        assertNoSideEffectRequests(backend)
    }

    @Test fun workshopFailedAdapterCanBeDeletedWithTheVoiceControlStillAvailable() = fixture { prefs, _, backend ->
        org.junit.Assume.assumeTrue(AdapterWifi.observe(context).connected == true)
        prefs.appView = AppView.WORKSHOP
        val spare = prefs.registerWorkshopAdapter("Spare adapter")
        val failed = prefs.registerWorkshopAdapter("Faulty adapter")
        val closedPort = ServerSocket(0).use { it.localPort }
        prefs.applyObdConnection(DongleDraft(transport = "tcp", adapter = "Wi-Fi adapter",
            host = "127.0.0.1", port = closedPort.toString(), wifiAcknowledged = true))
        recreate()
        GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("obd-connection"))
        find("Adapters")
        tap("Faulty adapter")
        assertTrue(control("Talk").isEnabled)
        tap("Check adapter connection")
        find("Couldn’t connect to the adapter")
        assertTrue(control("Try again").isEnabled)
        shot("workshop-failed-adapter")
        device.pressBack()
        find("Adapters")
        tap("Delete Faulty adapter")
        waitForDialog("Delete Faulty adapter?")
        tap("Cancel")
        assertEquals(failed, prefs.selectedWorkshopAdapter)
        tap("Delete Faulty adapter")
        waitForDialog("Delete Faulty adapter?")
        tap("Delete")
        find("Spare adapter")
        assertEquals(listOf(spare), prefs.workshopAdapters.map { it.id })
        assertTrue(control("Talk").isEnabled)
        assertNoSideEffectRequests(backend)
    }

    @Test fun bluetoothAccessUsesOneStatefulAndroidControlWithoutScanning() = fixture { prefs, _, backend ->
        assertTrue(control("Talk").isEnabled)
        tap("Bluetooth"); bluetoothStep()
        assertEquals(DonglePage.DEVICES, DongleDraft.from(prefs.obdSetupDraft).page)
        assertEquals("", prefs.obdPairingPending)
        val issue = bluetoothAccessIssue(TaskReadiness.bluetooth(context, ""), bluetoothRestricted(context))
        if (issue != null && issue.action.isNotEmpty()) {
            assertEquals(1, device.findObjects(By.text(issue.action)).size)
            guideCommand(prefs, "request_action", "phone_access")
            assertEquals(1, device.findObjects(By.text(issue.action)).size)
            assertNull(freshSetupNode(device, By.descStartsWith("Confirm:"), 200))
        }
        shot("ai-access-single-control")
        assertNoSideEffectRequests(backend)
    }

    @Test fun restoredSnapshotRecoveryUsesLocalHelpAndRejectsChangedAdapter() = fixture { prefs, _, backend ->
        val receipt = DongleReceipt("tcp", "Recovery fixture", "", "127.0.0.1", "35000", 115200)
        val draft = DongleDraft(transport = "tcp", adapter = receipt.adapter, host = receipt.host, port = receipt.port,
            wifiAcknowledged = true, receipt = receipt)
        prefs.applyObdConnection(draft)
        val car = ObdVehicle(java.util.UUID.randomUUID().toString(), "Montero fixture", "Mitsubishi-Montero", 2002)
        val store = ObdCaptureStore(context, prefs.accountKey)
        store.saveVehicles(listOf(car)); prefs.workingVehicleId = car.id
        val saved = store.save(car, ObdRead(emptyList(), true, ObdEcu(3, "486B00"),
            ObdPlan.metrics.map { ObdResult(it.request, "not_attempted") }, listOf(
                ObdSetupEvent("2026-12-08T00:00:00Z", "ATD", "OK\r", true),
                ObdSetupEvent("2026-12-08T00:00:01Z", "0100", "SEARCHING...\rUNABLE TO CONNECT\r", true),
                ObdSetupEvent("2026-12-08T00:00:02Z", "ATDPN", "A0\r", true)),
            "Vehicle protocol could not be identified"), draft.target + "|")
        recreate(); find("Recovery fixture"); tap("Test vehicle connection"); tap("Diagnostic snapshots"); tap("Read or open a saved snapshot")
        tap("Saved evidence and reports"); tap("Latest saved capture")
        find("Adapter could not connect to the vehicle"); find("Retry snapshot"); shot("saved-failure")
        assertEquals(saved.toString(), store.load()!!.toString()); assertNoSideEffectRequests(backend)
        tap("Help"); find("Help with vehicle setup"); find("Ask AI for setup help"); shot("saved-help")
        assertNoSideEffectRequests(backend)
        tap("Return to vehicle setup")
        prefs.applyObdConnection(draft.copy(port = "35001", receipt = receipt.copy(port = "35001")))
        recreate(); find("Test vehicle connection again")
        assertNull(freshSetupNode(device, By.text("Retry snapshot"), 300)); shot("changed-adapter-scrolled")
        assertEquals(saved.toString(), store.load()!!.toString()); assertNoSideEffectRequests(backend)
    }

    @Test fun guidedAdapterSetupPersonal() = guidedAdapterSetup(AppView.PERSONAL)

    @Test fun guidedAdapterSetupWorkshop() = guidedAdapterSetup(AppView.WORKSHOP)

    @Test fun recoveredAdapterCompletesGuidedSetupPersonal() = guidedAdapterSetup(AppView.PERSONAL, recovers = true)

    @Test fun recoveredAdapterCompletesGuidedSetupWorkshop() = guidedAdapterSetup(AppView.WORKSHOP, recovers = true)

    @Test fun guidedSetupLayoutPersonal() = guidedAdapterSetup(AppView.PERSONAL, layoutOnly = true)

    @Test fun guidedSetupLayoutWorkshop() = guidedAdapterSetup(AppView.WORKSHOP, layoutOnly = true)

    @Test fun signedSetupRepairsAndEnablesMetricsWithOneTap() {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("setupBackend")
        val token = args.getString("setupBackendToken")
        org.junit.Assume.assumeTrue(BuildConfig.OBD_TRIALS_ENABLED && url != null && token != null)
        fixture(openDefaultAdapter = false) { prefs, _, _ ->
            prefs.saveServer(checkNotNull(url), checkNotNull(token))
            prefs.appView = AppView.PERSONAL
            ServerSocket(0).use { socket ->
                val executor = Executors.newSingleThreadExecutor()
                val commands = Collections.synchronizedList(mutableListOf<Pair<Int, String>>())
                val server = executor.submit {
                    repeat(4) { connection ->
                        socket.accept().use { client ->
                            val input = client.getInputStream()
                            val output = client.getOutputStream()
                            while (true) {
                                val command = StringBuilder()
                                var byte = input.read()
                                while (byte != -1 && byte != '\r'.code) {
                                    command.append(byte.toChar())
                                    byte = input.read()
                                }
                                if (byte == -1) break
                                val request = command.toString()
                                commands += connection to request
                                val reply = when (request) {
                                    "ATD" -> "ELM327 v1.5"
                                    "ATDPN" -> "A6"
                                    "0100" -> "7E8 06 41 00 00 10 00 00"
                                    "010C" -> "7E8 04 41 0C 00 00"
                                    else -> if (request.startsWith("AT")) "OK" else "NO DATA"
                                }
                                output.write("$reply\r>".toByteArray(Charsets.US_ASCII))
                                output.flush()
                            }
                        }
                    }
                }
                try {
                    prefs.applyObdConnection(DongleDraft(transport = "tcp", adapter = "Repair fixture",
                        host = "127.0.0.1", port = socket.localPort.toString(), wifiAcknowledged = true))
                    recreate()
                    instrumentation.runOnMainSync {
                        val resumed = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single() as MainActivity
                        resumed.navigate("obd")
                    }
                    tap("Set up this adapter")
                    assertTrue(commands.isEmpty())
                    tap("Check adapter and fix issues")
                    assertNotNull(freshSetupNode(device, By.text("Fix applied"), 90_000))
                    find("Engine speed · 0 rpm")
                    assertEquals(listOf(2 to "010C"), commands.filter { it.second == "010C" })
                    val adapter = obdConfiguredAdapterDigest(prefs)
                    val trials = ObdTrialStore(context, prefs.accountKey)
                    val enabled = checkNotNull(trials.active(prefs.deviceId, adapter))
                    assertEquals("archived", trials.result(enabled.caseId)!!.getJSONObject("archive").getString("status"))
                    shot("guided-fix-applied")
                    tap("Open Metrics")
                    find("Metrics")
                    tap("Recording")
                    tap("Start OBD recording")
                    kotlinx.coroutines.runBlocking {
                        kotlinx.coroutines.withTimeout(30_000) {
                            while (true) {
                                val session = ObdMonitoringService.active.value
                                val sample = session?.let { id ->
                                    ObdTelemetry(context, prefs.accountKey).use { store ->
                                        val rows = store.page(id)
                                        (0 until rows.length()).map(rows::getJSONObject).firstOrNull {
                                            it.optString("request") == "010C" && it.has("reading")
                                        }
                                    }
                                }
                                if (sample != null) {
                                    assertEquals(0.0, sample.getJSONObject("reading").getDouble("value"), 0.0)
                                    assertEquals(enabled.selection!!.digest,
                                        sample.getJSONObject("adapter_evidence").getString("package_sha256"))
                                    break
                                }
                                kotlinx.coroutines.delay(250)
                            }
                        }
                    }
                    assertTrue(commands.contains(3 to "010C"))
                    tap("Stop OBD recording")
                    server.get(10, java.util.concurrent.TimeUnit.SECONDS)
                } finally {
                    ObdMonitoringService.stop(context)
                    socket.close()
                    server.cancel(true)
                    executor.shutdownNow()
                }
            }
        }
    }

    private fun guidedAdapterSetup(view: AppView, recovers: Boolean = false, layoutOnly: Boolean = false) {
        org.junit.Assume.assumeTrue(BuildConfig.OBD_TRIALS_ENABLED)
        InstrumentationRegistry.getArguments().getString("nativeUiFamily")?.let { family ->
            assertEquals("Native UI family", family == "phone", context.usesPhoneActivities())
        }
        val offlinePort = ServerSocket(0).use { it.localPort }
        fixture(openDefaultAdapter = false, configure = { prefs ->
            prefs.appView = view
            if (view == AppView.WORKSHOP) prefs.registerWorkshopAdapter("Adapter setup fixture")
            prefs.applyObdConnection(DongleDraft(transport = "tcp", adapter = "Adapter setup fixture",
                host = "127.0.0.1", port = offlinePort.toString(), wifiAcknowledged = true))
        }) { prefs, _, backend ->
            find("Talk")
            GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("obd"))
            if (view == AppView.WORKSHOP) {
                find("Adapters")
                tap("Adapter setup fixture")
            } else find("Adapter setup fixture")
            find("Set up this adapter")
            tap("Set up this adapter")
            find("Check adapter and fix issues")
            assertNoSideEffectRequests(backend)
            if (!recovers) shot("guided-check-${view.name.lowercase()}")
            if (layoutOnly) {
                for (label in listOf("Check the adapter", "Check adapter and fix issues", "What gets sent")) find(label)
                assertNull(freshSetupNode(device, By.text("Check details"), 300))
                assertNoSideEffectRequests(backend)
                return@fixture
            }
            if (recovers) {
                ServerSocket(offlinePort).use { socket ->
                    val commands = Collections.synchronizedList(mutableListOf<String>())
                    val executor = Executors.newSingleThreadExecutor()
                    val server = executor.submit {
                        socket.accept().use { client ->
                            val input = client.getInputStream()
                            val output = client.getOutputStream()
                            while (true) {
                                val command = StringBuilder()
                                var byte = input.read()
                                while (byte != -1 && byte != '\r'.code) {
                                    command.append(byte.toChar())
                                    byte = input.read()
                                }
                                if (byte == -1) break
                                commands += command.toString()
                                val reply = when (commands.last()) {
                                    "ATDPN" -> "A6"
                                    "0100" -> "7E8 06 41 00 00 10 00 00"
                                    "010C" -> "7E8 04 41 0C 00 00"
                                    else -> "OK"
                                }
                                output.write("$reply\r>".toByteArray(Charsets.US_ASCII))
                                output.flush()
                            }
                        }
                    }
                    try {
                        tap("Check adapter and fix issues")
                        find("Last vehicle check passed")
                        find("Engine speed · 0 rpm")
                        find("Open Metrics")
                        shot("guided-ready-${view.name.lowercase()}")
                        server.get(5, java.util.concurrent.TimeUnit.SECONDS)
                        assertEquals(1, commands.count { it == "0100" })
                        assertEquals(1, commands.count { it == "010C" })
                        tap("Check details")
                        find("Live reading verified during the check")
                        shot("guided-details-${view.name.lowercase()}")
                        tap("Reset adapter setup")
                        waitForDialog("Reset adapter setup?")
                        shot("guided-reset-${view.name.lowercase()}")
                        tap("Cancel")
                        find("Last vehicle check passed")
                        tap("Reset adapter setup")
                        waitForDialog("Reset adapter setup?")
                        tap("Reset setup")
                        find("Check adapter and fix issues")
                        val reports = ObdReportStore(context, prefs.accountKey)
                        assertNull(reports.setupRun(obdConfiguredAdapterDigest(prefs)))
                        assertEquals(socket.localPort, prefs.obdPort)
                        assertEquals(1, commands.count { it == "0100" })
                        assertTrue(reports.reports().isEmpty())
                        assertNoSideEffectRequests(backend)
                    } finally {
                        server.cancel(true)
                        executor.shutdownNow()
                    }
                }
                return@fixture
            }
            tap("Check adapter and fix issues")
            find("Couldn’t connect to the adapter")
            find("Run check again")
            assertNoSideEffectRequests(backend)
            assertTrue(ObdReportStore(context, prefs.accountKey).reports().isEmpty())
            tap("What gets sent")
            find("The adapter’s Bluetooth address or network address, VIN, location, conversations, and saved vehicle readings stay on this phone during setup.")
            shot("guided-link-failed-${view.name.lowercase()}")
            recreate()
            find("Couldn’t connect to the adapter")
            find("Run check again")
            assertNoSideEffectRequests(backend)
        }
    }

    @Test fun vehicleCapabilityGuideUsesSavedCarWhenVinIsUnavailable() = capabilityGuide(false, AppView.PERSONAL)

    @Test fun vehicleCapabilityGuideConfirmsReportedVinOnWorkshopAdapter() = capabilityGuide(true, AppView.WORKSHOP)

    @Test fun vehicleCapabilityGuideCanSkipMissingVin() = capabilityGuide(false, AppView.PERSONAL, skipVin = true)

    @Test fun vehicleCapabilityGuideCanSkipReportedVin() = capabilityGuide(true, AppView.WORKSHOP, skipVin = true)

    private fun capabilityGuide(vinAvailable: Boolean, view: AppView, skipVin: Boolean = false) = fixture(openDefaultAdapter = false) { prefs, _, backend ->
        val vin = "1G1JC5444R7252367"
        val car = ObdVehicle.profile(java.util.UUID.randomUUID().toString(), "Chevrolet", "Cavalier", 1994, vin, "")
        val otherCar = ObdVehicle.profile(java.util.UUID.randomUUID().toString(), "Toyota", "Camry", 2020, "", "")
        val store = VehicleStore(context, prefs.accountKey)
        val savedCars = if (skipVin) listOf(car, otherCar) else listOf(car)
        val initialSelection = if (skipVin) otherCar.id else ""
        store.saveVehicles(savedCars)
        prefs.workingVehicleId = initialSelection
        val accountHash = java.security.MessageDigest.getInstance("SHA-256").digest(prefs.accountKey.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val capabilities = File(context.filesDir, "obd-capabilities/$accountHash")
        prefs.appView = view
        if (view == AppView.WORKSHOP) prefs.registerWorkshopAdapter("Capability fixture")
        val commands = Collections.synchronizedList(mutableListOf<String>())
        val executor = Executors.newSingleThreadExecutor()
        ServerSocket(0).use { server ->
            server.soTimeout = 25000
            val served = executor.submit {
                server.accept().use { link ->
                    val input = link.getInputStream()
                    val output = link.getOutputStream()
                    val command = StringBuilder()
                    while (true) {
                        val byte = input.read()
                        if (byte == -1) break
                        if (byte != 13) { command.append(byte.toChar()); continue }
                        val request = command.toString()
                        commands += request
                        command.setLength(0)
                        val reply = when (request) {
                            "ATDPN" -> "A6"
                            "0100" -> "7E8 06 41 00 00 10 00 00"
                            "0902" -> if (vinAvailable) "7E8 10 14 49 02 01 31 47 31\r7E8 21 4A 43 35 34 34 34 52\r7E8 22 37 32 35 32 33 36 37" else "NO DATA"
                            else -> "OK"
                        }
                        output.write((reply + "\r>").toByteArray(Charsets.US_ASCII))
                        output.flush()
                    }
                }
            }
            try {
                prefs.applyObdConnection(DongleDraft(transport = "tcp", adapter = "Capability fixture",
                    host = "127.0.0.1", port = server.localPort.toString(), wifiAcknowledged = true))
                recreate()
                GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest = NavigationRequest("obd"))
                if (view == AppView.WORKSHOP) tap("Capability fixture")
                tap("Test vehicle connection"); find("Check what the car shares")
                assertTrue(commands.isEmpty())
                tap("Test vehicle connection")
                if (vinAvailable) {
                    find("Confirm the reported VIN"); find(vin)
                    tap(if (skipVin) "Skip VIN" else "Use this VIN")
                } else {
                    find("Which car is connected?"); find("Scan VIN"); find("Type VIN")
                    if (skipVin) tap("Skip VIN")
                    else {
                        tap("Choose a saved car"); tap("1994 Chevrolet Cavalier"); tap("Use this car")
                    }
                }
                find("Supported readings"); find("Engine speed")
                if (skipVin) {
                    find("These results won’t be saved to a car.")
                    device.pressBack()
                    tap("Type VIN"); find("Enter the VIN"); tap("Skip VIN")
                    find("Supported readings"); find("Engine speed")
                }
                assertEquals(initialSelection, prefs.workingVehicleId)
                tap("Done"); find("Capability fixture")
                assertEquals(if (skipVin) initialSelection else car.id, prefs.workingVehicleId)
                assertEquals(savedCars, store.vehicles())
                assertEquals(if (skipVin) 0 else 1, capabilities.listFiles().orEmpty().size)
                assertEquals(listOf("0100", "0902"), commands.filterNot { it.startsWith("AT") })
                assertNoSideEffectRequests(backend)
                served.get(5, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                executor.shutdownNow()
                capabilities.deleteRecursively()
            }
        }
    }

    @Test fun explicitVehicleTestFailedSnapshotRecoveryAndUploadRemainSeparateAndExplicit() = fixture { prefs, _, backend ->
        val socket = ServerSocket(0)
        val commands = Collections.synchronizedList(mutableListOf<String>())
        val executor = Executors.newSingleThreadExecutor()
        val releaseDiscovery = java.util.concurrent.CountDownLatch(1)
        val serving = executor.submit {
            repeat(3) { attempt ->
                socket.accept().use { client ->
                    val input = client.getInputStream(); val output = client.getOutputStream()
                    while (true) {
                        val command = StringBuilder()
                        while (true) {
                            val byte = input.read()
                            if (byte == -1) break
                            if (byte == 13) break
                            command.append(byte.toChar())
                        }
                        if (command.isEmpty()) break
                        val cmd = command.toString(); commands += cmd
                        if (commands.size == 1) releaseDiscovery.await(20, java.util.concurrent.TimeUnit.SECONDS)
                        val response = when {
                            cmd == "ATDPN" -> if (attempt == 1) "A0\r" else "A6\r"
                            cmd.startsWith("AT") -> "OK\r"
                            cmd == "0100" -> if (attempt == 1) "SEARCHING...\rUNABLE TO CONNECT\r\r" else "7E8 06 41 00 00 00 00 00\r"
                            else -> "NO DATA\r"
                        }
                        output.write((response + ">").toByteArray(Charsets.US_ASCII)); output.flush()
                    }
                }
            }
        }
        try {
            val receipt = DongleReceipt("tcp", "Test fixture endpoint", "", "127.0.0.1", socket.localPort.toString(), 115200)
            prefs.applyObdConnection(DongleDraft(transport = "tcp", adapter = receipt.adapter, host = receipt.host, port = receipt.port,
                wifiAcknowledged = true, receipt = receipt))
            recreate()
            find("Test fixture endpoint"); tap("Test vehicle connection")
            find("What the test does"); shot("vehicle-test")
            assertTrue(commands.isEmpty()); assertNoSideEffectRequests(backend)
            assertNull(freshSetupNode(device, By.text("Choose a vehicle"), 300))
            assertNull(freshSetupNode(device, By.text("Add a vehicle"), 300))
            tap("Diagnostic snapshots"); tap("Read or open a saved snapshot")
            tap("Test vehicle connection"); find("Cancel waiting; keep evidence"); releaseDiscovery.countDown(); find("Choose an ECU"); find("ECU 7E8"); shot("ecu-results")
            assertEquals(10, commands.size)
            tap("ECU 7E8"); tap("Snapshot details"); find("What will be read"); shot("read-plan")
            assertEquals(10, commands.size)
            tap("Read and save on phone"); find("Adapter could not connect to the vehicle")
            find("No parameters were read."); shot("snapshot-failed")
            val failureCount = commands.size
            assertTrue(commands.drop(10).all { it.startsWith("AT") || it == "0100" })
            assertNoSideEffectRequests(backend)
            val store = ObdCaptureStore(context, prefs.accountKey)
            val failed = checkNotNull(store.load())
            val original = failed.toString()
            assertNotNull(store.retryTarget(failed))
            assertNull(ObdCaptureStore(context, prefs.accountKey + "-other").retryTarget(failed))
            assertEquals(24, failed.getJSONObject("acquisition").getJSONArray("results").length())
            assertNull(freshSetupNode(device, By.textContains(": not attempted"), 300))
            tap("Show capture details"); find("SEARCHING...\nUNABLE TO CONNECT"); shot("snapshot-details-scrolled")
            tap("Hide capture details")
            tap("Help")
            find("Help with vehicle setup"); find("Ask AI for setup help"); shot("snapshot-help")
            assertNoSideEffectRequests(backend)
            tap("Return to vehicle setup")
            recreate()
            find("Adapter could not connect to the vehicle"); find("Retry snapshot"); shot("snapshot-restored")
            assertEquals(failureCount, commands.size); assertEquals(original, store.load()!!.toString())
            tap("Return to vehicle test"); tap("Saved evidence and reports"); tap("Latest saved capture")
            find("Adapter could not connect to the vehicle"); find("Retry snapshot")
            assertEquals(failureCount, commands.size)
            tap("Retry snapshot"); find("Capture saved on your phone"); shot("capture")
            assertEquals("7E8", store.load()!!.getJSONObject("acquisition").getString("ecu"))
            assertFalse(store.load()!!.getJSONObject("acquisition").getBoolean("interrupted"))
            assertNotEquals(original, store.load()!!.toString())
            assertTrue(File(context.filesDir, "obd").walkTopDown().any { it.isFile && it.name.matches(Regex("[a-f0-9]{64}\\.json")) && it.readText() == original })
            assertTrue(commands.contains("0902")); assertTrue(commands.contains("0A"))
            assertFalse(commands.any { it in setOf("04", "08") })
            val completeCount = commands.size
            recreate()
            find("Saved capture"); find("Send capture to GarageAid")
            assertEquals(completeCount, commands.size); assertNoSideEffectRequests(backend)
            val prior = store.beginUpload(checkNotNull(store.load()))
            recreate(); find("Check upload status"); shot("upload-unknown-scrolled")
            assertNoSideEffectRequests(backend)
            tap("Check upload status")
            val checked = checkNotNull(backend.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("GET", checked.method)
            assertEquals("/v1/diagnostics/capture-uploads/${prior.getString("id")}", checked.path)
            assertEquals(completeCount, commands.size)
            assertEquals("unknown", store.uploadState(checkNotNull(store.load()))!!.getString("status"))
        } finally { releaseDiscovery.countDown(); socket.close(); serving.cancel(true); executor.shutdownNow() }
    }
}
