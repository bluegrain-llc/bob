package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class CaptureSourceIdTest {
    @Test fun usbCameraIdentifiersRequireVendorAndProductNumbers() {
        for (valid in listOf("usb:13468:1041", "usb:0:65535")) {
            assertTrue(UsbCameraSource.validId(valid))
            assertTrue(supportsVideo(valid))
        }
        for (invalid in listOf("usb:", "usb:1", "usb:1:2:3", "usb:-1:2", "usb:65536:1", "usb:a:2", "usb:000001:2")) {
            assertFalse(UsbCameraSource.validId(invalid))
            assertFalse(supportsVideo(invalid))
        }
    }

    @Test fun unsupportedSourcesCannotEnableVideo() {
        assertTrue(supportsVideo("camera:0"))
        for (source in listOf("", "screen", "camera:", "headset:AA:BB:CC:DD:EE:FF")) assertFalse(supportsVideo(source))
    }
}
