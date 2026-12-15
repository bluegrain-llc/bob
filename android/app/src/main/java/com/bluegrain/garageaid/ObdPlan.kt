package com.bluegrain.garageaid

internal data class ObdEcu(val protocol: Int, val address: String)
internal data class ObdMetric(val request: String, val name: String, val width: Int)
internal data class ObdResult(val request: String, val status: String, val eventIndex: Int? = null)
internal data class ObdDiscovery(val protocol: Int, val ecus: List<ObdEcu>)

internal data class ObdSetupDiscovery(
    val support: Map<ObdEcu, Map<Int, Long>>, val vin: String?, val incomplete: Boolean = false,
) {
    val incompleteSupport get() = incomplete || support.values.any { pages ->
        pages.any { (base, bits) -> base < 224 && bits and 1L != 0L && base + 32 !in pages }
    }
    fun readings(ecu: ObdEcu): List<ObdMetric> = ObdPlan.metrics.filter { metric ->
        ObdPlan.advertised(support.getValue(ecu), metric.request.drop(2).toInt(16)) == true
    }
}

/** Only the reviewed standard core reads. Addresses are complete reported headers, not verified fitment. */
internal object ObdPlan {
    val extendedSupportBases = 32..224 step 32
    val supportRequests = setOf("0100") + extendedSupportBases.map { "01%02X".format(it) }

    val metrics = listOf(
        ObdMetric("010C", "Engine speed", 2), ObdMetric("010D", "Vehicle speed", 1),
        ObdMetric("0105", "Coolant temperature", 1), ObdMetric("010F", "Intake air temperature", 1),
        ObdMetric("0146", "Ambient air temperature", 1), ObdMetric("0104", "Calculated load", 1),
        ObdMetric("0143", "Absolute load", 2), ObdMetric("0111", "Throttle position", 1),
        ObdMetric("0145", "Relative throttle position", 1), ObdMetric("0149", "Accelerator pedal position D", 1),
        ObdMetric("010B", "Intake manifold absolute pressure", 1), ObdMetric("0110", "Mass airflow", 2),
        ObdMetric("0133", "Barometric pressure", 1), ObdMetric("0106", "Short-term fuel trim bank 1", 1),
        ObdMetric("0107", "Long-term fuel trim bank 1", 1), ObdMetric("0108", "Short-term fuel trim bank 2", 1),
        ObdMetric("0109", "Long-term fuel trim bank 2", 1), ObdMetric("010E", "Ignition advance", 1),
        ObdMetric("0123", "Fuel rail gauge pressure", 2), ObdMetric("0142", "Control module voltage", 2),
        ObdMetric("012F", "Fuel level", 1), ObdMetric("011F", "Engine run time", 2),
        ObdMetric("0130", "Warm-ups since clearing", 1), ObdMetric("0121", "Distance with MIL on", 2)
    )
    data class Reply(val ecu: String, val payload: List<Int>)

    // Core quantities and support replies fit in a single CAN frame. Other frames are
    // retained raw and never used to establish support. Legacy checksums stay unchecked.
    fun replies(text: String, protocol: Int, request: String): List<Reply> = buildList {
        text.uppercase().split('\r', '\n').forEach { raw ->
            val compact = raw.filterNot(Char::isWhitespace)
            if (compact.isEmpty() || compact == request || raw.trim() in listOf("NO DATA", "OK", "BUS INIT: OK") || raw.trim().startsWith("SEARCHING")) return@forEach
            val width = if (protocol >= 6) { if (protocol == 6 || protocol == 8) 3 else 8 } else 6
            if (compact.length < width || !compact.take(width).all { it in "0123456789ABCDEF" }) {
                add(Reply("", emptyList())); return@forEach
            }
            val ecu = compact.take(width)
            if (compact.length == width || !compact.all { it in "0123456789ABCDEF" } || (compact.length - width) % 2 != 0) { add(Reply(ecu, emptyList())); return@forEach }
            if (protocol >= 6 && ecu.toLong(16) > if (width == 3) 0x7FF else 0x1FFFFFFF) {
                add(Reply("", emptyList())); return@forEach
            }
            val data = compact.drop(width).chunked(2).map { it.toInt(16) }
            val payload = if (protocol >= 6) {
                if (data.size !in 2..8 || data[0] !in 1..7 || data.size < data[0] + 1) {
                    add(Reply(ecu, emptyList())); return@forEach
                }
                data.drop(1).take(data[0])
            } else {
                if (data.size < 2) { add(Reply(ecu, emptyList())); return@forEach }
                data.dropLast(1)
            }
            add(Reply(ecu, payload))
        }
    }
    // ISO 14230-4 includes payload length in the low six format-byte bits
    // (ELM327 datasheet, p.38). Keep the observed header in retained evidence.
    fun matchesEcu(protocol: Int, observed: String, selected: String): Boolean {
        if (protocol !in 4..5) return observed == selected
        if (observed.length != 6 || selected.length != 6) return false
        val a = observed.toIntOrNull(16) ?: return false
        val b = selected.toIntOrNull(16) ?: return false
        return (a and 0xC0FFFF) == (b and 0xC0FFFF)
    }
    fun bitmap(text: String, ecu: ObdEcu, base: Int): Long? {
        if (listOf("ERROR", "BUFFER FULL", "STOPPED", "UNABLE", "?").any { it in text.uppercase() }) return null
        val parsed = replies(text, ecu.protocol, "01%02X".format(base))
        if (parsed.any { it.ecu.isEmpty() }) return null
        val rows = parsed.filter { matchesEcu(ecu.protocol, it.ecu, ecu.address) }
        if (rows.size != 1) return null
        val payload = rows.single().payload
        if (payload.size != 6 || payload.take(2) != listOf(0x41, base)) return null
        return payload.drop(2).fold(0L) { n, byte -> (n shl 8) or byte.toLong() }
    }
    fun advertised(bitmaps: Map<Int, Long>, pid: Int): Boolean? {
        var base = 0
        while (true) {
            val bits = bitmaps[base] ?: return null
            if (pid <= base + 32) return bits and (1L shl (32 - (pid - base))) != 0L
            if (bits and 1L == 0L) return false
            base += 32
        }
    }
    fun status(text: String, ecu: ObdEcu, metric: ObdMetric): String {
        val parsed = replies(text, ecu.protocol, metric.request)
        if (parsed.any { it.ecu.isEmpty() }) return "malformed_selected_reply"
        val rows = parsed.filter { matchesEcu(ecu.protocol, it.ecu, ecu.address) }
        if (rows.size != 1) return if (rows.isEmpty()) {
            if (text.trim().equals("NO DATA", true)) "no_data" else "missing_or_malformed_selected_reply"
        } else "ambiguous_selected_reply"
        val payload = rows.single().payload
        if (payload.size == 3 && payload.take(2) == listOf(0x7F, 1))
            return if (payload[2] == 0x78) "response_pending" else "negative_response"
        return if (payload.take(2) == listOf(0x41, metric.request.drop(2).toInt(16)) && payload.size == metric.width + 2)
            "reply_retained_unverified" else "malformed_selected_reply"
    }
}
