package com.bluegrain.garageaid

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
        try { CameraAccess.acquire(); fail("Must reject a second owner") } catch (_: IllegalStateException) { }
        first()
        val second = CameraAccess.acquire()
        first()
        try { CameraAccess.acquire(); fail("Old release must not unlock a new owner") } catch (_: IllegalStateException) { }
        second()
    }
}
