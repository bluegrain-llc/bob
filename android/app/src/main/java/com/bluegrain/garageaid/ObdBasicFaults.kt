package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject

/** Standard emissions faults only. A fragment is never a complete vehicle fault inventory. */
internal object ObdBasicFaults {
    val requests = listOf("03", "07", "0A")
    fun decode(event: ObdEvent, ecu: ObdEcu): JSONObject {
        require(event.request in requests && event.protocol == ecu.protocol)
        val out = JSONObject().put("codes", JSONObject.NULL).put("complete_vehicle_inventory", false)
            .put("complete_reply", false).put("legacy_checksum_verified", false)
            .put("kind", when (event.request) { "03" -> "stored"; "07" -> "pending"; else -> "permanent" })
        fun status(value: String) = out.put("status", value)
        if (event.text.trim().equals("NO DATA", true)) return status("no_data")
        if (listOf("ERROR", "STOPPED", "UNABLE", "BUFFER FULL", "?").any { it in event.text.uppercase() }) return status("adapter_error")
        val replies = ObdPlan.replies(event.text, event.protocol, event.request)
        if (replies.any { it.ecu.isEmpty() }) return status("malformed_reply")
        val matching = replies.filter { ObdPlan.matchesEcu(ecu.protocol, it.ecu, ecu.address) }
        if (matching.size != 1) return status("missing_or_ambiguous_reply")
        val payload = matching.single().payload
        val service = event.request.toInt(16)
        if (payload.size == 3 && payload.take(2) == listOf(0x7F, service))
            return status(if (payload[2] == 0x78) "response_pending" else "negative_response")
        if (payload.firstOrNull() != service + 0x40) return status("malformed_or_multiframe_reply")
        if (event.protocol < 6 && service == 10) return status("layout_not_reviewed")
        val body = if (event.protocol >= 6) {
            if (payload.size < 2 || payload.size != 2 + payload[1] * 2) return status("count_length_mismatch")
            payload.drop(2)
        } else {
            if (payload.size != 7) return status("incomplete_legacy_fragment")
            payload.drop(1)
        }
        val codes = mutableListOf<String>()
        for ((a, b) in body.chunked(2)) {
            val raw = a * 256 + b
            if (raw == 0) {
                if (event.protocol >= 6) return status("count_includes_empty_code")
            } else codes += "${"PCBU"[raw shr 14]}%04X".format(raw and 0x3FFF)
        }
        return status("decoded").put("codes", JSONArray(codes)).put("complete_reply", event.protocol >= 6)
    }
}
