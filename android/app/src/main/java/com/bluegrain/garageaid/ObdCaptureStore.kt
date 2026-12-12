package com.bluegrain.garageaid

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/** Pending upload is scoped to the configured backend account. */
internal class ObdCaptureStore(private val directory: File, private val vehicleStore: VehicleStore = VehicleStore(directory)) {
    constructor(context: Context, account: String) : this(File(context.filesDir, "obd/${digest(account.toByteArray())}"), VehicleStore(context, account))
    private val pending get() = AtomicFile(File(directory, "pending.json"))
    /** Enumerate immutable captures only; pending/upload/retry files are not additional readings. */
    fun savedCaptures(): List<Pair<String, JSONObject?>> = directory.listFiles().orEmpty()
        .map { it.name.removeSuffix(".bak") }.filter { Regex("[a-f0-9]{64}\\.json").matches(it) }.distinct()
        .map { name -> name.removeSuffix(".json") to runCatching {
            JSONObject(AtomicFile(File(directory, name)).openRead().use { it.readBytes().toString(Charsets.UTF_8) })
        }.getOrNull() }
    fun savedId(capture: JSONObject): String = digest(capture.toString().toByteArray(Charsets.UTF_8))
    fun loadSaved(id: String): JSONObject {
        require(Regex("[a-f0-9]{64}").matches(id)) { "Invalid saved capture" }
        val limit = 256 * 1024
        val bytes = AtomicFile(File(directory, "$id.json")).openRead().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                require(output.size() + count <= limit) { "Saved capture exceeds its size limit" }
                output.write(chunk, 0, count)
            }
            output.toByteArray()
        }
        require(digest(bytes) == id) { "Saved capture could not be verified" }
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }
    /** Remove one local capture and its pending alias; upload receipts remain for reconciliation. */
    fun deleteSavedCapture(id: String) = synchronized(captureLock) {
        require(Regex("[a-f0-9]{64}").matches(id)) { "Invalid saved capture" }
        val hasPending = pending.baseFile.exists() || File(pending.baseFile.path + ".bak").exists()
        val pendingId = if(hasPending) digest(pending.openRead().use { it.readBytes() }) else null
        if(pendingId == id) deleteFile(pending)
        deleteFile(AtomicFile(File(directory,"retry-$id.json")))
        deleteFile(AtomicFile(File(directory,"$id.json")))
    }
    private fun deleteFile(file: AtomicFile) {
        // AtomicFile.delete() suppresses filesystem failures. Report them to the caller instead.
        Files.deleteIfExists(File(file.baseFile.path + ".bak").toPath())
        Files.deleteIfExists(File(file.baseFile.path + ".new").toPath())
        Files.deleteIfExists(file.baseFile.toPath())
    }
    // Compatibility entry points; vehicle management owns its independent store.
    fun vehicles(): List<ObdVehicle> = vehicleStore.vehicles()
    fun saveVehicles(vehicles: List<ObdVehicle>) = vehicleStore.saveVehicles(vehicles)
    fun workingVehicle(prefs: GarageAidPreferences): ObdVehicle? = vehicleStore.workingVehicle(prefs)
    fun latest(vehicle: ObdVehicle?): JSONObject? = directory.listFiles().orEmpty()
        .filter { Regex("[a-f0-9]{64}\\.json").matches(it.name) }.sortedByDescending { it.lastModified() }
        .firstNotNullOfOrNull { file -> runCatching { JSONObject(file.readText()) }.getOrNull()?.takeIf {
            it.optJSONObject("vehicle")?.optString("reference") == (vehicle?.reference ?: "unassigned")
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
    fun save(vehicle: ObdVehicle?, read: ObdRead, retryTarget: String? = null): JSONObject = synchronized(captureLock) {
        vehicle?.let { ObdVehicle.from(it.json()) }
        val events = JSONArray()
        read.events.forEach { event -> events.put(JSONObject().put("observed_at", event.observedAt)
            .put("protocol", event.protocol).put("request", event.request).put("text", event.text).also {
                if (event.adapterEvidence.isNotEmpty()) it.put("adapter_evidence", JSONObject(event.adapterEvidence))
            }) }
        val capture = JSONObject().put("schema_version", 1).put("origin", "local_reader_unverified")
            .put("vehicle", JSONObject().put("reference", vehicle?.reference ?: "unassigned").put("dataset", vehicle?.dataset ?: "unassigned").put("year", vehicle?.year ?: 0))
            .put("adapter", obdAdapterDescription(read.adapter)).put("events", events).put("provenance", obdProvenance())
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
        capture
    }
    private fun write(file: AtomicFile, bytes: ByteArray) {
        val stream = file.startWrite()
        try { stream.write(bytes); file.finishWrite(stream) }
        catch (error: Exception) { file.failWrite(stream); throw error }
    }
    companion object {
        private val captureLock = Any()
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
