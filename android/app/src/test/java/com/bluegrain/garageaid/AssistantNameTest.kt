package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class AssistantNameTest {
    @Test fun chosenNameControlsWakeRoutingAndDoesNotWakeForAnotherName() {
        (AssistantName.choices + listOf("Nova", "Robin", "Blue Bird", "bob")).forEach { name ->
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
        assertTrue(AssistantName.valid("Unknown name"))
    }
    @Test fun ownNamesAreNormalizedAndUnsafeOrOversizedNamesAreRejected() {
        assertEquals("Blue Bird", AssistantName.normalize("  Blue   Bird  "))
        assertTrue(AssistantName.valid("  Nova  "))
        listOf("", " ", "A", "N0va", "Bob\"", "[unk]", "one two three", "A".repeat(25), "Do Not", "No", "never")
            .forEach { assertFalse(it, AssistantName.valid(it)) }
        assertTrue(WakePhrases.confirm("bob wake up", "bob wake up", "bob"))
        assertTrue(WakePhrases.confirm("nova wake up", "nova wake up", "Nova"))
        assertFalse(WakePhrases.confirm("nova do not wake up", "nova wake up", "Nova"))
        assertFalse(WakePhrases.confirm("robin wake up", "nova wake up", "Nova"))
    }
    @Test fun customNamedConsentUsesTheExistingServerProtocolWithoutRemovingNegation() {
        assertEquals("apply settings", CommandRouter.serverText("Nova, apply settings", "Nova"))
        assertEquals("confirm deletion", CommandRouter.serverText("Nova, confirm deletion", "Nova"))
        assertEquals("send this photo", CommandRouter.serverText("Blue Bird, send this photo", "Blue Bird"))
        assertEquals("Nova, do not apply settings", CommandRouter.serverText("Nova, do not apply settings", "Nova"))
        assertEquals("Sam, apply settings", CommandRouter.serverText("Sam, apply settings", "Nova"))
        assertEquals("Nova is a star", CommandRouter.serverText("Nova is a star", "Nova"))
    }
    @Test fun forwardingPreservesDiagnosticPunctuationAndCustomAddressing() {
        val question = "forward this photo and explain -0.5 V, pin 1.2: 25%?"
        assertEquals(question, CommandRouter.serverText(question, "Nova"))
        assertEquals(question, CommandRouter.serverText("Nova, $question", "Nova"))
        assertEquals("send this photo and explain -0.5 V", CommandRouter.serverText("Blue Bird, send this photo and explain -0.5 V", "Blue Bird"))
        assertEquals("Nova, don't forward this photo", CommandRouter.serverText("Nova, don't forward this photo", "Nova"))
    }
    @Test fun sendQuestionsUseRawConjunctionBoundariesWithoutLosingDiagnosticSymbols() {
        val question = "explain -0.5 V, pin 1.2: 25%?"
        listOf("send the last photo and $question", "Send the last photo—and $question", "send the last photo,AND $question",
            "send the last photo_and $question").forEach { text -> assertEquals(text, question, CommandRouter.forwardedQuestion(text)) }
        assertEquals("-0.5 V", CommandRouter.forwardedQuestion("send the last photo and -0.5 V"))
        assertNull(CommandRouter.forwardedQuestion("send the candy photo"))
        assertEquals(question, CommandRouter.forwardedQuestion("And, send the last photo—and $question", "And"))
    }
    @Test fun leadingPunctuationDoesNotMakeTheHelperAndBecomeTheQuestionConjunction() {
        val question = "Explain -0.5 V, pin 1.2: 25%?"
        for (prefix in listOf("\"", "—", "(_", "é")) {
            val command = "${prefix}And, send the last photo—and $question"
            assertEquals("send the last photo—and $question", CommandRouter.serverText(command, "And"))
            assertEquals(question, CommandRouter.forwardedQuestion(command, "And"))
        }
        assertEquals("Sam, send the last photo and $question", CommandRouter.serverText("Sam, send the last photo and $question", "And"))
    }
    @Test fun wakeRoutingPreservesRawQuestionAcrossAcceptedNameAndTokenSeparators() {
        val question = "Explain -0.5 V, pin 1.2: 25%?"
        for (name in listOf("Garage Aid", "Nova", "Wake Up", "And")) {
            for (separator in listOf(" ", ",", "—", "_")) {
                val addressed = name.replace(" ", separator) + separator + "wake" + separator + "up! "
                val routed = CommandRouter.route(addressed + question, false, name)!!
                assertEquals(LocalCommand.WAKE, routed.command)
                assertEquals(question, routed.remainder)
                assertEquals(question, CommandRouter.stripWake(addressed + question, name))
                val send = CommandRouter.route(addressed + "send the last photo—and $question", false, name)!!
                assertEquals(question, CommandRouter.forwardedQuestion(send.remainder, name))
            }
            assertEquals(".5 V", CommandRouter.route("$name wake up .5 V", false, name)!!.remainder)
            assertEquals("-0.5 V", CommandRouter.route("$name wake up -0.5 V", false, name)!!.remainder)
            assertNull(CommandRouter.route("$name do not wake up $question", false, name))
            assertNull(CommandRouter.route("if $name wake up $question", false, name))
        }
    }
    @Test fun wakeUpCanBeTheAcceptedHelperNameWithoutLosingItsRequestOrQuestion() {
        assertTrue(AssistantName.valid("Wake Up"))
        assertTrue(WakePhrases.confirm("wake up wake up", "wake up wake up", "Wake Up"))
        assertTrue(WakePhrases.confirm("wake up wake up what part is this", "wake up wake up", "Wake Up"))
        assertEquals("what part is this", CommandRouter.route("wake up wake up what part is this", false, "Wake Up")!!.remainder)
        assertFalse(WakePhrases.confirm("wake up do not wake up", "wake up wake up", "Wake Up"))
        assertFalse(WakePhrases.confirm("wake up", "wake up wake up", "Wake Up"))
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
