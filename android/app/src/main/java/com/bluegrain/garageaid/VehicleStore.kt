package com.bluegrain.garageaid

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/** User car profile. name/dataset are retained only for old diagnostic records and clients. */
internal data class ObdVehicle(
    val id: String, val name: String, val dataset: String, val year: Int,
    val make: String = dataset.substringBefore('-'),
    val model: String = dataset.substringAfter('-', name),
    val vin: String = "", val notes: String = "",
) {
    init {
        require(UUID.fromString(id).toString() == id && name.isNotBlank() && name.toByteArray().size <= 128 && name.none(Char::isISOControl))
        require(Regex("[A-Za-z0-9_.-]{1,128}").matches(dataset) && year in 1886..2099)
        require(listOf(make, model).all { it.toByteArray().size <= 128 && it.none(Char::isISOControl) })
        require(vin.isEmpty() || Regex("[A-HJ-NPR-Z0-9]{17}").matches(vin))
        require(notes.toByteArray().size <= 4000 && notes.none { it.isISOControl() && it != '\n' && it != '\t' })
    }
    val reference get() = "vehicle:$id"
    /** Diagnostic context carries identity; private profile fields require Sync cars. */
    fun identityJson() = JSONObject().put("id", id).put("name", name).put("dataset", dataset).put("year", year)
    fun json() = identityJson().also {
        // A legacy catalog identifier may not contain separable make/model labels.
        if (make.isNotBlank() && model.isNotBlank()) it.put("make", make).put("model", model).put("vin", vin).put("notes", notes)
    }
    companion object {
        fun profile(id: String, make: String, model: String, year: Int, vin: String, notes: String): ObdVehicle {
            require(listOf(make.trim(), model.trim()).all { it.isNotBlank() && it.toByteArray().size <= 64 })
            val cleanMake = make.trim()
            val cleanModel = model.trim()
            val identifier = "$cleanMake-$cleanModel".map { if (it.isLetterOrDigit() && it.code < 128 || it in "_.-") it else '-' }.joinToString("")
            return ObdVehicle(id, "$cleanMake $cleanModel", identifier, year, cleanMake, cleanModel, vin.trim().uppercase(Locale.ROOT), notes.trim())
        }
        fun from(json: JSONObject): ObdVehicle {
            val dataset = json.getString("dataset")
            return ObdVehicle(json.getString("id"), json.getString("name"), dataset, json.getInt("year"),
                json.optString("make", dataset.substringBefore('-')),
                json.optString("model", dataset.substringAfter('-', json.getString("name"))), json.optString("vin"), json.optString("notes"))
        }
    }
}

/** Account-scoped car storage, independent of adapters, captures and monitoring. */
internal class VehicleStore(private val directory: File, private val legacyDirectory: File? = null) {
    constructor(context: Context, account: String) : this(
        File(context.filesDir, "vehicles/${digest(account)}"), File(context.filesDir, "obd/${digest(account)}"))
    private val garage get() = AtomicFile(File(directory, "vehicles.json"))
    private fun state(): VehicleSyncState {
        val source = if (garage.baseFile.exists()) garage else legacyDirectory?.let { AtomicFile(File(it, "vehicles.json")) } ?: return VehicleSyncState()
        if (!source.baseFile.exists()) return VehicleSyncState()
        val saved = VehicleSyncState.from(source.openRead().use { it.readBytes().toString(Charsets.UTF_8) })
        if (source.baseFile != garage.baseFile) write(saved)
        return saved
    }
    fun vehicles(): List<ObdVehicle> = synchronized(lock) { state().vehicles }
    fun pendingSyncIds(): Set<String> = synchronized(lock) { state().pendingSyncIds }
    fun saveVehicles(vehicles: List<ObdVehicle>) = synchronized(lock) {
        write(state().afterLocalSave(vehicles))
    }
    /** Match against the latest garage under the same lock that inserts a new profile. */
    fun addFromSetup(car: ObdVehicle): ObdVehicle = synchronized(lock) {
        require(car.vin.isNotEmpty())
        val current = state()
        val existing = current.vehicles.filter { it.vin == car.vin }
        check(existing.size <= 1) { "More than one saved car has this VIN. Choose the connected car from the list." }
        existing.singleOrNull() ?: car.also { write(current.afterLocalSave(current.vehicles + it)) }
    }
    fun remove(id: String): List<ObdVehicle> = synchronized(lock) {
        val current = state()
        val updated = current.afterLocalSave(current.vehicles.filterNot { it.id == id })
        write(updated)
        updated.vehicles
    }
    fun saveSynchronizedVehicles(vehicles: List<ObdVehicle>) = synchronized(lock) { write(VehicleSyncState(vehicles)) }
    private fun write(state: VehicleSyncState) {
        val vehicles = state.vehicles
        require(vehicles.map { it.id }.distinct().size == vehicles.size)
        check(directory.mkdirs() || directory.isDirectory)
        val bytes = state.json().toString().toByteArray(Charsets.UTF_8)
        val stream = garage.startWrite()
        try { stream.write(bytes); garage.finishWrite(stream) }
        catch (error: Exception) { garage.failWrite(stream); throw error }
    }
    fun workingVehicle(prefs: GarageAidPreferences): ObdVehicle? = vehicles().firstOrNull { it.id == prefs.workingVehicleId }
    companion object {
        // Migration and later writes must share a lock across independent store instances.
        private val lock = Any()
        private fun digest(account: String) = MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** Strip optional profile data from a copy, preserving the complete local session snapshot. */
internal fun obdSessionTransport(session: JSONObject): JSONObject = JSONObject(session.toString()).also { copy ->
    copy.optJSONObject("vehicle")?.let { copy.put("vehicle", ObdVehicle.from(it).identityJson()) }
}

/** Missing legacy fields are unknown; matching imports never replace the retained document. */
internal fun obdVehicleSnapshotsMatch(saved: JSONObject, incoming: JSONObject): Boolean {
    val original = ObdVehicle.from(saved)
    val replay = ObdVehicle.from(incoming)
    return original.id == replay.id && original.name == replay.name && original.dataset == replay.dataset && original.year == replay.year &&
        listOf("make", "model", "vin", "notes").all { key ->
            !saved.has(key) || !incoming.has(key) || saved.getString(key) == incoming.getString(key)
        }
}

/** Only an explicit local edit is republished; an unchanged cache follows the account. */
internal data class VehicleSyncState(val vehicles: List<ObdVehicle> = emptyList(), val pendingSyncIds: Set<String> = emptySet()) {
    fun afterLocalSave(updated: List<ObdVehicle>): VehicleSyncState {
        val changed = updated.filter { car -> vehicles.firstOrNull { it.id == car.id } != car }.map { it.id }
        val retained = updated.map { it.id }.toSet()
        return VehicleSyncState(updated, (pendingSyncIds + changed).intersect(retained))
    }
    fun json() = JSONObject().put("vehicles", JSONArray().also { rows -> vehicles.forEach { rows.put(it.json()) } })
        .put("pending_sync", JSONArray().also { rows -> pendingSyncIds.forEach(rows::put) })
    companion object {
        fun from(text: String): VehicleSyncState {
            val oldArray = text.trimStart().startsWith("[")
            val document = if (oldArray) null else JSONObject(text)
            val rows = document?.getJSONArray("vehicles") ?: JSONArray(text)
            val pending = document?.optJSONArray("pending_sync") ?: JSONArray()
            return VehicleSyncState((0 until rows.length()).map { ObdVehicle.from(rows.getJSONObject(it)) },
                (0 until pending.length()).map { pending.getString(it) }.toSet())
        }
    }
}

internal suspend fun synchronizeCarProfiles(cars: List<ObdVehicle>, pendingSyncIds: Set<String>,
    metadata: suspend (String, JSONObject?) -> String): List<ObdVehicle> {
    val path = "/v1/diagnostics/vehicles"
    val rows = JSONObject(metadata(path, null)).getJSONArray("vehicles")
    val remote = (0 until rows.length()).map { ObdVehicle.from(rows.getJSONObject(it)) }
    val changed = cars.filter { it.id in pendingSyncIds || remote.none { accountCar -> accountCar.id == it.id } }
    changed.forEach { metadata(path, it.json()) }
    return (changed + remote + cars).distinctBy { it.id }
}
