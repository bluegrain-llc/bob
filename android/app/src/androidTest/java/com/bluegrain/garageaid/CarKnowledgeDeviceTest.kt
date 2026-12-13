package com.bluegrain.garageaid

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CarKnowledgeDeviceTest {
    @Test fun downloadOfflineReuseIssueReviewAndRemoval() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val prefs = GarageAidPreferences(context)
        val storage = context.getSharedPreferences("garageaid", android.content.Context.MODE_PRIVATE)
        val previous = storage.all.toMap(); val runtime = GarageAidRuntime.state.value
        val server = MockWebServer()
        var activity: android.app.Activity? = null
        var account = ""
        val config = Configurator.getInstance(); val idle = config.waitForIdleTimeout
        val objects = mutableMapOf<String,String>()
        val knowledgeRequests = java.util.concurrent.atomic.AtomicInteger()
        val slowCatalog = java.util.concurrent.atomic.AtomicBoolean()
        fun put(doc: JSONObject): JSONObject {
            val bytes = doc.toString().toByteArray(); val sha = CarKnowledgeStore.sha(bytes)
            objects[sha] = bytes.toString(Charsets.UTF_8)
            return JSONObject().put("sha256",sha).put("bytes",bytes.size)
        }
        fun component(kind: String, id: String, data: JSONObject) = put(JSONObject().put("schema_version",1).put("kind",kind).put("id",id).put("data",data)).put("kind",kind).put("id",id)
        fun asset(name: String) = context.assets.open("obd/$name").use { it.readBytes().toString(Charsets.UTF_8) }
        val core = component("standard_core","SAEJ1979",JSONObject().put("review_json",asset("review.json")).put("source_json",asset("default.json")).put("license",asset("LICENSE")))
        val car = ObdVehicle(UUID.randomUUID().toString(),"Workshop test car","Brand-Model",2026)
        val vehicle = component("vehicle","Brand-Model:2026",JSONObject().put("status","simulator_fixture"))
        val manifest = put(JSONObject().put("schema_version",1).put("kind","car_manifest").put("reader_version",1)
            .put("dataset",car.dataset).put("year",car.year).put("components",JSONArray().put(core).put(vehicle)))
            .put("dataset",car.dataset).put("year",car.year)
        val catalog = JSONObject().put("schema_version",1).put("sequence",1).put("packages",JSONArray().put(manifest)).toString()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path == "/v1/knowledge/catalog" || path.startsWith("/v1/knowledge/objects/")) knowledgeRequests.incrementAndGet()
                val body = when {
                    path == "/v1/knowledge/catalog" -> catalog
                    path.startsWith("/v1/knowledge/objects/") -> objects[path.substringAfterLast('/')] ?: return MockResponse().setResponseCode(404)
                    path == "/v1/knowledge/reports" && request.method == "POST" -> {
                        val report = JSONObject(request.body.readUtf8())
                        check(!report.has("capture"))
                        JSONObject().put("id",report.getString("id")).put("status","received").toString()
                    }
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setHeader("Content-Type","application/json").setBody(body).also { response ->
                    if (path == "/v1/knowledge/catalog" && slowCatalog.getAndSet(false)) response.setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
        }
        try {
            server.start(); config.waitForIdleTimeout = 300
            storage.edit().clear().commit()
            prefs.saveServer(server.url("/").toString().trimEnd('/'),"knowledge-device-${UUID.randomUUID()}")
            account = prefs.accountKey; prefs.finishSetup(); prefs.helperName = "Sam"; prefs.setConfiguredCamera("camera:0")
            prefs.appView = AppView.PERSONAL
            prefs.workingVehicleId = car.id
            ObdCaptureStore(context,account).saveVehicles(listOf(car))
            // Keep voice stopped while exercising package management without
            // microphone, camera or assistant startup; adapter setup is tested below.
            GarageAidRuntime.state.value = runtime.copy(running=false, needsResume=true, navigationRequest=null)
            activity = instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            GarageAidRuntime.state.value = GarageAidRuntime.state.value.copy(navigationRequest=NavigationRequest("vehicles"))
            fun find(text: String): UiObject2 {
                // Allow cold emulator networking/WorkManager initialization,
                // while retaining a local bound on every failed transition.
                repeat(60) {
                    if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
                    device.findObject(By.desc(text))?.let { return it }
                    device.wait(Until.findObject(By.text(text)),500)?.let { return it }
                    device.findObjects(By.scrollable(true)).firstOrNull()?.scroll(Direction.DOWN,0.5f)
                }
                error("Missing package control: $text")
            }
            fun tap(text: String) {
                val item = find(text)
                val control = generateSequence(item) { it.parent }.firstOrNull { it.isClickable } ?: item
                control.click()
                device.waitForIdle()
            }
            val variant = InstrumentationRegistry.getArguments().getString("knowledgeVariant") ?: "phone"
            val out = File(context.getExternalFilesDir(null),"car-knowledge").apply { mkdirs() }
            fun shot(name: String) { device.waitForIdle(); device.takeScreenshot(File(out,"$variant-$name.png")) }
            checkNotNull(device.wait(Until.findObject(By.desc("Car knowledge for ${car.name}")), 10000)).click()
            find("Download car knowledge"); shot("missing")
            slowCatalog.set(true)
            tap("Download car knowledge"); find("Cancel download"); shot("downloading")
            tap("Cancel download")
            find("Download cancelled. Saved knowledge and readings are retained.")
            assertNull("Cancel keeps missing knowledge uninstalled", CarKnowledgeStore(context, account).installed(car))
            slowCatalog.set(true)
            tap("Download car knowledge"); find("Cancel download")
            device.pressBack()
            checkNotNull(device.wait(Until.findObject(By.desc("Car knowledge for ${car.name}")), 10000)).let { icon ->
                shot("downloading-icon")
                icon.click()
            }
            assertEquals("Package navigation keeps the selected car", car.id, prefs.workingVehicleId)
            find("Check for knowledge updates"); shot("downloaded")
            val count = server.requestCount
            assertNotNull(CarKnowledgeDownloads.load(context,prefs,car)); assertEquals(count,server.requestCount)
            val draft = CarKnowledgeActions.execute(context,prefs,"knowledge.report",JSONObject().put("operation","draft").put("report_id","").put("component_sha256","")
                .put("summary","Transmission definition missing").put("details","Synthetic fixture: review these notes before submission.").put("reviewed",false)).getJSONObject("draft")
            find("Car knowledge")
            checkNotNull(device.findObject(By.desc("Knowledge actions for ${car.name}"))).click()
            tap("Report a package issue"); tap("Transmission definition missing")
            find("Submit private package issue"); shot("issue-review")
            tap("Submit private package issue")
            find("Received by GarageAid. The draft remains saved.")
            assertTrue(CarKnowledgeReports(context,account).submitted(draft.getString("id")))
            // Return to the upper package actions without losing the saved issue.
            repeat(8) { device.findObjects(By.scrollable(true)).firstOrNull()?.scroll(Direction.UP,1f) }
            checkNotNull(device.findObject(By.desc("Knowledge actions for ${car.name}"))).click()
            tap("Remove downloaded knowledge")
            tap("Cancel")
            assertNotNull("Cancelling removal retains this car's knowledge", CarKnowledgeStore(context, account).installed(car))
            checkNotNull(device.findObject(By.desc("Knowledge actions for ${car.name}"))).click()
            tap("Remove downloaded knowledge")
            tap("Remove download")
            find("Download car knowledge"); shot("removed")
            assertNull(CarKnowledgeStore(context,account).installed(car))
            assertEquals(car,ObdCaptureStore(context,account).workingVehicle(prefs))
            // A missing package uses bundled definitions without fetching knowledge.
            // Stop while the adapter is waiting for its first protocol reply.
            val requestsBeforeMonitoring = knowledgeRequests.get()
            java.net.ServerSocket(0).use { adapter ->
                adapter.soTimeout = 8_000
                prefs.obdTransport = "tcp"; prefs.obdHost = "127.0.0.1"; prefs.obdPort = adapter.localPort
                ObdTelemetry(context,account).use { telemetry ->
                    val session = telemetry.create("knowledge-stop-fixture",car)
                    try {
                        ObdMonitoringService.start(context,"knowledge-stop-fixture",session)
                        adapter.accept().use { peer ->
                            peer.soTimeout = 8_000
                            assertTrue("Expected adapter setup with bundled definitions", peer.getInputStream().read() >= 0)
                            ObdMonitoringService.stop(context)
                            val deadline = android.os.SystemClock.elapsedRealtime() + 8_000
                            while (telemetry.session(session)?.getString("state") != "stopped" && android.os.SystemClock.elapsedRealtime() < deadline) kotlinx.coroutines.delay(50)
                            assertEquals("stopped",telemetry.session(session)?.getString("state"))
                            assertNull(ObdMonitoringService.active.value)
                            assertEquals(0,telemetry.samples(session).length())
                            assertEquals(requestsBeforeMonitoring,knowledgeRequests.get())
                        }
                    } finally { ObdMonitoringService.stop(context) }
                }
            }
        } catch (error: Throwable) {
            val out = File(context.getExternalFilesDir(null),"car-knowledge").apply { mkdirs() }
            device.takeScreenshot(File(out,"failure.png")); device.dumpWindowHierarchy(File(out,"failure.xml"))
            throw error
        } finally {
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            server.shutdown(); config.waitForIdleTimeout = idle
            val edit = storage.edit().clear()
            previous.forEach { (k,v) -> when(v) { is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v); is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v) } }; edit.commit()
            GarageAidRuntime.state.value = runtime
            if (account.isNotBlank()) {
                runCatching {
                    androidx.work.WorkManager.getInstance(context).cancelUniqueWork("car-knowledge-${CarKnowledgeStore.sha(account.toByteArray())}")
                        .result.get(5, java.util.concurrent.TimeUnit.SECONDS)
                }
                File(context.filesDir,"car-knowledge/${CarKnowledgeStore.sha(account.toByteArray())}").deleteRecursively()
                File(context.filesDir,"obd/${CarKnowledgeStore.sha(account.toByteArray())}").deleteRecursively()
                File(context.filesDir,"vehicles/${CarKnowledgeStore.sha(account.toByteArray())}").deleteRecursively()
                context.deleteDatabase("obd-stream-${account.take(24)}.db")
            }
        }
    }
}
