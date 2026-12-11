package com.bluegrain.garageaid

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ObdTelemetryRecoveryDeviceTest {
    private fun withStore(block: (ObdTelemetry)->Unit) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val account=UUID.randomUUID().toString().replace("-","")
        try { ObdTelemetry(context,account).use(block) }
        finally { context.deleteDatabase("obd-stream-${account.take(24)}.db") }
    }

    @Test fun importedStatesRefreshWithoutOwningOrOverwritingLocalMonitoringState() = withStore { store ->
        val remote=JSONObject().put("id",UUID.randomUUID()).put("dialog",UUID.randomUUID()).put("state","monitoring")
        store.importSession(remote,JSONArray(),JSONArray())
        val id=remote.getString("id")
        assertFalse(store.ownsState(id))
        store.recover()
        assertEquals("monitoring",store.session(id)!!.getString("state"))
        store.importSession(remote.put("state","complete"),JSONArray(),JSONArray())
        assertEquals("complete",store.session(id)!!.getString("state"))
        val local=store.create(UUID.randomUUID().toString())
        store.state(local,"stopped")
        val saved=store.session(local)!!
        store.importSession(JSONObject(saved.toString()).put("state","monitoring"),JSONArray(),JSONArray())
        assertTrue(store.ownsState(local))
        assertEquals("stopped",store.session(local)!!.getString("state"))
    }

    @Test fun oldSessionViewRemainsSyncableAfter100OtherSessionViews() = withStore { store ->
        val dialog=UUID.randomUUID().toString()
        val old=store.create(dialog)
        val view=store.view(dialog,old,"graph",listOf("0105"))
        val newer=store.create(dialog)
        repeat(110) { store.view(dialog,newer,"graph",listOf("0105")) }
        store.focus(view.put("format","table"))
        val synced=store.allViews(old)
        assertEquals(1,synced.length())
        assertEquals(view.getString("id"),synced.getJSONObject(0).getString("id"))
        assertEquals("table",synced.getJSONObject(0).getString("format"))
    }

    @Test fun recordingRequiresAMeasuredMetricAndKeepsOriginalUtcBounds() = withStore { store ->
        val start = Instant.parse("2026-12-11T03:58:00Z")
        val observed = "2026-12-11T03:59:00Z"
        val end = Instant.parse("2026-12-11T04:01:00Z")
        val dialog = UUID.randomUUID().toString()
        val empty = store.create(dialog, requireMetric = true, startedAt = start)
        val view = store.view(dialog, empty, "summary", listOf("010C"))
        store.append(empty, JSONObject().put("observed_at", observed).put("status", "connection_gap"))
        store.append(empty, JSONObject().put("observed_at", observed).put("request", "0100").put("status", "support_evidence"))
        store.append(empty, JSONObject().put("observed_at", observed).put("request", "010C")
            .put("reading", JSONObject().put("value", JSONObject.NULL)))
        assertEquals(0, store.sessions().length())
        assertTrue(store.savedReadingSummaries().isEmpty())
        store.finish(empty, "stopped", end)
        assertNull(store.session(empty))
        assertEquals(0, store.page(empty).length())
        assertNull(store.savedView(view.getString("id")))

        val recorded = store.create(dialog, requireMetric = true, startedAt = start)
        val metric = JSONObject().put("observed_at", observed).put("request", "010C")
            .put("reading", JSONObject().put("value", 0))
        assertThrows(IllegalStateException::class.java) { store.append(recorded, metric) { error("Dialog write failed") } }
        assertFalse(store.isSaved(recorded))
        assertEquals(0, store.page(recorded).length())
        store.append(recorded, metric)
        assertEquals(recorded, store.sessions().getJSONObject(0).getString("id"))
        assertTrue(store.session(recorded)!!.isNull("ended_at"))
        store.finish(recorded, "stopped", end)
        store.finish(recorded, "interrupted", end.plusSeconds(10))
        val saved = store.savedReadingSummaries().single()
        assertEquals("stopped", saved.getString("state"))
        assertEquals(start.toString(), saved.getString("started_at"))
        assertEquals(end.toString(), saved.getString("ended_at"))
        assertEquals(observed, saved.getJSONObject("first").getString("observed_at"))
    }

    @Test fun recoveryDiscardsEmptyAttemptsAndUsesLastObservationForInterruptedRecordings() = withStore { store ->
        val empty = store.create("empty", requireMetric = true)
        val interrupted = store.create("interrupted", requireMetric = true, startedAt = Instant.parse("2026-12-11T03:58:00Z"))
        val observed = "2026-12-11T03:59:00Z"
        store.append(interrupted, JSONObject().put("observed_at", observed).put("request", "010C")
            .put("reading", JSONObject().put("value", 100)))
        store.recover()
        assertNull(store.session(empty))
        val saved = store.session(interrupted)!!
        assertEquals("interrupted", saved.getString("state"))
        assertEquals(observed, saved.getString("ended_at"))
    }

    @Test fun openingAnotherHandleDoesNotRecoverAnActiveAttempt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val account = UUID.randomUUID().toString().replace("-", "")
        try {
            ObdTelemetry(context, account).use { store ->
                val id = store.create("dialog", requireMetric = true)
                ObdTelemetry(context, account).use { second -> assertEquals("starting", second.session(id)?.optString("state")) }
            }
        } finally {
            context.deleteDatabase("obd-stream-${account.take(24)}.db")
        }
    }

    @Test fun openingVersionSixHistoryKeepsDeletionsAndRecoversTheLastObservation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val account = UUID.randomUUID().toString().replace("-", "")
        val name = "obd-stream-${account.take(24)}.db"
        val observed = "2026-12-11T03:59:00Z"
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE sessions(id TEXT PRIMARY KEY,dialog TEXT NOT NULL,state TEXT NOT NULL,vehicle TEXT,local_state INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE samples(seq INTEGER NOT NULL,session TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(session,seq))")
                db.execSQL("CREATE TABLE views(id TEXT PRIMARY KEY,dialog TEXT NOT NULL,document TEXT NOT NULL)")
                db.execSQL("CREATE TABLE checks(session TEXT NOT NULL,seq INTEGER NOT NULL,version TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(session,seq,version))")
                db.execSQL("CREATE TABLE deleted_sessions(id TEXT PRIMARY KEY)")
                db.execSQL("INSERT INTO deleted_sessions VALUES('deleted')")
                db.execSQL("INSERT INTO sessions VALUES('previous','dialog','monitoring',NULL,1)")
                db.execSQL("INSERT INTO samples VALUES(1,'previous',?)", arrayOf(JSONObject().put("observed_at", observed).toString()))
                db.version = 6
            }
            ObdTelemetry(context, account).use { store ->
                assertTrue(store.isDeleted("deleted"))
                val saved = store.savedReadingSummaries().single()
                assertEquals("interrupted", saved.optString("state"))
                assertEquals(observed, saved.optString("ended_at"))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun legacyMigrationNeverClaimsOwnershipOfAnImportedSession() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val account=UUID.randomUUID().toString().replace("-","")
        val name="obd-stream-${account.take(24)}.db"
        val id=UUID.randomUUID().toString()
        val dialog=UUID.randomUUID().toString()
        try {
            context.openOrCreateDatabase(name,Context.MODE_PRIVATE,null).use { db ->
                db.execSQL("CREATE TABLE sessions(id TEXT PRIMARY KEY,dialog TEXT NOT NULL,state TEXT NOT NULL,vehicle TEXT)")
                db.execSQL("CREATE TABLE samples(seq INTEGER NOT NULL,session TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(session,seq))")
                db.execSQL("CREATE TABLE views(id TEXT PRIMARY KEY,dialog TEXT NOT NULL,document TEXT NOT NULL)")
                db.execSQL("CREATE TABLE checks(session TEXT NOT NULL,seq INTEGER NOT NULL,version TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(session,seq,version))")
                db.execSQL("INSERT INTO sessions VALUES(?,?,'monitoring',NULL)",arrayOf(id,dialog))
                db.version=4
            }
            ObdTelemetry(context,account).use { store ->
                assertFalse(store.ownsState(id))
                store.importSession(JSONObject().put("id",id).put("dialog",dialog).put("state","complete"),JSONArray(),JSONArray())
                assertEquals("complete",store.session(id)!!.getString("state"))
            }
        } finally { context.deleteDatabase(name) }
    }
}
