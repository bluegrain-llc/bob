package com.bluegrain.garageaid

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID

class ObdInvestigationTest {
    @Test fun bridgeWritesAreSingleReviewedCommandsAndRepliesComeFromWire() {
        fun bytes(s: String) = s.toByteArray(Charsets.US_ASCII)
        ObdScriptReadPolicy.checkWrite(bytes("ATZ\r"), true, null)
        ObdScriptReadPolicy.checkWrite(bytes("0105\r"), false, "0105")
        for (command in listOf("04\r", "0105\r04\r", "0105\n", "010C\r", "ATSH7E0\r", "AT\r", "\r")) {
            assertThrows(IllegalStateException::class.java) { ObdScriptReadPolicy.checkWrite(bytes(command), false, "0105") }
        }
        assertThrows(IllegalStateException::class.java) { ObdScriptReadPolicy.checkWrite(bytes("2EF190\r"), true, null) }
        assertEquals("NO DATA\r", ObdScriptReadPolicy.reply("NO DATA\r>"))
        assertThrows(IllegalStateException::class.java) {
            ObdScriptReadPolicy.verifyReply("NO DATA\r>", "7E8 03 41 05 82\r")
        }
        assertThrows(IllegalStateException::class.java) { ObdScriptReadPolicy.reply("NO DATA\r>>") }
        assertThrows(IllegalStateException::class.java) { ObdScriptReadPolicy.reply("7E8 03 41 05 82") }
    }

    @Test fun guidedEvidenceKeepsSupportRepliesAndDropsIdentifiersOrOtherReads() {
        fun event(command: String, reply: String) = ObdSetupEvent("", command, "script text", true, mapOf(
            "wire_command_base64" to java.util.Base64.getEncoder().encodeToString("$command\r".toByteArray()),
            "wire_reply_base64" to java.util.Base64.getEncoder().encodeToString(reply.toByteArray()),
            "write_completed" to true,
        ))
        val support = "7E8 06 41 00 BE 3F A8 13\r>"
        assertEquals(support, obdSetupExchange(event("0100", support))?.getString("reply"))
        assertNull(obdSetupExchange(event("0100", "1M8GDM9AXKP042788\r>")))
        assertNull(obdSetupExchange(event("0902", "OK\r>")))
        assertNull(obdSetupExchange(event("ATD", "ELM327 v1.5\r secret\r>")))
        val search = "OK\r\r>SEARCHING...\r\r"
        assertEquals(search, obdSetupExchange(event("ATCAF1", search), "ble.gatt")?.getString("reply"))
        assertNull(obdSetupExchange(event("ATCAF1", search), "wifi.tcp"))
        assertNull(obdSetupExchange(event("ATCAF1", search + "00"), "ble.gatt"))
    }

    @Test fun sharedBleFixRequiresTheExactInventoryAndAnUnambiguousUart() {
        val uart = mapOf("uuid" to "0000ffe0-0000-1000-8000-00805f9b34fb", "characteristics" to listOf(
            mapOf("uuid" to "0000ffe1-0000-1000-8000-00805f9b34fb", "cccd" to true, "properties" to 16),
            mapOf("uuid" to "0000ffe2-0000-1000-8000-00805f9b34fb", "cccd" to false, "properties" to 8),
        ))
        val inventory = listOf(uart)
        val family = ObdAdapterFamily("ble", obdBleInventory(inventory), obdBleMapping(inventory))
        assertTrue(family.matches("ble.gatt", inventory))
        assertFalse(family.matches("classic.spp", inventory))
        assertFalse(family.matches("ble.gatt", inventory + uart))
        assertNull(obdBleMapping(inventory + uart))
    }

    @Test fun guidedArchiveRequiresAnExactReadbackBoundToThePassingComparison() {
        val submission = JSONObject().put("id", "attempt").put("envelope_sha256", "fix")
            .put("candidate", JSONObject().put("package_sha256", "package"))
        val receipt = JSONObject().put("status", "archived").put("case_id", "case")
            .put("attempt_id", "attempt").put("envelope_sha256", "fix").put("package_sha256", "package")
        assertTrue(obdSetupArchiveMatches(receipt, JSONObject(receipt.toString()), "case", submission))
        assertFalse(obdSetupArchiveMatches(receipt, JSONObject(), "case", submission))
        assertFalse(obdSetupArchiveMatches(receipt, receipt, "other-case", submission))
        assertFalse(obdSetupArchiveMatches(receipt, receipt, "case", submission.put("id", "different-attempt")))
    }

    @Test fun exactMetricReviewPinsCursorEcuAndWindow() {
        val id = UUID.randomUUID().toString()
        fun row(seq: Int, ecu: String) = JSONObject().put("seq", seq).put("request", "0105")
            .put("ecu", ecu).put("protocol", 6).put("observed_at", "2026-12-08T12:00:0${seq}Z")
            .put("raw_reply", "$ecu 03 41 05 82").put("segment", 1)
        val selected = row(2, "7E8")
        val evidence = obdMetricInvestigation(id, id, null, "0105", "7E8", selected,
            listOf(row(1, "7E9"), selected, row(3, "7E8")), emptyList())
        assertEquals("7E8", evidence.target.getString("ecu"))
        assertEquals(selected.getString("observed_at"), evidence.target.getString("window_start"))
        val events = evidence.capture!!.getJSONArray("events")
        assertEquals(1, events.length())
        assertEquals(selected.getString("raw_reply"), events.getJSONObject(0).getString("text"))
    }

    @Test fun cdcUsesRawPayloadAndRejectsOtherCompositeLayouts() {
        val endpoints = listOf(ObdUsbEndpoint(2, 0, 64), ObdUsbEndpoint(2, 0x80, 64))
        assertEquals(ObdUsbProfiles.CDC_ACM, ObdUsbProfiles.cdc(1, listOf(2, 10), 2, endpoints)?.id)
        assertNull(ObdUsbProfiles.cdc(1, listOf(14, 10), 2, endpoints))
        assertArrayEquals(byteArrayOf(0, -62, 1, 0, 0, 0, 8), ObdUsbProfiles.lineCoding(115200))
        val inbox = ObdUsbInbox(ftdi = false)
        inbox.receive(byteArrayOf('O'.code.toByte(), 'K'.code.toByte()))
        assertEquals('O'.code, inbox.poll())
        assertEquals('K'.code, inbox.poll())
    }

    @Test fun udpSendsOneCommandToTheSelectedPeerAndRetainsReplyBytes() = runBlocking<Unit> {
        val loopback = InetAddress.getByName("127.0.0.1")
        DatagramSocket(0, loopback).use { receiver ->
            receiver.soTimeout = 1000
            val connector = ObdUdpConnector("127.0.0.1", receiver.localPort) { socket, destination ->
                assertEquals(loopback, destination)
                assertFalse(socket.isConnected)
            }
            connector.open().use { link ->
                val sent = "0105\r".toByteArray()
                link.write(sent)
                val packet = DatagramPacket(ByteArray(128), 128)
                receiver.receive(packet)
                assertArrayEquals(sent, packet.data.copyOf(packet.length))
                val response = "7E8 03 41 05 82\r>".toByteArray()
                receiver.send(DatagramPacket(response, response.size, packet.socketAddress))
                assertArrayEquals(response, ByteArray(response.size) { link.read().toByte() })
                receiver.soTimeout = 50
                assertThrows(java.net.SocketTimeoutException::class.java) { receiver.receive(packet) }
            }
        }
    }

    @Test fun wifiEndpointMustBeOnLinkAndUnicast() {
        val local = InetAddress.getByName("192.168.0.2")
        fun matches(destination: String, prefix: Int = 24) =
            ObdDrivers.isUnicastOnLink(InetAddress.getByName(destination), local, prefix)
        assertTrue(matches("192.168.0.10"))
        assertTrue(matches("192.168.0.3", 31))
        assertFalse(matches("192.168.0.0"))
        assertFalse(matches("192.168.0.255"))
        assertFalse(matches("192.168.0.2"))
        assertFalse(matches("192.168.1.1"))
    }
}
