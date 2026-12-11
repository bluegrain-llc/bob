package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class PhoneActivityExpiryTest {
    @Test
    fun eachTerminalEventExpiresAtItsOwnDeadline() {
        val obd = ActivityStatus(PhoneActivity.OBD, ActivityPhase.STOPPED, "obd", endedAt = 5_000)
        val bluetooth = ActivityStatus(PhoneActivity.BLUETOOTH, ActivityPhase.DISCONNECTED, "bt", endedAt = 9_000)
        assertTrue(obd.visible(604_999, 10))
        assertFalse(obd.visible(605_000, 10))
        assertTrue(bluetooth.visible(605_000, 10))
        assertFalse(bluetooth.visible(609_000, 10))
        assertFalse(obd.visible(4_999, 10))
    }

    @Test
    fun delayChangesUseTheOriginalEndTimeAndNeverExpireSaving() {
        val saving = ActivityStatus(PhoneActivity.VIDEO, ActivityPhase.SAVING, "video")
        assertTrue(saving.visible(Long.MAX_VALUE, 1))
        assertNull(saving.expiresAt(1))
        val saved = saving.copy(phase = ActivityPhase.SAVED, endedAt = 10_000)
        assertTrue(saved.visible(70_000, 10))
        assertFalse(saved.visible(70_000, 1))
    }
}
