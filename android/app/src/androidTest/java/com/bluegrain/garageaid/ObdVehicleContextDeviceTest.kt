package com.bluegrain.garageaid

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ObdVehicleContextDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun car(name: String) = ObdVehicle(UUID.randomUUID().toString(), name, "Ford-Explorer", 2015)

    @Test fun importsCannotRelabelEvidenceAndCarsStayAccountScoped() {
        val account = "vehicle-binding-${UUID.randomUUID()}"
        val a = car("A"); val b = car("B")
        ObdTelemetry(context, account).use { store ->
            val id = store.create(UUID.randomUUID().toString(), a)
            store.append(id, JSONObject().put("observed_at", "2026-12-08T12:00:00Z").put("status", "no_data"))
            val incoming = JSONObject(store.session(id).toString()).put("vehicle", b.json())
            assertThrows(IllegalStateException::class.java) { store.importSession(incoming, JSONArray(), JSONArray()) }
            assertEquals(a, store.vehicle(id))
            assertEquals(1, store.samples(id).length())
            assertTrue(store.sessionsFor(b).isEmpty())
            incoming.put("vehicle", JSONObject.NULL)
            assertThrows(IllegalStateException::class.java) { store.importSession(incoming, JSONArray(), JSONArray()) }
            ObdTelemetry(context, "other-$account").use { other -> assertTrue(other.sessionsFor(a).isEmpty()) }
        }
        context.deleteDatabase("obd-stream-${account.take(24)}.db")
        context.deleteDatabase("obd-stream-${("other-$account").take(24)}.db")
    }

    @Test fun legacyMigrationDoesNotAssignCurrentCar() {
        val account = UUID.randomUUID().toString()
        val name = "obd-stream-${account.take(24)}.db"
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE sessions(id TEXT PRIMARY KEY,dialog TEXT NOT NULL,state TEXT NOT NULL)")
            db.execSQL("CREATE TABLE samples(seq INTEGER NOT NULL,session TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(session,seq))")
            db.execSQL("CREATE TABLE views(id TEXT PRIMARY KEY,dialog TEXT NOT NULL,document TEXT NOT NULL)")
            db.execSQL("CREATE TABLE checks(session TEXT NOT NULL,seq INTEGER NOT NULL,version TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(session,seq,version))")
            db.execSQL("INSERT INTO sessions VALUES('legacy','dialog','complete')")
            db.version = 3
        }
        ObdTelemetry(context, account).use { store ->
            assertNull(store.vehicle("legacy"))
            assertTrue(store.sessionsFor(car("Current")).isEmpty())
            val incoming = store.session("legacy")!!.put("vehicle", car("Current").json())
            assertThrows(IllegalStateException::class.java) { store.importSession(incoming, JSONArray(), JSONArray()) }
        }
        context.deleteDatabase(name)
    }

    @Test fun vehicleIsChosenBeforeObdAndEvidenceHasNoCarControls() {
        val storage=context.getSharedPreferences("garageaid",Context.MODE_PRIVATE)
        val previous=storage.all.toMap(); val runtime=GarageAidRuntime.state.value
        val config=Configurator.getInstance(); val oldIdle=config.waitForIdleTimeout
        config.waitForIdleTimeout=300
        val oldScroll=config.scrollAcknowledgmentTimeout; config.scrollAcknowledgmentTimeout=100
        var activity: android.app.Activity?=null
        var account=""
        try {
            storage.edit().clear().commit()
            val prefs=GarageAidPreferences(context)
            prefs.saveServer("http://127.0.0.1:19891","native-evidence-${UUID.randomUUID()}")
            account=prefs.accountKey
            prefs.finishSetup(); prefs.helperName="Sam"; prefs.setConfiguredCamera("camera:0")
            val vehicle=car("Workshop Explorer")
            ObdCaptureStore(context,account).saveVehicles(listOf(vehicle))
            val receipt=DongleReceipt("tcp","Saved test adapter","","127.0.0.1","35000",115200)
            prefs.saveObdConnection(DongleDraft(transport="tcp",adapter=receipt.adapter,host=receipt.host,port=receipt.port,wifiAcknowledged=true,receipt=receipt))
            LocalLibrary(context,prefs).use { library ->
                val dialog=library.newSession("Native evidence preview"); prefs.selectedDialog=dialog.id
                ObdTelemetry(context,account).use { store ->
                    val stream=store.create(dialog.id,vehicle)
                    for(i in 0..20) store.append(stream,JSONObject().put("origin","simulator").put("observed_at",java.time.Instant.now().minusSeconds(20L-i).toString()).put("request","0105").put("ecu","7E8").put("protocol",6).put("decoder_version","fixture").put("segment",1).put("status","reply_retained_unverified").put("reading",JSONObject().put("status","decoded").put("value",70+i).put("unit","celsius")))
                    store.state(stream,"complete")
                    GarageAidRuntime.state.value=GarageAidState(needsResume=true,selectedDialog=dialog.id)
                    activity=instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    fun top() { for(i in 0..7) { if(device.findObjects(By.scrollable(true)).firstOrNull()?.scroll(Direction.UP,1f)!=true) break } }
                    fun find(text: String): UiObject2 {
                        repeat(12) {
                            device.findObject(By.text(text))?.let { return it }
                            device.findObjects(By.scrollable(true)).firstOrNull()?.scroll(Direction.DOWN,0.5f)
                        }
                        error("Missing native action: $text")
                    }
                    fun tap(text: String) { find(text).click(); device.waitForIdle() }
                    val out=File(context.getExternalFilesDir(null),"obd-evidence").apply { mkdirs() }
                    val variant=InstrumentationRegistry.getArguments().getString("obdVariant") ?: "phone"
                    fun shot(name: String) { device.waitForIdle(); Thread.sleep(350); device.takeScreenshot(File(out,"$variant-$name.png")); device.dumpWindowHierarchy(File(out,"$variant-$name.xml")) }
                    GarageAidRuntime.state.value=GarageAidRuntime.state.value.copy(navigationRequest=NavigationRequest("obd"))
                    find("Which vehicle are you working on?")
                    assertEquals("",prefs.workingVehicleId)
                    shot("vehicles-before-obd")
                    tap("Workshop Explorer"); tap("Open OBD for this vehicle")
                    find("Your adapter is configured")
                    assertFalse(device.hasObject(By.text("Choose a vehicle")))
                    tap("Vehicle & readings"); find("Check the vehicle before reading")
                    assertFalse(device.hasObject(By.text("Add a vehicle")))
                    assertFalse(device.hasObject(By.text("Continue with this vehicle")))
                    top(); shot("known-vehicle-test")
                    tap("Explore OBD evidence"); find("What did the car report?")
                    top(); shot("overview")
                    for(lens in ObdLens.entries.filter { it!=ObdLens.OVERVIEW }) {
                        top()
                        device.wait(Until.findObject(By.desc("Choose evidence view")),5000).click()
                        device.wait(Until.findObject(By.text(lens.label)),5000).click()
                        device.waitForIdle(); shot(lens.name.lowercase())
                    }
                    assertEquals(vehicle.id,prefs.workingVehicleId)
                    assertEquals(vehicle,store.vehicle(stream))
                    assertNull(ObdMonitoringService.active.value)
                }
                library.deleteSession(dialog.id)
            }
        } finally {
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            config.waitForIdleTimeout=oldIdle; config.scrollAcknowledgmentTimeout=oldScroll
            val edit=storage.edit().clear()
            previous.forEach { (k,v) -> when(v) { is String -> edit.putString(k,v); is Boolean -> edit.putBoolean(k,v); is Int -> edit.putInt(k,v); is Long -> edit.putLong(k,v); is Float -> edit.putFloat(k,v) } }; edit.commit()
            GarageAidRuntime.state.value=runtime
            if(account.isNotBlank()) {
                context.deleteDatabase("obd-stream-${account.take(24)}.db")
                File(context.filesDir,"obd/"+java.security.MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).joinToString("") { "%02x".format(it) }).deleteRecursively()
            }
        }
    }
}
