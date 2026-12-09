package com.bluegrain.garageaid

import kotlinx.coroutines.*

import org.junit.Assert.*
import org.junit.Test

class VinRecognitionTest {
    private val vin = "1M8GDM9AXKP042788"
    @Test fun syntaxAndUSCheckDigitAreSeparateFromIdentity() {
        assertTrue(VinText.valid(vin)); assertNull(VinText.warning(vin))
        assertNotNull(VinText.warning("1M8GDM9A0KP042788"))
        for (letter in "IOQ") assertFalse(VinText.valid(vin.replace('X', letter)))
        assertFalse(VinText.valid(vin.dropLast(1)))
        assertEquals(vin, VinText.normalize(" 1m8gdm9axkp 042788\n"))
    }
    @Test fun requiresFreshStableFramesAndAnnouncesOnce() {
        val state = VinStability()
        assertNull(state.observe(listOf(vin), true, 100))
        assertNull(state.observe(listOf(vin), true, 100))
        assertNull(state.observe(listOf(vin), true, 400))
        assertEquals(vin, state.observe(listOf(vin), true, 700))
        assertNull(state.observe(listOf(vin), true, 1100))
    }
    @Test fun blurPartialGlareLowLightAndConflictsResetStability() {
        for (middle in listOf(listOf(vin.dropLast(1)), listOf(vin.replace('X','I')), listOf(vin, "1M8GDM9A0KP042788"), emptyList())) {
            val state = VinStability()
            assertNull(state.observe(listOf(vin), true, 100))
            assertNull(state.observe(middle, true, 400))
            assertNull(state.observe(listOf(vin), true, 700))
            assertNull(state.observe(listOf(vin), true, 1000))
            assertEquals(vin, state.observe(listOf(vin), true, 1300))
        }
        val state = VinStability()
        state.observe(listOf(vin), true, 100); state.observe(listOf(vin), false, 400)
        assertNull(state.observe(listOf(vin), true, 700))
        assertNull(state.observe(listOf(vin), true, 1000))
        assertEquals(vin, state.observe(listOf(vin), true, 1300))
    }
    @Test fun staleFrameGapDoesNotProveStableText() {
        val state = VinStability()
        state.observe(listOf(vin), true, 100); state.observe(listOf(vin), true, 400)
        assertNull(state.observe(listOf(vin), true, 5000))
    }
    @Test fun neverSlicesLongerMarkingOrGuessesSpokenWords() {
        assertTrue(VinText.candidates(listOf("0$vin", "VIN:$vin")).isEmpty())
        assertEquals("1M8GDM9AXKP042788", VinText.dictated("one mike eight golf delta mike nine alpha xray kilo papa zero four two seven eight eight"))
        assertNull(VinText.dictated("one maybe eight"))
        assertEquals("IOQ", VinText.dictated("india oscar quebec"))
        assertFalse(VinText.valid(VinText.dictated("india oscar quebec")!!))
    }
    @Test fun cameraCannotBeTakenOverAndOldReleaseCannotUnlockNewOwner() {
        val first = CameraAccess.acquire()
        try { CameraAccess.acquire().invoke(); fail("Must reject a second owner") } catch (_: IllegalStateException) { }
        first()
        val second = CameraAccess.acquire()
        first()
        try { CameraAccess.acquire().invoke(); fail("Old release must not unlock a new owner") } catch (_: IllegalStateException) { }
        second()
    }
    @Test fun portraitAndLandscapeGuidesMapToTheActualOcrCrop() {
        assertEquals(VinRegion(36, 572, 648, 135), VinCrop.region(720, 1280))
        assertEquals(VinRegion(64, 240, 1152, 240), VinCrop.region(1280, 720))
        val portrait = VinCrop.guide(720, 1280, 1280f, 720f)
        assertEquals(64f, portrait.left, 0.01f); assertEquals(239.111f, portrait.top, 0.01f)
        assertEquals(1152f, portrait.width, 0.01f); assertEquals(240f, portrait.height, 0.01f)
        val landscape = VinCrop.guide(1280, 720, 1280f, 720f)
        assertEquals(VinGuide(64f, 240f, 1152f, 240f), landscape)
    }

    @Test fun closingCameraHandsOffWithoutAllowingSimultaneousUse() = runBlocking {
        val first = CameraAccess.acquire()
        val acquired = CompletableDeferred<Unit>()
        first.beginClosing()
        val next = launch(start = CoroutineStart.UNDISPATCHED) {
            val lease = CameraAccess.acquireWhenReady()
            try { acquired.complete(Unit); awaitCancellation() } finally { lease() }
        }
        try {
            assertFalse(acquired.isCompleted)
            first()
            withTimeout(1000) { acquired.await() }
            try { CameraAccess.acquireWhenReady().invoke(); fail("A live owner must still exclude capture") }
            catch (error: IllegalStateException) { assertTrue(error.message!!.contains("camera is in use")) }
        } finally { first(); next.cancelAndJoin() }
        CameraAccess.acquire().invoke()
    }

    @Test fun cancelledCameraHandoffDoesNotClaimTheNextLease() = runBlocking {
        val first = CameraAccess.acquire()
        first.beginClosing()
        val next = launch(start = CoroutineStart.UNDISPATCHED) { CameraAccess.acquireWhenReady().invoke() }
        try { next.cancelAndJoin(); first(); CameraAccess.acquire().invoke() }
        finally { first(); next.cancelAndJoin() }
    }

    @Test fun cameraBusyRecoverySurvivesTheUserMessageFilter() {
        val first = CameraAccess.acquire()
        try {
            try { CameraAccess.acquire().invoke(); fail("Must reject a second owner") }
            catch (error: IllegalStateException) { assertEquals(CameraAccess.busy, error.userMessage("generic failure")) }
            assertEquals(CameraAccess.releaseFailed, IllegalStateException(CameraAccess.releaseFailed).userMessage("generic failure"))
            assertEquals("generic failure", IllegalStateException("untrusted details").userMessage("generic failure"))
        } finally { first() }
    }

}
