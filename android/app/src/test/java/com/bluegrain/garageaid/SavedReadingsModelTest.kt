package com.bluegrain.garageaid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

class SavedReadingsModelTest {
    private fun event(request: String, text: String, at: String = "2026-12-10T14:00:00Z") = JSONObject()
        .put("request",request).put("protocol",6).put("text",text).put("observed_at",at)
    private fun capture(rows: List<JSONObject>, car: String = "vehicle:one", interrupted: Boolean = false) = JSONObject()
        .put("vehicle",JSONObject().put("reference",car).put("dataset","Mitsubishi-Montero").put("year",2002))
        .put("events",JSONArray(rows)).put("acquisition",JSONObject().put("ecu","7E8").put("interrupted",interrupted))
    private fun snapshot(at: String = "2026-12-10T14:00:00Z",car: String = "vehicle:one") =
        SavedReadingsModel.snapshot(at+car,capture(listOf(event("0105","7E8 03 41 05 7E",at)),car))
    private fun decoder(): ObdDecoder {
        val root = File("src/main/assets/obd")
        return ObdDecoder(JSONObject(File(root,"review.json").readText()),JSONObject(File(root,"default.json").readText()))
    }
    @Test fun originalIdentityAndTimesComeFromCaptureAndAreNotMutated() {
        val raw = capture(listOf(event("0105","", "2026-12-10T14:00:05Z"),event("010C","", "2026-12-10T14:00:00Z")))
        val before = raw.toString()
        val saved = SavedReadingsModel.snapshot("one",raw)
        assertEquals("Mitsubishi Montero",saved.carName); assertEquals(2002,saved.year)
        assertEquals("vehicle:one",saved.car); assertEquals(Instant.parse("2026-12-10T14:00:00Z").toEpochMilli(),saved.time)
        assertEquals(before,raw.toString())
        assertEquals("Unassigned car",SavedReadingsModel.snapshot("two",capture(emptyList(),"unassigned")).carName)
        assertNull(SavedReadingsModel.snapshot("three",capture(emptyList())).time)
        assertEquals("",SavedReadingsModel.date(null))
        assertEquals("",SavedReadingsModel.group(null))
    }
    @Test fun corruptAndLegacyCapturesRemainVisibleWithUnknownState() {
        assertEquals("unavailable",SavedReadingsModel.snapshot("bad",null).state)
        for(raw in listOf(JSONObject(), JSONObject().put("events",JSONArray().put("invalid")),
            JSONObject().put("events",JSONArray().put(JSONObject().put("request","03"))))) {
            val before = raw.toString()
            val record = SavedReadingsModel.snapshot("malformed",raw)
            assertEquals("unavailable",record.state)
            assertNull(record.document)
            assertEquals(before,raw.toString())
        }
        val legacy = capture(emptyList()).apply { remove("acquisition") }
        assertEquals("unknown",SavedReadingsModel.snapshot("old",legacy).state)
        assertEquals(2,SavedReadingsModel.sorted(listOf(SavedReadingsModel.snapshot("bad",null),snapshot())).size)
    }
    @Test fun zeroCodesRequiresACompleteExactEcuReply() {
        assertEquals("No stored codes reported",SavedReadingsModel.snapshot("ok",capture(listOf(event("03","7E8 02 43 00")))).summary)
        for(text in listOf("NO DATA","7E9 02 43 00","7E8 04 43 02 01 71","7E8 02 43 00\rSTOPPED"))
            assertFalse(text,SavedReadingsModel.snapshot("bad",capture(listOf(event("03",text)))).summary.contains("No stored codes"))
        assertEquals("1 stored code",SavedReadingsModel.snapshot("one",capture(listOf(event("03","7E8 04 43 01 01 71")))).summary)
    }
    @Test fun filtersCombineCarTypeStateAndInclusiveLocalDates() {
        val record = snapshot("2026-12-10T01:00:00Z")
        val today = LocalDate.of(2026,12,9); val zone = ZoneId.of("America/Santo_Domingo")
        assertTrue(SavedReadingsFilter("vehicle:one","SNAPSHOT","today","saved").matches(record,today,zone))
        assertFalse(SavedReadingsFilter(kind = "RECORDING").matches(record,today,zone))
        assertFalse(SavedReadingsFilter(car = "unassigned").matches(record,today,zone))
        assertTrue(SavedReadingsFilter(period = "week").matches(snapshot("2026-12-04T01:00:00Z"),today,zone))
        assertFalse(SavedReadingsFilter(period = "week").matches(snapshot("2026-12-03T01:00:00Z"),today,zone))
        assertFalse(SavedReadingsFilter(period = "today").matches(record.copy(time = null),today,zone))
    }
    @Test fun comparisonNeverPairsUnassignedDifferentCarsTypesOrLaterReadings() {
        val selected = snapshot(); val earlier = snapshot("2026-12-09T14:00:00Z")
        val candidates = listOf(selected,earlier,snapshot("2026-12-11T14:00:00Z"),snapshot("2026-12-08T14:00:00Z","vehicle:two"),earlier.copy(id="recording",kind=SavedReadingKind.RECORDING))
        assertEquals(listOf(earlier),SavedReadingsModel.comparisons(selected,candidates))
        assertTrue(SavedReadingsModel.comparisons(selected.copy(car="unassigned"),candidates).isEmpty())
    }
    @Test fun snapshotDecodingKeepsEcusAndRejectsMalformedErrorAndDuplicateReplies() {
        val raw = capture(listOf(event("0105","7E8 03 41 05 7E\r7E9 03 41 05 64")))
        val before = raw.toString()
        val rows = SavedReadingsModel.snapshotSignals(raw,decoder())
        assertEquals(listOf("7E8","7E9"),rows.map { it.getString("ecu") })
        assertEquals(listOf(86.0,60.0),rows.map { it.getJSONObject("reading").getDouble("value") })
        assertEquals(before,raw.toString())
        for(text in listOf("7E8 03 41 05 7E\rSTOPPED","7E8 02 41 05","7E8 03 41 05 7E\r7E8 03 41 05 64"))
            assertTrue(text,SavedReadingsModel.snapshotSignals(capture(listOf(event("0105",text))),decoder()).isEmpty())
    }
    @Test fun recordingSummaryUsesOriginalCarAndActualServiceOwnership() {
        val session = JSONObject().put("id","stream").put("state","monitoring").put("observations",22)
            .put("vehicle",JSONObject().put("id","one").put("name","Original name").put("year",2002))
            .put("first",event("0105",""));
        assertEquals("recording",SavedReadingsModel.recording(session,"stream").state)
        assertEquals("interrupted",SavedReadingsModel.recording(session,null).state)
        session.put("state","stopped")
        val saved = SavedReadingsModel.recording(session,null)
        assertEquals("saved",saved.state); assertEquals("Original name",saved.carName); assertEquals("vehicle:one",saved.car)
    }

    @Test fun recordingUsesSessionBoundsAndFormatsBothInTheLocalZone() {
        val session = JSONObject().put("id", "stream").put("state", "stopped")
            .put("started_at", "2026-12-11T03:58:00Z").put("ended_at", "2026-12-11T04:01:00Z")
            .put("first", event("010C", "", "2026-12-11T03:59:00Z"))
            .put("last", event("010C", "", "2026-12-11T04:00:00Z"))
        val originalZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Santo_Domingo"))
            val record = SavedReadingsModel.recording(session, null)
            assertEquals("Dec 10, 2026 · 23:58:00", SavedReadingsModel.date(record.time))
            assertEquals("Dec 11, 2026 · 00:01:00", SavedReadingsModel.date(record.end))
            val legacy = SavedReadingsModel.recording(session.apply { remove("started_at"); remove("ended_at") }, null)
            assertEquals("Dec 10, 2026 · 23:59:00", SavedReadingsModel.date(legacy.time))
            assertEquals("Dec 11, 2026 · 00:00:00", SavedReadingsModel.date(legacy.end))
        } finally {
            TimeZone.setDefault(originalZone)
        }
    }
}
