package com.bluegrain.garageaid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObdEvidenceComparisonTest {
    private fun sample() = JSONObject("""{"request":"0105","ecu":"7E8","protocol":6,"decoder_version":"review-v1","observed_at":"2026-12-08T12:00:00Z","reading":{"status":"decoded","value":90,"unit":"celsius"}}""")
    @Test fun definitionsProtocolAndFullEcuMustMatch() {
        assertEquals(1, ObdEvidenceComparison.pairs(listOf(sample()), listOf(sample())).size)
        for ((key, value) in listOf("request" to "010C", "ecu" to "7E9", "protocol" to 8, "decoder_version" to "other")) {
            assertTrue(ObdEvidenceComparison.pairs(listOf(sample()), listOf(sample().put(key, value))).isEmpty())
        }
        assertTrue(ObdEvidenceComparison.pairs(listOf(sample()), listOf(sample().apply { getJSONObject("reading").put("unit", "fahrenheit") })).isEmpty())
    }
    @Test fun missingValuesAndUnknownSourcesAreNotComparable() {
        for (row in listOf(sample().apply { remove("decoder_version") }, sample().apply { getJSONObject("reading").put("value", JSONObject.NULL) }, sample().apply { getJSONObject("reading").put("status", "source_null") })) {
            assertTrue(ObdEvidenceComparison.pairs(listOf(sample()), listOf(row)).isEmpty())
        }
    }
}
