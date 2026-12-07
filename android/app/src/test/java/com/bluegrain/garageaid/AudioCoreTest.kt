package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioCoreTest {
    @Test fun recognizesOnlyCompleteWakePhrases() {
        listOf("Garage Aid, wake up, what part is this?", "garage aid wake up", "well GARAGE AID WAKE UP").forEach { assertTrue(it, WakePhrases.matches(it)) }
        listOf("look what is this", "look here", "garage aid", "garage helper look", "garage aid let us look", "look garage aid", "garage aid do not look", "Garage Aid look", "garage aid не wake up").forEach { assertFalse(it, WakePhrases.matches(it)) }
    }
    @Test fun twoSecondPrerollKeepsChronologicalSamples() {
        val ring = PcmRing()
        ring.add(ShortArray(40_000) { it.toShort() })
        assertArrayEquals(ShortArray(32_000) { (it + 8000).toShort() }, ring.snapshot())
        ring.clear(); assertEquals(0, ring.snapshot().size)
    }
    @Test fun endpointPreservesQuestionFollowingWakeAndStopsAfterSilence() {
        val clip = ClipRecorder(shortArrayOf(101, 102), 250.0)
        repeat(10) { assertFalse(clip.append(ShortArray(1600) { 1000 }, 1600)) }
        repeat(11) { assertFalse(clip.append(ShortArray(1600), 1600)) }
        assertTrue(clip.append(ShortArray(1600), 1600))
        val bytes = clip.wav()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(101.toShort(), buffer.getShort(44))
        assertEquals(102.toShort(), buffer.getShort(46))
        assertEquals(16_000, buffer.getInt(24))
        assertEquals(2 * (2 + 22 * 1600), buffer.getInt(40))
    }
    @Test fun continuousNoiseCannotExceedTwentySecondsAfterTrigger() {
        val clip = ClipRecorder(ShortArray(32_000), 250.0)
        repeat(199) { assertFalse(clip.append(ShortArray(1600) { 2000 }, 1600)) }
        assertTrue(clip.append(ShortArray(1600) { 2000 }, 1600))
        assertEquals(44 + 22 * 32_000, clip.wav().size)
    }
}
