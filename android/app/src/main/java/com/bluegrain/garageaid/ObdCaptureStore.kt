package com.bluegrain.garageaid

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Pending upload is scoped to the configured backend account. */
internal class ObdCaptureStore(context: Context, account: String) {
    private val directory = File(context.filesDir, "obd/${digest(account.toByteArray())}")
    private val pending get() = AtomicFile(File(directory, "pending.json"))
    fun load(): JSONObject? = if (pending.baseFile.exists()) JSONObject(pending.openRead().use { it.readBytes().toString(Charsets.UTF_8) }) else null
    fun save(dataset: String, year: Int, read: ObdRead): JSONObject {
        require(dataset in datasets && year in 2000..2026)
        val events = JSONArray()
        read.events.forEach { event -> events.put(JSONObject().put("observed_at", event.observedAt)
            .put("protocol", event.protocol).put("request", event.request).put("text", event.text)) }
        val capture = JSONObject().put("schema_version", 1).put("origin", "local_reader_unverified")
            .put("vehicle", JSONObject().put("reference", "phone snapshot").put("dataset", dataset).put("year", year))
            .put("adapter", "User-configured ELM-compatible TCP endpoint, unverified").put("events", events)
        check(directory.mkdirs() || directory.isDirectory)
        val bytes = capture.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= 256 * 1024)
        // Previous captures survive failed upload and later captures in private app storage.
        write(AtomicFile(File(directory, "${digest(bytes)}.json")), bytes)
        write(pending, bytes)
        return capture
    }
    private fun write(file: AtomicFile, bytes: ByteArray) {
        val stream = file.startWrite()
        try { stream.write(bytes); file.finishWrite(stream) }
        catch (error: Exception) { file.failWrite(stream); throw error }
    }
    companion object {
        val datasets = listOf("Ford-F-150", "Chevrolet-Silverado", "Ford-Explorer", "Toyota-Camry",
            "Toyota-Corolla", "Toyota-RAV4", "Honda-Civic", "Honda-CR-V")
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
