package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject

internal object ObdSyncPayload {
    const val MAX_SAMPLE_BYTES = 512 * 1024
    const val SAMPLE_BATCH_BYTES = 1024 * 1024

    fun rows(source: Sequence<JSONObject>): JSONArray {
        val rows = JSONArray()
        var bytes = 2
        for (row in source) {
            val size = row.toString().toByteArray(Charsets.UTF_8).size
            require(size <= MAX_SAMPLE_BYTES) { "Saved OBD sample exceeds the supported transfer limit" }
            if (rows.length() > 0 && bytes + size + 1 > SAMPLE_BATCH_BYTES) break
            rows.put(row); bytes += size + 1
            if (rows.length() == 50) break
        }
        return rows
    }

    fun nextBefore(page: JSONObject, before: Long?): Long? {
        val rows = page.getJSONArray("samples")
        val next = if (page.has("next_before_seq")) {
            if (page.isNull("next_before_seq")) null else page.getLong("next_before_seq")
        } else if (rows.length() == 600) rows.getJSONObject(0).getLong("seq") else null
        if (next != null) require(next > 0 && (before == null || next < before)) { "Invalid OBD history cursor" }
        return next
    }
}

/** Persist the next cursor only after its samples and checks have been retained. */
internal suspend fun syncObdHistory(
    initialBefore: Long?, completed: Boolean,
    load: suspend (Long?) -> JSONObject,
    known: (Long) -> Boolean,
    retain: (JSONObject) -> Unit,
    checkpoint: (Long?) -> Unit,
    canLoad: () -> Boolean = { true },
): Boolean {
    var before = initialBefore
    while (true) {
        if (!canLoad()) return false
        val page = load(before)
        val rows = page.getJSONArray("samples")
        val overlaps = (0 until rows.length()).any { known(rows.getJSONObject(it).getLong("seq")) }
        val next = ObdSyncPayload.nextBefore(page,before)
        retain(page)
        if (next == null || completed && overlaps) { checkpoint(null); return true }
        checkpoint(next)
        before = next
    }
}
