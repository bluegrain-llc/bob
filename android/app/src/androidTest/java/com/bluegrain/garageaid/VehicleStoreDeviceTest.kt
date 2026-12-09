package com.bluegrain.garageaid

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class VehicleStoreDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun concurrentMigrationReadersPreserveAcceptedEditsAndPendingState() {
        val root = File(context.cacheDir, "car-migration-${UUID.randomUUID()}").apply { mkdirs() }
        val executor = Executors.newFixedThreadPool(8)
        try {
            repeat(12) { round ->
                val legacy = File(root, "legacy-$round").apply { mkdirs() }
                val destination = File(root, "cars-$round")
                val original = ObdVehicle.profile(UUID.randomUUID().toString(), "Toyota", "Camry", 2020, "", "Legacy notes")
                val cars = listOf(original) + (1..255).map { original.copy(id = UUID.randomUUID().toString(), notes = "x".repeat(500)) }
                File(legacy, "vehicles.json").writeText(JSONArray(cars.map { it.json() }).toString())
                val barrier = CyclicBarrier(9)
                val readers = (1..8).map { executor.submit<List<ObdVehicle>> {
                    barrier.await(5, TimeUnit.SECONDS)
                    VehicleStore(destination, legacy).vehicles()
                } }
                barrier.await(5, TimeUnit.SECONDS)
                val edited = original.copy(notes = "Accepted edit $round")
                VehicleStore(destination, legacy).saveVehicles(listOf(edited) + cars.drop(1))
                readers.forEach { it.get(10, TimeUnit.SECONDS) }
                val reopened = VehicleStore(destination, legacy)
                assertEquals(edited, reopened.vehicles().first())
                assertEquals(setOf(edited.id), reopened.pendingSyncIds())
            }
        } finally {
            executor.shutdownNow()
            try { assertTrue("Migration workers did not stop", executor.awaitTermination(5, TimeUnit.SECONDS)) }
            finally { root.deleteRecursively() }
        }
    }

    @Test fun aiContextAndLegacyImportsPreservePrivateLocalSnapshots() {
        val settings = context.getSharedPreferences("garageaid", Context.MODE_PRIVATE)
        val previous = settings.all.toMap()
        var account = ""
        try {
            val prefs = GarageAidPreferences(context)
            prefs.saveServer("http://127.0.0.1:19891", "private-car-${UUID.randomUUID()}")
            account = prefs.accountKey
            val car = ObdVehicle.profile(UUID.randomUUID().toString(), "Land-Rover", "Discovery", 2020, "1HGCM82633A004352", "Private customer notes")
            VehicleStore(context, account).saveVehicles(listOf(car)); prefs.workingVehicleId = car.id
            ObdTelemetry(context, account).use { telemetry ->
                val id = telemetry.create("private-car-dialog", car)
                val view = telemetry.view("private-car-dialog", id, "summary", emptyList())
                telemetry.focus(view)
                val outgoing = ObdTelemetryActions.context(context, prefs, "private-car-dialog").toString()
                assertFalse(outgoing.contains(car.vin)); assertFalse(outgoing.contains(car.notes))
                assertTrue(outgoing.contains(car.name))
                val legacy = obdSessionTransport(telemetry.session(id)!!)
                telemetry.importSession(legacy, JSONArray(), JSONArray())
                assertEquals(car, telemetry.vehicle(id))
                assertEquals(car, VehicleStore(context, account).vehicles().single())
            }
        } finally {
            val edit = settings.edit().clear()
            previous.forEach { (key, value) -> when (value) {
                is String -> edit.putString(key, value); is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value); is Float -> edit.putFloat(key, value)
            } }
            edit.commit()
            if (account.isNotBlank()) {
                context.deleteDatabase("obd-stream-${account.take(24)}.db")
                File(context.filesDir, "vehicles/${CarKnowledgeStore.sha(account.toByteArray())}").deleteRecursively()
            }
        }
    }
}
