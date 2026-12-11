package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObdPresentationTest {
    @Test fun graphSelectionUsesTheInsetAndKeepsNearbyTimestampsDistinct() {
        val first = 1_800_000_000_000L
        val last = first + 120_000
        val times = listOf(first, first + 3_000, last)
        assertEquals(0, ObdPresentation.nearestTimestampIndex(times, first, last, 5f, 300f, 5f))
        assertEquals(1, ObdPresentation.nearestTimestampIndex(times, first, last, 12.25f, 300f, 5f))
        assertEquals(2, ObdPresentation.nearestTimestampIndex(times, first, last, 295f, 300f, 5f))
    }

    private fun row(time: Int) = JSONObject().put("observed_at","2026-12-08T12:00:%02dZ".format(time))
        .put("reading",JSONObject().put("value",90))

    @Test fun missingSegmentDoesNotCrashOrInventContinuity() {
        val first=row(0); val second=row(1)
        assertFalse(ObdPresentation.connected(first,second))
        first.put("segment",1)
        assertFalse(ObdPresentation.connected(first,second))
        second.put("segment",1)
        assertTrue(ObdPresentation.connected(first,second))
        second.put("segment",2)
        assertFalse(ObdPresentation.connected(first,second))
        second.put("segment",JSONObject.NULL)
        assertFalse(ObdPresentation.connected(first,second))
    }

    @Test fun selectedMismatchRemainsHeldOutsideTheCurrentWindow() {
        val sample=row(0)
        val mismatch=JSONArray().put(JSONObject().put("seq",1).put("status","decoder_mismatch"))
        assertEquals("Held for review",ObdPresentation.selectedValue(sample,false,mismatch))
        assertEquals("Held for review",ObdPresentation.selectedValue(sample,true,JSONArray()))
        assertEquals("90",ObdPresentation.selectedValue(sample,false,JSONArray()))
        assertEquals(90,sample.getJSONObject("reading").getInt("value"))
    }
}
