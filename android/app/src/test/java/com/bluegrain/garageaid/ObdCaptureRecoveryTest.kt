package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObdCaptureRecoveryTest {
    private val car = ObdVehicle("00000000-0000-0000-0000-000000000001", "Montero", "Mitsubishi-Montero", 2002)
    private fun capture(protocol: String = "A0", failure: String = "Vehicle protocol could not be identified") = JSONObject()
        .put("vehicle", JSONObject().put("reference", car.reference))
        .put("events", JSONArray().put(JSONObject().put("text", "VIN must stay local")))
        .put("acquisition", JSONObject().put("interrupted", true).put("protocol", 3).put("ecu", "486B00")
            .put("failure", failure).put("results", JSONArray().also { rows -> ObdPlan.metrics.forEach {
                rows.put(JSONObject().put("request", it.request).put("status", "not_attempted"))
            } }).put("setup_events", JSONArray()
                .put(JSONObject().put("command", "ATD").put("text", "OK\r").put("complete", true))
                .put(JSONObject().put("command", "0100").put("text", "SEARCHING...\rUNABLE TO CONNECT\r\r").put("complete", true))
                .put(JSONObject().put("command", "ATDPN").put("text", "$protocol\r").put("complete", true))))

    @Test fun realFailureExplainsAdapterReplyAndVehicleFailureAfterReloadWithoutInventingCurrentProtocol() {
        val raw = capture()
        val before = raw.toString()
        val saved = ObdCaptureRecovery(JSONObject(before))
        assertEquals("Adapter could not connect to the vehicle", saved.title)
        assertTrue(saved.explanation.contains("adapter replied"))
        assertTrue(saved.explanation.contains("UNABLE TO CONNECT"))
        assertNull(saved.confirmedProtocol)
        assertEquals("Previously selected ECU 486B00 · protocol 3. Protocol not confirmed for this attempt.", saved.protocolSummary)
        assertEquals("No parameters were read.", saved.parameterSummary)
        assertTrue(saved.recovery.contains("ignition"))
        assertEquals(before, raw.toString())
    }
    @Test fun partialCapturesKeepAttemptCountsAndProtocolConfirmedOnThisAttempt() {
        val raw = capture("A3")
        raw.getJSONObject("acquisition").getJSONArray("results").getJSONObject(0).put("status", "reply_retained_unverified")
        val saved = ObdCaptureRecovery(raw)
        assertEquals(3, saved.confirmedProtocol)
        assertTrue(saved.parameterSummary.startsWith("1 of 24 parameters attempted"))
        assertTrue(saved.protocolSummary.endsWith("Protocol 3 confirmed during this attempt."))
        raw.getJSONObject("acquisition").getJSONArray("setup_events").getJSONObject(2).put("complete", false)
        assertNull(ObdCaptureRecovery(raw).confirmedProtocol)
    }
    @Test fun retryRequiresMatchingCaptureTargetVehicleAndSelectedEcu() {
        val raw = capture()
        assertEquals(ObdEcu(3, "486B00"), obdRetryEcu(raw, "classic|a", "classic|a", car))
        assertNull(obdRetryEcu(raw, null, "classic|a", car)) // Legacy capture has no binding.
        assertNull(obdRetryEcu(raw, "classic|a", "classic|b", car))
        assertNull(obdRetryEcu(raw, "usb|device1", "usb|device2", car))
        assertNull(obdRetryEcu(raw, "classic|a", "classic|a", car.copy(id = "00000000-0000-0000-0000-000000000002")))
        raw.getJSONObject("acquisition").put("failure", "Vehicle protocol changed. Discover ECUs again")
        assertNull(obdRetryEcu(raw, "classic|a", "classic|a", car))
        assertTrue(ObdCaptureRecovery(raw).requiresDiscovery)
        raw.getJSONObject("acquisition").put("failure", "Selected ECU did not provide a complete support reply. Test vehicle connection again")
        assertNull(obdRetryEcu(raw, "classic|a", "classic|a", car))
    }
    @Test fun unassignedRetryKeepsItsOriginalContextWithoutRequiringACar() {
        val raw = capture().put("vehicle", JSONObject().put("reference", "unassigned").put("dataset", "unassigned").put("year", 0))
        assertEquals(ObdEcu(3, "486B00"), obdRetryEcu(raw, "tcp|a", "tcp|a", null))
        assertNull(obdRetryEcu(raw, "tcp|a", "tcp|b", null))
        assertNull(obdRetryEcu(raw, "tcp|a", "tcp|a", car))
        raw.getJSONObject("vehicle").put("reference", car.reference)
        assertNull(obdRetryEcu(raw, "tcp|a", "tcp|a", null))
    }
    @Test fun helpUsesBoundedFactsAndExcludesRawVehicleAndSetupPayloads() {
        val raw = capture(failure = "private failure VIN ".repeat(1000))
        raw.getJSONObject("acquisition").put("ecu", "private ECU VIN ".repeat(1000))
        raw.getJSONObject("acquisition").getJSONArray("setup_events").getJSONObject(0).put("text", "private adapter text")
        val summary = ObdCaptureRecovery(raw).helpSnapshot()
        assertFalse(summary.toString().contains("private failure VIN"))
        assertFalse(summary.toString().contains("private ECU VIN"))
        assertEquals("UNABLE TO CONNECT", summary.getString("vehicle_connection_status"))
        assertFalse(summary.toString().contains("VIN must stay local"))
        assertFalse(summary.toString().contains("private adapter text"))
        assertTrue(summary.toString().length < 2200)
    }
    @Test fun oldCapturesAndCancelledSetupRemainReadableWithoutFalseConnectionClaims() {
        val old = ObdCaptureRecovery(JSONObject().put("events", JSONArray()))
        assertNull(old.confirmedProtocol)
        assertTrue(old.parameterSummary.contains("unavailable"))
        assertTrue(old.protocolSummary.contains("not confirmed"))
        val raw = capture()
        raw.getJSONObject("acquisition").put("failure", JSONObject.NULL).put("setup_events", JSONArray())
        val cancelled = ObdCaptureRecovery(raw)
        assertEquals("Read stopped before completion", cancelled.title)
        assertFalse(cancelled.explanation.contains("adapter replied"))
    }
}
