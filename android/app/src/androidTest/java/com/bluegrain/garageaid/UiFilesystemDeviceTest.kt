package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runEmptyComposeUiTest
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
                UiCatalog.available(prefs.appView == AppView.WORKSHOP, context.usesPhoneActivities())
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
        val (page,widget) = widget(prefs,name,type)
        return call(prefs,request("act",widget.getString("path"),revision=page.getString("revision"),action=action,value=value), userText)
    }
    private fun await(test: () -> Boolean) {
        val end = SystemClock.uptimeMillis()+8000
        while(!test() && SystemClock.uptimeMillis()<end) Thread.sleep(50)
        assertTrue("Native UI did not reach the expected state",test())
    }
    private fun fixture(test: (GarageAidPreferences,MainActivity) -> Unit) {
        val storage = context.getSharedPreferences("garageaid",Context.MODE_PRIVATE)
        val previous = storage.all.toMap()
        val previousRuntime = GarageAidRuntime.state.value
        var activity: MainActivity? = null
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setHeader("Content-Type","application/json").setBody(when(request.path) {
                    "/v1/access" -> "{\"ai\":true,\"plan\":\"paid\"}"
                    "/v1/ui" -> "{\"protocol\":1,\"tool\":\"app.ui\",\"enabled\":true,\"operations\":[\"list\",\"read\",\"search\",\"open\",\"point\",\"act\"]}"
                    "/v1/voice" -> "{\"gemini_live\":{\"available\":false}}"
                    else -> "{}"
                })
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
            await { UiFilesystem.summary(prefs).getString("current_path") == "/home" }
            await { GarageAidRuntime.state.value.uiProtocolAvailable }
            device.waitForIdle()
            test(prefs,activity)
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            val edit = storage.edit().clear()
            previous.forEach { (k,v) -> when(v) { is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v); is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v); is Set<*> -> edit.putStringSet(k,v.filterIsInstance<String>().toSet()) } }
            edit.commit(); GarageAidRuntime.state.value = previousRuntime
            if(account.isNotEmpty()) VinEntryStore(context,account).clear()
            server.shutdown()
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
        assertEquals("Honda", VinEntryStore(context, prefs.accountKey).load().getString("make"))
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
        val (page,save) = widget(prefs,"Save car","button")
        val before = VehicleStore(context,prefs.accountKey).vehicles().size
        val point = call(prefs,request("point",save.getString("path"),revision=page.getString("revision")))
        assertTrue(point.getBoolean("highlighted")); assertFalse(point.getBoolean("changed"))
        assertEquals(before,VehicleStore(context,prefs.accountKey).vehicles().size)
        Thread.sleep(250)
        val dir = File(context.getExternalFilesDir(null),"ui-filesystem").apply { mkdirs() }
        assertTrue(device.takeScreenshot(File(dir,"point-save-car.png")))
        val accepted = call(prefs,request("act",save.getString("path"),revision=page.getString("revision"),action="click"))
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
        val original = VinEntryStore(context,prefs.accountKey).load().toString()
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
        assertEquals(original,VinEntryStore(context,prefs.accountKey).load().toString())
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
        await { entries(call(prefs,request("search","/diagnostics/metrics",query="Engine speed",by="name"))).count { it.optBoolean("dynamic") } >= 2 }
        val matches = call(prefs,request("search","/diagnostics/metrics",query="Engine speed",by="name"))
        val ecus = entries(matches).filter { it.optBoolean("dynamic") }
        assertEquals(setOf("7E8","7E9"),ecus.map { it.getJSONObject("context").getString("ecu") }.toSet())
        assertTrue(ecus.all { it.getString("path").contains(id) && it.getJSONObject("context").getString("session_id") == id })
        val opened = call(prefs,request("open",ecus.first().getString("path"),revision=matches.getString("revision")), "Open ${ecus.first().getString("name")}")
        assertTrue(opened.toString(),opened.getBoolean("opened"))
        assertNull("Discovering and opening metrics must never start acquisition",ObdMonitoringService.active.value)
    }
    @OptIn(ExperimentalTestApi::class)
    @Test fun uiFilesystemEveryOpenablePageAndSettingHasAWorkingNativeDestination() = runEmptyComposeUiTest {
        fixture { prefs, _ -> checkNativeDestinations(prefs) }
    }

    @OptIn(ExperimentalTestApi::class)
    private fun ComposeUiTest.checkNativeDestinations(prefs: GarageAidPreferences) {
        fun clickWhenReady(name: String, type: String? = null): JSONObject {
            repeat(3) { attempt ->
                waitForIdle()
                try {
                    return act(prefs, name, type = type)
                } catch (failure: IllegalStateException) {
                    if (attempt == 2 || failure.message?.startsWith("The UI changed.") != true) throw failure
                }
            }
            error("Could not activate $name")
        }
        for(page in UiCatalog.available(false, context.usesPhoneActivities()).filter { (it.route.isNotEmpty() || it.setting.isNotEmpty()) && it.route != "app-view" }) {
            val result = call(prefs,request("open",page.path))
            assertTrue("${page.path}: $result",result.getBoolean("opened"))
            waitForIdle()
            val children = entries(listing(prefs)).filter { it.optBoolean("mounted") }
            assertTrue("Empty native page ${page.path}",children.isNotEmpty())
            assertTrue("Missing native heading ${page.name} on ${page.path}: $children",
                children.any { it.getString("name") == page.name })
            val incomplete = children.filterNot { it.getString("path").startsWith('/') && it.getString("description").isNotBlank() }
            assertTrue("Incomplete widgets on ${page.path}: $incomplete", incomplete.isEmpty())
        }
        call(prefs,request("open","/settings/app-view"))
        assertTrue(clickWhenReady("Workshop", "choice").getBoolean("accepted"))
        assertEquals("Selecting a view must remain a draft until Save", AppView.PERSONAL, prefs.appView)
        assertTrue(clickWhenReady("Save changes").getBoolean("accepted"))
        assertEquals(AppView.WORKSHOP,prefs.appView)
        val bench = prefs.registerWorkshopAdapter("Bench Wi-Fi")
        prefs.applyObdConnection(DongleDraft(transport = "tcp", host = "192.168.0.10", port = "35001", adapter = "Wi-Fi OBD adapter"))
        val trolley = prefs.registerWorkshopAdapter("Trolley Bluetooth")
        assertFalse(UiCatalog.available(workshop = true).any { it.path == "/adapters" })
        assertTrue(call(prefs,request("open","/diagnostics")).getBoolean("opened"))
        assertTrue(clickWhenReady("Adapters").getBoolean("accepted"))
        waitForIdle()
        await { entries(listing(prefs)).any { it.optString("name") == "Trolley Bluetooth" && it.optString("state") == "In use" } }
        assertEquals(trolley, prefs.selectedWorkshopAdapter)
        val selection = clickWhenReady("Bench Wi-Fi", "choice")
        assertFalse(selection.getBoolean("accepted"))
        assertTrue(selection.getBoolean("requires_local_confirmation"))
        onNodeWithText("Bench Wi-Fi").performTouchInput { click() }
        await { prefs.selectedWorkshopAdapter == bench }
        assertEquals("192.168.0.10", prefs.obdHost)
        assertFalse(DongleDraft.from(prefs.obdSetupDraft).wifiAcknowledged)
        assertTrue(call(prefs,request("open","/clients")).getBoolean("opened"))
        waitForIdle()
        assertTrue(entries(listing(prefs)).any { it.getString("name") == "Add client" })
        assertNull(ObdMonitoringService.active.value)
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
        assertTrue(entries(call(prefs, request("search", query = "Register adapter", by = "name"))).isEmpty())
        call(prefs, request("open", "/settings/app-view"))
        act(prefs, "Workshop")
        assertTrue(act(prefs, "Save changes").getBoolean("accepted"))
        assertEquals(AppView.WORKSHOP, prefs.appView)
        call(prefs, request("open", "/clients"))
        await { entries(listing(prefs)).any { it.getString("name") == "Add client" } }
        val adapter = call(prefs, request("read", "/diagnostics/adapter")).getJSONObject("entry")
        assertEquals("Adapters", adapter.getString("name"))
        act(prefs, "Add client")
        assertEquals("Client details", call(prefs, request("read", "/clients/client-form")).getJSONObject("entry").getString("name"))
        call(prefs, request("open", "/settings/app-view"))
        act(prefs, "Personal")
        assertTrue(act(prefs, "Save changes").getBoolean("accepted"))
        for (query in listOf("Add client", "Register adapter")) {
            assertTrue(entries(call(prefs, request("search", query = query, by = "name"))).isEmpty())
        }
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
}
