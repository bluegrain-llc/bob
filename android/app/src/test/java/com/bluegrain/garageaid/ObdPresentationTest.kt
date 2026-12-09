package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObdPresentationTest {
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
