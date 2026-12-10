package com.bluegrain.garageaid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature

class ObdDriverTest {
    private fun bytes() = File("src/main/assets/obd/drivers.json").readBytes()
    private fun catalog() = ObdDriverCatalog.parse(bytes())
    private fun reject(block: () -> Unit) { assertTrue(runCatching(block).isFailure) }

    @Test fun explicitReadCanCorrectTheCxProfileForTheSamePairedClassicDongle() {
        val selected = ObdBluetoothDevice("00:11:22:33:44:55", "VEEPEAK", true, 3)
        val other = selected.copy(address = "00:11:22:33:44:66")
        fun resolve(transport: String = "ble", address: String = selected.address, host: String = "", pending: Boolean = false,
            rows: List<ObdBluetoothDevice> = listOf(selected, other)) =
            ObdDrivers.classicReadCandidate(transport, address, host, pending, rows, catalog())
        assertEquals(selected, resolve())
        assertNull(resolve(address = "00:11:22:33:44:77"))
        assertNull(resolve(pending = true))
        assertNull(resolve(rows = listOf(selected.copy(type = 2))))
        assertNull(resolve(rows = listOf(selected.copy(type = 0))))
        assertNull(resolve(rows = listOf(selected.copy(paired = false))))
        assertNull(resolve(rows = listOf(selected.copy(name = "OBDLink CX"))))
        assertNull(resolve(rows = listOf(selected.copy(name = "Unknown device"))))
        assertNull(resolve(transport = "tcp", address = "", host = "192.168.0.10"))
        assertNull(resolve(transport = "usb", address = ""))
        assertNull(resolve(transport = "classic", address = "")) // two candidates
        assertEquals(selected, resolve(transport = "classic", address = "", rows = listOf(selected)))
    }

    @Test fun onlyAnUnambiguousPairedClassicCandidateCanBeSelected() {
        val veepeak = ObdBluetoothDevice("00:11:22:33:44:55", "VEEPEAK", true, 3)
        val headset = ObdBluetoothDevice("00:11:22:33:44:66", "Headset", true, 1)
        assertEquals(veepeak, ObdDrivers.automaticClassic(listOf(headset, veepeak), catalog()))
        assertNull(ObdDrivers.automaticClassic(listOf(veepeak.copy(paired = false)), catalog()))
        assertNull(ObdDrivers.automaticClassic(listOf(veepeak.copy(type = 2)), catalog()))
        assertNull(ObdDrivers.automaticClassic(listOf(veepeak, veepeak.copy(address = "00:11:22:33:44:77")), catalog()))
        assertNull(ObdDrivers.automaticClassic(listOf(headset), catalog()))
        assertEquals(veepeak, ObdDrivers.automaticClassic(listOf(veepeak, veepeak), catalog()))
        assertNull(ObdDrivers.automaticClassic(listOf(veepeak) + List(63) { headset.copy(address = "headset-$it") }, catalog()))
    }
    @Test fun captureAdapterLabelsRespectTheUtf8ByteLimit() {
        val description = "elm_spp · User-selected Bluetooth Classic SPP endpoint, unverified · package " +
            "a".repeat(64) + " · source " + "b".repeat(64) + " · bridge 1 / Rhino 1.9.2"
        for (text in listOf(description, "a".repeat(255) + "·", "a".repeat(253) + "🚗", "short")) {
            val label = obdAdapterDescription(text)
            assertTrue(label.toByteArray(Charsets.UTF_8).size <= 256)
            assertTrue(text.startsWith(label))
            assertFalse(label.any { Character.isSurrogate(it) })
        }
        assertEquals("a".repeat(254) + "·", obdAdapterDescription("a".repeat(254) + "·x"))
        assertEquals("short", obdAdapterDescription("short"))
    }
    @Test fun packsCannotInjectCommandsOrSelectUncompiledEngines() {
        for (field in listOf("commands", "class_name", "code", "permissions")) {
            val json = JSONObject(bytes().toString(Charsets.UTF_8))
            json.getJSONArray("profiles").getJSONObject(0).put(field, "04")
            reject { ObdDriverCatalog.parse(json.toString().toByteArray()) }
        }
        val json = JSONObject(bytes().toString(Charsets.UTF_8))
        json.getJSONArray("profiles").getJSONObject(0).put("engine", "downloaded_dex")
        reject { ObdDriverCatalog.parse(json.toString().toByteArray()) }
        reject { ObdDriverCatalog.parse(ByteArray(ObdDriverCatalog.MAX_BYTES + 1)) }
        reject { catalog().profile("unknown") }
        for (invalid in listOf("1", 1.5, 0, -1)) {
            val malformed = JSONObject(bytes().toString(Charsets.UTF_8)).put("schema", invalid)
            reject { ObdDriverCatalog.parse(malformed.toString().toByteArray()) }
        }
    }
    @Test fun profileDataCanAddAnAcknowledgedBleLayoutWithoutNewDriverCode() {
        val json = JSONObject(bytes().toString(Charsets.UTF_8))
        val profiles = json.getJSONArray("profiles")
        val extra = JSONObject(profiles.getJSONObject(3).toString()).put("id", "example_uart")
            .put("service", "6e400001-b5a3-f393-e0a9-e50e24dcca9e")
            .put("notify", "6e400003-b5a3-f393-e0a9-e50e24dcca9e")
            .put("write", "6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        profiles.put(extra)
        val catalog = ObdDriverCatalog.parse(json.toString().toByteArray())
        val services = mapOf(extra.getString("service") to mapOf(
            extra.getString("notify") to (0x10 to true), extra.getString("write") to (0x08 to false)))
        assertEquals("example_uart", catalog.bleProfile(services).id)
        reject { catalog.bleProfile(emptyMap()) }
        reject { catalog.bleProfile(mapOf(extra.getString("service") to mapOf(
            extra.getString("notify") to (0x10 to false), extra.getString("write") to (0x04 to false)))) }
        profiles.put(JSONObject(extra.toString()).put("id", "ambiguous_uart"))
        reject { ObdDriverCatalog.parse(json.toString().toByteArray()).bleProfile(services) }
    }
    @Test fun signedUpdateRejectsTamperingWrongKeyAndDowngrade() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val update = JSONObject(bytes().toString(Charsets.UTF_8)).put("version", 2).toString().toByteArray()
        val signature = Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(update); sign() }
        assertEquals(2, ObdDriverCatalog.verified(update, signature, pair.public, 1).version)
        reject { ObdDriverCatalog.verified(update + ' '.code.toByte(), signature, pair.public, 1) }
        reject { ObdDriverCatalog.verified(update, signature, pair.public, 2) }
        val wrongKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public
        reject { ObdDriverCatalog.verified(update, signature, wrongKey, 1) }
    }
}
