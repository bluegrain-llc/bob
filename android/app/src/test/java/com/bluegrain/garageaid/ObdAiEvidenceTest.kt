package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObdAiEvidenceTest {
    private fun sample(seq: Long, value: Int = 90) = JSONObject()
        .put("seq",seq).put("request","0105").put("ecu","7E8").put("protocol",6)
        .put("decoder_version","source-v1").put("observed_at","2026-12-08T12:00:00Z")
        .put("raw_reply","7E8 03 41 05 82")
        .put("reading",JSONObject().put("status","decoded").put("value",value).put("unit","celsius"))

    @Test fun scriptWireBytesStayPrivateWithoutLosingNormalizationProvenance() {
        val original = sample(1).put("adapter_evidence",JSONObject().put("normalized",true)
            .put("source_sha256","a".repeat(64)).put("wire_reply_base64","AAEC").put("wire_command_base64","BA=="))
        val projected = ObdAiEvidence.sample(original)
        assertFalse(projected.has("raw_reply"))
        val evidence = projected.getJSONObject("adapter_evidence")
        assertTrue(evidence.getBoolean("normalized")); assertEquals("a".repeat(64),evidence.getString("source_sha256"))
        assertFalse(evidence.has("wire_reply_base64")); assertFalse(evidence.has("wire_command_base64"))
        assertEquals("AAEC",original.getJSONObject("adapter_evidence").getString("wire_reply_base64"))
    }

    @Test fun omittedMismatchStillHoldsTheWholeDisplayedWindow() {
        val rows = (1L..600L).map { sample(it) }
        val checks = JSONArray().put(JSONObject().put("seq",1).put("status","decoder_mismatch"))
        val data = ObdAiEvidence.window(rows,checks)
        assertEquals(40,data.getJSONArray("samples").length())
        assertEquals(561,data.getJSONArray("samples").getJSONObject(0).getInt("seq"))
        assertTrue(data.getBoolean("truncated"))
        assertTrue(data.getBoolean("window_has_decoder_mismatch"))
        assertEquals(1,data.getJSONObject("verification_counts").getInt("decoder_mismatch"))
        assertEquals(0,data.getJSONArray("checks").length())
        assertEquals(1,data.getInt("window_first_seq"))
        assertEquals(600,data.getInt("window_last_seq"))
        assertFalse(data.toString().contains("raw_reply"))
        assertTrue(rows.first().has("raw_reply"))
    }

    @Test fun comparisonCarriesBothExactObservationsAndRejectsUnsupportedConclusions() {
        val data = ObdAiEvidence.comparison(listOf(sample(1,80)),listOf(sample(50,90)),false)
        val pair = data.getJSONArray("pairs").getJSONObject(0)
        assertEquals(80,pair.getJSONObject("before").getJSONObject("reading").getInt("value"))
        assertEquals(90,pair.getJSONObject("after").getJSONObject("reading").getInt("value"))
        assertFalse(data.getBoolean("operating_conditions_matched"))
        assertFalse(data.getBoolean("repair_improvement_established"))
        assertFalse(data.toString().contains("raw_reply"))
        assertEquals("held_for_decoder_review",ObdAiEvidence.comparison(listOf(sample(1)),listOf(sample(2)),true).getString("status"))
        assertEquals(0,ObdAiEvidence.comparison(listOf(sample(1)),listOf(sample(2).put("ecu","7E9")),false).getInt("pair_count"))
    }

    @Test fun importedComparisonObservationsStayWithinTheConversationBudget() {
        val before = ObdPlan.metrics.take(12).mapIndexed { index, metric ->
            sample(index+1L).put("request",metric.request).put("notes","x".repeat(5_000))
        }
        val after = before.map { JSONObject(it.toString()).put("seq",it.getLong("seq")+20) }
        val original = before.map { it.toString() } + after.map { it.toString() }
        val comparison = ObdAiEvidence.comparison(before,after,false)
        assertEquals(12,comparison.getInt("pair_count"))
        assertTrue(comparison.getBoolean("truncated"))
        assertTrue(comparison.getJSONArray("pairs").length() in 1..11)
        assertTrue(comparison.toString().toByteArray().size <= 24_000)
        val context = ObdAiEvidence.window(after,JSONArray()).put("comparison",comparison)
        assertTrue(context.toString().toByteArray().size < 100_000)
        val pair = comparison.getJSONArray("pairs").getJSONObject(0)
        assertEquals(before.first().getLong("seq"),pair.getJSONObject("before").getLong("seq"))
        assertEquals(after.first().getLong("seq"),pair.getJSONObject("after").getLong("seq"))
        assertEquals(original,before.map { it.toString() } + after.map { it.toString() })
    }

    @Test fun captureContextPreservesDisplayedFactsAndInterpretationGates() {
        val row = JSONObject().put("reply",JSONObject().put("ecu","7E8").put("raw","private raw"))
            .put("status","decoded_source_candidate").put("source_integrity_verified",false)
            .put("same_address_stream_complete",false).put("selected_value",JSONObject.NULL)
            .put("support",JSONObject().put("status","not_established"))
            .put("interpretation",JSONObject().put("MIL_commanded_on",true).put("codes",JSONArray().put("P0300")))
        val summary = ObdAiEvidence.captureAnalysis(JSONObject().put("request","03").put("results",JSONArray().put(row)).put("next_message_offset",20))
        val result = summary.getJSONArray("results").getJSONObject(0)
        assertEquals("7E8",result.getString("ecu"))
        assertEquals("P0300",result.getJSONObject("interpretation").getJSONArray("codes").getString(0))
        assertFalse(result.getBoolean("source_integrity_verified"))
        assertFalse(result.getBoolean("same_address_stream_complete"))
        assertTrue(result.isNull("selected_value"))
        assertEquals("not_established",result.getJSONObject("support").getString("status"))
        assertEquals(20,summary.getInt("next_message_offset"))
        assertFalse(summary.toString().contains("private raw"))
    }

    @Test fun oversizedEvidenceIsExplicitlyTruncated() {
        val row = JSONObject().put("interpretation",JSONObject().put("long", "x".repeat(9000)))
        val summary = ObdAiEvidence.captureAnalysis(JSONObject().put("results",JSONArray().put(row)))
        assertTrue(summary.getBoolean("truncated"))
        assertEquals(1,summary.getInt("result_count"))
        assertEquals(0,summary.getJSONArray("results").length())
    }

    @Test fun syncedAnalysisFitsTheWholeViewWithoutChangingLocalEvidence() {
        val rows = JSONArray().put(JSONObject().put("interpretation",JSONObject().put("notes","x".repeat(100))))
            .put(JSONObject().put("interpretation",JSONObject().put("notes","x".repeat(7_700))))
        val analysis = ObdAiEvidence.captureAnalysis(JSONObject().put("request","03").put("observed_at","2026-12-08T12:00:00Z").put("results",rows))
        assertEquals(2,analysis.getJSONArray("results").length())
        val selection = JSONObject().put("capture_id","a".repeat(64)).put("event_index",4).put("message_offset",0)
            .put("selected_ecu","7E8").put("status","analyzed_saved_reply").put("analysis",analysis)
        val view = JSONObject().put("id",java.util.UUID.randomUUID().toString()).put("session_id",java.util.UUID.randomUUID().toString())
            .put("dialog",java.util.UUID.randomUUID().toString()).put("revision",1_800_000_000_000L).put("format","graph")
            .put("requests",JSONArray(List(24) { "0105" })).put("lens","FAULTS").put("audience","mechanic").put("capture_selection",selection)
        val original = view.toString()
        assertTrue(original.toByteArray().size > 8_192)
        val synced = ObdAiEvidence.syncedView(view)
        assertTrue(synced.toString().toByteArray().size <= 8_192)
        val retained = synced.getJSONObject("capture_selection")
        assertEquals(selection.getString("capture_id"),retained.getString("capture_id"))
        assertEquals(4,retained.getInt("event_index"))
        assertTrue(retained.getJSONObject("analysis").getBoolean("truncated"))
        assertEquals(2,retained.getJSONObject("analysis").getInt("result_count"))
        assertEquals(1,retained.getJSONObject("analysis").getJSONArray("results").length())
        assertEquals(original,view.toString())
    }
}
