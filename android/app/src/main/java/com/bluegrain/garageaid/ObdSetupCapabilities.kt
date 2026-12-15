package com.bluegrain.garageaid

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.time.Instant

/** A private capability record, separate from diagnostic snapshots and their upload queue. */
internal class ObdSetupCapabilities(context: Context, account: String) {
    private val directory = File(context.filesDir, "obd-capabilities/${digest(account)}")

    fun save(car: ObdVehicle, adapter: String, result: ObdSetupDiscovery) = synchronized(lock) {
        val protocol = result.support.keys.first().protocol
        val target = File(directory, digest("${car.id}|$adapter|$protocol") + ".json")
        val document = JSONObject().put("vehicle_id", car.id).put("protocol", protocol)
            .put("checked_at", Instant.now().toString()).put("incomplete", result.incompleteSupport)
            .put("responses", JSONArray().apply {
                result.support.forEach { (ecu, pages) ->
                    put(JSONObject().put("address", ecu.address).put("pages", JSONObject().apply {
                        pages.forEach { (base, bits) -> put(base.toString(), bits) }
                    }))
                }
            })
        check(directory.isDirectory || directory.mkdirs())
        val atomic = AtomicFile(target)
        val output = atomic.startWrite()
        try {
            output.write(document.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (e: Exception) {
            atomic.failWrite(output)
            throw e
        }
    }

    private companion object {
        val lock = Any()
        fun digest(value: String) = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
