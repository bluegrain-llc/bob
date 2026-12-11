package com.bluegrain.garageaid

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Append-only samples; presentation state belongs to the same private account as its dialog. */
internal class ObdTelemetry(context: Context, account: String) : SQLiteOpenHelper(context, "obd-stream-${account.take(24)}.db", null, 6) {
    companion object {
        fun focusOrder(view: JSONObject): Long = view.optLong("focused_at",view.optLong("revision"))
    }
    override fun onCreate(db: SQLiteDatabase) { db.execSQL("CREATE TABLE sessions(id TEXT PRIMARY KEY, dialog TEXT NOT NULL, state TEXT NOT NULL, vehicle TEXT,local_state INTEGER NOT NULL DEFAULT 0)"); db.execSQL("CREATE TABLE samples(seq INTEGER NOT NULL, session TEXT NOT NULL, document TEXT NOT NULL, PRIMARY KEY(session,seq))"); db.execSQL("CREATE INDEX samples_session ON samples(session,seq)"); db.execSQL("CREATE TABLE views(id TEXT PRIMARY KEY, dialog TEXT NOT NULL, document TEXT NOT NULL)"); createChecks(db); createDeletedSessions(db) }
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
    @Synchronized fun create(dialog: String, vehicle: ObdVehicle? = null): String = UUID.randomUUID().toString().also { writableDatabase.execSQL("INSERT INTO sessions(id,dialog,state,vehicle,local_state) VALUES(?,?,'starting',?,1)", arrayOf(it, dialog, vehicle?.json()?.toString())) }
    fun vehicle(id: String): ObdVehicle? = session(id)?.optJSONObject("vehicle")?.let { ObdVehicle.from(it) }
    fun sessionsFor(vehicle: ObdVehicle): List<JSONObject> = sessions(all=true).let { rows ->
        (0 until rows.length()).map { rows.getJSONObject(it) }.filter { it.optJSONObject("vehicle")?.optString("id") == vehicle.id }
    }
    @Synchronized fun state(id: String, state: String) { writableDatabase.execSQL("UPDATE sessions SET state=?,local_state=1 WHERE id=?", arrayOf(state, id)) }
    @Synchronized fun recover() { writableDatabase.execSQL("UPDATE sessions SET state='interrupted' WHERE local_state=1 AND state NOT IN ('stopped','complete','interrupted')") }
    @Synchronized fun append(id: String, sample: JSONObject) {
        writableDatabase.execSQL("INSERT INTO samples(seq,session,document) SELECT (SELECT COALESCE(MAX(seq),0)+1 FROM samples WHERE session=?),?,? WHERE NOT EXISTS(SELECT 1 FROM deleted_sessions WHERE id=?)", arrayOf(id,id, sample.toString(),id))
    }
    @Synchronized fun sessions(all: Boolean=false): JSONArray = readableDatabase.rawQuery("SELECT id,dialog,state,vehicle FROM sessions ORDER BY rowid DESC"+if(all) "" else " LIMIT 50", null).use { c -> JSONArray().also { rows -> while(c.moveToNext()) rows.put(JSONObject().put("id",c.getString(0)).put("dialog",c.getString(1)).put("state",c.getString(2)).put("vehicle",if(c.isNull(3)) JSONObject.NULL else JSONObject(c.getString(3)))) } }
    @Synchronized fun session(id: String): JSONObject? = readableDatabase.rawQuery("SELECT dialog,state,vehicle FROM sessions WHERE id=?",arrayOf(id)).use { c -> if(c.moveToFirst()) JSONObject().put("id",id).put("dialog",c.getString(0)).put("state",c.getString(1)).put("vehicle",if(c.isNull(2)) JSONObject.NULL else JSONObject(c.getString(2))) else null }
    /** Bounded documents for the saved-record list, without loading every retained sample. */
    @Synchronized fun savedReadingSummaries(): List<JSONObject> = readableDatabase.rawQuery("""
        SELECT s.id,s.dialog,s.state,s.vehicle,
          (SELECT document FROM samples WHERE session=s.id ORDER BY seq LIMIT 1),
          (SELECT document FROM samples WHERE session=s.id ORDER BY seq DESC LIMIT 1),
          (SELECT COUNT(*) FROM samples WHERE session=s.id)
        FROM sessions s ORDER BY s.rowid DESC
    """.trimIndent(), null).use { c -> buildList {
        while(c.moveToNext()) add(JSONObject().put("id",c.getString(0)).put("dialog",c.getString(1))
            .put("state",c.getString(2)).put("vehicle",if(c.isNull(3)) JSONObject.NULL else JSONObject(c.getString(3)))
            .put("first",if(c.isNull(4)) JSONObject.NULL else JSONObject(c.getString(4)))
            .put("last",if(c.isNull(5)) JSONObject.NULL else JSONObject(c.getString(5))).put("observations",c.getLong(6)))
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
            writableDatabase.execSQL("INSERT OR IGNORE INTO sessions(id,dialog,state,vehicle) VALUES(?,?,?,?)",arrayOf(id,session.getString("dialog"),session.getString("state"),vehicle?.toString()))
            if (old != null && !ownsState(id)) writableDatabase.execSQL("UPDATE sessions SET state=? WHERE id=?",arrayOf(session.getString("state"),id))
            for(i in 0 until samples.length()) {
                val row=JSONObject(samples.getJSONObject(i).toString()); val seq=row.getLong("seq"); row.remove("seq")
                writableDatabase.execSQL("INSERT OR IGNORE INTO samples VALUES(?,?,?)",arrayOf(seq,id,row.toString()))
            }
            for(i in 0 until views.length()) {
                val v=views.getJSONObject(i)
                if(isDeleted(v.optString("session_id"))) continue
                val previous=readableDatabase.rawQuery("SELECT document FROM views WHERE id=?",arrayOf(v.getString("id"))).use { c -> if(c.moveToFirst()) JSONObject(c.getString(0)) else null }
                if(previous==null || previous.optLong("revision")<v.optLong("revision")) writableDatabase.execSQL("INSERT OR REPLACE INTO views VALUES(?,?,?)",arrayOf(v.getString("id"),v.optString("dialog",session.getString("dialog")),v.toString()))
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
        writableDatabase.execSQL("INSERT INTO views SELECT ?,?,? WHERE NOT EXISTS(SELECT 1 FROM deleted_sessions WHERE id=?)",arrayOf(view.getString("id"), dialog, view.toString(),stream)); return view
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
