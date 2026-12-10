package com.bluegrain.garageaid

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal enum class AppView(val label: String) { PERSONAL("Personal"), WORKSHOP("Workshop") }
internal data class WorkshopClient(val id: String, val name: String, val phone: String = "", val email: String = "", val notes: String = "") {
    init { require(UUID.fromString(id).toString() == id); require(name.isNotBlank() && name.length <= 100); require(phone.length <= 100 && email.length <= 254 && notes.length <= 4000) }
    fun json() = JSONObject().put("id", id).put("name", name).put("phone", phone).put("email", email).put("notes", notes)
    companion object { fun from(j: JSONObject) = WorkshopClient(j.getString("id"), j.getString("name"), j.optString("phone"), j.optString("email"), j.optString("notes")) }
}
internal data class WorkEntry(val id: String, val type: String, val text: String, val hours: String = "", val created: Long = System.currentTimeMillis()) {
    init { require(UUID.fromString(id).toString() == id); require(type in types && text.isNotBlank() && text.length <= 4000); require(hours.isBlank() || hours.toDoubleOrNull()?.let { it.isFinite() && it in 0.0..999.0 } == true) }
    fun json() = JSONObject().put("id", id).put("type", type).put("text", text).put("hours", hours).put("created", created)
    companion object {
        val types = listOf("Inspection", "Work performed", "Parts", "Note")
        fun from(j: JSONObject) = WorkEntry(j.getString("id"), j.getString("type"), j.getString("text"), j.optString("hours"), j.getLong("created"))
    }
}
internal data class WorkshopJob(val id: String, val title: String, val clientId: String = "", val carId: String = "", val status: String = "Open", val notes: String = "", val entries: List<WorkEntry> = emptyList()) {
    init { require(UUID.fromString(id).toString() == id); require(title.isNotBlank() && title.length <= 160 && notes.length <= 4000); require(status in statuses); require(entries.map { it.id }.distinct().size == entries.size) }
    fun json() = JSONObject().put("id", id).put("title", title).put("client_id", clientId).put("car_id", carId).put("status", status).put("notes", notes).put("entries", JSONArray().also { a -> entries.forEach { a.put(it.json()) } })
    companion object {
        val statuses = listOf("Open", "In progress", "Completed")
        fun from(j: JSONObject): WorkshopJob { val rows = j.optJSONArray("entries") ?: JSONArray(); return WorkshopJob(j.getString("id"), j.getString("title"), j.optString("client_id"), j.optString("car_id"), j.optString("status", "Open"), j.optString("notes"), (0 until rows.length()).map { WorkEntry.from(rows.getJSONObject(it)) }) }
    }
}
internal data class WorkshopDocument(val clients: List<WorkshopClient> = emptyList(), val jobs: List<WorkshopJob> = emptyList(), val carClients: Map<String, String> = emptyMap(), val drafts: Map<String, String> = emptyMap()) {
    init { require(clients.map { it.id }.distinct().size == clients.size && jobs.map { it.id }.distinct().size == jobs.size); require(jobs.all { it.clientId.isBlank() || clients.any { c -> c.id == it.clientId } }); require(carClients.values.all { id -> clients.any { it.id == id } }) }
    fun json() = JSONObject().put("clients", JSONArray().also { a -> clients.forEach { a.put(it.json()) } }).put("jobs", JSONArray().also { a -> jobs.forEach { a.put(it.json()) } }).put("car_clients", JSONObject(carClients)).put("drafts", JSONObject(drafts))
    fun draft(key: String) = JSONObject(drafts[key] ?: "{}")
    fun withDraft(key: String, value: JSONObject?) = copy(drafts = if (value == null) drafts - key else drafts + (key to value.toString()))
    companion object {
        fun from(j: JSONObject): WorkshopDocument {
            fun objects(key: String): List<JSONObject> { val a = j.optJSONArray(key) ?: JSONArray(); return (0 until a.length()).map { a.getJSONObject(it) } }
            fun strings(key: String): Map<String, String> { val o = j.optJSONObject(key) ?: JSONObject(); return o.keys().asSequence().associateWith { o.getString(it) } }
            return WorkshopDocument(objects("clients").map(WorkshopClient::from), objects("jobs").map(WorkshopJob::from), strings("car_clients"), strings("drafts"))
        }
    }
}
/** Account-private atomic document. Draft keys include entity ownership; switching views changes no records. */
internal class WorkshopStore(context: Context, account: String) {
    private val file = AtomicFile(File(context.filesDir, "workshop/${MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).joinToString("") { "%02x".format(it) }}.json"))
    fun load(): WorkshopDocument = synchronized(lock) { read() }
    private fun read() = if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) WorkshopDocument.from(JSONObject(file.openRead().use { it.readBytes().toString(Charsets.UTF_8) })) else WorkshopDocument()
    fun update(change: (WorkshopDocument) -> WorkshopDocument): WorkshopDocument = synchronized(lock) {
        val next = change(read()); check(file.baseFile.parentFile!!.mkdirs() || file.baseFile.parentFile!!.isDirectory)
        val output = file.startWrite()
        try { output.write(next.json().toString().toByteArray()); file.finishWrite(output) } catch (e: Exception) { file.failWrite(output); throw e }
        changes.value += 1; next
    }
    fun saveDraft(key: String, draft: JSONObject?) { update { it.withDraft(key, draft) } }
    companion object { private val lock = Any(); val changes = MutableStateFlow(0L) }
}
