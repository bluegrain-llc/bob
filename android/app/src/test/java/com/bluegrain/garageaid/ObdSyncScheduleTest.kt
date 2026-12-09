package com.bluegrain.garageaid

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ObdSyncScheduleTest {
    @Test fun slowHistoryRefreshCannotPermanentlyStarveUploadsOrLaterSessions() = runBlocking {
        val ids=(0..4).map { "remote-$it" }
        val retained=mutableSetOf<String>()
        val sent=mutableListOf<String>()
        var next: String?=null
        var uploadFirst=false
        suspend fun attempt(): Boolean {
            var now=0L
            val canContinue={ now<=360_000L }
            return syncObdDirections(uploadFirst,{uploadFirst=it},download={
                syncObdRound(ids,next,canContinue,{next=it}) { id ->
                    now+=100_000L
                    retained+=id
                    true
                }
            },upload={
                syncObdRound(listOf("local"),null,canContinue,{}) { id ->
                    now+=100_000L
                    sent+=id
                    true
                }
            })
        }
        assertFalse(attempt())
        assertEquals("remote-4",next)
        assertTrue(sent.isEmpty())
        assertFalse(attempt())
        assertEquals(listOf("local"),sent)
        assertEquals(ids.toSet(),retained)
    }

    @Test fun partialSessionRotatesSoLaterUploadsAlsoGetTime() = runBlocking {
        var next: String?=null
        val attempted=mutableListOf<String>()
        val ids=listOf("busy", "later")
        assertFalse(syncObdRound(ids,next,{true},{next=it}) { id ->
            attempted+=id
            false
        })
        assertEquals("later",next)
        assertTrue(syncObdRound(ids,next,{true},{next=it}) { id ->
            attempted+=id
            true
        })
        assertEquals(listOf("busy","later","busy"),attempted)
    }
}
