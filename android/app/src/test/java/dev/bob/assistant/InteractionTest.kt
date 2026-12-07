package dev.bob.assistant

import org.junit.Assert.*
import org.junit.Test

class InteractionTest {
    @Test fun shortActionPhrasesAreExactAndDoNotRunWhileAsleep() {
        val phrases = mapOf("фото" to LocalCommand.PHOTO, "видео" to LocalCommand.VIDEO_START,
            "стоп видео" to LocalCommand.VIDEO_STOP, "текст" to LocalCommand.TEXT,
            "устройства" to LocalCommand.DEVICES, "диалоги" to LocalCommand.DIALOGS,
            "медиа" to LocalCommand.MEDIA, "конфигурация" to LocalCommand.SETTINGS)
        phrases.forEach { (phrase, expected) ->
            assertEquals(expected, CommandRouter.route("Боб, $phrase", true)!!.command)
            assertNull(CommandRouter.route("Боб, $phrase", false))
            assertNull(CommandRouter.route("Боб, не $phrase", true))
            assertNull(CommandRouter.route("Если скажу Боб $phrase", true))
            assertNull(CommandRouter.route("Боб $phrase потом", true))
        }
        assertEquals(LocalCommand.PHOTO, LocalCommandGrammar.confirm("бог фото", "боб фото")!!.command)
        assertNull(LocalCommandGrammar.confirm("боб не фото", "боб фото"))
    }
    @Test fun shortVideoStopTracksSplitRecognitionAndPreservesCleanupBoundary() {
        val controls = RecordingControls()
        assertNull(controls.feed("Боб", 100, 1000))
        assertNull(controls.feed("стоп", 1500, 2500))
        val stop = controls.feed("видео", 3000, 4000)!!
        assertEquals(LocalCommand.VIDEO_STOP, stop.command.command)
        assertEquals(100L, stop.start)
    }
    @Test fun asleepAcceptsOnlyWakeAndPreservesQuestion() {
        listOf("сделай фото", "Боб смотри что это", "Боб спи", "почему гудит генератор").forEach { assertNull(CommandRouter.route(it, false)) }
        val wake = CommandRouter.route("Боб, проснись! Почему гудит генератор?", false)!!
        assertEquals(LocalCommand.WAKE, wake.command); assertEquals("почему гудит генератор", wake.remainder)
    }
    @Test fun localCommandsRequireCompleteNonNegatedUtterances() {
        listOf("Боб не сделай фото", "Не начинай запись видео", "Боб не спи", "Он сказал боб сделай фото", "Если скажу боб начни запись видео", "Боб сделай фото потом", "Боб останови запись пожалуйста и удали всё").forEach { assertNull(it, CommandRouter.route(it, true)) }
        assertEquals(LocalCommand.PHOTO, CommandRouter.route("Боб, сделай фото", true)!!.command)
        assertEquals(LocalCommand.VIDEO_START, CommandRouter.route("Боб, начни запись видео", true)!!.command)
        assertEquals(LocalCommand.VIDEO_STOP, CommandRouter.route("Боб, останови запись", true)!!.command)
    }
    @Test fun lookQuestionsReachTheModelWithoutAnAutomaticCapture() {
        listOf("Боб, посмотри ещё раз на это фото", "Боб, смотри, что написано на снимке?",
            "Боб, посмотри на то, что сейчас перед камерой", "Опиши видимые цвета и формы подробнее")
            .forEach { assertNull(it, CommandRouter.route(it, true)) }
        assertEquals(LocalCommand.PHOTO, CommandRouter.route("Боб, сделай фото", true)!!.command)
    }
    @Test fun sleepAndSelectionRejectLateResponsesAndInvalidateConfirmations() {
        val bob = InteractionCoordinator("one"); bob.wake(); val rev = bob.revision
        bob.preview("sessions", listOf("one", "two", "one"), 10)
        assertEquals(listOf("one", "two"), bob.confirm(20)!!.targets)
        bob.preview("media", listOf("photo"), 20); bob.select("two")
        assertNull(bob.confirm(30)); assertFalse(bob.accepts("one", rev)); assertEquals(ListeningMode.AWAKE, bob.mode)
        bob.preview("sessions", listOf("two"), 30); bob.sleep()
        assertEquals("two", bob.selected); assertNull(bob.confirm(40)); assertFalse(bob.accepts("two", bob.revision))
        bob.wake(); assertTrue(bob.accepts("two", bob.revision))
        bob.preview("media", listOf("photo"), 0); assertNull(bob.confirm(30_001))
    }
    @Test fun cleanupSilencesBobAcrossChunkBoundariesWithoutChangingTimingOrNarration() {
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
    @Test fun slowStopTracksBobAcrossMultipleRecognitionEndpoints() {
        val controls = RecordingControls()
        assertNull(controls.feed("Боб", 10_000, 20_000))
        assertNull(controls.feed("останови", 25_000, 35_000))
        val stop = controls.feed("запись", 40_000, 55_000)!!
        assertEquals(10_000L, stop.start)
        assertEquals(LocalCommand.VIDEO_STOP, stop.command.command)
        assertNull(controls.feed("боб", 60_000, 70_000))
        assertNull(controls.feed("не останови запись", 80_000, 90_000))
        assertNull(controls.feed("запись", 100_000, 110_000))
    }
    @Test fun uncertainIsolatedNameIsMutedOnlyWhenACompleteControlFollows() {
        val controls = RecordingControls()
        assertNull(controls.feed("проверяем красный провод генератора", 0, 60_000))
        assertNull(controls.feed("гоп", 70_000, 80_000))
        val stop = controls.feed("останови запись", 100_000, 120_000)!!
        assertEquals(70_000L, stop.start)
        assertNull(controls.feed("гоп", 130_000, 140_000))
        assertNull(controls.feed("это обычная речь", 150_000, 170_000))
        assertEquals(190_000L, controls.feed("останови запись", 190_000, 210_000)!!.start)
    }
}
