package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject

/** Read-only projections of retained evidence. Raw adapter replies stay in their explicit capture path. */
internal object ObdAiEvidence {
    fun sample(row: JSONObject): JSONObject = JSONObject(row.toString()).apply {
        remove("raw_reply")
        optJSONObject("adapter_evidence")?.let { evidence ->
            evidence.remove("wire_reply_base64"); evidence.remove("wire_command_base64")
        }
    }

    fun syncedView(view: JSONObject): JSONObject = JSONObject(view.toString()).apply {
        val analysis = optJSONObject("capture_selection")?.optJSONObject("analysis") ?: return@apply
        val results = analysis.optJSONArray("results") ?: return@apply
        while (toString().toByteArray().size > 8_192 && results.length() > 0) {
            results.remove(results.length() - 1)
            analysis.put("truncated",true)
        }
    }

    fun window(rows: List<JSONObject>, checks: JSONArray, limit: Int = 40): JSONObject {
        require(limit in 1..100)
        val retained = rows.takeLast(limit).map(::sample).toMutableList()
        // Keep ordinary conversation context bounded even for imported evidence.
        while (retained.isNotEmpty() && JSONArray(retained).toString().toByteArray().size > 24_000) retained.removeAt(0)
        val first = retained.firstOrNull()?.getLong("seq")
        val last = retained.lastOrNull()?.getLong("seq")
        val allChecks = (0 until checks.length()).map { checks.getJSONObject(it) }
        return JSONObject()
            .put("samples", JSONArray(retained))
            .put("checks", JSONArray(allChecks.filter { first != null && last != null && it.getLong("seq") in first..last }))
            .put("page_sample_count", rows.size)
            .put("truncated", retained.size < rows.size)
            .put("window_first_seq", rows.firstOrNull()?.getLong("seq") ?: JSONObject.NULL)
            .put("window_last_seq", rows.lastOrNull()?.getLong("seq") ?: JSONObject.NULL)
            .put("window_has_decoder_mismatch", allChecks.any { it.optString("status") == "decoder_mismatch" })
            .put("verification_counts", JSONObject(allChecks.groupingBy { it.optString("status") }.eachCount()))
    }

    fun comparison(before: List<JSONObject>, after: List<JSONObject>, blocked: Boolean): JSONObject {
        val pairs = if (blocked) emptyList() else ObdEvidenceComparison.pairs(before, after)
        val retained = JSONArray(pairs.take(12).map { (a, b) -> JSONObject().put("before", sample(a)).put("after", sample(b)) })
        val comparison = JSONObject().put("status", if (blocked) "held_for_decoder_review" else if (pairs.isEmpty()) "no_compatible_measurements" else "comparable_definitions_only")
            .put("operating_conditions_matched", false).put("repair_improvement_established", false)
            .put("pair_count", pairs.size).put("truncated", pairs.size > 12)
            .put("pairs", retained)
        while (comparison.toString().toByteArray().size > 24_000 && retained.length() > 0) {
            retained.remove(retained.length() - 1)
            comparison.put("truncated",true)
        }
        return comparison
    }

    /** The facts rendered by the fault/readiness panel, with source and completeness gates. */
    fun captureAnalysis(analysis: JSONObject): JSONObject {
        val summary = JSONObject()
        for (key in listOf("request", "observed_at", "status", "next_message_offset")) {
            if (analysis.has(key)) summary.put(key, analysis.get(key))
        }
        val input = analysis.optJSONArray("results") ?: JSONArray()
        val rows = JSONArray()
        for (i in 0 until input.length()) {
            val row = input.getJSONObject(i)
            val projected = JSONObject()
            for (key in listOf("status", "interpretation", "selected_value", "source_integrity_verified", "same_address_stream_complete", "support", "frame_storage_status", "source_review_required", "source_issue_ids")) {
                if (row.has(key)) projected.put(key, row.get(key))
            }
            projected.put("ecu", row.optJSONObject("reply")?.opt("ecu") ?: JSONObject.NULL)
            if (rows.toString().toByteArray().size + projected.toString().toByteArray().size > 8_000) break
            rows.put(projected)
        }
        return summary.put("results", rows).put("result_count", input.length()).put("truncated", rows.length() < input.length())
    }
}
