package com.bluegrain.garageaid

import org.json.JSONObject
import java.security.PublicKey
import java.security.Signature
import java.util.Locale
import java.util.UUID

/** Data selects a compiled engine. Packs cannot supply commands, code or Android permissions. */
internal data class ObdDriverProfile(
    val id: String, val engine: String, val label: String, val protocols: IntRange,
    val nameHints: List<String>, val service: String? = null,
    val notify: String? = null, val write: String? = null,
) {
    fun matchesName(name: String) = nameHints.any { name.uppercase(Locale.ROOT).contains(it) }
    fun validateGatt(notifyProperties: Int, writeProperties: Int, hasCccd: Boolean) {
        if (notifyProperties and 0x10 == 0 || writeProperties and 0x08 == 0 || !hasCccd)
            throw ObdTransportException("Unsupported BLE capabilities for $label: notifications, CCCD and acknowledged writes are required")
    }
}

internal class ObdDriverCatalog private constructor(val version: Int, val profiles: List<ObdDriverProfile>) {
    fun profile(id: String) = profiles.singleOrNull { it.id == id }
        ?: throw ObdTransportException("Unknown OBD driver profile: $id")

    /** Ambiguous layouts require selection; never guess between two UART endpoints. */
    fun bleProfile(services: Map<String, Map<String, Pair<Int, Boolean>>>): ObdDriverProfile {
        val matches = profiles.filter { p ->
            if (p.engine != "ble_uart_elm") false else services[p.service]?.let { characteristics ->
                val notify = characteristics[p.notify]
                val write = characteristics[p.write]
                notify != null && write != null && runCatching { p.validateGatt(notify.first, write.first, notify.second) }.isSuccess
            } == true
        }
        if (matches.size != 1) throw ObdTransportException(if (matches.isEmpty())
            "No supported BLE UART layout. Choose the adapter's documented profile."
        else "Multiple BLE UART layouts match. Select a documented driver profile.")
        return matches.single()
    }

    companion object {
        const val MAX_BYTES = 65536
        private val engines = setOf("tcp_elm", "udp_elm", "classic_spp_elm", "ble_uart_elm", "ftdi_elm")
        fun parse(bytes: ByteArray): ObdDriverCatalog {
            require(bytes.size in 1..MAX_BYTES) { "OBD profile pack size is invalid" }
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            keys(json, setOf("schema", "version", "profiles"))
            require(integer(json, "schema") == 1)
            val version = integer(json, "version").also { require(it > 0) }
            val rows = json.getJSONArray("profiles").also { require(it.length() in 1..64) }
            val profiles = (0 until rows.length()).map { i ->
                val row = rows.getJSONObject(i)
                keys(row, setOf("id", "engine", "label", "protocol_min", "protocol_max", "name_hints", "service", "notify", "write"))
                val id = row.getString("id").also { require(Regex("[a-z][a-z0-9_]{0,63}").matches(it)) }
                val engine = row.getString("engine").also { require(it in engines) }
                val label = row.getString("label").also { require(it.length in 1..100 && it.none(Char::isISOControl)) }
                val low = integer(row, "protocol_min"); val high = integer(row, "protocol_max")
                require(low in 1..9 && high in low..9)
                val hints = row.getJSONArray("name_hints").also { require(it.length() <= 32) }
                val names = (0 until hints.length()).map { n -> hints.getString(n).also { require(it.length in 3..40) }.uppercase(Locale.ROOT) }
                fun uuid(key: String): String = row.getString(key).lowercase(Locale.ROOT).also {
                    require(it.length == 36 && UUID.fromString(it).toString() == it)
                }
                if (engine == "ble_uart_elm") ObdDriverProfile(id, engine, label, low..high, names, uuid("service"), uuid("notify"), uuid("write"))
                else {
                    require(listOf("service", "notify", "write").none(row::has))
                    ObdDriverProfile(id, engine, label, low..high, names)
                }
            }
            require(profiles.map { it.id }.distinct().size == profiles.size)
            return ObdDriverCatalog(version, profiles)
        }
        /** Verify the exact downloaded bytes with a caller-pinned release key before parsing. */
        fun verified(bytes: ByteArray, signature: ByteArray, releaseKey: PublicKey, currentVersion: Int): ObdDriverCatalog {
            require(bytes.size in 1..MAX_BYTES && signature.size in 1..1024)
            require(Signature.getInstance("SHA256withRSA").run {
                initVerify(releaseKey); update(bytes); verify(signature)
            }) { "OBD profile signature is invalid" }
            return parse(bytes).also { require(it.version > currentVersion) { "OBD profile update must be newer" } }
        }
        private fun keys(json: JSONObject, allowed: Set<String>) {
            require(json.keys().asSequence().all { it in allowed }) { "Unknown OBD profile field" }
        }
        private fun integer(json: JSONObject, key: String): Int {
            val value = json.get(key)
            require(value is Int) { "OBD profile $key must be an integer" }
            return value
        }
    }
}
