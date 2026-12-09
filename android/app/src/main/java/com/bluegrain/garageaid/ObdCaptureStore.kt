package com.bluegrain.garageaid

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal data class ObdVehicle(val id: String, val name: String, val dataset: String, val year: Int) {
    init {
        require(UUID.fromString(id).toString() == id && name.isNotBlank() && name.toByteArray().size <= 128 && name.none(Char::isISOControl))
        require(Regex("[A-Za-z0-9_.-]{1,128}").matches(dataset) && year in 2000..2099)
    }
    val reference get() = "vehicle:$id"
    fun json() = JSONObject().put("id", id).put("name", name).put("dataset", dataset).put("year", year)
    companion object {
        fun from(json: JSONObject) = ObdVehicle(json.getString("id"), json.getString("name"), json.getString("dataset"), json.getInt("year"))
    }
}

/** Pending upload is scoped to the configured backend account. */
internal class ObdCaptureStore(private val directory: File) {
    constructor(context: Context, account: String) : this(File(context.filesDir, "obd/${digest(account.toByteArray())}"))
    private val pending get() = AtomicFile(File(directory, "pending.json"))
    private val garage get() = AtomicFile(File(directory, "vehicles.json"))
    fun vehicles(): List<ObdVehicle> {
        if (!garage.baseFile.exists()) return emptyList()
        val rows = JSONArray(garage.openRead().use { it.readBytes().toString(Charsets.UTF_8) })
        return (0 until rows.length()).map { ObdVehicle.from(rows.getJSONObject(it)) }
    }
    fun saveVehicles(vehicles: List<ObdVehicle>) {
        check(directory.mkdirs() || directory.isDirectory)
        val rows = JSONArray()
        vehicles.forEach { rows.put(it.json()) }
        write(garage, rows.toString().toByteArray(Charsets.UTF_8))
    }
    fun workingVehicle(prefs: GarageAidPreferences): ObdVehicle? = vehicles().firstOrNull { it.id == prefs.workingVehicleId }
    fun latest(vehicle: ObdVehicle): JSONObject? = directory.listFiles().orEmpty()
        .filter { Regex("[a-f0-9]{64}\\.json").matches(it.name) }.sortedByDescending { it.lastModified() }
        .firstNotNullOfOrNull { file -> runCatching { JSONObject(file.readText()) }.getOrNull()?.takeIf {
            it.optJSONObject("vehicle")?.optString("reference") == vehicle.reference
        } }
    fun load(): JSONObject? = if (pending.baseFile.exists()) JSONObject(pending.openRead().use { it.readBytes().toString(Charsets.UTF_8) }) else null
    private fun uploadFile(capture: JSONObject) = AtomicFile(File(directory, "upload-${digest(capture.toString().toByteArray(Charsets.UTF_8))}.json"))
    fun uploadState(capture: JSONObject): JSONObject? = uploadFile(capture).let { file ->
        if (file.baseFile.exists()) JSONObject(file.openRead().use { it.readBytes().toString(Charsets.UTF_8) }) else null
    }
    fun beginUpload(capture: JSONObject): JSONObject {
        check(uploadState(capture) == null) { "Check the existing upload status before another attempt" }
        val state = JSONObject().put("id", UUID.randomUUID().toString()).put("status", "unknown")
        check(directory.mkdirs() || directory.isDirectory)
        write(uploadFile(capture), state.toString().toByteArray(Charsets.UTF_8))
        return state
    }
    fun resumeUpload(capture: JSONObject, prior: JSONObject): JSONObject {
        val state = JSONObject(prior.toString()).put("status", "unknown")
        write(uploadFile(capture), state.toString().toByteArray(Charsets.UTF_8))
        return state
    }
    fun uploadMissing(capture: JSONObject, state: JSONObject) {
        write(uploadFile(capture), JSONObject(state.toString()).put("status", "not_found").toString().toByteArray(Charsets.UTF_8))
    }
    fun uploadAccepted(capture: JSONObject, state: JSONObject, receipt: JSONObject) {
        val accepted = JSONObject(state.toString()).put("status", "complete").put("receipt", receipt)
        write(uploadFile(capture), accepted.toString().toByteArray(Charsets.UTF_8))
    }
    private fun retryFile(capture: JSONObject) = AtomicFile(File(directory, "retry-${digest(capture.toString().toByteArray(Charsets.UTF_8))}.json"))
    fun retryTarget(capture: JSONObject): String? = retryFile(capture).let { file ->
        if (!file.baseFile.exists()) null else try {
            JSONObject(file.openRead().use { it.readBytes().toString(Charsets.UTF_8) }).getString("target")
        } catch (_: Exception) { null } // Unreadable context requires an explicit new discovery.
    }
    fun save(vehicle: ObdVehicle, read: ObdRead, retryTarget: String? = null): JSONObject {
        ObdVehicle.from(vehicle.json())
        val events = JSONArray()
        read.events.forEach { event -> events.put(JSONObject().put("observed_at", event.observedAt)
            .put("protocol", event.protocol).put("request", event.request).put("text", event.text).also {
                if (event.adapterEvidence.isNotEmpty()) it.put("adapter_evidence", JSONObject(event.adapterEvidence))
            }) }
        val capture = JSONObject().put("schema_version", 1).put("origin", "local_reader_unverified")
            .put("vehicle", JSONObject().put("reference", vehicle.reference).put("dataset", vehicle.dataset).put("year", vehicle.year))
            .put("adapter", read.adapter).put("events", events).put("provenance", obdProvenance())
        if (read.selectedEcu != null || read.setupEvents.isNotEmpty()) {
            capture.put("acquisition", JSONObject().put("protocol", read.selectedEcu?.protocol ?: read.discoveredProtocol ?: JSONObject.NULL)
                .put("ecu", read.selectedEcu?.address ?: JSONObject.NULL)
                .put("interrupted", read.interrupted).put("failure", read.failure ?: JSONObject.NULL)
                .put("setup_events", JSONArray().also { rows -> read.setupEvents.forEach { event ->
                    rows.put(JSONObject().put("observed_at", event.observedAt).put("command", event.command)
                        .put("text", event.text).put("complete", event.complete).also {
                            if (event.adapterEvidence.isNotEmpty()) it.put("adapter_evidence", JSONObject(event.adapterEvidence))
                        })
                } }).put("results", JSONArray().also { rows ->
                    read.results.forEach { row -> rows.put(JSONObject().put("request", row.request)
                        .put("status", row.status).put("event_index", row.eventIndex ?: JSONObject.NULL)) }
                }))
        }
        check(directory.mkdirs() || directory.isDirectory)
        val bytes = capture.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= 256 * 1024)
        // Previous captures survive failed upload and later captures in private app storage.
        write(AtomicFile(File(directory, "${digest(bytes)}.json")), bytes)
        // Keep connection identity private and outside the immutable upload schema.
        if (retryTarget != null && read.selectedEcu != null)
            write(retryFile(capture), JSONObject().put("target", retryTarget).toString().toByteArray(Charsets.UTF_8))
        write(pending, bytes)
        return capture
    }
    private fun write(file: AtomicFile, bytes: ByteArray) {
        val stream = file.startWrite()
        try { stream.write(bytes); file.finishWrite(stream) }
        catch (error: Exception) { file.failWrite(stream); throw error }
    }
    companion object {
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
