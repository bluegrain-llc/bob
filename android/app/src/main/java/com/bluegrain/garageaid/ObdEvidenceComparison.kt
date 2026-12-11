package com.bluegrain.garageaid

import org.json.JSONObject

internal object ObdEvidenceComparison {
    fun pairs(before: List<JSONObject>, after: List<JSONObject>): List<Pair<JSONObject, JSONObject>> {
        fun key(row: JSONObject): String? {
            val reading = row.optJSONObject("reading") ?: return null
            if (reading.optString("status") != "decoded" || reading.isNull("value") || !row.has("decoder_version") || row.optString("ecu").isBlank() || !row.has("protocol")) return null
            return listOf("request", "ecu", "protocol", "decoder_version").joinToString(":") { row.optString(it) } + ":" + reading.optString("unit")
        }
        val previous = before.mapNotNull { row -> key(row)?.let { it to row } }.toMap()
        return after.mapNotNull { row -> key(row)?.let { it to row } }.toMap().mapNotNull { (key, row) -> previous[key]?.let { it to row } }
    }
}
