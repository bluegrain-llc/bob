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
    fun json() = JSONObject().put("id", id).put("name", name).put("dataset", dataset).put("year", year).also {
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
    fun vehicles(): List<ObdVehicle> {
        val source = if (garage.baseFile.exists()) garage else legacyDirectory?.let { AtomicFile(File(it, "vehicles.json")) } ?: return emptyList()
        if (!source.baseFile.exists()) return emptyList()
        val rows = JSONArray(source.openRead().use { it.readBytes().toString(Charsets.UTF_8) })
        val cars = (0 until rows.length()).map { ObdVehicle.from(rows.getJSONObject(it)) }
        if (source.baseFile != garage.baseFile) saveVehicles(cars)
        return cars
    }
    fun saveVehicles(vehicles: List<ObdVehicle>) {
        require(vehicles.map { it.id }.distinct().size == vehicles.size)
        check(directory.mkdirs() || directory.isDirectory)
        val bytes = JSONArray().also { rows -> vehicles.forEach { rows.put(it.json()) } }.toString().toByteArray(Charsets.UTF_8)
        val stream = garage.startWrite()
        try { stream.write(bytes); garage.finishWrite(stream) }
        catch (error: Exception) { garage.failWrite(stream); throw error }
    }
    fun workingVehicle(prefs: GarageAidPreferences): ObdVehicle? = vehicles().firstOrNull { it.id == prefs.workingVehicleId }
    companion object {
        private fun digest(account: String) = MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
