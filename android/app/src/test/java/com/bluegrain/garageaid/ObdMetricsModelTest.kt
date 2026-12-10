package com.bluegrain.garageaid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObdMetricsModelTest {
    private fun row(seq: Long, request: String = "0105", ecu: String? = "7E8", value: Double? = 90.0) = JSONObject()
        .put("seq",seq).put("request",request).put("ecu",ecu ?: JSONObject.NULL).put("segment",1)
        .put("observed_at","2026-12-09T12:00:%02dZ".format(seq))
        .put("reading",JSONObject().put("value",value ?: JSONObject.NULL).put("status",if(value == null) "source_null" else "decoded"))
    private fun support(seq: Long, request: String, reply: String, segment: Int = 1) = JSONObject().put("seq",seq)
        .put("status","support_evidence").put("protocol",6).put("segment",segment).put("request",request).put("raw_reply",reply)

    @Test fun reorderingPreservesMembershipAndValidatesSavedSelection() {
        assertEquals(listOf("0105","010C"),ObdMetricsModel.selection(listOf("0105","BAD","010C","0105")))
        assertEquals(listOf("010C","0105","0142"),ObdMetricsModel.move(listOf("0105","010C","0142"),"010C",0))
        assertEquals(listOf("010C","0142","0105"),ObdMetricsModel.move(listOf("0105","010C","0142"),"0105",99))
        assertEquals(listOf("0105"),ObdMetricsModel.move(listOf("0105"),"0142",0))
    }
    @Test fun historicalValuesUseOnlyPriorRealSamplesAndKeepSourceTime() {
        val rows = listOf(row(1,value=40.0),row(2,"010C",value=1200.0),row(3,value=50.0))
        val value = ObdMetricsModel.current(ObdMetricTrace("0105","7E8"),rows,rows[1],false,emptyMap())
        assertEquals(40.0,value.value!!,0.0)
        assertEquals(1,value.row!!.getInt("seq"))
        assertNull(ObdMetricsModel.current(ObdMetricTrace("010C","7E8"),rows,rows[0],false,emptyMap()).value)
    }
    @Test fun nullFailureAndConnectionGapNeverBecomeZeroOrReuseAnEarlierReading() {
        val trace = ObdMetricTrace("0105","7E8")
        val first = row(1,value=80.0)
        val failed = row(2,value=null)
        assertNull(ObdMetricsModel.current(trace,listOf(first,failed),null,false,emptyMap()).value)
        val gap = JSONObject().put("seq",3).put("status","connection_gap").put("observed_at","2026-12-09T12:00:03Z")
        assertNull(ObdMetricsModel.current(trace,listOf(first,gap),null,false,emptyMap()).value)
        assertEquals(80.0,ObdMetricsModel.current(trace,listOf(first,gap),first,false,emptyMap()).value!!,0.0)
        assertNull(ObdMetricsModel.current(trace,listOf(first),null,true,emptyMap()).value)
    }
    @Test fun respondersAreNeverMergedAndUnknownSupportStaysUnknown() {
        val evidence = listOf(support(1,"0100","7E8 06 41 00 08 10 00 00\r7E9 06 41 00 00 00 00 01"))
        val supported = ObdMetricsModel.support(evidence)
        assertEquals(true,supported["0105"]!!["7E8"])
        assertNull(supported["0142"]!!["7E9"])
        assertEquals(false,supported["0142"]!!["7E8"])
        assertEquals("Support unknown",ObdMetricsModel.availability("0142",supported,emptyList()))
        val rows = listOf(row(1,ecu="7E8",value=90.0),row(2,ecu="7E9",value=70.0))
        assertEquals(2,ObdMetricsModel.traces(listOf("0105"),rows,supported).size)
        assertEquals(90.0,ObdMetricsModel.current(ObdMetricTrace("0105","7E8"),rows,null,false,supported).value!!,0.0)
    }
    @Test fun oldConnectionSupportCannotCertifyNewConnection() {
        val evidence = listOf(support(1,"0100","7E8 06 41 00 08 10 00 00"),support(5,"0100","7E8 06 41 00 00 00 00 00",segment=2))
        val supported = ObdMetricsModel.support(evidence)
        assertEquals(false,supported["0105"]!!["7E8"])
        assertEquals(true,ObdMetricsModel.support(evidence.filter { it.optLong("seq") < 5 })["0105"]!!["7E8"])
    }
    @Test fun graphsRespectGapsNullRepliesSegmentsAndResponderIdentity() {
        val a=row(1);val b=row(4)
        assertTrue(ObdMetricsModel.connected(a,b,listOf(a,b)))
        assertFalse(ObdMetricsModel.connected(a,b,listOf(a,row(2,value=null),b)))
        assertTrue(ObdMetricsModel.connected(a,b,listOf(a,row(2,ecu="7E9",value=null),b)))
        assertFalse(ObdMetricsModel.connected(a,b.put("segment",2),listOf(a,b)))
        assertFalse(ObdMetricsModel.connected(a,row(4,ecu="7E9"),emptyList()))
    }
}
