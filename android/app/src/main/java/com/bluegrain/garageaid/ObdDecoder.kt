package com.bluegrain.garageaid

import android.content.Context
import org.json.JSONObject
import java.security.MessageDigest

/** Pinned source arithmetic, never a health range or a vehicle applicability claim. */
internal class ObdDecoder @JvmOverloads constructor(private val review: JSONObject, private val source: JSONObject,
    val version: String = "6dbd6b31bbf85e47c9e2e86d41f67525e0a990cbbb79c0a07847e3ce38358a19") {
    fun decode(request: String, payload: List<Int>): JSONObject {
        val metrics = review.getJSONArray("metrics")
        val row = (0 until metrics.length()).map { metrics.getJSONObject(it) }.single { it.getString("id") == request }
        val width = row.getInt("byte_width")
        require(payload.size == width + 2 && payload.take(2) == listOf(0x41, request.drop(2).toInt(16)))
        val pointer = row.getString("pointer").split('/')
        val fmt = source.getJSONArray("commands").getJSONObject(pointer[2].toInt()).getJSONArray("signals").getJSONObject(pointer[4].toInt()).getJSONObject("fmt")
        val raw = payload.drop(2).fold(0) { n, b -> require(b in 0..255); n * 256 + b }
        val value = raw * fmt.optDouble("mul", 1.0) / fmt.optDouble("div", 1.0) + fmt.optDouble("add", 0.0)
        val nullValue = fmt.has("nullmin") && value <= fmt.getDouble("nullmin") || fmt.has("nullmax") && value >= fmt.getDouble("nullmax")
        val outside = fmt.has("min") && value < fmt.getDouble("min") || fmt.has("max") && value > fmt.getDouble("max")
        return JSONObject().put("value", if (nullValue) JSONObject.NULL else value).put("unit", row.getString("expected_source_unit"))
            .put("status", if (nullValue) "source_null" else if (outside) "outside_source_encoding_range" else "decoded")
            .put("source_review_required", row.getJSONArray("source_issue_ids").length() > 0).put("source_issue_ids", row.getJSONArray("source_issue_ids"))
            .put("decoder_version", version).put("raw", raw)
    }
    companion object {
        fun fromKnowledge(snapshot: CarKnowledgeSnapshot): ObdDecoder {
            val core = snapshot.core()
            val reviewText = core.getString("review_json")
            val sourceText = core.getString("source_json")
            val review = CarKnowledgeStore.parse(reviewText.toByteArray(), CarKnowledgeStore.OBJECT_LIMIT)
            val source = CarKnowledgeStore.parse(sourceText.toByteArray(), CarKnowledgeStore.OBJECT_LIMIT)
            val hashes = review.getJSONObject("sources").getJSONObject("obdb").getJSONObject("hashes")
            require(CarKnowledgeStore.sha(sourceText.toByteArray()) == hashes.getString("default.json"))
            require(CarKnowledgeStore.sha(core.getString("license").toByteArray()) == hashes.getString("LICENSE"))
            val rows = review.getJSONArray("metrics")
            require(rows.length() == ObdPlan.metrics.size)
            val ids = mutableSetOf<String>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i); val id = row.getString("id")
                require(ids.add(id))
                val metric = ObdPlan.metrics.single { it.request == id }
                require(row.getInt("byte_width") == metric.width)
                val pointer = row.getString("pointer").split('/')
                require(pointer.size == 5 && pointer[1] == "commands" && pointer[3] == "signals")
                val command = source.getJSONArray("commands").getJSONObject(pointer[2].toInt())
                require(command.getJSONObject("cmd").getString("01") == id.drop(2))
                val signal = command.getJSONArray("signals").getJSONObject(pointer[4].toInt())
                require(signal.getString("id") == row.getString("signal_id"))
                val fmt = signal.getJSONObject("fmt")
                require(fmt.keys().asSequence().all { it in setOf("len", "bix", "mul", "div", "add", "min", "max", "nullmin", "nullmax", "unit") })
                require(fmt.getInt("len") == metric.width * 8 && fmt.optInt("bix", 0) == 0 && fmt.getString("unit") == row.getString("expected_source_unit"))
                for (field in listOf("mul", "div", "add", "min", "max", "nullmin", "nullmax")) if (fmt.has(field)) require(fmt.getDouble(field).isFinite())
                require(fmt.optDouble("div", 1.0) != 0.0)
                // Supported unsigned scalars use affine arithmetic. Its two
                // raw endpoints bound every value the reader can supply.
                val maxRaw = ((1L shl (metric.width * 8)) - 1).toDouble()
                require(listOf(0.0, maxRaw).all { raw ->
                    (raw * fmt.optDouble("mul", 1.0) / fmt.optDouble("div", 1.0) + fmt.optDouble("add", 0.0)).isFinite()
                }) { "Car knowledge arithmetic exceeds the supported numeric range" }
                row.getJSONArray("source_issue_ids")
            }
            return ObdDecoder(review, source, CarKnowledgeStore.sha(reviewText.toByteArray()))
        }
        fun load(context: Context): ObdDecoder {
            val reviewBytes = context.assets.open("obd/review.json").use { it.readBytes() }
            fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            check(sha(reviewBytes) == "6dbd6b31bbf85e47c9e2e86d41f67525e0a990cbbb79c0a07847e3ce38358a19")
            val review = JSONObject(reviewBytes.toString(Charsets.UTF_8))
            val bytes = context.assets.open("obd/default.json").use { it.readBytes() }
            check(sha(bytes) == review.getJSONObject("sources").getJSONObject("obdb").getJSONObject("hashes").getString("default.json"))
            return ObdDecoder(review, JSONObject(bytes.toString(Charsets.UTF_8)))
        }
    }
}
