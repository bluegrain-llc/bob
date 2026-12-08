package com.bluegrain.garageaid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ObdDecoderTest {
    private val root=File("src/main/assets/obd")
    private val review=JSONObject(File(root,"review.json").readText())
    private val source=JSONObject(File(root,"default.json").readText())
    private val decoder=ObdDecoder(review,source)
    @Test fun knownReadingsAndNullPoliciesRemainDistinct() {
        assertEquals(90.0,decoder.decode("0105",listOf(0x41,5,130)).getDouble("value"),0.0)
        assertEquals(800.0,decoder.decode("010C",listOf(0x41,12,12,128)).getDouble("value"),0.0)
        assertTrue(decoder.decode("010C",listOf(0x41,12,255,255)).isNull("value"))
        assertTrue(decoder.decode("010C",listOf(0x41,12,12,128)).getBoolean("source_review_required"))
        assertEquals(-100.0,decoder.decode("0106",listOf(0x41,6,0)).getDouble("value"),0.0)
    }
    @Test fun everyReviewedMetricMatchesItsIndependentReferenceAwayFromSentinels() {
        val rows=review.getJSONArray("metrics")
        assertEquals(24,rows.length())
        for(i in 0 until rows.length()) {
            val row=rows.getJSONObject(i); val width=row.getInt("byte_width"); val id=row.getString("id")
            for(raw in listOf(1,100,if(width==1)200 else 10000)) {
                val data=if(width==1) listOf(raw) else listOf(raw/256,raw%256)
                val result=decoder.decode(id,listOf(0x41,id.drop(2).toInt(16))+data)
                val rule=row.getJSONObject("reference_arithmetic")
                val expected=raw*rule.getDouble("mul")/rule.getDouble("div")+rule.getDouble("add")
                if(!result.isNull("value")) assertEquals(id,expected,result.getDouble("value"),0.0000001)
            }
        }
    }
    @Test(expected=IllegalArgumentException::class) fun mismatchedPidCannotDecode() { decoder.decode("0105",listOf(0x41,12,90)) }
}
