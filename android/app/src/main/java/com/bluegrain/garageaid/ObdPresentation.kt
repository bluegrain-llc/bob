package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant

internal object ObdPresentation {
    fun hasMismatch(checks: JSONArray): Boolean = (0 until checks.length()).any {
        checks.getJSONObject(it).optString("status") == "decoder_mismatch"
    }

    fun selectedValue(sample: JSONObject, windowHeld: Boolean, checks: JSONArray): String =
        if (windowHeld || hasMismatch(checks)) "Held for review"
        else sample.optJSONObject("reading")?.opt("value")?.toString() ?: "Unavailable"

    fun connected(previous: JSONObject, next: JSONObject): Boolean {
        // Imported samples may omit segment identity. Unknown segments never establish continuity.
        fun segment(sample: JSONObject): Long? = when (val value = sample.opt("segment")) {
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }
        val segment = segment(previous) ?: return false
        if (segment != segment(next)) return false
        return Duration.between(Instant.parse(previous.getString("observed_at")), Instant.parse(next.getString("observed_at"))).seconds in 0..9
    }
}
