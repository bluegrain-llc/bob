package dev.bob.assistant

import org.junit.Assert.*
import org.junit.Test

class SpeechEchoGuardTest {
    @Test fun ignoresCompleteReplyAndRecognizedFragmentsIncludingQuotedCommands() {
        val guard = SpeechEchoGuard()
        guard.begin("Это генератор. Чтобы закончить запись, скажите: Боб, останови запись.")
        val playback = guard.snapshot()
        assertTrue(guard.isEcho("это генератор", playback))
        assertTrue(guard.isEcho("Боб останови запись", playback))
        assertTrue(guard.isEcho("это генератор чтобы закончить запись скажите боб останови запись", playback))
        assertFalse(guard.isEcho("какой провод проверить первым", playback))
    }
    @Test fun keepsActualNewQuestionsAndDifferentShortCommands() {
        val guard = SpeechEchoGuard()
        guard.begin("Боб, начни запись видео. Красный провод находится справа от чёрного провода.")
        val playback = guard.snapshot()
        assertFalse(guard.isEcho("Боб останови запись видео", playback))
        assertFalse(guard.isEcho("Почему красный провод находится справа от чёрного провода и что проверить?", playback))
        assertFalse(guard.isEcho("красный провод находится слева от черного провода", playback))
    }
    @Test fun tailExpiresButAnUtteranceThatStartedDuringPlaybackKeepsItsReference() {
        var time = 10L
        val guard = SpeechEchoGuard { time }
        guard.begin("Ответ доступен на экране")
        val utteranceReference = guard.snapshot()
        guard.end()
        time += 1000
        assertNotNull(guard.snapshot())
        time += 501
        assertNull(guard.snapshot())
        assertTrue(guard.isEcho("ответ доступен на экране", utteranceReference))
        assertFalse(guard.isEcho("ответ доступен на экране", guard.snapshot()))
    }
    @Test fun emptyMicrophoneNoiseDuringReplyDoesNotInterruptIt() {
        val guard = SpeechEchoGuard()
        guard.begin("Четыре")
        assertTrue(guard.isEcho("", guard.snapshot()))
        assertTrue(guard.isEcho("четыре", guard.snapshot()))
        assertFalse(guard.isEcho("пять", guard.snapshot()))
    }
}
