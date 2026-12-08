package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class SpeechEchoGuardTest {
    @Test fun streamingTextUpdatesReachAnUtteranceThatAlreadyStarted() {
        val guard = SpeechEchoGuard()
        guard.begin("Check the")
        val snapshot = guard.snapshot()
        guard.begin("Check the alternator belt")
        assertTrue(guard.isEcho("check the alternator belt", snapshot))
        assertFalse(guard.isEcho("do not check the belt", snapshot))
        guard.end()
        guard.begin("A separate answer")
        assertFalse(guard.isEcho("a separate answer", snapshot))
    }
    @Test fun ignoresCompleteReplyAndRecognizedFragmentsIncludingQuotedCommands() {
        val guard = SpeechEchoGuard()
        guard.begin("This is an alternator. Чтобы закончить recording, скажите: Garage Aid, stop recording.")
        val playback = guard.snapshot()
        assertTrue(guard.isEcho("this is an alternator", playback))
        assertTrue(guard.isEcho("Garage Aid stop recording", playback))
        assertTrue(guard.isEcho("this is an alternator чтобы закончить recording скажите garage aid stop recording", playback))
        assertFalse(guard.isEcho("which wire should I check first", playback))
    }
    @Test fun keepsActualNewQuestionsAndDifferentShortCommands() {
        val guard = SpeechEchoGuard()
        guard.begin("Garage Aid, start recording. The red wire is to the right of the black wire.")
        val playback = guard.snapshot()
        assertFalse(guard.isEcho("Garage Aid stop recording video", playback))
        assertFalse(guard.isEcho("Why is the red wire to the right of the black wire and what should I check?", playback))
        assertFalse(guard.isEcho("the red wire is to the left of the black wire", playback))
    }
    @Test fun tailExpiresButAnUtteranceThatStartedDuringPlaybackKeepsItsReference() {
        var time = 10L
        val guard = SpeechEchoGuard { time }
        guard.begin("The answer is on the screen")
        val utteranceReference = guard.snapshot()
        guard.end()
        time += 1000
        assertNotNull(guard.snapshot())
        time += 501
        assertNull(guard.snapshot())
        assertTrue(guard.isEcho("the answer is on the screen", utteranceReference))
        assertFalse(guard.isEcho("the answer is on the screen", guard.snapshot()))
    }
    @Test fun emptyMicrophoneNoiseDuringReplyDoesNotInterruptIt() {
        val guard = SpeechEchoGuard()
        guard.begin("Four")
        assertTrue(guard.isEcho("", guard.snapshot()))
        assertTrue(guard.isEcho("four", guard.snapshot()))
        assertFalse(guard.isEcho("five", guard.snapshot()))
    }
}
