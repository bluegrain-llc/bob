package com.bluegrain.garageaid

import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

class ObdReportTest {
    private fun capture() = JSONObject("""{"schema_version":1,"origin":"local_reader_unverified","vehicle":{"reference":"car","dataset":"Ford-F-150","year":2000},"adapter":"USB unverified","events":[],"acquisition":{"protocol":null,"ecu":null,"interrupted":true,"setup_events":[{"command":"0100","text":"7E8 06","complete":false}],"results":[]}}""")
    private fun claims() = JSONObject("""{"evidence_origin":"unknown","operation":"discovery","symptom":"detached","expected":"reply","observed_behavior":"partial","engine":"","transmission":"","controller":""}""")
    private fun version() = JSONObject().put("app_version","test").put("reader_sha256","a".repeat(64)).put("source_review_sha256","b".repeat(64))
    @Test fun failedAndUncertainSubmissionRetainsExactDraftAcrossReopenAndExplicitRetry() = runBlocking {
        val dir=Files.createTempDirectory("report-test").toFile()
        try {
            val store=ObdReportStore(dir);val raw=capture();val report=store.create(raw,claims(),version());raw.put("adapter","changed after draft")
            var sends=0;var sent=""
            try { store.submit(report) { sends++;sent=it.toString();throw IOException("offline") };fail() } catch (_:IOException) { }
            val reopened=ObdReportStore(dir);val saved=reopened.reports().single();assertEquals(report.toString(),saved.toString());assertNull(reopened.receipt(saved.getString("id")))
            assertEquals("USB unverified",saved.getJSONObject("capture").getString("adapter"))
            reopened.submit(saved) { sends++;assertEquals(sent,it.toString());JSONObject().put("id",it.getString("id")) }
            assertEquals(2,sends);assertEquals(saved.getString("id"),ObdReportStore(dir).receipt(saved.getString("id"))!!.getString("id"))
            assertEquals(saved.toString(),ObdReportStore(dir).reports().single().toString())
        } finally { dir.deleteRecursively() }
    }
    @Test fun cancelledSubmissionAndWrongReceiptNeverAcknowledgeOrDeleteDraft() = runBlocking {
        val dir=Files.createTempDirectory("report-test").toFile()
        try {
            val store=ObdReportStore(dir);val report=store.create(capture(),claims(),version());val id=report.getString("id")
            val entered=CompletableDeferred<Unit>();val job=launch { store.submit(report) { entered.complete(Unit);awaitCancellation() } }
            withTimeout(1000) { entered.await() };job.cancelAndJoin();assertEquals(id,store.reports().single().getString("id"));assertNull(store.receipt(id))
            try {store.submit(report){JSONObject().put("id",UUID.randomUUID().toString())};fail()} catch (_:IllegalArgumentException) { }
            assertNull(store.receipt(id));assertTrue(File(dir,"$id.json").isFile)
        } finally { dir.deleteRecursively() }
    }
    @Test fun pendingOutcomeSurvivesLostResponseAndRetryDoesNotReplaceItsClaims() = runBlocking {
        val dir=Files.createTempDirectory("report-test").toFile()
        try {
            val store=ObdReportStore(dir);val report=store.create(capture(),claims(),version());val id=report.getString("id");var exact=""
            try { store.submitOutcome(id,"failed","note") { exact=it.toString();throw IOException("response lost") };fail() } catch (_:IOException) { }
            val reopened=ObdReportStore(dir);assertEquals(exact,reopened.pendingOutcome(id)!!.toString())
            reopened.submitOutcome(id,"worked","new input must not alter pending") { assertEquals(exact,it.toString());JSONObject().put("status","user_outcome_recorded_unverified").put("scope",JSONObject().put("report_id",id)) }
            assertNull(reopened.pendingOutcome(id));assertEquals(1,dir.listFiles()!!.count{it.name.endsWith(".sent")});assertTrue(File(dir,"$id.json").isFile)
        } finally { dir.deleteRecursively() }
    }
    @Test fun outcomeHistoryPreviewCannotBeRenderedUnderAnotherReport() {
        val first=UUID.randomUUID().toString();val next=UUID.randomUUID().toString()
        val preview=ObdReportPreview(first,"outcomes for first")
        assertEquals("outcomes for first",preview.forReport(first))
        assertNull(preview.forReport(next));assertNull(preview.forReport(""))
    }
    @Test fun olderDraftsRemainReachableThroughBoundedLocalPages() {
        val dir=Files.createTempDirectory("report-test").toFile()
        try {
            val store=ObdReportStore(dir)
            repeat(21){store.create(capture(),claims(),version())}
            val first=store.reports(0);val second=store.reports(1)
            assertEquals(20,first.size);assertEquals(1,second.size)
            assertEquals(21,(first+second).map{it.getString("id")}.toSet().size)
            assertTrue(store.reports(2).isEmpty());assertEquals(21,dir.listFiles()!!.count{it.name.endsWith(".json")})
        } finally {dir.deleteRecursively()}
    }
    @Test fun corruptOrOversizedDraftFailsVisiblyAndSeparateDirectoriesNeverMix() {
        val root=Files.createTempDirectory("report-test").toFile()
        try {
            val alice=ObdReportStore(File(root,"alice"));val bob=ObdReportStore(File(root,"bob"));val report=alice.create(capture(),claims(),version());assertTrue(bob.reports().isEmpty())
            val file=File(root,"alice/${report.getString("id")}.json");file.writeText("{")
            try{alice.reports();fail()}catch(_:org.json.JSONException){}
            file.writeBytes(ByteArray(320*1024+1));try{alice.reports();fail()}catch(_:IllegalArgumentException){}
        } finally {root.deleteRecursively()}
    }
    @Test fun analysisPendingSaveIsImmutableAcrossReopenAndRetainedAfterFailure() {
        val root=Files.createTempDirectory("analysis-test").toFile()
        try {
            val store=ObdReportStore(File(root,"alice")); val id=UUID.randomUUID().toString()
            val request=JSONObject().put("id",UUID.randomUUID().toString()).put("review_sha256","a".repeat(64)).put("consent",true)
            store.saveObservation(id,request)
            val reopened=ObdReportStore(File(root,"alice"))
            assertEquals(request.toString(),reopened.pendingObservation(id)!!.toString())
            assertNull(ObdReportStore(File(root,"bob")).pendingObservation(id))
            try { reopened.saveObservation(id,JSONObject(request.toString()).put("consent",false)); fail() } catch (_:IllegalStateException) { }
            assertEquals(true,reopened.pendingObservation(id)!!.getBoolean("consent"))
            reopened.observationSent(id,request);assertNull(reopened.pendingObservation(id))
            assertEquals(1,File(root,"alice").listFiles()!!.count{it.name.endsWith(".analysis-sent")})
        } finally {root.deleteRecursively()}
    }
    @Test fun unreadablePendingAnalysisIsRetainedAndRequiresExplicitRecovery() {
        val root=Files.createTempDirectory("analysis-recovery-test").toFile()
        try {
            val store=ObdReportStore(root);val id=UUID.randomUUID().toString()
            val file=File(root,"$id.analysis-pending")
            assertFalse(store.restoreObservation(id).unreadable)
            file.writeText("{")
            val malformed=store.restoreObservation(id)
            assertTrue(malformed.unreadable);assertNull(malformed.request);assertEquals("{",file.readText())
            file.writeBytes(ByteArray(320*1024+1))
            val oversized=store.restoreObservation(id)
            assertTrue(oversized.unreadable);assertNull(oversized.request);assertEquals(320*1024+1,file.length().toInt())
            store.dismissObservation(id)
            assertFalse(file.exists());assertFalse(store.restoreObservation(id).unreadable)
            val exact=JSONObject().put("id",UUID.randomUUID().toString()).put("consent",true)
            store.saveObservation(id,exact)
            assertEquals(exact.toString(),store.restoreObservation(id).request!!.toString())
        } finally {root.deleteRecursively()}
    }
}
