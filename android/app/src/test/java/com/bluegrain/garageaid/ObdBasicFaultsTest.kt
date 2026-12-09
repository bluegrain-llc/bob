package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class ObdBasicFaultsTest {
    private fun decode(text: String, protocol: Int = 6, request: String = "03", address: String = "7E8") =
        ObdBasicFaults.decode(ObdEvent("2026-12-08T00:00:00Z", protocol, request, text), ObdEcu(protocol, address))
    @Test fun canCountAndLegacySlotsHaveDifferentCompleteness() {
        val can = decode("7E8 06 43 02 01 33 D0 16\r")
        assertEquals("[\"P0133\",\"U1016\"]", can.getJSONArray("codes").toString())
        assertTrue(can.getBoolean("complete_reply"))
        assertFalse(can.getBoolean("complete_vehicle_inventory"))
        val legacy = decode("48 6B 10 43 01 33 00 00 00 00 AA\r", 3, address = "486B10")
        assertEquals("[\"P0133\"]", legacy.getJSONArray("codes").toString())
        assertFalse(legacy.getBoolean("complete_reply"))
        assertFalse(legacy.getBoolean("legacy_checksum_verified"))
        assertEquals("[]", decode("7E8 02 43 00\r").getJSONArray("codes").toString())
    }
    @Test fun missingNegativeMalformedAndIncompleteAreNeverZeroFaults() {
        val cases = listOf("NO DATA\r", "7E8 03 7F 03 78\r", "7E8 03 7F 03 11\r",
            "7E8 04 43 02 01 33\r", "7E8 04 43 01 00 00\r", "7E9 02 43 00\r",
            "7E8 10 0A 43 04 01 33 01 71\r7E8 21 02 00 03 00 00 00 00\r",
            "7E8 02 43 00\r7E8 02 43 00\r", "7E8 02 43 00\rSTOPPED\r")
        for (text in cases) {
            val result = decode(text)
            assertTrue(text, result.isNull("codes"))
            assertFalse(text, result.getBoolean("complete_reply"))
        }
        assertEquals("response_pending", decode(cases[1]).getString("status"))
        assertEquals("negative_response", decode(cases[2]).getString("status"))
    }
    @Test fun pendingAndPermanentStaySeparateAndDoNotBorrowAnotherEcusCodes() {
        val pending = decode("7E8 04 47 01 01 71\r7E9 04 47 01 01 33\r", request = "07")
        assertEquals("pending", pending.getString("kind"))
        assertEquals("[\"P0171\"]", pending.getJSONArray("codes").toString())
        assertEquals("permanent", decode("7E8 02 4A 00\r", request = "0A").getString("kind"))
        assertEquals("layout_not_reviewed", decode("48 6B 10 4A 00 00 00 00 00 00 AA\r", 3, "0A", "486B10").getString("status"))
    }
}
