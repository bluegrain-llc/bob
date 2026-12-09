package com.bluegrain.garageaid

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObdSyncPayloadTest {
    private fun sample(seq: Long) = JSONObject().put("seq",seq).put("observed_at","2026-12-08T12:00:00Z")
        .put("status","interrupted").put("raw_reply","\u0001".repeat(65_536))
        .put("adapter_evidence",JSONObject().put("wire_reply_base64",java.util.Base64.getEncoder().encodeToString(ByteArray(65_536) { 1 })))

    @Test fun largeRetainedFailuresTransferCompletelyInByteBoundedBatches() {
        val original = (1L..12L).map(::sample)
        val sent = mutableListOf<String>()
        var after = 0L
        while (after < 12) {
            val batch = ObdSyncPayload.rows(original.asSequence().filter { it.getLong("seq")>after })
            assertTrue(batch.length() in 1..49)
            assertTrue(batch.toString().toByteArray().size <= ObdSyncPayload.SAMPLE_BATCH_BYTES)
            for (i in 0 until batch.length()) sent += batch.getJSONObject(i).toString()
            after = batch.getJSONObject(batch.length()-1).getLong("seq")
        }
        assertEquals(original.map { it.toString() },sent)
    }

    @Test fun historicalPagesRetainEverySampleAndCheckPastTheLatest600() = runBlocking {
        val retained = mutableSetOf<Long>()
        val checks = mutableSetOf<Long>()
        val cursors = mutableListOf<Long?>()
        syncObdHistory(null,false,load={ before ->
            val last=(before?.minus(1) ?: 1300).coerceAtMost(1300)
            val first=(last-599).coerceAtLeast(1)
            val rows=if(last<1) emptyList() else (first..last).map { JSONObject().put("seq",it) }
            JSONObject().put("samples",JSONArray(rows)).put("checks",JSONArray(rows))
        },known={ it in retained },retain={ page ->
            for(i in 0 until page.getJSONArray("samples").length()) retained += page.getJSONArray("samples").getJSONObject(i).getLong("seq")
            for(i in 0 until page.getJSONArray("checks").length()) checks += page.getJSONArray("checks").getJSONObject(i).getLong("seq")
        },checkpoint={ cursors += it })
        assertEquals((1L..1300L).toSet(),retained)
        assertEquals(retained,checks)
        assertEquals(listOf(701L,101L,null),cursors)
    }

    @Test fun interruptedByteBoundedHistoryResumesFromItsDurableCursor() = runBlocking {
        val retained=mutableSetOf<Long>()
        var cursor: Long?=null
        var fail=true
        val load: suspend (Long?) -> JSONObject = { before ->
            if(before==3L && fail) error("Temporary transport failure")
            val seq=before?.minus(1) ?: 3L
            JSONObject().put("samples",JSONArray().put(JSONObject().put("seq",seq)))
                .put("next_before_seq",if(seq>1) seq else JSONObject.NULL)
        }
        val retain: (JSONObject)->Unit = { retained += it.getJSONArray("samples").getJSONObject(0).getLong("seq") }
        try { syncObdHistory(cursor,false,load,{it in retained},retain,{cursor=it}); fail("Expected transport failure") }
        catch(_: IllegalStateException) { }
        assertEquals(3L,cursor)
        fail=false
        syncObdHistory(cursor,false,load,{it in retained},retain,{cursor=it})
        assertEquals(setOf(1L,2L,3L),retained)
        assertNull(cursor)
    }

    @Test fun nonAdvancingHistoryCursorIsRejectedBeforeItCanLoop() {
        try {
            ObdSyncPayload.nextBefore(JSONObject().put("samples",JSONArray()).put("next_before_seq",20),20)
            fail("Expected invalid cursor rejection")
        } catch(_: IllegalArgumentException) { }
    }

    @Test fun budgetPauseRetainsItsHistoryCursorBeforeTheNextAttempt() = runBlocking {
        val retained=mutableSetOf<Long>()
        var cursor: Long?=null
        var remaining=1
        val load: suspend (Long?) -> JSONObject = { before ->
            remaining--
            val seq=before?.minus(1) ?: 3L
            JSONObject().put("samples",JSONArray().put(JSONObject().put("seq",seq)))
                .put("next_before_seq",if(seq>1) seq else JSONObject.NULL)
        }
        val retain: (JSONObject)->Unit = { retained += it.getJSONArray("samples").getJSONObject(0).getLong("seq") }
        assertFalse(syncObdHistory(cursor,false,load,{it in retained},retain,{cursor=it},{remaining>0}))
        assertEquals(setOf(3L),retained)
        assertEquals(3L,cursor)
        remaining=2
        assertTrue(syncObdHistory(cursor,false,load,{it in retained},retain,{cursor=it},{remaining>0}))
        assertEquals(setOf(1L,2L,3L),retained)
        assertNull(cursor)
    }
}
