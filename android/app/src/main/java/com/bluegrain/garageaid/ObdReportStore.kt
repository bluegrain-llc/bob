package com.bluegrain.garageaid

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

internal fun obdProvenance() = JSONObject().put("app_version", BuildConfig.VERSION_NAME)
    .put("reader_sha256", BuildConfig.OBD_READER_SHA256).put("source_review_sha256", BuildConfig.OBD_SOURCE_REVIEW_SHA256)

internal data class ObdReportPreview(val reportId: String, val text: String) {
    fun forReport(id: String): String? = text.takeIf { reportId == id }
}

internal data class ObdPendingObservation(val request: JSONObject?, val unreadable: Boolean)

/** Immutable local drafts/outcomes are saved before any network request; account scopes never mix. */
internal class ObdReportStore(private val directory: File) {
    constructor(context: Context, account: String) : this(File(context.filesDir, "obd/${sha(account.toByteArray())}/reports"))
    fun reports(page: Int = 0): List<JSONObject> = directory.listFiles { f -> f.name.matches(Regex("[a-f0-9-]{36}\\.json")) }
        .orEmpty().sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name }).drop(page.also { require(it in 0..100000) } * 20).take(20).map { read(it) }
    fun create(capture: JSONObject?, claims: JSONObject, version: JSONObject = obdProvenance(),
        investigation: JSONObject? = null, id: String = UUID.randomUUID().toString()): JSONObject {
        require(capture != null || investigation != null)
        val doc = JSONObject().put("schema_version", 1).put("id", id)
            .put("created_at", Instant.now().toString()).put("claims", JSONObject(claims.toString()))
            .put("capture", capture?.let { JSONObject(it.toString()) } ?: JSONObject.NULL)
            .put("reporter_version", version).put("investigation", investigation)
        save(doc.getString("id") + ".json", doc, immutable = true)
        return doc
    }
    suspend fun submit(report: JSONObject, send: suspend (JSONObject) -> JSONObject): JSONObject {
        val id = report.getString("id")
        save("$id.json", report, immutable = true)
        val result = send(JSONObject(report.toString()))
        saveReceipt(id, result)
        return result
    }
    suspend fun submitOutcome(id: String, result: String, note: String, send: suspend (JSONObject) -> JSONObject): JSONObject {
        val outcome = pendingOutcome(id) ?: outcome(id, result, note)
        val response = send(JSONObject(outcome.toString()))
        check(response.getString("status") == "user_outcome_recorded_unverified" && response.getJSONObject("scope").getString("report_id") == id)
        outcomeSent(id, outcome)
        return response
    }
    fun setupReport(id: String): JSONObject? = load("$id.json")
    fun setupRun(adapter: String): JSONObject? = load("run-$adapter")
    fun saveSetupRun(adapter: String, run: JSONObject) = save("run-$adapter", run, immutable = false)
    fun clearSetupRun(adapter: String) {
        Files.deleteIfExists(file("run-$adapter").toPath())
    }
    fun receipt(id: String): JSONObject? = load("$id.receipt")
    fun investigation(id: String): JSONObject? = load("$id.investigation")
    fun saveInvestigation(id: String, detail: JSONObject) {
        require(detail.getString("id") == id)
        save("$id.investigation", detail, immutable = false)
    }
    fun saveReceipt(id: String, receipt: JSONObject) { require(receipt.getString("id") == id); save("$id.receipt", receipt, immutable = false) }
    fun pendingOutcome(id: String): JSONObject? = load("$id.outcome")
    fun outcome(id: String, result: String, note: String): JSONObject {
        require(result in listOf("worked", "failed", "inconclusive", "correction") && note.toByteArray().size <= 512)
        check(pendingOutcome(id) == null) { "Retry or dismiss the saved outcome first" }
        val doc = JSONObject().put("schema_version", 1).put("id", UUID.randomUUID().toString())
            .put("created_at", Instant.now().toString()).put("result", result).put("note", note)
        save("$id.outcome", doc, immutable = true)
        return doc
    }
    fun outcomeSent(id: String, outcome: JSONObject) {
        // Keep the exact successful outcome locally as an immutable audit record.
        save("$id.${outcome.getString("id")}.sent", outcome, immutable = true)
        Files.deleteIfExists(file("$id.outcome").toPath())
    }
    private fun load(name: String) = file(name).takeIf(File::isFile)?.let(::read)
    private fun file(name: String): File {
        require(name.matches(Regex("[a-z0-9.-]{1,90}")) && !name.startsWith(".") && !name.contains(".."))
        return File(directory, name)
    }
    private fun read(file: File): JSONObject {
        require(file.length() <= 320 * 1024)
        return JSONObject(file.inputStream().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) { val count = input.read(chunk); if (count < 0) break
                require(output.size() + count <= 320 * 1024); output.write(chunk, 0, count)
            }
            output.toByteArray().toString(Charsets.UTF_8)
        })
    }
    private fun save(name: String, doc: JSONObject, immutable: Boolean) {
        val bytes = doc.toString().toByteArray(Charsets.UTF_8); require(bytes.size <= 320 * 1024)
        check(directory.mkdirs() || directory.isDirectory)
        val target = file(name)
        if (immutable && target.exists()) { check(target.readBytes().contentEquals(bytes)); return }
        val temp = File.createTempFile("draft-", ".tmp", directory)
        try {
            FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
    }
    fun restoreObservation(id: String): ObdPendingObservation = try {
        ObdPendingObservation(pendingObservation(id), false)
    } catch (_: Exception) { ObdPendingObservation(null, true) }
    fun pendingObservation(id: String): JSONObject? = load("$id.analysis-pending")
    fun saveObservation(id: String, request: JSONObject) { save("$id.analysis-pending", request, immutable = true) }
    fun observationSent(id: String, request: JSONObject) {
        save("$id.${request.getString("id")}.analysis-sent", request, immutable = true)
        Files.deleteIfExists(file("$id.analysis-pending").toPath())
    }
    fun dismissObservation(id: String) { Files.deleteIfExists(file("$id.analysis-pending").toPath()) }
    companion object {
        private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
