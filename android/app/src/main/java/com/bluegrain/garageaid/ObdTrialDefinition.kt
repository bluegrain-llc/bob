package com.bluegrain.garageaid

import com.bluegrain.obdscript.Json
import org.json.JSONObject

internal class ObdTrialDefinition(document: Map<String, Any?>, val digest: String, val ecu: ObdEcu) {
    private val request = Json.string(document["request"])
    val metric = ObdPlan.metrics.single { it.request == request }.copy(width = Json.integer(document["width"]).toInt())
    private val multiplier = (document["multiplier"] as Number).toDouble()
    private val divisor = (document["divisor"] as Number).toDouble()
    private val offset = (document["offset"] as Number).toDouble()
    private val unit = Json.string(document["unit"])
    private val source = Json.string(document["source_sha256"])

    fun applies(request: String, observed: ObdEcu) = request == metric.request && observed.protocol == ecu.protocol &&
        ObdPlan.matchesEcu(ecu.protocol, observed.address, ecu.address)

    fun decode(payload: List<Int>): JSONObject {
        require(payload.size == metric.width + 2 && payload.take(2) == listOf(0x41, request.drop(2).toInt(16)))
        val raw = payload.drop(2).fold(0L) { value, byte -> require(byte in 0..255); value * 256 + byte }
        val value = raw * multiplier / divisor + offset
        require(value.isFinite())
        return JSONObject().put("value", value).put("unit", unit).put("status", "decoded").put("raw", raw)
            .put("decoder_version", digest).put("definition_sha256", digest).put("source_sha256", source)
    }
}
