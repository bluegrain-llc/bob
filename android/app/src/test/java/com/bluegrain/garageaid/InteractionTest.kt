package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class InteractionTest {
    @Test fun shortActionPhrasesAreExactAndDoNotRunWhileAsleep() {
        val phrases = mapOf("photo" to LocalCommand.PHOTO, "video" to LocalCommand.VIDEO_START,
            "stop video" to LocalCommand.VIDEO_STOP, "text" to LocalCommand.TEXT,
            "devices" to LocalCommand.DEVICES, "conversations" to LocalCommand.DIALOGS,
            "media" to LocalCommand.MEDIA, "settings" to LocalCommand.SETTINGS)
        phrases.forEach { (phrase, expected) ->
            assertEquals(expected, CommandRouter.route("Garage Aid, $phrase", true)!!.command)
            assertNull(CommandRouter.route("Garage Aid, $phrase", false))
            assertNull(CommandRouter.route("Garage Aid, не $phrase", true))
            assertNull(CommandRouter.route("If I say Garage Aid $phrase", true))
            assertNull(CommandRouter.route("Garage Aid $phrase later", true))
        }
        assertEquals(LocalCommand.PHOTO, LocalCommandGrammar.confirm("garage aid photo", "garage aid photo")!!.command)
        assertNull(LocalCommandGrammar.confirm("garage aid do not photo", "garage aid photo"))
    }
    @Test fun dongleConnectionCommandsOpenOnlyTheGuideAndRequireAwakeExactSpeech() {
        listOf("connect my dongle", "connect to dongle", "connect to the dongle", "connect dongle", "connect obd dongle").forEach { text ->
            assertEquals(LocalCommand.OBD, CommandRouter.route("Sam, $text", true, "Sam")!!.command)
            assertNull(CommandRouter.route(text, false, "Sam"))
            assertNull(CommandRouter.route("do not $text", true, "Sam"))
            assertNull(CommandRouter.route("how do I $text", true, "Sam"))
        }
    }
    @Test fun shortVideoStopTracksSplitRecognitionAndPreservesCleanupBoundary() {
        val controls = RecordingControls()
        assertNull(controls.feed("Garage Aid", 100, 1000))
        assertNull(controls.feed("stop", 1500, 2500))
        val stop = controls.feed("video", 3000, 4000)!!
        assertEquals(LocalCommand.VIDEO_STOP, stop.command.command)
        assertEquals(100L, stop.start)
    }
    @Test fun asleepAcceptsOnlyWakeAndPreservesQuestion() {
        listOf("take a photo", "Garage Aid look what is this", "Garage Aid sleep", "why is the alternator buzzing").forEach { assertNull(CommandRouter.route(it, false)) }
        val wake = CommandRouter.route("Garage Aid, wake up! Why is the alternator buzzing?", false)!!
        assertEquals(LocalCommand.WAKE, wake.command); assertEquals("Why is the alternator buzzing?", wake.remainder)
    }
    @Test fun localCommandsRequireCompleteNonNegatedUtterances() {
        listOf("Garage Aid do not take a photo", "Do not start recording video", "Garage Aid do not sleep", "He said garage aid take a photo", "If I say garage aid start recording", "Garage Aid take a photo later", "Garage Aid stop recording please and delete everything").forEach { assertNull(it, CommandRouter.route(it, true)) }
        assertEquals(LocalCommand.PHOTO, CommandRouter.route("Garage Aid, take a photo", true)!!.command)
        assertEquals(LocalCommand.VIDEO_START, CommandRouter.route("Garage Aid, start recording", true)!!.command)
        assertEquals(LocalCommand.VIDEO_STOP, CommandRouter.route("Garage Aid, stop recording", true)!!.command)
    }
    @Test fun lookQuestionsReachTheModelWithoutAnAutomaticCapture() {
        listOf("Garage Aid, look at this photo again", "Garage Aid, look at what is written in the photo?",
            "Garage Aid, look at what is in front of the camera now", "Describe the visible colors and shapes in more detail")
            .forEach { assertNull(it, CommandRouter.route(it, true)) }
        assertEquals(LocalCommand.PHOTO, CommandRouter.route("Garage Aid, take a photo", true)!!.command)
    }
    @Test fun sleepAndSelectionRejectLateResponsesAndInvalidateConfirmations() {
        val garageaid = InteractionCoordinator("one"); garageaid.wake(); val rev = garageaid.revision
        garageaid.preview("sessions", listOf("one", "two", "one"), 10)
        assertEquals(listOf("one", "two"), garageaid.confirm(20)!!.targets)
        garageaid.preview("media", listOf("photo"), 20); garageaid.select("two")
        assertNull(garageaid.confirm(30)); assertFalse(garageaid.accepts("one", rev)); assertEquals(ListeningMode.AWAKE, garageaid.mode)
        garageaid.preview("sessions", listOf("two"), 30); garageaid.sleep()
        assertEquals("two", garageaid.selected); assertNull(garageaid.confirm(40)); assertFalse(garageaid.accepts("two", garageaid.revision))
        garageaid.wake(); assertTrue(garageaid.accepts("two", garageaid.revision))
        garageaid.preview("media", listOf("photo"), 0); assertNull(garageaid.confirm(30_001))
    }
    @Test fun cleanupSilencesGarageAidAcrossChunkBoundariesWithoutChangingTimingOrNarration() {
        val original = ShortArray(16_000) { (it % 30000 + 1).toShort() }
        val from = ControlAudioCleanup.startSample(12_000, 1000)
        assertEquals(7800L, from)
        val parts = original.asList().chunked(1600).map { it.toShortArray() }
        parts.forEachIndexed { i, chunk -> ControlAudioCleanup.mute(chunk, i * 1600L, from) }
        val cleaned = parts.flatMap { it.asList() }.toShortArray()
        assertEquals(original.size, cleaned.size)
        assertArrayEquals(original.copyOfRange(0, 7800), cleaned.copyOfRange(0, 7800))
        assertTrue(cleaned.drop(7800).all { it == 0.toShort() })
    }
    @Test fun uncertainControlAtStartMutesAllSamples() {
        val pcm = ShortArray(100) { 400 }
        ControlAudioCleanup.mute(pcm, 0, ControlAudioCleanup.startSample(100, 100))
        assertTrue(pcm.all { it == 0.toShort() })
    }
    @Test fun slowStopTracksGarageAidAcrossMultipleRecognitionEndpoints() {
        val controls = RecordingControls()
        assertNull(controls.feed("Garage Aid", 10_000, 20_000))
        assertNull(controls.feed("stop", 25_000, 35_000))
        val stop = controls.feed("recording", 40_000, 55_000)!!
        assertEquals(10_000L, stop.start)
        assertEquals(LocalCommand.VIDEO_STOP, stop.command.command)
        assertNull(controls.feed("garage aid", 60_000, 70_000))
        assertNull(controls.feed("do not stop recording", 80_000, 90_000))
        assertNull(controls.feed("recording", 100_000, 110_000))
    }
    @Test fun uncertainIsolatedNameIsMutedOnlyWhenACompleteControlFollows() {
        val controls = RecordingControls()
        assertNull(controls.feed("checking the red alternator wire", 0, 60_000))
        assertNull(controls.feed("hop", 70_000, 80_000))
        val stop = controls.feed("stop recording", 100_000, 120_000)!!
        assertEquals(70_000L, stop.start)
        assertNull(controls.feed("hop", 130_000, 140_000))
        assertNull(controls.feed("this is ordinary speech", 150_000, 170_000))
        assertEquals(190_000L, controls.feed("stop recording", 190_000, 210_000)!!.start)
    }
}
