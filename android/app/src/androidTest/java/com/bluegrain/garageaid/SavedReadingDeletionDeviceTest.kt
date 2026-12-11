package com.bluegrain.garageaid

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class SavedReadingDeletionDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun snapshotDeletionClearsOnlyItsPendingAliasAndRetainsOtherCaptures() {
        val directory = File(context.cacheDir,"capture-delete-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val store = ObdCaptureStore(directory)
            fun save(at: String) = store.save(null,ObdRead(listOf(ObdEvent(at,6,"0105","7E8 03 41 05 50")),false))
            save("2026-12-10T10:00:00Z")
            val firstId = store.savedCaptures().single().first
            save("2026-12-11T10:00:00Z")
            val lastId = store.savedCaptures().single { it.first != firstId }.first
            val pending = store.load().toString()
            store.deleteSavedCapture(firstId)
            assertEquals(pending,store.load().toString())
            assertEquals(listOf(lastId),store.savedCaptures().map { it.first })
            store.deleteSavedCapture(lastId)
            assertNull(store.load()); assertTrue(store.savedCaptures().isEmpty())
            // A corrupt capture and AtomicFile backup are still deletable by their validated ID.
            File(directory,"$firstId.json.bak").writeText("broken")
            store.deleteSavedCapture(firstId)
            assertTrue(store.savedCaptures().isEmpty())
            assertFalse(File(directory,"$firstId.json.bak").exists())
            try { store.deleteSavedCapture("../pending"); fail("Invalid ID accepted") }
            catch(_: IllegalArgumentException) { }
        } finally { directory.deleteRecursively() }
    }

    @Test fun recordingDeletionRemovesSamplesChecksAndViewsAndSurvivesReimport() {
        val account = UUID.randomUUID().toString().replace("-","")
        try {
            var deletedId = ""
            ObdTelemetry(context,account).use { store ->
                val id = store.create("fixture"); deletedId = id
                val other = store.create("fixture"); store.state(other,"complete")
                store.append(id,JSONObject().put("value",1))
                store.saveChecks(id,JSONArray().put(JSONObject().put("seq",1).put("version","fixture")))
                val view = store.view("fixture",id,"graph",listOf("0105"))
                val otherView = store.view("fixture",other,"table",listOf("010C"))
                try { store.deleteSavedSession(id); fail("Pending recording deleted") }
                catch(_: IllegalStateException) { }
                assertNotNull(store.session(id))
                store.state(id,"complete")
                val session = store.session(id)!!
                val activeBefore = ObdMonitoringService.active.value
                try {
                    ObdMonitoringService.active.value = id
                    try { store.deleteSavedSession(id); fail("Active recording deleted") }
                    catch(_: IllegalStateException) { }
                } finally { ObdMonitoringService.active.value = activeBefore }
                store.deleteSavedSession(id)
                assertNull(store.session(id)); assertEquals(0,store.page(id).length())
                assertEquals(0,store.checks(id,0,Long.MAX_VALUE).length())
                assertNull(store.savedView(view.getString("id")))
                assertNotNull(store.savedView(otherView.getString("id")))
                assertNotNull(store.session(other))
                store.importSession(session,JSONArray().put(JSONObject().put("seq",1)),JSONArray().put(view))
                store.append(id,JSONObject().put("value",2))
                store.saveChecks(id,JSONArray().put(JSONObject().put("seq",1).put("version","late")))
                assertNull(store.session(id)); assertEquals(0,store.page(id).length())
                assertEquals(0,store.checks(id,0,Long.MAX_VALUE).length())
                assertNull(store.savedView(view.getString("id")))
            }
            ObdTelemetry(context,account).use { assertTrue(it.isDeleted(deletedId)) }
        } finally { context.deleteDatabase("obd-stream-${account.take(24)}.db") }
    }
}
