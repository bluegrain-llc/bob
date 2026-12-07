package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class AssistantNameTest {
    @Test fun chosenNameControlsWakeRoutingAndDoesNotWakeForAnotherName() {
        AssistantName.choices.forEach { name ->
            val other = if (name == "Sam") "Max" else "Sam"
            assertTrue(AssistantName.valid(name))
            assertEquals(LocalCommand.WAKE, CommandRouter.route("$name, wake up", false, name)?.command)
            assertTrue(WakePhrases.matches("$name wake up", name))
            assertFalse(WakePhrases.matches("$other wake up", name))
            assertNull(CommandRouter.route("$other, wake up", false, name))
            assertEquals("What part is this?", CommandRouter.stripWake("$name, wake up! What part is this?", name))
            assertNull(CommandRouter.route("$name, do not take a photo", true, name))
            assertNull(LocalCommandGrammar.confirm("$name do not take a photo", "$name take a photo", name))
        }
        assertFalse(AssistantName.valid("[unk]"))
        assertFalse(AssistantName.valid("Unknown name"))
    }
    @Test fun namedStopKeepsTheOriginalRecordingBoundary() {
        val controls = RecordingControls("Sam")
        assertNull(controls.feed("sam", 100, 200))
        assertNull(controls.feed("stop", 300, 400))
        val match = controls.feed("recording", 500, 600)!!
        assertEquals(LocalCommand.VIDEO_STOP, match.command.command)
        assertEquals(100L, match.start)
    }
    @Test fun grammarRepairsNamesWithoutRemovingNegationOrAcceptingAnotherHelper() {
        assertTrue(WakePhrases.confirm("garage eight wake up what part is this", "garage aid wake up"))
        assertTrue(WakePhrases.confirm("your as a wake up what part is this", "garage aid wake up"))
        assertTrue(WakePhrases.confirm("the wake up", "bob wake up", "Bob"))
        listOf("garage aid do not wake up", "garage aid don't wake up", "wake up", "sam wake up", "if i say garage aid wake up", "never wake up")
            .forEach { assertFalse(it, WakePhrases.confirm(it, "garage aid wake up")) }
        assertFalse(WakePhrases.confirm("garage aid look at this part", "garage aid wake up"))
    }

}
