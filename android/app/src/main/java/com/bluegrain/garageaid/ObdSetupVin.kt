package com.bluegrain.garageaid

/** Accept a complete Service 09 VIN only. Keep responses from different headers separate. */
internal fun obdSetupVin(text: String, protocol: Int): String? {
    if (protocol !in 1..9) return null
    val can = protocol >= 6
    val width = when (protocol) { 6, 8 -> 3; 7, 9 -> 8; else -> 6 }
    val frames = mutableMapOf<String, MutableList<List<Int>>>()
    for (raw in text.lineSequence()) {
        val line = raw.trim().uppercase()
        if (line in listOf("", "0902", "NO DATA", "BUS INIT: OK") || line.startsWith("SEARCHING")) continue
        val compact = line.filterNot(Char::isWhitespace)
        if (compact.length <= width || (compact.length - width) % 2 != 0 ||
            compact.any { it !in "0123456789ABCDEF" }) return null
        val header = compact.take(width)
        if (can && header.toLong(16) > if (width == 3) 0x7FF else 0x1FFFFFFF) return null
        val bytes = compact.drop(width).chunked(2).map { it.toInt(16) }
        val source = if (protocol in 4..5) (header.toInt(16) and 0xC0FFFF).toString(16) else header
        frames.getOrPut(source) { mutableListOf() } += bytes
    }
    val candidates = mutableSetOf<String>()
    for (rows in frames.values) {
        // A negative response or flow-control frame cannot supply VIN data.
        val data = if (can) rows.filterNot { (it.size >= 2 && it[0] in 1..7 && it[1] == 0x7F) || it[0] ushr 4 == 3 }
            else rows.filterNot { it[0] == 0x7F }
        if (data.isEmpty()) continue
        val payload = if (can) canVinPayload(data) else legacyVinPayload(data)
        if (payload == null) return null
        val vin = payload.map(Int::toChar).joinToString("")
        if (!VinText.valid(vin)) return null
        candidates += vin
    }
    return candidates.singleOrNull()
}

private fun canVinPayload(frames: List<List<Int>>): List<Int>? {
    if (frames.size != 3) return null
    val (first, second, third) = frames
    if (first.size != 8 || first.take(5) != listOf(0x10, 20, 0x49, 0x02, 0x01) ||
        second.size != 8 || second[0] != 0x21 || third.size != 8 || third[0] != 0x22) return null
    return first.drop(5) + second.drop(1) + third.drop(1)
}

private fun legacyVinPayload(frames: List<List<Int>>): List<Int>? {
    if (frames.size != 5 || frames.any { it.size != 8 || it.take(2) != listOf(0x49, 0x02) }) return null
    val numbered = frames.sortedBy { it[2] }
    if (numbered.map { it[2] } != (1..5).toList()) return null
    val data = numbered.flatMap { it.subList(3, 7) }
    return data.drop(3).takeIf { data.take(3).all { byte -> byte == 0 } }
}
