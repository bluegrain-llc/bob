package com.bluegrain.garageaid
import com.bluegrain.garageaid.ui.phone.GarageAidTheme

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The real production bridge drives real native pages. No accessibility service or model is mocked in it. */
@RunWith(AndroidJUnit4::class)
class UiFilesystemDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun request(operation: String, path: String = "/", query: String = "", by: String = "both",
        revision: String = "", action: String = "", value: String = "", cursor: String = "") = JSONObject()
        .put("operation",operation).put("path",path).put("query",query).put("search_by",by).put("cursor",cursor)
        .put("limit",50).put("revision",revision).put("action",action).put("value",value)
    private fun call(prefs: GarageAidPreferences, args: JSONObject, userText: String? = null) = runBlocking {
        val text = userText ?: if (args.getString("operation") == "open") {
            val target = args.getString("path")
            val page = if (target == "/settings/recording-space") "App storage" else
                UiCatalog.available(prefs.appView, context.usesPhoneActivities())
                    .firstOrNull { it.path == target }?.name
            "Open ${page.orEmpty()}"
        } else "Use this control"
        UiFilesystem.execute(prefs, args, text)
    }
    private fun entries(result: JSONObject) = result.getJSONArray("entries").let { a -> (0 until a.length()).map(a::getJSONObject) }
    private fun listing(prefs: GarageAidPreferences): JSONObject {
        val path = UiFilesystem.summary(prefs).getString("current_path")
        return call(prefs,request("list",path))
    }
    private fun widget(prefs: GarageAidPreferences, name: String, type: String? = null): Pair<JSONObject,JSONObject> {
        var cursor = ""
        repeat(20) {
            val result = call(prefs,request("list",UiFilesystem.summary(prefs).getString("current_path"),cursor=cursor))
            entries(result).firstOrNull {
                it.optBoolean("mounted") && it.has("actions") && it.getString("name") == name &&
                    (type == null || it.getString("type") == type)
            }?.let { return result to it }
            if(result.isNull("next_cursor")) error("No native widget $name in $result")
            cursor = result.getString("next_cursor")
        }
        error("Too many UI pages")
    }
    private fun act(prefs: GarageAidPreferences, name: String, action: String = "click", value: String = "", type: String? = null, userText: String = name): JSONObject {
        repeat(5) { attempt ->
            val (page, widget) = widget(prefs, name, type)
            try {
                return call(prefs, request("act", widget.getString("path"),
                    revision = page.getString("revision"), action = action, value = value), userText)
            } catch (error: IllegalStateException) {
                // A transient layout update can invalidate discovery before the action runs.
                // Re-discover only after a rejection that occurs before invoking the control.
                if (attempt == 4 || error.message?.startsWith("The UI changed.") != true) throw error
                instrumentation.waitForIdleSync()
            }
        }
        error("No current revision for $name")
    }
    private fun openDynamic(prefs: GarageAidPreferences, entry: JSONObject): JSONObject {
        val path = entry.getString("path")
        val directory = path.substringBeforeLast('/')
        val name = entry.getString("name")
        repeat(5) { attempt ->
            instrumentation.waitForIdleSync()
            val page = call(prefs, request("list", directory))
            assertTrue("$path is not openable in $page", entries(page).any {
                it.getString("path") == path && it.optBoolean("dynamic") && it.optBoolean("can_open")
            })
            try {
                return call(prefs, request("open", path, revision = page.getString("revision")), "Open $name")
            } catch (error: IllegalStateException) {
                // This rejection occurs before navigation. Rediscover the same entry after layout changes.
                if (attempt == 4 || error.message?.startsWith("The dynamic UI changed.") != true) throw error
            }
        }
        error("No current revision for $path")
    }
    private fun await(message: String = "Native UI did not reach the expected state", test: () -> Boolean) {
        val end = SystemClock.uptimeMillis()+8000
        while(!test() && SystemClock.uptimeMillis()<end) Thread.sleep(50)
        assertTrue(message, test())
    }
    private fun fixture(socketListener: WebSocketListener? = null, failFirstUiProbe: Boolean = false,
        test: (GarageAidPreferences, MainActivity) -> Unit) {
        val storage = context.getSharedPreferences("garageaid",Context.MODE_PRIVATE)
        val previous = storage.all.toMap()
        val previousRuntime = GarageAidRuntime.state.value
        var activity: MainActivity? = null
        val firstProbe = AtomicBoolean(failFirstUiProbe)
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path == "/v1/socket" && socketListener != null) {
                        return MockResponse().withWebSocketUpgrade(socketListener)
                    }
                    if (request.path == "/v1/ui" && firstProbe.getAndSet(false)) {
                        return MockResponse().setResponseCode(503)
                    }
                    return MockResponse().setHeader("Content-Type","application/json").setBody(when(request.path) {
                    "/v1/access" -> "{\"ai\":true,\"plan\":\"paid\"}"
                    "/v1/ui" -> "{\"protocol\":1,\"tool\":\"app.ui\",\"enabled\":true,\"operations\":[\"list\",\"read\",\"search\",\"open\",\"point\",\"act\"]}"
                    "/v1/voice" -> "{\"gemini_live\":{\"available\":${socketListener != null}}}"
                    else -> "{}"
                    })
                }
            }
            start()
        }
        var account = ""
        try {
            device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard")
            storage.edit().clear().commit()
            val prefs = GarageAidPreferences(context)
            prefs.saveServer(server.url("/").toString().trimEnd('/'),"ui-filesystem-fixture-${UUID.randomUUID()}")
            account = prefs.accountKey
            prefs.aiAccess = true; prefs.appView = AppView.PERSONAL; prefs.helperName = "Sam"
            prefs.setConfiguredCamera("camera:0"); prefs.finishSetup()
            InstrumentationRegistry.getArguments().getString("appStorageScreenshot")?.let { prefs.appearance = it }
            GarageAidRuntime.state.value = GarageAidState(needsResume=true)
            activity = instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            await { UiFilesystem.summary(prefs).getString("current_path") == "/chat" }
            val chatMenu = freshSetupNode(device, By.desc("Chat menu").pkg(context.packageName), 10_000)
                ?: error("Chat menu is missing. Foreground package: ${device.currentPackageName}")
            chatMenu.click()
            val garage = freshSetupNode(device, By.text("Garage").pkg(context.packageName))
                ?: error("Garage is missing from the chat menu")
            garage.click()
            await { UiFilesystem.summary(prefs).getString("current_path") == "/home" }
            if (failFirstUiProbe) {
                await { GarageAidRuntime.state.value.status.startsWith("UI assistance could not verify") }
                assertFalse(GarageAidRuntime.state.value.uiProtocolAvailable)
            } else {
                await { GarageAidRuntime.state.value.uiProtocolAvailable }
            }
            device.waitForIdle()
            test(prefs,activity)
        } finally {
            instrumentation.runOnMainSync {
                activity?.finish()
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().forEach { it.finish() }
            }
            val edit = storage.edit().clear()
            previous.forEach { (k,v) -> when(v) { is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v); is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v); is Set<*> -> edit.putStringSet(k,v.filterIsInstance<String>().toSet()) } }
            edit.commit(); GarageAidRuntime.state.value = previousRuntime
            if (account.isNotEmpty()) {
                val drafts = context.getSharedPreferences("vehicle-editor", Context.MODE_PRIVATE)
                val cleanup = drafts.edit()
                drafts.all.keys.filter { key ->
                    key.substringAfter(':').substringBefore(':') == account
                }.forEach(cleanup::remove)
                cleanup.commit()
                val digest = CarKnowledgeStore.sha(account.toByteArray())
                File(context.filesDir, "workshop/$digest.json").delete()
                File(context.filesDir, "vehicles/$digest").deleteRecursively()
            }
            server.shutdown()
        }
    }
    @Test fun chatAttachmentMenuOpensFilesAndBothViewfindersInEachAppView() = fixture { prefs, activity ->
        val expectedFamily = InstrumentationRegistry.getArguments().getString("nativeUiFamily")
        if (expectedFamily != null) {
            assertEquals(expectedFamily == "phone", activity.resources.configuration.smallestScreenWidthDp < 600)
        }
        fun tap(selector: BySelector) {
            checkNotNull(device.wait(Until.findObject(selector.pkg(context.packageName)), 8_000)) {
                "Missing attachment control $selector"
            }.click()
        }
        fun expect(path: String) = await("Expected $path") {
            UiFilesystem.summary(prefs).getString("current_path") == path
        }
        for (view in AppView.entries) {
            instrumentation.runOnMainSync {
                prefs.appView = view
                activity.navigate("chat")
            }
            expect("/chat")
            tap(By.desc("Add attachment"))
            for (label in listOf("Attach a file", "Take a photo", "Take a video")) {
                assertTrue("Missing $label in ${view.label}",
                    device.wait(Until.hasObject(By.text(label).pkg(context.packageName)), 8_000))
            }
            device.pressBack()
            assertTrue(device.wait(Until.gone(By.text("Attach a file").pkg(context.packageName)), 5_000))

            tap(By.desc("Add attachment"))
            val otherView = AppView.entries.first { it != view }
            instrumentation.runOnMainSync { prefs.appView = otherView }
            assertTrue("Attachment menu remained open after switching views",
                device.wait(Until.gone(By.text("Attach a file").pkg(context.packageName)), 5_000))
            instrumentation.runOnMainSync { prefs.appView = view }
            expect("/chat")

            val picker = instrumentation.addMonitor(
                IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply { addDataType("*/*") }, null, false,
            )
            try {
                tap(By.desc("Add attachment"))
                tap(By.text("Attach a file"))
                await("Android Files did not open") { device.currentPackageName?.endsWith(".documentsui") == true }
                assertEquals("Attach a file must request a document result", 1, picker.hits)
                device.pressBack()
                expect("/chat")
            } finally {
                instrumentation.removeMonitor(picker)
            }

            for ((label, path) in listOf("Take a photo" to "/capture/photo", "Take a video" to "/capture/video")) {
                tap(By.desc("Add attachment"))
                tap(By.text(label))
                expect(path)
                device.pressBack()
                expect("/chat")
            }
        }
    }

    @Test fun recreatedChatCaptureTargetStagesInOriginEvenWhenAnotherChatIsSelected() = fixture { prefs, activity ->
        instrumentation.runOnMainSync {
            activity.navigate("chat")
            activity.openChatCapture("photo")
        }
        val original = checkNotNull(activity.chatCaptureTarget)
        val restored = MainActivity.ChatCaptureTarget(
            original.account, original.viewRevision, original.dialog, original.newChat,
        )
        LocalLibrary(context, prefs).use { library ->
            assertNull(library.index.session(original.dialog))
            val otherChat = library.newSession()
            val captures = listOf("photo", "video").map { kind ->
                LibraryDatabase.Media().apply {
                    id = UUID.randomUUID().toString()
                    type = kind
                    status = "ready"
                }.also { library.index.save(it) }
            }
            instrumentation.runOnMainSync {
                prefs.selectedDialog = otherChat.id
                assertTrue(activity.finishLocalCapture(captures[0], original))
                assertTrue(activity.finishLocalCapture(captures[1], restored))
                assertEquals(otherChat.id, prefs.selectedDialog)
            }
            assertEquals(captures.map { it.id }.toSet(),
                library.index.media().filter { it.stagedSession == original.dialog }.map { it.id }.toSet())
        }
    }

    @Test fun appStorageReportsUsageAndKeepsCleanupAndRecordingSeparate() = fixture { prefs, _ ->
        fun expect(path: String) = await { UiFilesystem.summary(prefs).getString("current_path") == path }
        fun click(selector: BySelector) = checkNotNull(device.wait(Until.findObject(selector.pkg(context.packageName)), 5000)).click()
        val file = File.createTempFile("app-storage-fixture-", ".tmp", context.cacheDir).apply { writeText("temporary file") }
        try {
            assertTrue((appStorageUsage(context, prefs, prefs.accountKey).total ?: 0) > 0)
            assertTrue(call(prefs, request("open", "/settings/recording-space")).getBoolean("opened"))
            expect("/settings/app-storage")
            await { device.hasObject(By.text("Used by GarageAid")) }
            assertFalse(device.hasObject(By.desc("Start recording")))
            InstrumentationRegistry.getArguments().getString("appStorageScreenshot")?.let { theme ->
                device.waitForIdle()
                device.takeScreenshot(File(context.getExternalFilesDir(null), "app-storage-$theme.png"))
            }
            click(By.desc("Cache"))
            expect("/settings/app-storage/cache")
            click(By.text("Clear cache"))
            await { device.hasObject(By.text("Clear cache?")) }
            click(By.text("Cancel"))
            assertTrue(file.exists())
            device.pressBack()
            expect("/settings/app-storage")
            click(By.desc("Recording limits"))
            expect("/settings/video-limits")
            click(By.desc("Back"))
            expect("/settings/app-storage")
        } finally { file.delete() }
    }

    @Test fun toolbarOpensTheParentWhileAndroidBackReturnsToThePreviousScreen() = fixture { prefs, _ ->
        fun expect(path: String) = await { UiFilesystem.summary(prefs).getString("current_path") == path }
        fun open(path: String) {
            assertTrue(call(prefs, request("open", path)).getBoolean("opened"))
            expect(path)
        }
        fun up() {
            val toolbarArrow = device.wait(Until.findObject(By.desc("Back").pkg(context.packageName)), 5000)
            assertNotNull(toolbarArrow)
            toolbarArrow.click()
        }

        open("/capture")
        open("/devices")
        device.pressBack()
        expect("/capture")
        open("/devices")
        up()
        expect("/settings")
        device.pressBack()
        expect("/home")

        open("/library/conversations")
        open("/library/conversation")
        device.pressBack()
        expect("/library/conversations")
        up()
        expect("/library")

        open("/cars")
        act(prefs, "Add car")
        expect("/cars/editor")
        act(prefs, "Make", "set_text", "Honda", "field")
        up()
        expect("/cars")
        act(prefs, "Resume car draft")
        expect("/cars/editor")
        assertEquals("Honda", VinEntryStore(context, prefs).load().getString("make"))
    }

    @Test fun uiFilesystemOpensRealPagesEditsAndSavesUsingNativeValidation() = fixture { prefs,_ ->
        val root = call(prefs,request("list"))
        assertTrue(entries(root).any { it.getString("path") == "/cars" })
        assertFalse("Only top-level entries belong in the initial prompt",UiFilesystem.summary(prefs).toString().contains("Save car"))
        assertTrue(call(prefs,request("open","/cars")).getBoolean("opened"))
        act(prefs,"Add car")
        await { UiFilesystem.summary(prefs).getString("current_path") == "/cars/editor" }
        act(prefs,"Make","set_text","Honda","field")
        act(prefs,"Model","set_text","Civic","field")
        act(prefs,"Year","set_text","2020","field")
        val before = VehicleStore(context,prefs.accountKey).vehicles().size
        val (page,save) = widget(prefs,"Save car","button")
        val point = call(prefs,request("point",save.getString("path"),revision=page.getString("revision")))
        assertTrue(point.getBoolean("highlighted")); assertFalse(point.getBoolean("changed"))
        assertEquals(before,VehicleStore(context,prefs.accountKey).vehicles().size)
        Thread.sleep(250)
        val dir = File(context.getExternalFilesDir(null),"ui-filesystem").apply { mkdirs() }
        assertTrue(device.takeScreenshot(File(dir,"point-save-car.png")))
        val accepted = act(prefs, "Save car", type = "button")
        assertTrue(accepted.getBoolean("accepted"))
        await { VehicleStore(context,prefs.accountKey).vehicles().size == before+1 }
        assertEquals("Civic",VehicleStore(context,prefs.accountKey).vehicles().last().model)
        assertTrue(call(prefs,request("open","/settings/video-limits")).getBoolean("opened"))
        val limits = listing(prefs)
        assertTrue(entries(limits).all { it.getString("path").startsWith("/settings/video-limits/") && it.getString("description").isNotBlank() })
    }
    @Test fun uiFilesystemVinScanStartsImmediatelyOnlyForAScanRequest() = fixture { prefs,_ ->
        org.junit.Assume.assumeTrue(context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        prefs.setConfiguredCamera(runBlocking { CameraSource.cameras(context).first().first })
        assertTrue(call(prefs,request("open","/settings/connections")).getBoolean("opened"))
        val userText = "Scan the VIN without saving the car"
        fun scanCall(args: JSONObject) = runBlocking { UiFilesystem.execute(prefs,args,userText) }
        assertTrue(scanCall(request("open","/cars")).getBoolean("opened"))
        act(prefs,"Add car")
        act(prefs,"Make","set_text","Toyota","field")
        val original = VinEntryStore(context, prefs).load().toString()
        val (page,scan) = widget(prefs,"Scan VIN with camera","button")
        assertFalse(scan.getBoolean("requires_local_confirmation"))
        assertTrue(scan.getBoolean("requires_vin_scan_request"))
        val action = request("act",scan.getString("path"),revision=page.getString("revision"),action="click")
        assertThrows(IllegalStateException::class.java) { call(prefs,action) }
        assertTrue(scanCall(action).getBoolean("accepted"))
        assertTrue(device.wait(Until.hasObject(By.desc("Live camera preview")),10000))
        for (name in listOf("Start scanning","Choose photo","Enter VIN manually")) assertFalse(name,device.hasObject(By.desc(name)))
        device.pressBack()
        await { UiFilesystem.summary(prefs).getString("current_path") == "/cars/editor" }
        val release = CameraAccess.acquire(); release()
        assertEquals(original,VinEntryStore(context, prefs).load().toString())
        assertTrue(VehicleStore(context,prefs.accountKey).vehicles().isEmpty())
    }

    @Test fun uiFilesystemExportsNewControlsAndRejectsStaleDisabledPrivateAndConsentActions() = fixture { prefs,activity ->
        var text by mutableStateOf("")
        var count by mutableIntStateOf(0)
        var progress by mutableFloatStateOf(.5f)
        var enabled by mutableStateOf(false)
        instrumentation.runOnMainSync {
            activity.setContent { GarageAidTheme {
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    Button({count++}) { Text("New uncatalogued native action") }
                    OutlinedTextField(text,{text=it},label={Text("Fixture value")})
                    Slider(progress,{progress=it},modifier=Modifier.uiHelp("Adjust the fixture amount.","fixture-amount"))
                    Checkbox(enabled,{enabled=it},modifier=Modifier.uiHelp("Toggle the fixture choice.","fixture-choice"))
                    Button({count++},enabled=false) { Text("Disabled action") }
                    OutlinedTextField("fixture-private-secret",{},label={Text("Private token")},visualTransformation=PasswordVisualTransformation())
                    Button({count++},modifier=Modifier.uiHelp("Upload this fixture only after local review.",localConsent=true)) { Text("Upload fixture") }
                }
            } }
        }
        // Accessibility's cross-process cache can retain the replaced screen on API 35.
        // Wait for the production semantic inventory that the assistant actually uses.
        await { entries(listing(prefs)).any { it.getString("name") == "New uncatalogued native action" } }
        val first = listing(prefs)
        assertFalse(first.toString().contains("fixture-private-secret"))
        val new = (entries(first).singleOrNull { it.getString("name") == "New uncatalogued native action" } ?: error("New control missing: $first"))
        assertTrue(new.getString("description").isNotBlank())
        call(prefs,request("point",new.getString("path"),revision=first.getString("revision")))
        assertEquals(0,count)
        call(prefs,request("act",new.getString("path"),revision=first.getString("revision"),action="click"))
        assertEquals(1,count)
        assertThrows(IllegalStateException::class.java) { call(prefs,request("act",new.getString("path"),revision=first.getString("revision"),action="click")) }
        act(prefs,"Fixture value","set_text","A longer value: ñ 東京","field"); assertEquals("A longer value: ñ 東京",text)
        val slider = (entries(listing(prefs)).singleOrNull { it.getString("type") == "slider" } ?: error("Slider missing: ${listing(prefs)}"))
        val current = listing(prefs)
        call(prefs,request("act",slider.getString("path"),revision=current.getString("revision"),action="set_value",value="0.75"))
        assertEquals(.75f,progress,.001f)
        assertThrows(IllegalStateException::class.java) { act(prefs,"Disabled action") }
        val refused = act(prefs,"Upload fixture")
        assertFalse(refused.getBoolean("accepted")); assertTrue(refused.getBoolean("requires_local_confirmation")); assertEquals(1,count)
        assertThrows(IllegalArgumentException::class.java) { call(prefs,request("list","/home/../settings")) }
    }
    @Test fun uiFilesystemSearchesNamesDescriptionsAndPagesAndResolvesDynamicObdIdentity() = fixture { prefs,_ ->
        assertTrue(entries(call(prefs,request("search",query="maximum recording duration",by="description"))).any { it.getString("path") == "/settings/video-limits" })
        assertFalse(entries(call(prefs,request("search",query="maximum recording duration",by="name"))).any { it.getString("path") == "/settings/video-limits" })
        assertTrue(entries(call(prefs,request("search",query="Save car",by="name"))).any { it.getString("type") == "definition" })
        val cold = call(prefs,request("search",query="Duration",by="name"))
        val definition = entries(cold).first { it.getString("type") == "definition" && it.getString("name") == "Maximum duration" }
        val unmounted = call(prefs,request("point",definition.getString("path"),revision=cold.getString("revision")))
        assertFalse(unmounted.getBoolean("highlighted")); assertFalse(unmounted.getBoolean("changed"))
        assertEquals("/settings/video-limits",unmounted.getString("open_path"))
        val dialog = LocalLibrary(context,prefs).use { it.newSession("Filesystem OBD fixture").id }
        val id = ObdTelemetry(context,prefs.accountKey).use { store ->
            val id = store.create(dialog)
            for(ecu in listOf("7E8","7E9")) store.append(id,JSONObject().put("request","010C").put("ecu",ecu).put("protocol",6)
                .put("status","ok").put("observed_at",Instant.now().toString()).put("raw_reply","").put("origin","simulator")
                .put("reading",JSONObject().put("value",if(ecu == "7E8") 850 else 1200).put("unit","rpm")))
            store.state(id,"complete"); id
        }
        ObdMetricPreferences(context,prefs.accountKey).saveSession(id)
        assertTrue(call(prefs,request("open","/diagnostics/metrics")).getBoolean("opened"))
        val panelPath = "/diagnostics/metrics/panels"
        await { entries(call(prefs, request("list", "/diagnostics/metrics"))).any { it.getString("path") == panelPath } }
        val panels = call(prefs, request("list", panelPath))
        val warmup = entries(panels).single { it.getString("name") == "Warm-up" }
        assertEquals("WARMUP", warmup.getJSONObject("context").getString("panel_id"))
        assertFalse(entries(call(prefs, request("search", "/diagnostics/metrics", query = "Engine speed", by = "name")))
            .any { it.optBoolean("dynamic") || it.getString("type") == "metric_definition" })
        val panelResult = openDynamic(prefs, warmup)
        assertTrue(panelResult.toString(), panelResult.getBoolean("opened"))
        val search = request("search", "/diagnostics/metrics", query = "Engine speed", by = "name")
        fun readings(matches: JSONObject) = entries(matches).filter {
            it.optBoolean("dynamic") && it.getString("name") == "Engine speed"
        }
        await { readings(call(prefs, search)).size == 2 }
        val matches = call(prefs, search)
        val ecus = readings(matches)
        assertEquals(setOf("7E8","7E9"),ecus.map { it.getJSONObject("context").getString("ecu") }.toSet())
        assertEquals(setOf(id), ecus.map { it.getJSONObject("context").getString("session_id") }.toSet())
        val signalDirectory = ecus.first().getString("path").substringBeforeLast('/')
        val panelDirectory = signalDirectory.substringBeforeLast('/')
        assertEquals("/diagnostics/metrics/sessions/$id/panels/WARMUP", panelDirectory)
        assertTrue(entries(call(prefs, request("list", panelDirectory))).any { it.getString("path") == signalDirectory })
        val opened = openDynamic(prefs, ecus.first())
        assertTrue(opened.toString(),opened.getBoolean("opened"))
        assertNull("Discovering and opening metrics must never start acquisition",ObdMonitoringService.active.value)
    }
    @Test fun uiFilesystemEveryOpenablePageAndSettingHasAWorkingNativeDestination() = fixture { prefs,_ ->
        for(page in UiCatalog.available(AppView.PERSONAL, context.usesPhoneActivities()).filter { (it.route.isNotEmpty() || it.setting.isNotEmpty()) && it.route != "app-view" }) {
            val result = call(prefs,request("open",page.path))
            assertTrue("${page.path}: $result",result.getBoolean("opened"))
            val path = result.getString("current_path")
            await("Missing native heading ${page.name} on ${page.path}") {
                entries(call(prefs, request("search", path, query = page.name, by = "name"))).any {
                    it.getString("name") == page.name && it.optBoolean("mounted") && it.optBoolean("visible")
                }
            }
            val children = entries(listing(prefs)).filter { it.optBoolean("mounted") }
            assertTrue("Empty native page ${page.path}", children.isNotEmpty())
            val incomplete = children.filterNot { it.getString("path").startsWith('/') && it.getString("description").isNotBlank() }
            assertTrue("Incomplete widgets on ${page.path}: $incomplete", incomplete.isEmpty())
        }
        call(prefs,request("open","/settings/app-view"))
        val chooser = listing(prefs)
        val workshop = entries(chooser).first { it.getString("type") == "choice" && it.getString("name").startsWith("Workshop") }
        assertTrue(act(prefs, workshop.getString("name"), type = "choice").getBoolean("accepted"))
        assertEquals("Selecting a view must remain a draft until Save", AppView.PERSONAL, prefs.appView)
        assertTrue(act(prefs, "Save changes").getBoolean("accepted"))
        assertEquals(AppView.WORKSHOP,prefs.appView)
        val bench = prefs.registerWorkshopAdapter("Bench Wi-Fi")
        prefs.applyObdConnection(DongleDraft(transport = "tcp", host = "192.168.0.10", port = "35001", adapter = "Wi-Fi OBD adapter"))
        val trolley = prefs.registerWorkshopAdapter("Trolley Bluetooth")
        assertFalse(UiCatalog.available(AppView.WORKSHOP).any { it.path == "/adapters" })
        assertTrue(call(prefs,request("open","/diagnostics")).getBoolean("opened"))
        assertTrue(act(prefs, "Adapters").getBoolean("accepted"))
        await { entries(listing(prefs)).any { it.optString("name") == "Trolley Bluetooth" && it.optString("state") == "Selected adapter" } }
        assertEquals(trolley, prefs.selectedWorkshopAdapter)
        val selection = act(prefs, "Bench Wi-Fi", type = "choice")
        assertFalse(selection.getBoolean("accepted"))
        assertTrue(selection.getBoolean("requires_local_confirmation"))
        val row = device.wait(Until.findObject(By.textContains("Bench Wi-Fi").pkg(context.packageName)), 8000)
        assertNotNull("The registered adapter should be available to tap", row)
        row.click()
        await { prefs.selectedWorkshopAdapter == bench }
        assertEquals("192.168.0.10", prefs.obdHost)
        assertFalse(DongleDraft.from(prefs.obdSetupDraft).wifiAcknowledged)
        assertTrue(call(prefs,request("open","/clients")).getBoolean("opened"))
        await { entries(listing(prefs)).any { it.getString("name") == "Add client" } }
        assertNull(ObdMonitoringService.active.value)
    }

    @Test fun bluetoothDetailsExposeTheSelectedAddressWithoutExtraRows() = fixture { prefs, _ ->
        fun verifyDetails(address: String, profileDetail: String) {
            assertTrue(act(prefs, "Connection").getBoolean("accepted"))
            await { UiFilesystem.summary(prefs).getString("current_path") == "/diagnostics/adapter/details" }
            val (page, selected) = widget(prefs, "Selected adapter", "button")
            assertTrue(selected.toString(), selected.getString("description").contains(address))
            assertFalse(entries(page).any {
                it.optBoolean("mounted") && it.optString("name") in setOf("Bluetooth address", "Bluetooth connection", "Supported profile")
            })
            assertEquals("Collapsed", widget(prefs, "Device package", "button").second.getString("state"))
            assertTrue(act(prefs, "Device package").getBoolean("accepted"))
            assertEquals("Expanded", widget(prefs, "Device package", "button").second.getString("state"))
            assertTrue(entries(listing(prefs)).any { it.optBoolean("mounted") && it.optString("name").contains(profileDetail) })
        }

        prefs.applyObdConnection(DongleDraft(adapter = "Personal adapter", address = "11:22:33:44:55:66"))
        assertTrue(call(prefs, request("open", "/diagnostics")).getBoolean("opened"))
        await { UiFilesystem.summary(prefs).getString("current_path") == "/diagnostics" }
        assertTrue(act(prefs, "Adapter").getBoolean("accepted"))
        await { UiFilesystem.summary(prefs).getString("current_path") == "/diagnostics/adapter/overview" }
        verifyDetails("11:22:33:44:55:66", "Bluetooth Serial Port Profile")

        instrumentation.runOnMainSync {
            prefs.appView = AppView.WORKSHOP
            prefs.registerWorkshopAdapter("Workshop adapter")
            prefs.applyObdConnection(DongleDraft(transport = "ble", adapter = "CX", address = "AA:BB:CC:DD:EE:FF"))
        }
        await("Workshop native UI did not mount after the app view changed") {
            UiFilesystem.summary(prefs).getString("current_path") != "/background"
        }
        assertTrue(call(prefs, request("open", "/diagnostics/adapter/registered")).getBoolean("opened"))
        checkNotNull(device.wait(Until.findObject(By.text("Workshop adapter").pkg(context.packageName)), 8_000)).click()
        await { UiFilesystem.summary(prefs).getString("current_path") == "/diagnostics/adapter/overview" }
        verifyDetails("AA:BB:CC:DD:EE:FF", "OBDLink CX only")
    }

    @Test fun workshopAvailabilitySurvivesTouchSwitchesRestorationAndStaleAiRequests() = fixture { prefs, activity ->
        val expectedFamily = InstrumentationRegistry.getArguments().getString("nativeUiFamily")
        if (expectedFamily != null) {
            assertEquals(expectedFamily == "phone", activity.resources.configuration.smallestScreenWidthDp < 600)
        }
        fun open(path: String) {
            val result = call(prefs, request("open", path))
            assertTrue(result.toString(), result.getBoolean("opened"))
        }
        fun tap(selector: BySelector) {
            checkNotNull(device.wait(Until.findObject(selector.pkg(context.packageName)), 8_000)) {
                "Missing touch control $selector on ${UiFilesystem.summary(prefs).optString("current_path")}"
            }.click()
        }
        fun switchTo(view: AppView) {
            open("/settings/app-view")
            tap(By.text(view.label))
            tap(By.desc("Save changes"))
            await { prefs.appView == view }
            open("/home")
        }
        fun reject(request: JSONObject) {
            assertTrue("Unexpected UI access: $request", runCatching { call(prefs, request) }.isFailure)
        }
        val workshopPaths = listOf("/clients", "/worklog", "/diagnostics/adapter/registered")
        val workshopQueries = listOf("Clients", "Worklog", "Client (optional)", "Add adapter", "New job")
        fun verifyPersonal() {
            open("/home")
            for (label in listOf("Clients", "Worklog", "Maintenance history")) {
                assertFalse("Personal touch exposed $label", device.hasObject(By.text(label).pkg(context.packageName)))
            }
            for (path in workshopPaths) {
                reject(request("open", path))
                reject(request("read", path))
            }
            for (query in workshopQueries) {
                val results = entries(call(prefs, request("search", query = query, by = "name")))
                assertFalse("Personal search exposed $query: $results", results.any {
                    it.optString("name").split(" / ").contains(query)
                })
            }
            val contextJson = WorkbenchActions.context(context, prefs)
            val destinations = contextJson.getJSONArray("destinations").toString()
            assertFalse(destinations.contains("clients"))
            assertFalse(destinations.contains("worklog"))
            assertTrue(runCatching { WorkbenchActions.execute(context, prefs, "workshop.query",
                JSONObject().put("kind", "jobs"), "Show worklog") }.isFailure)
            assertTrue(runCatching { WorkbenchActions.execute(context, prefs, "app.navigate",
                JSONObject().put("destination", "clients"), "Open Clients") }.isFailure)
            open("/diagnostics")
            tap(By.text("Adapter"))
            await { UiFilesystem.summary(prefs).getString("current_path").startsWith("/diagnostics/adapter") }
            assertFalse(device.hasObject(By.desc("Add adapter").pkg(context.packageName)))
            open("/cars")
            val addCar = By.desc("Add car").pkg(context.packageName)
            fun editorOpen() = UiFilesystem.summary(prefs).getString("current_path") == "/cars/editor"
            await { editorOpen() || device.hasObject(addCar) }
            if (!editorOpen()) tap(By.desc("Add car"))
            await { editorOpen() }
            assertFalse(device.hasObject(By.text("Client (optional)").pkg(context.packageName)))
        }

        verifyPersonal()
        switchTo(AppView.WORKSHOP)
        val client = WorkshopClient(UUID.randomUUID().toString(), "Boundary customer")
        val car = ObdVehicle.profile(UUID.randomUUID().toString(), "Toyota", "Corolla", 2020, "", "")
        val job = WorkshopJob(UUID.randomUUID().toString(), "Boundary job", client.id, car.id,
            entries = listOf(WorkEntry(UUID.randomUUID().toString(), "Inspection", "Boundary entry", "")))
        val store = WorkshopStore(context, prefs.accountKey)
        store.update {
            it.copy(clients = listOf(client), jobs = listOf(job), carClients = mapOf(car.id to client.id))
                .withDraft("job:new", JSONObject().put("title", "Unfinished job"))
        }
        VehicleStore(context, prefs.accountKey).saveVehicles(listOf(car))
        val adapter = prefs.registerWorkshopAdapter("Boundary adapter")
        val workshopDraft = VinEntryStore(context, prefs)
        workshopDraft.save(JSONObject().put("id", car.id).put("make", car.make).put("model", car.model)
            .put("year", car.year.toString()).put("client_id", client.id))

        open("/cars")
        await { device.hasObject(By.text("Client (optional)").pkg(context.packageName)) }
        open("/diagnostics/adapter/registered")
        tap(By.desc("Boundary adapter"))
        open("/home")
        tap(By.text("Clients"))
        await { device.hasObject(By.text(client.name).pkg(context.packageName)) }
        val workshopRevision = prefs.appViewRevision
        val (clientPage, addClient) = widget(prefs, "Add client")
        val stale = request("act", addClient.getString("path"), revision = clientPage.getString("revision"), action = "click")

        // Stay on the same native page across the round trip so navigation cannot rotate the widget revision.
        instrumentation.runOnMainSync {
            prefs.appView = AppView.PERSONAL
            prefs.appView = AppView.WORKSHOP
        }
        await { UiFilesystem.summary(prefs).getString("current_path") == "/clients" }
        val staleError = assertThrows(IllegalStateException::class.java) { call(prefs, stale, "Add client") }
        assertTrue(staleError.message.orEmpty().startsWith("The UI changed."))
        val (currentPage, currentWidget) = widget(prefs, "Add client")
        assertTrue(call(prefs, request("point", currentWidget.getString("path"),
            revision = currentPage.getString("revision"))).getBoolean("highlighted"))

        switchTo(AppView.PERSONAL)
        reject(stale)
        verifyPersonal()
        val draft = VinEntryStore(context, prefs)
        draft.save(JSONObject().put("id", car.id).put("make", car.make).put("model", car.model)
            .put("year", car.year.toString()).put("notes", "Personal edit"))
        draft.authorize(car.id)
        WorkbenchActions.execute(context, prefs, "vehicles.save",
            JSONObject().put("draft_revision", draft.assistantRevision(prefs.appViewRevision)), "Save this car")
        assertEquals(client.id, store.load().carClients[car.id])

        switchTo(AppView.WORKSHOP)
        open("/clients")
        assertTrue(runCatching {
            runBlocking { UiFilesystem.execute(prefs, request("list"), "Show current controls", workshopRevision) }
        }.isFailure)
        await { device.hasObject(By.text(client.name).pkg(context.packageName)) }
        open("/worklog")
        tap(By.text(job.title))
        await { device.hasObject(By.text("Boundary entry").pkg(context.packageName)) }
        assertEquals("Unfinished job", store.load().draft("job:new").getString("title"))
        assertEquals(client.id, VinEntryStore(context, prefs).load().getString("client_id"))
        assertEquals(adapter, prefs.selectedWorkshopAdapter)
        assertTrue(WorkbenchActions.execute(context, prefs, "workshop.query",
            JSONObject().put("kind", "jobs"), "Show worklog").getJSONArray("rows").length() == 1)

        // Change view after Android saves the Workshop Activity and before its replacement restores.
        var savedRoute: String? = null
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPostSaveInstanceState(saved: Activity, state: Bundle) {
                if (saved === activity) {
                    savedRoute = state.getString("garageaid-page")
                    prefs.appView = AppView.PERSONAL
                }
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        instrumentation.runOnMainSync {
            activity.application.registerActivityLifecycleCallbacks(lifecycle)
            activity.recreate()
        }
        try {
            await { activity.isDestroyed && UiFilesystem.summary(prefs).getString("current_path") == "/home" }
            assertEquals("worklog", savedRoute)
        } finally {
            instrumentation.runOnMainSync { activity.application.unregisterActivityLifecycleCallbacks(lifecycle) }
        }
        verifyPersonal()
        assertEquals("Personal edit", VehicleStore(context, prefs.accountKey).vehicles().single().notes)
        assertEquals(listOf(job), store.load().jobs)
    }

    @Test fun aLegacyPersonalCarDraftStaysInPersonalEvenWithAClientLink() = fixture { prefs, _ ->
        val carId = UUID.randomUUID().toString()
        val pending = JSONObject().put("id", carId).put("client_id", "workshop-client").put("notes", "Unsaved edit")
        val owner = prefs.accountKey
        val legacy = context.getSharedPreferences("vehicle-editor", Context.MODE_PRIVATE)
        assertTrue(legacy.edit().putString("draft:$owner", pending.toString())
            .putString("authorized:$owner", carId).putLong("revision:$owner", 7).commit())

        val migrated = VinEntryStore(context, prefs)
        assertEquals("Unsaved edit", migrated.load().getString("notes"))
        assertTrue(migrated.authorized(carId))
        assertEquals(7L, migrated.revision)
        assertFalse(legacy.contains("draft:$owner"))
        assertFalse(VinEntryStore(context, owner, AppView.WORKSHOP).load().has("id"))
    }

    @Test fun aDraftRevisionCannotCrossViewsWithEqualLocalRevisions() = fixture { prefs, _ ->
        fun saveDraft(): VinEntryStore {
            val id = UUID.randomUUID().toString()
            return VinEntryStore(context, prefs).apply {
                save(JSONObject().put("id", id).put("make", "Toyota").put("model", "Corolla"))
                authorize(id)
            }
        }
        instrumentation.runOnMainSync { prefs.appView = AppView.WORKSHOP }
        val workshop = saveDraft()
        val old = WorkbenchActions.execute(context, prefs, "vehicles.list", JSONObject(), "List cars")
        instrumentation.runOnMainSync { prefs.appView = AppView.PERSONAL }
        val personal = saveDraft()
        assertEquals(workshop.revision, personal.revision)
        assertThrows(IllegalStateException::class.java) {
            WorkbenchActions.execute(context, prefs, "vehicles.save",
                JSONObject().put("draft_revision", old.getLong("draft_revision")), "Save this car")
        }
        assertTrue(VehicleStore(context, prefs.accountKey).vehicles().isEmpty())
    }

    @Test fun delayedSocketActionsKeepTheViewRevisionOfTheOriginalTurn() {
        val turns = LinkedBlockingQueue<Pair<WebSocket, JSONObject>>()
        val receipts = LinkedBlockingQueue<JSONObject>()
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val frame = JSONObject(text)
                when (frame.getString("type")) {
                    "turn" -> turns.add(webSocket to frame.getJSONObject("request"))
                    "tool_result" -> receipts.add(frame.getJSONObject("request").getJSONObject("result"))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }
        }
        fixture(listener, failFirstUiProbe = true) { prefs, activity ->
            val service = Intent(context, GarageAidService::class.java)
            prefs.voiceProvider = VoiceProvider.GEMINI_LIVE
            instrumentation.runOnMainSync { prefs.appView = AppView.WORKSHOP }
            val startingRevision = prefs.appViewRevision
            try {
                androidx.core.content.ContextCompat.startForegroundService(context,
                    service.putExtra(GarageAidService.TYPED_ONLY, true)
                        .putExtra(GarageAidService.TEXT, "Please close this conversation"))
                val (socket, turn) = checkNotNull(turns.poll(12, TimeUnit.SECONDS)) {
                    GarageAidRuntime.state.value.status
                }
                val deviceContext = turn.getJSONObject("device_context")
                assertEquals(startingRevision, deviceContext.getLong("app_view_revision"))
                assertTrue(deviceContext.getJSONObject("capabilities").getBoolean("ui_filesystem"))
                fun sendAction(name: String, arguments: JSONObject): JSONObject {
                    val action = JSONObject().put("id", UUID.randomUUID().toString()).put("name", name)
                        .put("revision", turn.getLong("revision")).put("expires_at", System.currentTimeMillis() / 1000 + 30)
                        .put("arguments", arguments)
                    assertTrue(socket.send(JSONObject().put("type", "action").put("request_id", turn.getString("id"))
                        .put("action", action).toString()))
                    return checkNotNull(receipts.poll(10, TimeUnit.SECONDS))
                }
                val home = sendAction("app.ui", request("list", "/home"))
                assertEquals("/home", home.getString("current_path"))
                assertTrue(entries(home).any { it.optBoolean("mounted") && it.optString("name") == "Cars" })
                instrumentation.runOnMainSync {
                    prefs.appView = AppView.PERSONAL
                    prefs.appView = AppView.WORKSHOP
                }
                fun rejectDelayed(name: String, arguments: JSONObject) {
                    val result = sendAction(name, arguments)
                    assertTrue(result.toString(), result.getString("error").startsWith("The app view changed."))
                }
                rejectDelayed("app.ui", request("open", "/clients"))
                rejectDelayed("obd.present", JSONObject().put("session_id", "").put("format", "table").put("focus", ""))
                instrumentation.runOnMainSync { assertEquals("home", activity.page) }
                val session = turn.getString("session_id")
                val closeAction = JSONObject().put("id", UUID.randomUUID().toString()).put("name", "sessions.close")
                    .put("revision", turn.getLong("revision")).put("expires_at", System.currentTimeMillis() / 1000 + 30)
                    .put("arguments", JSONObject())
                val response = JSONObject().put("request_id", turn.getString("id")).put("session_id", session)
                    .put("revision", turn.getLong("revision")).put("transcript", "Please close this conversation")
                    .put("answer", "Conversation closed.").put("action", closeAction)
                assertTrue(socket.send(JSONObject().put("type", "result").put("request_id", turn.getString("id"))
                    .put("response", response).toString()))
                await("The phone did not reflect the server's closed conversation") {
                    LocalLibrary(context, prefs).use { it.index.session(session)?.closed == true }
                }
                await { prefs.selectedDialog == null }
            } finally {
                context.stopService(service)
                try {
                    await { !GarageAidRuntime.state.value.running }
                } finally {
                    LocalLibrary(context, prefs).use { library ->
                        library.index.sessions().forEach { library.deleteSession(it.id) }
                    }
                }
            }
        }
    }

    @Test fun pendingWorkshopAdapterGuideDoesNotOpenInPersonal() = fixture { prefs, _ ->
        instrumentation.runOnMainSync {
            prefs.appView = AppView.WORKSHOP
            assertTrue(prefs.selectedWorkshopAdapter.isBlank())
            GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(
                navigationRequest = NavigationRequest("obd-guide", viewRevision = prefs.appViewRevision))
        }
        await { UiFilesystem.summary(prefs).getString("current_path") == "/diagnostics/adapter/registered" }
        instrumentation.runOnMainSync {
            assertTrue(ObdGuide.requested(prefs))
            prefs.appView = AppView.PERSONAL
            assertFalse(ObdGuide.requested(prefs))
        }
    }

    @Test fun workshopGuideOpensTheMigratedAdapterOnTheFirstRequest() = fixture { prefs, _ ->
        instrumentation.runOnMainSync {
            prefs.appView = AppView.WORKSHOP
            prefs.obdTransport = "tcp"
            prefs.obdHost = "192.168.0.10"
            prefs.obdSetupDraft = ""
            assertTrue(prefs.workshopAdapters.isEmpty())
            GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(
                navigationRequest = NavigationRequest("obd-guide", viewRevision = prefs.appViewRevision))
        }
        await { runBlocking { ObdGuide.snapshot(prefs) }?.has("guide") == true }
        assertEquals("192.168.0.10", prefs.workshopAdapters.single().settings.host)
    }

    @Test fun adapterReadRechecksViewAfterLoadingTheWorkingCar() = fixture { prefs, _ ->
        runBlocking {
            withTimeout(8_000) {
                val loading = CompletableDeferred<Unit>()
                val resume = CompletableDeferred<Unit>()
                val result = async(Dispatchers.Main.immediate) {
                    runCatching {
                        ObdTelemetryActions.execute(context, prefs, UUID.randomUUID().toString(),
                            "obd.read", JSONObject(), loadWorkingVehicle = {
                                loading.complete(Unit)
                                resume.await()
                                null
                            })
                    }
                }
                loading.await()
                withContext(Dispatchers.Main.immediate) { prefs.appView = AppView.WORKSHOP }
                resume.complete(Unit)
                assertEquals("The app view changed. Review the adapter before starting a read.",
                    result.await().exceptionOrNull()?.message)
                assertFalse(ObdMonitoringService.sourceBusy)
            }
        }
    }

    @Test fun tabletRestoresTheExactRecordingOpenedByThePhoneActivityRoute() = fixture { prefs, activity ->
        org.junit.Assume.assumeFalse(context.usesPhoneActivities())
        val id = ObdTelemetry(context, prefs.accountKey).use { store ->
            store.create(UUID.randomUUID().toString()).also { store.finish(it, "complete") }
        }
        val item = ActivityStatus(PhoneActivity.OBD, ActivityPhase.STOPPED, id)
        fun recordingIsOpen() = UiFilesystem.summary(prefs).getString("current_path").endsWith("/sessions/$id")
        instrumentation.runOnMainSync { activity.openActivity(item) }
        await { recordingIsOpen() }
        instrumentation.runOnMainSync { activity.recreate() }
        await { activity.isDestroyed && recordingIsOpen() }
    }

    @Test fun tabletRestoresTheExactSavedVideoOpenedByThePhoneActivityRoute() = fixture { prefs, activity ->
        org.junit.Assume.assumeFalse(context.usesPhoneActivities())
        val id = UUID.randomUUID().toString()
        val saved = By.desc("Open saved video").pkg(context.packageName)
        try {
            PhoneActivities.report(context, prefs.accountKey, PhoneActivity.VIDEO, id, ActivityPhase.RECORDING)
            PhoneActivities.report(context, prefs.accountKey, PhoneActivity.VIDEO, id, ActivityPhase.SAVED)
            val item = PhoneActivities.snapshot(context, prefs.accountKey).single { it.kind == PhoneActivity.VIDEO }
            instrumentation.runOnMainSync { activity.openActivity(item) }
            await { device.hasObject(saved) }
            instrumentation.runOnMainSync { activity.recreate() }
            await { activity.isDestroyed && device.hasObject(saved) }
            instrumentation.runOnMainSync {
                val restored = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().single()
                assertEquals(id, restored.openedVideoStatus?.id)
            }
        } finally {
            context.getSharedPreferences("activity_status", Context.MODE_PRIVATE).edit()
                .remove("${prefs.accountKey}:VIDEO").commit()
        }
    }

    @Test fun uiFilesystemUsesNativeNamesAndFiltersPreviousViewResults() = fixture { prefs, _ ->
        val names = mapOf(
            "/diagnostics/metrics" to "Metrics",
            "/settings/voice" to "Voice assistance",
            "/settings/connections" to "Connection status",
        )
        for ((path, name) in names) {
            assertEquals(name, call(prefs, request("read", path)).getJSONObject("entry").getString("name"))
        }
        assertTrue(entries(call(prefs, request("search", query = "Server access", by = "name"))).isEmpty())
        assertTrue(entries(call(prefs, request("search", query = "Access token", by = "name"))).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { call(prefs, request("open", "/settings/server"), "Open Server access") }
        fun workshopAdapterSearch() = entries(call(prefs, request("search", query = "Add adapter", by = "name")))
            .filter { it.getString("path").startsWith("/diagnostics/adapter/registered/") }
        assertTrue(workshopAdapterSearch().isEmpty())
        call(prefs, request("open", "/settings/app-view"))
        act(prefs, entries(listing(prefs)).first { it.optString("name").startsWith("Workshop") && it.optString("type") == "choice" }.getString("name"))
        assertTrue(act(prefs, "Save changes").getBoolean("accepted"))
        assertEquals(AppView.WORKSHOP, prefs.appView)
        call(prefs, request("open", "/clients"))
        await { entries(listing(prefs)).any { it.getString("name") == "Add client" } }
        val adapter = call(prefs, request("read", "/diagnostics/adapter/registered")).getJSONObject("entry")
        assertEquals("Adapters", adapter.getString("name"))
        assertTrue(workshopAdapterSearch().any { it.getString("name") == "Add adapter" })
        act(prefs, "Add client")
        assertEquals("Client details", call(prefs, request("read", "/clients/client-form")).getJSONObject("entry").getString("name"))
        call(prefs, request("open", "/settings/app-view"))
        act(prefs, entries(listing(prefs)).first { it.optString("name").startsWith("Personal") && it.optString("type") == "choice" }.getString("name"))
        assertTrue(act(prefs, "Save changes").getBoolean("accepted"))
        assertTrue(entries(call(prefs, request("search", query = "Add client", by = "name"))).isEmpty())
        assertTrue(workshopAdapterSearch().isEmpty())
    }

    @Test fun protectedNavigationRequiresTheRequestedDestination() = fixture { prefs, _ ->
        assertThrows(IllegalStateException::class.java) {
            call(prefs, request("open", "/library/conversation"), "Tell me what's here")
        }
        call(prefs, request("open", "/cars"))
        await { entries(listing(prefs)).any { it.optString("name") == "Add car" && it.optBoolean("enabled") } }
        val refused = assertThrows(IllegalStateException::class.java) {
            call(prefs, request("open", "/home"), "Show me a summary")
        }
        assertTrue(refused.message.orEmpty().contains("Ask the user"))
        val back = assertThrows(IllegalStateException::class.java) { act(prefs, "Back", userText = "Tell me what's here") }
        assertTrue(back.message.orEmpty().contains("Ask the user"))
        val pin = act(prefs, "Pin UI")
        assertTrue(pin.getBoolean("requires_local_confirmation"))
        assertTrue(act(prefs, "Back", userText = "Go back").getBoolean("accepted"))
        assertEquals("/home", UiFilesystem.summary(prefs).getString("current_path"))
    }

    @Test fun phoneStatusOpensBluetoothControlsAndShowsTheTerminalState() = fixture { prefs,_ ->
        org.junit.Assume.assumeTrue(context.usesPhoneActivities())
        assertFalse(entries(listing(prefs)).any { it.optString("name") == "Bluetooth" })
        val id = UUID.randomUUID().toString()
        try {
            PhoneActivities.report(context, prefs.accountKey, PhoneActivity.BLUETOOTH, id, ActivityPhase.CONNECTED)
            assertFalse(entries(listing(prefs)).any { it.optString("name") == "Bluetooth" })
            assertTrue(call(prefs, request("open", "/diagnostics")).getBoolean("opened"))
            await { entries(listing(prefs)).any { it.optString("name") == "Bluetooth" && it.optString("state") == "Connected" } }
            assertTrue(act(prefs, "Bluetooth", type = "button").getBoolean("accepted"))
            await { UiFilesystem.summary(prefs).getString("current_path") == "/diagnostics/adapter/bluetooth" }
            device.pressBack()
            await { UiFilesystem.summary(prefs).getString("current_path") == "/diagnostics" }

            PhoneActivities.report(context, prefs.accountKey, PhoneActivity.BLUETOOTH, id, ActivityPhase.DISCONNECTED)
            await { entries(listing(prefs)).any { it.optString("name") == "Bluetooth" && it.optString("state") == "Disconnected" } }
            assertTrue(call(prefs, request("open", "/diagnostics/adapter/bluetooth")).getBoolean("opened"))
            assertTrue(call(prefs, request("open", "/settings/appearance/activity-status")).getBoolean("opened"))
            assertNull(ObdMonitoringService.active.value)
        } finally {
            PhoneActivities.report(context, prefs.accountKey, PhoneActivity.BLUETOOTH, id, ActivityPhase.DISCONNECTED)
        }
    }

    @Test fun phoneMetricsKeepsTheActiveVideoStopControlReachable() = fixture { prefs, _ ->
        org.junit.Assume.assumeTrue(context.usesPhoneActivities())
        assertTrue(call(prefs, request("open", "/diagnostics/metrics")).getBoolean("opened"))
        val id = UUID.randomUUID().toString()
        val video = By.desc("Video").pkg(context.packageName)
        try {
            PhoneActivities.report(context, prefs.accountKey, PhoneActivity.VIDEO, id, ActivityPhase.RECORDING, assistant = true)
            checkNotNull(device.wait(Until.findObject(video), 5_000)).click()
            await { device.hasObject(By.desc("Stop recording").pkg(context.packageName)) }
            device.pressBack()
            await { UiFilesystem.summary(prefs).getString("current_path") == "/diagnostics/metrics" }
            PhoneActivities.report(context, prefs.accountKey, PhoneActivity.VIDEO, id, ActivityPhase.SAVED)
            await { !device.hasObject(video) }
        } finally {
            PhoneActivities.report(context, prefs.accountKey, PhoneActivity.VIDEO, id, ActivityPhase.SAVED)
            context.getSharedPreferences("activity_status", Context.MODE_PRIVATE).edit()
                .remove("${prefs.accountKey}:VIDEO").commit()
        }
    }
}
