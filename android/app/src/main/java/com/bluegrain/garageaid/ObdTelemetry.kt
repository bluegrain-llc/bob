package com.bluegrain.garageaid

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

/** Append-only samples; presentation state belongs to the same private account as its dialog. */
internal class ObdTelemetry(context: Context, account: String) : SQLiteOpenHelper(context, "obd-stream-${account.take(24)}.db", null, 7) {
    companion object {
        private val recoveredDatabases = mutableSetOf<String>()
        fun focusOrder(view: JSONObject): Long = view.optLong("focused_at",view.optLong("revision"))
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE sessions(id TEXT PRIMARY KEY, dialog TEXT NOT NULL, state TEXT NOT NULL, vehicle TEXT, local_state INTEGER NOT NULL DEFAULT 0, started_at TEXT, ended_at TEXT, awaiting_metrics INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE samples(seq INTEGER NOT NULL, session TEXT NOT NULL, document TEXT NOT NULL, PRIMARY KEY(session,seq))")
        db.execSQL("CREATE INDEX samples_session ON samples(session,seq)")
        db.execSQL("CREATE TABLE views(id TEXT PRIMARY KEY, dialog TEXT NOT NULL, document TEXT NOT NULL, stream TEXT)")
        createChecks(db)
        createDeletedSessions(db)
    }
    private fun createChecks(db: SQLiteDatabase) { db.execSQL("CREATE TABLE checks(session TEXT NOT NULL,seq INTEGER NOT NULL,version TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(session,seq,version))") }
    private fun createDeletedSessions(db: SQLiteDatabase) { db.execSQL("CREATE TABLE IF NOT EXISTS deleted_sessions(id TEXT PRIMARY KEY)") }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if(old<2) {
            db.execSQL("CREATE TABLE samples_new(seq INTEGER NOT NULL, session TEXT NOT NULL, document TEXT NOT NULL, PRIMARY KEY(session,seq))")
            db.execSQL("INSERT INTO samples_new SELECT seq,session,document FROM samples")
            db.execSQL("DROP TABLE samples")
            db.execSQL("ALTER TABLE samples_new RENAME TO samples")
            db.execSQL("CREATE INDEX samples_session ON samples(session,seq)")
        }
        if(old<3) createChecks(db)
        if(old<4) db.execSQL("ALTER TABLE sessions ADD COLUMN vehicle TEXT")
        if(old<5) db.execSQL("ALTER TABLE sessions ADD COLUMN local_state INTEGER NOT NULL DEFAULT 0")
        if(old<6) createDeletedSessions(db)
        if(old<7) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN started_at TEXT")
            db.execSQL("ALTER TABLE sessions ADD COLUMN ended_at TEXT")
            db.execSQL("ALTER TABLE sessions ADD COLUMN awaiting_metrics INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE views ADD COLUMN stream TEXT")
        }
    }
    @Synchronized fun isDeleted(id: String): Boolean = readableDatabase.rawQuery("SELECT 1 FROM deleted_sessions WHERE id=?",arrayOf(id)).use { it.moveToFirst() }
    /** Local deletion is durable across downloads; it never deletes the server copy. */
    @Synchronized fun deleteSavedSession(id: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(ObdMonitoringService.active.value != id) { "Stop recording before deleting this reading." }
            check(!ownsState(id) || session(id)?.optString("state") != "starting") { "Stop the pending recording before deleting this reading." }
            val views = db.rawQuery("SELECT id,document FROM views",null).use { c -> buildList {
                while(c.moveToNext()) if(JSONObject(c.getString(1)).optString("session_id") == id) add(c.getString(0))
            } }
            views.forEach { db.delete("views","id=?",arrayOf(it)) }
            db.delete("checks","session=?",arrayOf(id))
            db.delete("samples","session=?",arrayOf(id))
            db.delete("sessions","id=?",arrayOf(id))
            db.execSQL("INSERT OR IGNORE INTO deleted_sessions(id) VALUES(?)",arrayOf(id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (db.isReadOnly) return
        synchronized(recoveredDatabases) {
            // UI, acquisition, and sync use separate handles in the same process.
            if (db.path !in recoveredDatabases) {
                recover(db)
                recoveredDatabases.add(db.path)
            }
        }
    }
    @Synchronized fun create(dialog: String, vehicle: ObdVehicle? = null, requireMetric: Boolean = false, startedAt: Instant = Instant.now()): String =
        UUID.randomUUID().toString().also { id ->
            writableDatabase.execSQL("INSERT INTO sessions(id,dialog,state,vehicle,local_state,started_at,awaiting_metrics) VALUES(?,?,'starting',?,1,?,?)",
                arrayOf(id, dialog, vehicle?.json()?.toString(), startedAt.toString(), if (requireMetric) 1 else 0))
        }
    fun vehicle(id: String): ObdVehicle? = session(id)?.optJSONObject("vehicle")?.let { ObdVehicle.from(it) }
    fun sessionsFor(vehicle: ObdVehicle): List<JSONObject> = sessions(all=true).let { rows ->
        (0 until rows.length()).map { rows.getJSONObject(it) }.filter { it.optJSONObject("vehicle")?.optString("id") == vehicle.id }
    }
    @Synchronized fun state(id: String, state: String) { writableDatabase.execSQL("UPDATE sessions SET state=?,local_state=1 WHERE id=?", arrayOf(state, id)) }
    @Synchronized fun finish(id: String, state: String, endedAt: Instant = Instant.now()) = writableDatabase.transaction {
        val pending = rawQuery("SELECT awaiting_metrics FROM sessions WHERE id=?", arrayOf(id)).use { it.moveToFirst() && it.getInt(0) == 1 }
        if (pending) discardPending(id)
        else execSQL("UPDATE sessions SET state=?,ended_at=? WHERE id=? AND ended_at IS NULL", arrayOf(state, endedAt.toString(), id))
    }
    @Synchronized fun recover() = recover(writableDatabase)
    private fun recover(db: SQLiteDatabase) = db.transaction {
        val unfinished = rawQuery("""
            SELECT id,awaiting_metrics FROM sessions WHERE local_state=1
              AND (awaiting_metrics=1 OR (ended_at IS NULL AND state NOT IN ('stopped','complete','interrupted')))
        """.trimIndent(), null).use { cursor -> buildList {
            while (cursor.moveToNext()) add(cursor.getString(0) to (cursor.getInt(1) == 1))
        } }
        for ((id, pending) in unfinished) {
            if (pending) discardPending(id)
            else {
                val last = rawQuery("SELECT document FROM samples WHERE session=? ORDER BY seq DESC LIMIT 1", arrayOf(id))
                    .use { if (it.moveToFirst()) JSONObject(it.getString(0)).opt("observed_at") as? String else null }
                execSQL("UPDATE sessions SET state='interrupted',ended_at=COALESCE(ended_at,?) WHERE id=?", arrayOf(last, id))
            }
        }
    }
    private fun SQLiteDatabase.discardPending(id: String) {
        val args = arrayOf(id)
        execSQL("DELETE FROM samples WHERE session=?", args)
        execSQL("DELETE FROM views WHERE stream=?", args)
        execSQL("DELETE FROM sessions WHERE id=?", args)
    }
    @Synchronized fun append(id: String, sample: JSONObject, beforeFirstMetric: () -> Unit = {}) {
        writableDatabase.transaction {
            execSQL("INSERT INTO samples(seq,session,document) SELECT (SELECT COALESCE(MAX(seq),0)+1 FROM samples WHERE session=?),id,? FROM sessions WHERE id=?",
                arrayOf(id, sample.toString(), id))
            if (ObdPlan.metrics.any { it.request == sample.optString("request") } && ObdMetricsModel.number(sample) != null) {
                val pending = compileStatement("UPDATE sessions SET awaiting_metrics=0 WHERE id=? AND awaiting_metrics=1").use {
                    it.bindString(1, id)
                    it.executeUpdateDelete() == 1
                }
                if (pending) beforeFirstMetric()
            }
        }
    }
    private fun Cursor.sessionDocument() = JSONObject().put("id",getString(0)).put("dialog",getString(1)).put("state",getString(2))
        .put("vehicle",getString(3)?.let(::JSONObject) ?: JSONObject.NULL).put("started_at",getString(4)).put("ended_at",getString(5))
    @Synchronized fun sessions(all: Boolean=false): JSONArray = readableDatabase.rawQuery(
        "SELECT id,dialog,state,vehicle,started_at,ended_at FROM sessions WHERE awaiting_metrics=0 ORDER BY rowid DESC" + if(all) "" else " LIMIT 50", null
    ).use { c -> JSONArray().also { rows -> while(c.moveToNext()) rows.put(c.sessionDocument()) } }
    @Synchronized fun session(id: String): JSONObject? = readableDatabase.rawQuery(
        "SELECT id,dialog,state,vehicle,started_at,ended_at FROM sessions WHERE id=?",arrayOf(id)
    ).use { c -> if(c.moveToFirst()) c.sessionDocument() else null }
    @Synchronized fun isSaved(id: String): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM sessions WHERE id=? AND awaiting_metrics=0", arrayOf(id)
    ).use { it.moveToFirst() }
    @Synchronized fun firstSample(id: String): JSONObject? = readableDatabase.rawQuery(
        "SELECT document FROM samples WHERE session=? ORDER BY seq LIMIT 1", arrayOf(id)
    ).use { c -> if (c.moveToFirst()) JSONObject(c.getString(0)) else null }
    /** Bounded documents for the saved-record list, without loading every retained sample. */
    @Synchronized fun savedReadingSummaries(): List<JSONObject> = readableDatabase.rawQuery("""
        SELECT s.id,s.dialog,s.state,s.vehicle,s.started_at,s.ended_at,
          (SELECT document FROM samples WHERE session=s.id ORDER BY seq LIMIT 1),
          (SELECT document FROM samples WHERE session=s.id ORDER BY seq DESC LIMIT 1),
          (SELECT COUNT(*) FROM samples WHERE session=s.id)
        FROM sessions s WHERE s.awaiting_metrics=0 ORDER BY s.rowid DESC
    """.trimIndent(), null).use { c -> buildList {
        while(c.moveToNext()) add(c.sessionDocument().put("first",c.getString(6)?.let(::JSONObject) ?: JSONObject.NULL)
            .put("last",c.getString(7)?.let(::JSONObject) ?: JSONObject.NULL).put("observations",c.getLong(8)))
    } }
    @Synchronized fun batch(id: String, after: Long): JSONArray = readableDatabase.rawQuery("SELECT seq,document FROM samples WHERE session=? AND seq>? ORDER BY seq LIMIT 50", arrayOf(id,after.toString())).use { c -> ObdSyncPayload.rows(sequence { while(c.moveToNext()) yield(JSONObject(c.getString(1)).put("seq",c.getLong(0))) }) }
    @Synchronized fun hasSamplesAfter(id: String, after: Long): Boolean = readableDatabase.rawQuery("SELECT 1 FROM samples WHERE session=? AND seq>? LIMIT 1",arrayOf(id,after.toString())).use { it.moveToFirst() }
    @Synchronized fun ownsState(id: String): Boolean = readableDatabase.rawQuery("SELECT local_state FROM sessions WHERE id=?",arrayOf(id)).use { it.moveToFirst() && it.getInt(0)==1 }
    @Synchronized fun samples(id: String, after: Long = 0, limit: Int = 600): JSONArray = readableDatabase.rawQuery("SELECT seq,document FROM samples WHERE session=? AND seq>? ORDER BY seq DESC LIMIT ?", arrayOf(id, after.toString(), limit.coerceIn(1,600).toString())).use { c ->
        val rows = mutableListOf<JSONObject>(); while(c.moveToNext()) rows += JSONObject(c.getString(1)).put("seq",c.getLong(0)); JSONArray(rows.reversed())
    }
    @Synchronized fun importSession(session: JSONObject, samples: JSONArray, views: JSONArray) {
        val id=session.getString("id")
        writableDatabase.beginTransaction()
        try {
            if(isDeleted(id)) return
            val incomingVehicle = session.optJSONObject("vehicle")
            val vehicle = incomingVehicle?.let { ObdVehicle.from(it).json() }
            val old = session(id)
            val savedVehicle = old?.optJSONObject("vehicle")
            val sameVehicle = when {
                savedVehicle == null -> incomingVehicle == null
                incomingVehicle == null -> false
                else -> obdVehicleSnapshotsMatch(savedVehicle, incomingVehicle)
            }
            // Remote data must never relabel local evidence, including legacy unbound sessions.
            check(old == null || old.getString("dialog") == session.getString("dialog") && sameVehicle) { "OBD session identity conflicts with saved evidence" }
            val startedAt = session.opt("started_at") as? String
            val endedAt = session.opt("ended_at") as? String
            writableDatabase.execSQL("INSERT OR IGNORE INTO sessions(id,dialog,state,vehicle,started_at,ended_at) VALUES(?,?,?,?,?,?)",
                arrayOf(id,session.getString("dialog"),session.getString("state"),vehicle?.toString(),startedAt,endedAt))
            if (old != null && !ownsState(id)) writableDatabase.execSQL(
                "UPDATE sessions SET state=?,started_at=COALESCE(started_at,?),ended_at=COALESCE(ended_at,?) WHERE id=?",
                arrayOf(session.getString("state"),startedAt,endedAt,id))
            for(i in 0 until samples.length()) {
                val row=JSONObject(samples.getJSONObject(i).toString()); val seq=row.getLong("seq"); row.remove("seq")
                writableDatabase.execSQL("INSERT OR IGNORE INTO samples VALUES(?,?,?)",arrayOf(seq,id,row.toString()))
            }
            for(i in 0 until views.length()) {
                val v=views.getJSONObject(i)
                if(isDeleted(v.optString("session_id"))) continue
                val previous=readableDatabase.rawQuery("SELECT document FROM views WHERE id=?",arrayOf(v.getString("id"))).use { c -> if(c.moveToFirst()) JSONObject(c.getString(0)) else null }
                if(previous==null || previous.optLong("revision")<v.optLong("revision")) writableDatabase.execSQL("INSERT OR REPLACE INTO views(id,dialog,document,stream) VALUES(?,?,?,?)",arrayOf(v.getString("id"),v.optString("dialog",session.getString("dialog")),v.toString(),id))
            }
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
    }
    @Synchronized fun sample(id: String, seq: Long): JSONObject? = readableDatabase.rawQuery("SELECT document FROM samples WHERE session=? AND seq=?",arrayOf(id,seq.toString())).use { c -> if(c.moveToFirst()) JSONObject(c.getString(0)).put("seq",seq) else null }
    @Synchronized fun supportSamples(id: String, through: Long = Long.MAX_VALUE): List<JSONObject> = readableDatabase.rawQuery(
        "SELECT seq,document FROM samples WHERE session=? AND seq<=? AND document LIKE '%support_evidence%' ORDER BY seq DESC LIMIT 96",
        arrayOf(id,through.toString())).use { c -> buildList {
            while(c.moveToNext()) {
                val row=JSONObject(c.getString(1)).put("seq",c.getLong(0))
                if(row.optString("status")=="support_evidence") add(row)
            }
        }.reversed() }
    @Synchronized fun saveChecks(id: String, checks: JSONArray) {
        writableDatabase.beginTransaction()
        try { if(isDeleted(id)) return; for(i in 0 until checks.length()) { val check=checks.getJSONObject(i); writableDatabase.execSQL("INSERT OR REPLACE INTO checks VALUES(?,?,?,?)",arrayOf(id,check.getLong("seq"),check.getString("version"),check.toString())) }; writableDatabase.setTransactionSuccessful() }
        finally { writableDatabase.endTransaction() }
    }
    @Synchronized fun checks(id: String, first: Long, last: Long): JSONArray = readableDatabase.rawQuery("SELECT document FROM checks WHERE session=? AND seq>=? AND seq<=? ORDER BY seq",arrayOf(id,first.toString(),last.toString())).use { c -> JSONArray().also { a -> while(c.moveToNext()) a.put(JSONObject(c.getString(0))) } }
    @Synchronized fun page(id: String, before: Long = Long.MAX_VALUE): JSONArray = readableDatabase.rawQuery("SELECT seq,document FROM samples WHERE session=? AND seq<? ORDER BY seq DESC LIMIT 600",arrayOf(id,before.toString())).use { c -> val rows=mutableListOf<JSONObject>(); while(c.moveToNext()) rows+=JSONObject(c.getString(1)).put("seq",c.getLong(0)); JSONArray(rows.reversed()) }
    @Synchronized fun allViews(stream: String): JSONArray = readableDatabase.rawQuery("SELECT dialog,document FROM views ORDER BY rowid DESC",null).use { c -> JSONArray().also { a -> while(c.moveToNext()) { val v=JSONObject(c.getString(1)); if(v.getString("session_id")==stream) { a.put(ObdAiEvidence.syncedView(v.put("dialog",c.getString(0)))); if(a.length()==100)break } } } }
    @Synchronized fun view(dialog: String, stream: String, format: String, requests: List<String>): JSONObject {
        val view = JSONObject().put("id",UUID.randomUUID().toString()).put("session_id",stream).put("format",format).put("requests",JSONArray(requests)).put("revision",System.currentTimeMillis())
        writableDatabase.execSQL("INSERT INTO views(id,dialog,document,stream) SELECT ?,?,?,id FROM sessions WHERE id=?",
            arrayOf(view.getString("id"), dialog, view.toString(),stream)); return view
    }
    @Synchronized fun focus(view: JSONObject) {
        val saved = savedView(view.getString("id"))
        if (saved?.optString("lens") == view.optString("lens") && saved?.has("capture_selection") == true) {
            view.put("capture_selection",saved.get("capture_selection"))
        } else view.remove("capture_selection")
        saveFocused(view,saved?.optLong("revision") ?: 0)
    }
    private fun saveFocused(view: JSONObject, previousRevision: Long) {
        val now=maxOf(System.currentTimeMillis(),previousRevision+1)
        view.put("revision",now).put("focused_at",now)
        writableDatabase.execSQL("UPDATE views SET document=? WHERE id=?",arrayOf(view.toString(),view.getString("id")))
    }
    @Synchronized fun captureSelection(id: String, lens: ObdLens, selection: JSONObject) {
        val current = savedView(id)?.takeIf { it.optString("lens") == lens.name } ?: return
        if (selection.optString("status") == "analysis_requested") {
            saveFocused(current.put("capture_selection",selection),current.optLong("revision"))
        } else {
            val pending = current.optJSONObject("capture_selection") ?: return
            if (listOf("capture_id","event_index","message_offset","selected_ecu").any { pending.opt(it) != selection.opt(it) }) return
            current.put("focused_at",focusOrder(current)).put("revision",maxOf(System.currentTimeMillis(),current.optLong("revision")+1)).put("capture_selection",selection)
            writableDatabase.execSQL("UPDATE views SET document=? WHERE id=?",arrayOf(current.toString(),id))
        }
    }
    @Synchronized fun savedView(id: String): JSONObject? = readableDatabase.rawQuery("SELECT document FROM views WHERE id=?",arrayOf(id)).use { c -> if(c.moveToFirst()) JSONObject(c.getString(0)) else null }
    @Synchronized fun focusedVehicleView(vehicle: ObdVehicle): JSONObject? {
        val sessions = sessionsFor(vehicle).map { it.getString("id") }.toSet()
        return readableDatabase.rawQuery("SELECT document FROM views",null).use { c ->
            var focused: JSONObject? = null
            while (c.moveToNext()) {
                val candidate = JSONObject(c.getString(0))
                if (candidate.getString("session_id") in sessions && (focused == null || focusOrder(candidate) > focusOrder(focused))) focused = candidate
            }
            focused
        }
    }
    @Synchronized fun views(dialog: String): List<JSONObject> = readableDatabase.rawQuery("SELECT document FROM views WHERE dialog=? ORDER BY rowid DESC LIMIT 10",arrayOf(dialog)).use { c -> buildList { while(c.moveToNext()) add(JSONObject(c.getString(0))) }.reversed() }
}
