package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class ObdAssistantTest {
    @Test fun selectedBondIsQueriedDirectlyAndUnavailableStateStaysUnknown() {
        val address = "11:22:33:44:55:66"
        val bonded = (0..64).associate { "11:22:33:44:55:%02X".format(it) to true } + (address to true)
        var queried = ""
        assertEquals(true, ObdAssistant.selectedPairingState(address) { queried = it; bonded[it] == true })
        assertEquals(address, queried)
        assertEquals(false, ObdAssistant.selectedPairingState("11:22:33:44:55:FF") { bonded[it] == true })
        assertNull(ObdAssistant.selectedPairingState(address) { throw SecurityException("Permission denied") })
        assertNull(ObdAssistant.selectedPairingState(address) { throw ObdTransportException("Bluetooth off") })
        assertNull(ObdAssistant.selectedPairingState("") { error("No adapter selected") })
    }

    @Test fun pairingRequiresAnExplicitCommandForTheSelectedAdapter() {
        for (command in listOf("Pair selected adapter", "Pair the selected adapter", "Pair selected OBD adapter", "Nova, pair the selected OBD adapter!")) {
            assertTrue(command, ObdAssistant.pairingRequested(command, "Nova"))
        }
        for (question in listOf("Don't pair selected adapter", "Never pair selected adapter", "Can you pair selected adapter?", "If I pair selected adapter", "How do I pair selected adapter?", "Pair nearby adapter", "Pair adapter 11:22:33:44:55:66")) {
            assertFalse(question, ObdAssistant.pairingRequested(question, "Nova"))
        }
    }

    @Test fun obdSetupIsAvailableAsAnExactLocalCommand() {
        assertEquals(LocalCommand.OBD, CommandRouter.route("Nova, connect OBD dongle", true, "Nova")?.command)
        assertEquals(LocalCommand.OBD, CommandRouter.route("obd setup", true, "Nova")?.command)
        assertNull(CommandRouter.route("Don't connect OBD dongle", true, "Nova"))
        assertNull(CommandRouter.route("obd setup", false, "Nova"))
    }
}
