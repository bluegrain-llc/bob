package com.bluegrain.garageaid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID

/** Package issues contain reviewed notes/version claims; never raw captures or credentials. */
internal class CarKnowledgeReports(private val directory: File) {
    constructor(context: Context, account: String) : this(File(context.filesDir, "car-knowledge/${CarKnowledgeStore.sha(account.toByteArray())}/reports"))
    fun list(car: ObdVehicle): List<JSONObject> = directory.listFiles().orEmpty()
        .filter { it.name.matches(Regex("[a-f0-9-]{36}\\.json")) }.sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name })
        .map { CarKnowledgeStore.parse(CarKnowledgeStore.readBounded(it, 16 * 1024), 16 * 1024) }
        .filter { it.getString("dataset") == car.dataset && it.getInt("year") == car.year }
    fun page(car: ObdVehicle, afterId: String = ""): JSONObject {
        val drafts = list(car)
        val start = if (afterId.isEmpty()) 0 else drafts.indexOfFirst { it.getString("id") == afterId }.also { require(it >= 0) { "Saved issue cursor was not found" } } + 1
        val rows = JSONArray()
        var index = start
        var bytes = 0
        while (index < drafts.size && rows.length() < 20) {
            val draft = JSONObject(drafts[index].toString()).put("submitted", submitted(drafts[index].getString("id")))
            val size = draft.toString().toByteArray().size
            if (bytes + size > 64 * 1024 && rows.length() > 0) break
            rows.put(draft); bytes += size; index++
        }
        return JSONObject().put("reports", rows).put("next_report_id", if (index < drafts.size) drafts[index - 1].getString("id") else JSONObject.NULL)
    }
    fun draft(car: ObdVehicle, snapshot: CarKnowledgeSnapshot?, summary: String, details: String, origin: String, component: String = "", packageDigest: String? = snapshot?.digest): JSONObject {
        require(summary.isNotBlank() && summary.toByteArray().size <= 512 && details.toByteArray().size <= 8192)
        require(origin in setOf("manual", "ai_assisted"))
        require((summary + details).none { it.isISOControl() && it != '\n' && it != '\t' })
        require(packageDigest == null || CarKnowledgeStore.HASH.matches(packageDigest))
        if (component.isNotEmpty()) {
            require(snapshot != null)
            val rows = snapshot.manifest.getJSONArray("components")
            require((0 until rows.length()).any { rows.getJSONObject(it).getString("sha256") == component })
        }
        val doc = JSONObject().put("schema_version", 1).put("id", UUID.randomUUID().toString()).put("created_at", Instant.now().toString())
            .put("origin", origin).put("dataset", car.dataset).put("year", car.year)
            .put("package_sha256", packageDigest ?: JSONObject.NULL).put("component_sha256", component.ifEmpty { null } ?: JSONObject.NULL)
            .put("summary", summary).put("details", details)
        val bytes = doc.toString().toByteArray()
        require(bytes.size <= 16 * 1024) { "Issue notes are too long after encoding. Shorten them and save again." }
        CarKnowledgeStore.write(file(doc.getString("id"), ".json"), bytes)
        return doc
    }
    fun read(id: String): JSONObject = CarKnowledgeStore.parse(CarKnowledgeStore.readBounded(file(id, ".json"), 16 * 1024), 16 * 1024)
    fun submitted(id: String): Boolean = file(id, ".receipt").isFile
    suspend fun submit(id: String, send: suspend (JSONObject) -> JSONObject): JSONObject {
        val doc = read(id)
        val response = send(JSONObject(doc.toString()))
        require(response.getString("id") == id && response.getString("status") == "received")
        CarKnowledgeStore.write(file(id, ".receipt"), response.toString().toByteArray())
        return response
    }
    private fun file(id: String, suffix: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(directory, "$id$suffix")
    }
}
