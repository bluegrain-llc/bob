package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class SavedReadingKind(val label: String) { SNAPSHOT("Snapshot"), RECORDING("Recording") }
internal data class SavedReading(
    val id: String, val kind: SavedReadingKind, val car: String, val carName: String, val year: Int?,
    val time: Long?, val end: Long?, val state: String, val source: String, val summary: String,
    val document: JSONObject?, val simulator: Boolean = false,
) {
    val key get() = "${kind.name}:$id"
    val carLabel get() = carName + (year?.let { " · $it" } ?: "")
}
internal data class SavedReadingsFilter(val car: String = "all", val kind: String = "all", val period: String = "all", val state: String = "all") {
    val active get() = listOf(car,kind,period,state).any { it != "all" }
    fun matches(record: SavedReading, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if(car != "all" && record.car != car || kind != "all" && record.kind.name != kind || state != "all" && record.state != state) return false
        if(period == "all") return true
        val date = record.time?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: return false
        return if(period == "today") date == today else date in today.minusDays(6)..today
    }
}

/** Projection of retained evidence only. No adapter access, uploads, or current car lookup. */
internal object SavedReadingsModel {
    fun rows(array: JSONArray?): List<JSONObject> = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }
    private fun timestamp(row: JSONObject?, field: String) = (row?.opt(field) as? String)?.let {
        runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
    }
    fun time(row: JSONObject?) = timestamp(row, "observed_at")
    fun recordingStart(session: JSONObject, first: () -> JSONObject?) = timestamp(session, "started_at") ?: time(first())
    fun recordingEnd(session: JSONObject, last: () -> JSONObject?) = timestamp(session, "ended_at")
        ?: if (timestamp(session, "started_at") == null) time(last()) else null
    fun date(time: Long?, pattern: String = "MMM d, yyyy · HH:mm:ss"): String = time?.let {
        DateTimeFormatter.ofPattern(pattern,Locale.US).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it))
    } ?: "Time not recorded"
    fun group(time: Long?, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): String {
        val day = time?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: return "Time not recorded"
        val label = DateTimeFormatter.ofPattern("MMM d, yyyy",Locale.US).format(day)
        return when(day) { today -> "Today · $label"; today.minusDays(1) -> "Yesterday · $label"; else -> label }
    }
    fun sorted(records: List<SavedReading>) = records.sortedWith(compareByDescending<SavedReading> { it.time ?: Long.MIN_VALUE }.thenBy { it.key })
    fun snapshot(id: String, capture: JSONObject?): SavedReading {
        val savedEvents = capture?.optJSONArray("events")
        if(savedEvents == null || (0 until savedEvents.length()).any { index ->
            val row = savedEvents.optJSONObject(index)
            row == null || listOf("request", "observed_at", "text").any { row.opt(it) !is String }
        }) return SavedReading(id,SavedReadingKind.SNAPSHOT,"unassigned","Unreadable snapshot",null,null,null,"unavailable",
            "Source unavailable","The saved file could not be opened. It has been kept.",null)
        checkNotNull(capture)
        val claim = capture.optJSONObject("vehicle")
        val car = claim?.optString("reference")?.takeIf { it.isNotBlank() && it != "null" } ?: "unassigned"
        val name = if(car == "unassigned") "Unassigned car" else claim?.optString("name")?.takeIf { it.isNotBlank() }
            ?: claim?.optString("dataset")?.takeIf { it.isNotBlank() }?.replace('-', ' ') ?: "Car name not recorded"
        val events = rows(capture.optJSONArray("events"))
        val setup = rows(capture.optJSONObject("acquisition")?.optJSONArray("setup_events"))
        val times = (events + setup).mapNotNull(::time)
        val acquisition = capture.optJSONObject("acquisition")
        val state = when { acquisition?.optBoolean("interrupted") == true -> "interrupted"; acquisition?.has("interrupted") == true -> "saved"; else -> "unknown" }
        val selected = acquisition?.optString("ecu")?.takeIf { it.isNotBlank() && it != "null" }
        val ecu = selected?.let { "Selected ECU $it" } ?: eventEcus(events).takeIf { it.isNotEmpty() }?.joinToString(", ","ECU ") ?: "ECU not recorded"
        val fault = events.lastOrNull { it.optString("request") == "03" }?.let { row ->
            if(selected == null) null else runCatching { ObdBasicFaults.decode(event(row),ObdEcu(row.optInt("protocol"),selected)) }.getOrNull()
        }
        val count = fault?.optJSONArray("codes")?.length()
        val summary = when {
            state == "interrupted" -> "Interrupted · ${events.size} replies saved"
            count != null && fault?.optBoolean("complete_reply") == true -> if(count == 0) "No stored codes reported" else "$count stored ${if(count == 1) "code" else "codes"}"
            else -> "${events.size} replies saved"
        }
        return SavedReading(id,SavedReadingKind.SNAPSHOT,car,name,claim?.optInt("year")?.takeIf { it in 1886..2099 },
            times.minOrNull(),times.maxOrNull(),state,ecu,summary,capture,capture.optString("origin") == "simulator")
    }
    fun recording(session: JSONObject, active: String?): SavedReading {
        val car = session.optJSONObject("vehicle")
        val rawState = session.optString("state")
        val state = when { session.optString("id") == active -> "recording"; rawState in setOf("complete","stopped") -> "saved"; else -> "interrupted" }
        val first = session.optJSONObject("first"); val last = session.optJSONObject("last")
        val sources = listOfNotNull(first,last).mapNotNull { it.optString("ecu").takeIf { ecu -> ecu.isNotBlank() && ecu != "null" } }.distinct()
        return SavedReading(session.getString("id"),SavedReadingKind.RECORDING,car?.optString("id")?.let { "vehicle:$it" } ?: "unassigned",
            car?.optString("name")?.takeIf { it.isNotBlank() } ?: "Unassigned car",car?.optInt("year")?.takeIf { it in 1886..2099 },
            recordingStart(session) { first },if (state == "recording") null else recordingEnd(session) { last },
            state,sources.takeIf { it.isNotEmpty() }?.joinToString(", ","ECU ") ?: "ECU details in saved signals",
            "${session.optLong("observations")} saved observations",session,listOfNotNull(first,last).any { it.optString("origin") == "simulator" })
    }
    fun event(row: JSONObject) = ObdEvent(row.optString("observed_at"),row.optInt("protocol"),row.optString("request"),row.optString("text"))
    fun eventEcus(events: List<JSONObject>): List<String> = events.flatMap { row ->
        runCatching { ObdPlan.replies(row.optString("text"),row.optInt("protocol"),row.optString("request")).map { it.ecu } }.getOrDefault(emptyList())
    }.filter(String::isNotBlank).distinct()
    fun snapshotSignals(capture: JSONObject, decoder: ObdDecoder): List<JSONObject> = rows(capture.optJSONArray("events")).flatMapIndexed { index,row ->
        val metric = ObdPlan.metrics.firstOrNull { it.request == row.optString("request") } ?: return@flatMapIndexed emptyList()
        if(listOf("ERROR","STOPPED","UNABLE","BUFFER FULL","?").any { it in row.optString("text").uppercase(Locale.US) }) return@flatMapIndexed emptyList()
        val replies = runCatching { ObdPlan.replies(row.optString("text"),row.optInt("protocol"),metric.request) }.getOrDefault(emptyList())
        replies.groupBy { it.ecu }.mapNotNull { (ecu,matching) ->
            if(ecu.isBlank() || matching.size != 1) return@mapNotNull null
            val reading = runCatching { decoder.decode(metric.request,matching.single().payload) }.getOrNull() ?: return@mapNotNull null
            JSONObject().put("seq",index+1).put("request",metric.request).put("ecu",ecu).put("protocol",row.optInt("protocol"))
                .put("observed_at",row.optString("observed_at")).put("decoder_version",decoder.version).put("segment",1).put("reading",reading)
        }
    }
    fun comparisons(record: SavedReading, records: List<SavedReading>) = records.filter {
        it.key != record.key && record.car != "unassigned" && it.car == record.car && it.kind == record.kind &&
            record.time != null && it.time != null && it.time < record.time && it.document != null
    }
}
