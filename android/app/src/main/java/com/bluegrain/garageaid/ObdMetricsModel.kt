package com.bluegrain.garageaid

import org.json.JSONObject
import java.time.Instant
import java.util.Locale

internal enum class ObdMetricPage(val label: String, val requests: List<String>) {
    WARMUP("Warm-up", listOf("0105", "010F", "010C", "011F")),
    FUEL("Fuel & air", listOf("0106", "0107", "0108", "0109", "0110", "010B", "0104", "0111")),
    ELECTRICAL("Electrical", listOf("0142", "010C"))
}
internal data class ObdMetricLayout(
    val id: String,
    val name: String,
    val requests: List<String>,
    val graphs: Set<String> = emptySet(),
)

internal enum class ObdMetricEditor { CREATE, LAYOUT, RECORDING }
internal data class ObdMetricTrace(val request: String, val ecu: String) {
    val key get() = "$request:$ecu"
    val name get() = ObdPlan.metrics.first { it.request == request }.name
    val source get() = ecu.takeIf(String::isNotBlank)?.let { "ECU $it" }
}
internal data class ObdMetricValue(val row: JSONObject?, val value: Double?, val label: String)

internal class ObdMetricView(view: JSONObject, layouts: List<ObdMetricLayout>) {
    private val group = view.optString("signal_group").removePrefix("${UiCatalog.METRICS} · ")
    private val page = ObdMetricPage.entries.firstOrNull {
        it.label == group || (it == ObdMetricPage.FUEL && group == "Fuel / air")
    }
    val layout = layouts.firstOrNull { it.name == group }
    val title = layout?.name ?: page?.label ?: UiCatalog.METRICS
    val format = view.optString("format")
    val before = ObdTelemetryActions.before(view)
    val selected = view.optLong("selected_seq")
    private val requests = view.optJSONArray("requests")?.let { requests ->
        ObdMetricsModel.selection((0 until requests.length()).map { requests.getString(it) })
    }.orEmpty()

    fun requests(rows: List<JSONObject>): List<String> = requests.ifEmpty {
        ObdMetricsModel.selection(rows.map { it.optString("request") })
            .ifEmpty { layout?.requests ?: page?.requests.orEmpty() }
    }
}

/** Projection only: never acquires data, interpolates a value, or combines ECU responders. */
internal object ObdMetricsModel {
    private val ids = ObdPlan.metrics.map { it.request }.toSet()
    fun selection(values: List<String>) = values.filter { it in ids }.distinct()
    fun move(values: List<String>, request: String, position: Int): List<String> {
        if (request !in values) return values
        return values.toMutableList().apply { remove(request); add(position.coerceIn(0, size), request) }
    }
    fun time(row: JSONObject): Long? = runCatching { Instant.parse(row.getString("observed_at")).toEpochMilli() }.getOrNull()
    fun number(row: JSONObject): Double? = row.optJSONObject("reading")?.let {
        if (it.isNull("value")) null else it.optDouble("value").takeIf(Double::isFinite)
    }
    fun unit(request: String) = when (request) {
        "010C" -> "rpm"; "010D" -> "km/h"; "0105", "010F", "0146" -> "°C"
        "010B", "0133", "0123" -> "kPa"; "0110" -> "g/s"; "010E" -> "°"
        "0142" -> "V"; "011F" -> "s"; "0130" -> "count"; "0121" -> "km"; else -> "%"
    }
    fun unit(request: String, row: JSONObject?): String =
        if (row?.optString("definition_trial_case_id")?.isNotBlank() == true)
            row.optJSONObject("reading")?.optString("unit")?.takeIf(String::isNotBlank) ?: unit(request)
        else unit(request)
    fun formatted(request: String, value: Double): String = String.format(Locale.US, when (request) {
        "010C", "010D", "0105", "010F", "0146", "010B", "0133", "011F", "0130", "0121" -> "%,.0f"
        "0110" -> "%.2f"; else -> "%.1f"
    }, value)

    /** Support belongs to the last retained connection segment, never another visit or ECU. */
    fun support(evidence: List<JSONObject>): Map<String, Map<String, Boolean?>> {
        val valid = evidence.filter { it.optString("status") == "support_evidence" }.sortedBy { it.optLong("seq") }
        val last = valid.lastOrNull() ?: return emptyMap()
        val protocol = last.optInt("protocol")
        val segment = last.opt("segment")
        val current = valid.filter { it.optInt("protocol") == protocol && it.opt("segment") == segment }
        val initial = current.lastOrNull { it.optString("request") == "0100" } ?: return emptyMap()
        val ecus = ObdPlan.replies(initial.optString("raw_reply"), protocol, "0100").map { ObdEcu(protocol, it.ecu) }
            .distinct().filter { ObdPlan.bitmap(initial.optString("raw_reply"), it, 0) != null }
        return ObdPlan.metrics.associate { metric -> metric.request to ecus.associate { ecu ->
            val bitmaps = mutableMapOf<Int, Long>()
            for (base in listOf(0, 32, 64)) {
                val request = "01%02X".format(base)
                current.lastOrNull { it.optString("request") == request && it.optLong("seq") >= initial.optLong("seq") }
                    ?.let { ObdPlan.bitmap(it.optString("raw_reply"), ecu, base) }?.let { bitmaps[base] = it }
            }
            ecu.address to ObdPlan.advertised(bitmaps, metric.request.drop(2).toInt(16))
        } }
    }
    fun availability(request: String, support: Map<String, Map<String, Boolean?>>, rows: List<JSONObject>): String {
        val states = support[request]?.values.orEmpty()
        return when {
            states.any { it == true } -> "Available"
            states.isNotEmpty() && states.all { it == false } -> "Not supported"
            rows.any { it.optString("request") == request && it.has("reading") } -> "Reply retained"
            else -> "Support unknown"
        }
    }
    fun traces(requests: List<String>, rows: List<JSONObject>, support: Map<String, Map<String, Boolean?>>): List<ObdMetricTrace> =
        requests.flatMap { request ->
            val responders = (support[request].orEmpty().filterValues { it == true }.keys + rows.filter {
                it.optString("request") == request && !it.isNull("ecu") && it.optString("ecu").isNotEmpty()
            }.map { it.getString("ecu") }).distinct().sorted()
            (responders.ifEmpty { listOf("") }).map { ObdMetricTrace(request, it) }
        }
    fun previewTraces(requests: List<String>, rows: List<JSONObject>, support: Map<String, Map<String, Boolean?>>,
        cursor: JSONObject?): List<ObdMetricTrace> {
        val cutoff = cursor?.getLong("seq") ?: Long.MAX_VALUE
        return traces(requests, rows, support).filter { trace ->
            val responders = support[trace.request].orEmpty()
            val advertised = responders[trace.ecu]
            when {
                advertised != null -> advertised
                trace.ecu.isBlank() && responders.isNotEmpty() && responders.values.all { it == false } -> false
                // The reader records this when no ECU was eligible for the request.
                else -> observations(rows, trace).lastOrNull { it.getLong("seq") <= cutoff }
                    ?.optString("status") != "unsupported_or_unknown"
            }
        }
    }
    fun observations(rows: List<JSONObject>, trace: ObdMetricTrace) = rows.filter {
        it.optString("request") == trace.request && (it.isNull("ecu") || it.optString("ecu") == trace.ecu)
    }
    fun current(trace: ObdMetricTrace, rows: List<JSONObject>, cursor: JSONObject?, held: Boolean,
        support: Map<String, Map<String, Boolean?>>): ObdMetricValue {
        val cutoff = cursor?.optLong("seq") ?: Long.MAX_VALUE
        val at = cursor?.let(::time) ?: Long.MAX_VALUE
        val before = rows.filter { it.optLong("seq") <= cutoff && (time(it) ?: Long.MAX_VALUE) <= at }
        val row = observations(before, trace).lastOrNull()
        if (held) return ObdMetricValue(row, null, "Held for decoder review")
        if (row == null) return ObdMetricValue(null, null,
            if (availability(trace.request, support, before) == "Not supported") "Not supported" else "")
        if (before.any { it.optString("status") == "connection_gap" && it.optLong("seq") > row.optLong("seq") })
            return ObdMetricValue(row, null, "No sample after connection loss")
        val value = number(row)
        return ObdMetricValue(row, value, when {
            value != null -> "Captured reply"
            row.optString("status") == "unsupported_or_unknown" -> if (availability(trace.request, support, before) == "Not supported") "Not supported" else "Support unknown"
            row.optJSONObject("reading")?.optString("status") == "source_null" -> "Source returned no value"
            else -> "No valid reply"
        })
    }
    fun connected(a: JSONObject, b: JSONObject, all: List<JSONObject>): Boolean =
        a.optString("ecu") == b.optString("ecu") && runCatching { ObdPresentation.connected(a, b) }.getOrDefault(false) &&
            a.optString("definition_sha256", a.optString("decoder_version")) == b.optString("definition_sha256", b.optString("decoder_version")) &&
            all.none { row -> row.optLong("seq") > a.optLong("seq") && row.optLong("seq") < b.optLong("seq") &&
                (row.optString("status") == "connection_gap" || row.optString("request") == b.optString("request") &&
                    (row.isNull("ecu") || row.optString("ecu") == b.optString("ecu")) && number(row) == null) }
}
