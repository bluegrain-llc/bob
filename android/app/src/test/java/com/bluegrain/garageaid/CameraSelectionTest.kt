package com.bluegrain.garageaid

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraSelectionTest {
    @Test fun idleUseExpiresAtExactlyTwoMinutes() {
        val used = 1_000_000L
        assertEquals("usb:1:2", CameraSelection.resolve("camera:0", "usb:1:2", used, false, used + 119_999))
        assertEquals("camera:0", CameraSelection.resolve("camera:0", "usb:1:2", used, false, used + 120_000))
        assertEquals("camera:0", CameraSelection.resolve("camera:0", "usb:1:2", used, false, used + 900_000))
    }
    @Test fun explicitChoiceWinsUntilItIsUsed() {
        assertEquals("camera:1", CameraSelection.resolve("camera:0", "camera:1", 0, true, 9_000_000))
        assertEquals("camera:0", CameraSelection.resolve("camera:0", "camera:1", 0, false, 9_000_000))
    }
    @Test fun clockRollbackAndNoPriorCameraUseConfiguredDefault() {
        assertEquals("camera:0", CameraSelection.resolve("camera:0", "camera:1", 5_000, false, 4_999))
        assertEquals("camera:0", CameraSelection.resolve("camera:0", "", 5_000, true, 5_001))
    }
}
