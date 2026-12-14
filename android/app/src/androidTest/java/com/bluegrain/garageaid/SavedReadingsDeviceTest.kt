package com.bluegrain.garageaid
import com.bluegrain.garageaid.ui.phone.GarageAidTheme

import com.bluegrain.garageaid.ui.phone.LocalTaskWorkspace
import com.bluegrain.garageaid.ui.phone.SavedReadingsWorkspace

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.net.ServerSocket
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Emulator-only, isolated account fixture: browsing must not acquire or upload anything. */
class SavedReadingsDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var prefs: GarageAidPreferences
    private lateinit var captures: ObdCaptureStore
    private var backend: MockWebServer? = null
    private var adapter: ServerSocket? = null
    private var original: Map<String,*>? = null
    private var account = ""
    private var captureBytes = emptyMap<String,String>()
    private var olderLabel = ""
    private var expectedRecordings = 1
    private val appearance get() = InstrumentationRegistry.getArguments().getString("savedReadingsAppearance") ?: "light"

    @Before fun fixture() {
        Assume.assumeTrue("Saved-readings fixtures run only on an emulator",Build.HARDWARE in setOf("ranchu","goldfish"))
        original = context.getSharedPreferences("garageaid",Context.MODE_PRIVATE).all.toMap()
        backend = MockWebServer().also { it.start() }
        adapter = ServerSocket(0).apply { soTimeout = 100 }
        prefs = GarageAidPreferences(context)
        prefs.saveServer(backend!!.url("/").toString(),"saved-readings-${UUID.randomUUID()}")
        account = prefs.accountKey
        prefs.obdTransport = "tcp"; prefs.obdHost = "127.0.0.1"; prefs.obdPort = adapter!!.localPort
        captures = ObdCaptureStore(context,account)
        val car = ObdVehicle(UUID.randomUUID().toString(),"Mitsubishi Montero","Mitsubishi-Montero",2002)
        val camry = ObdVehicle(UUID.randomUUID().toString(),"Toyota Camry","Toyota-Camry",2020)
        val base = LocalDate.now().atTime(12,0).atZone(ZoneId.systemDefault()).toInstant()
        fun snapshot(vehicle: ObdVehicle?, at: java.time.Instant, coolant: Int, interrupted: Boolean = false) = captures.save(vehicle,ObdRead(listOf(
            ObdEvent(at.toString(),6,"03","7E8 06 43 02 01 71 03 00\r"),
            ObdEvent(at.plusSeconds(1).toString(),6,"0105","7E8 03 41 05 %02X\r".format(coolant+40)),
            ObdEvent(at.plusSeconds(2).toString(),6,"010C","7E8 04 41 0C 0C B0\r"),
            ObdEvent(at.plusSeconds(3).toString(),6,"0101","7E8 06 41 01 82 07 65 00\r"),
            ObdEvent(at.plusSeconds(4).toString(),6,"020500","7E8 04 42 05 00 7E\r")),interrupted,ObdEcu(6,"7E8")))
        snapshot(car,base,86)
        val older = snapshot(car,base.minusSeconds(86400),80)
        snapshot(camry,base.minusSeconds(7200),87)
        snapshot(null,base.minusSeconds(14400),42,true)
        val olderRecord = SavedReadingsModel.snapshot("older",older)
        olderLabel = "${olderRecord.carLabel} · ${SavedReadingsModel.date(olderRecord.time)}"
        ObdTelemetry(context,account).use { store ->
            val id = store.create(UUID.randomUUID().toString(),car)
            repeat(5) { i -> store.append(id,JSONObject().put("request","010C").put("ecu","7E8").put("protocol",6).put("segment",1)
                .put("observed_at",base.minusSeconds(3600).plusSeconds(i*5L).toString()).put("decoder_version","fixture-v1").put("origin","simulator")
                .put("reading",JSONObject().put("value",800+i*10).put("unit","rpm").put("status","decoded"))) }
            store.state(id,"complete")
        }
        captureBytes = captures.savedCaptures().associate { it.first to it.second.toString() }
        assertEquals(4,captureBytes.size) // pending.json is an alias, not a fifth snapshot.
        val scale = InstrumentationRegistry.getArguments().getString("savedReadingsFontScale")?.toFloat() ?: 1f
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,scale), LocalTaskWorkspace provides true) {
                GarageAidTheme(appearance) { Surface(Modifier.fillMaxSize()) { SavedReadingsWorkspace(prefs,{}) } }
            }
        }
        compose.waitUntil(20000) { compose.onAllNodesWithText("Mitsubishi Montero").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun capture(name: String) {
        compose.waitForIdle(); instrumentation.waitForIdleSync()
        val device = UiDevice.getInstance(instrumentation)
        device.waitForIdle(500); android.os.SystemClock.sleep(200)
        val directory = File(context.getExternalFilesDir(null),"saved-readings-review").apply { mkdirs() }
        check(device.takeScreenshot(File(directory,"$appearance-$name.png")))
    }
    private fun click(text: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).performClick()
    }
    private fun back() {
        compose.waitForIdle(); instrumentation.waitForIdleSync()
        UiDevice.getInstance(instrumentation).apply { waitForIdle(1000); pressBack(); waitForIdle(1000) }
        compose.waitForIdle()
    }

    @Test fun filtersSurviveInspectionAndCancelWhileOriginalCapturesRemainUntouched() {
        capture("list")
        compose.onNodeWithContentDescription("Filter saved readings").performClick(); capture("filters")
        compose.onNodeWithText("Car: All cars").performClick()
        compose.onNodeWithText("Toyota Camry · 2020").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Toyota Camry").assertExists(); compose.onAllNodesWithText("Mitsubishi Montero").assertCountEquals(0)
        click("Toyota Camry"); compose.onNodeWithText("Toyota Camry · 2020").assertExists(); capture("record")
        back(); compose.onNodeWithText("Toyota Camry").assertExists(); compose.onAllNodesWithText("Mitsubishi Montero").assertCountEquals(0)
        compose.onNodeWithContentDescription("Filter saved readings, filters applied").performClick()
        compose.onNodeWithText("Car: Toyota Camry · 2020").performClick()
        compose.onNodeWithText("Mitsubishi Montero · 2002").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Toyota Camry").assertExists(); compose.onAllNodesWithText("Mitsubishi Montero").assertCountEquals(0)
        compose.onNodeWithText("Clear").performClick(); compose.onNodeWithContentDescription("Filter saved readings").assertExists(); compose.onNodeWithText("Toyota Camry").assertExists()
        compose.onNodeWithContentDescription("Filter saved readings").performClick()
        compose.onNodeWithText("Car: All cars").performClick()
        compose.onNode(hasText("Unassigned car") and hasAnyAncestor(isPopup())).performClick()
        compose.onNodeWithText("Reading type: Snapshots and recordings").performClick(); compose.onNodeWithText("Recording").performClick()
        compose.onNodeWithText("Apply").performClick(); compose.onNodeWithText("No readings match").assertExists(); capture("no-matches")
        click("Clear filters"); compose.onNodeWithContentDescription("Filter saved readings").assertExists(); compose.onNodeWithText("Toyota Camry").assertExists()
    }
    @Test fun exactSnapshotEvidenceAndSavedRecordingGraphsNeverReadOrUploadOnNavigation() {
        compose.onAllNodesWithText("Mitsubishi Montero")[0].performScrollTo().performClick()
        click("Fault evidence")
        compose.onNodeWithText("P0171").assertExists(); compose.onNodeWithText("P0300").assertExists()
        compose.onNodeWithText("Original saved record · Selected ECU 7E8").assertExists(); capture("faults")
        click("Send capture for interpretation")
        compose.onNodeWithText("Send this saved capture?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        back(); click("Readiness")
        compose.onNodeWithText("Original saved record · Selected ECU 7E8").assertExists(); capture("readiness")
        back(); click("Freeze frames"); capture("freeze")
        back(); click("Compare readings")
        click("Earlier reading: Choose an earlier reading"); compose.onNodeWithText(olderLabel).performClick()
        click("Metrics")
        click("Warm-up")
        compose.waitUntil(20000) { compose.onAllNodes(hasText("Earlier 80",substring = true)).fetchSemanticsNodes().isNotEmpty() }
        capture("comparison")
        back(); back(); back(); back()
        // Recording is the third dated car row: inspect it without starting monitoring.
        compose.onAllNodesWithText("Mitsubishi Montero")[1].performScrollTo().performClick()
        click("Metrics")
        click("Warm-up")
        compose.waitUntil(20000) { compose.onAllNodesWithText("Engine speed").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Display mode for Engine speed").performClick()
        compose.onNodeWithContentDescription("Display mode for Engine speed").assertIsOn()
        capture("warm-up")
        assertNull(ObdMonitoringService.active.value)
    }
    @Test fun deletionRequiresConfirmationAndRemovesOnlyTheSelectedLocalReading() {
        val snapshotId = captures.savedCaptures().single { SavedReadingsModel.snapshot(it.first,it.second).carName == "Toyota Camry" }.first
        click("Toyota Camry")
        compose.onNodeWithContentDescription("Delete saved reading").performClick()
        compose.onNodeWithText("Delete saved reading?").assertExists()
        capture("delete-confirmation")
        compose.onNode(hasText("Toyota Camry · 2020",substring = true) and hasAnyAncestor(isDialog())).assertExists()
        compose.onNodeWithContentDescription("Cancel").performClick()
        assertEquals(captureBytes,captures.savedCaptures().associate { it.first to it.second.toString() })
        compose.onNodeWithContentDescription("Delete saved reading").performClick()
        compose.onNodeWithContentDescription("Delete reading from device").performClick()
        compose.waitUntil(20000) { compose.onAllNodesWithText("Saved readings").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Toyota Camry").assertCountEquals(0)
        captureBytes = captureBytes - snapshotId
        assertEquals(captureBytes,captures.savedCaptures().associate { it.first to it.second.toString() })

        val recording = ObdTelemetry(context,account).use { it.sessions(all = true).getJSONObject(0) }
        val recordingCard = hasText("Mitsubishi Montero") and hasText(" · Recording", substring = true)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(recordingCard)
        compose.onNode(recordingCard).performClick()
        compose.onNodeWithContentDescription("Delete saved reading").performClick()
        compose.onNodeWithText("Delete this recording, its samples and saved views", substring = true).assertExists()
        compose.onNodeWithContentDescription("Delete reading from device").performClick()
        compose.waitUntil(20000) { compose.onAllNodesWithText("Saved readings").fetchSemanticsNodes().isNotEmpty() }
        expectedRecordings = 0
        ObdTelemetry(context,account).use { store ->
            val id = recording.getString("id")
            assertNull(store.session(id)); assertEquals(0,store.page(id).length())
            assertTrue(store.isDeleted(id))
            store.importSession(recording,org.json.JSONArray().put(JSONObject().put("seq",1)),org.json.JSONArray())
            assertNull("Sync must not restore a deleted recording",store.session(id))
        }
    }
    @After fun preserveAndCleanOnlyFixture() {
        if(account.isBlank()) return
        try {
            assertEquals("Viewing must not replace or delete any saved capture",captureBytes,captures.savedCaptures().associate { it.first to it.second.toString() })
            assertEquals("Viewing must not upload or request interpretation",0,backend!!.requestCount)
            assertTrue("Viewing must not connect to an adapter",runCatching { adapter!!.accept().close(); false }.getOrElse { it is java.net.SocketTimeoutException })
            ObdTelemetry(context,account).use { assertEquals(expectedRecordings,it.sessions(all = true).length()) }
        } finally {
            backend?.shutdown(); adapter?.close()
            val digest = MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).joinToString("") { "%02x".format(it) }
            File(context.filesDir,"obd/$digest").deleteRecursively()
            context.deleteDatabase("obd-stream-${account.take(24)}.db")
            val edit = context.getSharedPreferences("garageaid",Context.MODE_PRIVATE).edit().clear()
            original?.forEach { (key,value) -> when(value) { is String -> edit.putString(key,value); is Boolean -> edit.putBoolean(key,value); is Int -> edit.putInt(key,value); is Long -> edit.putLong(key,value); is Float -> edit.putFloat(key,value) } }
            edit.commit()
        }
    }
}
