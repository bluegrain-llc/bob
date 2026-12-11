package com.bluegrain.garageaid

import org.junit.Assert.*
import org.junit.Test

class ObdSetupStateTest {
    private val mac = "AA:BB:CC:DD:EE:FF"
    @Test fun retainedChoicesAndUnknownIntentsSurviveRoundTripWithoutEstablishingReadiness() {
        val draft = DongleDraft(transport = "usb", adapter = "FTDI adapter", baud = 38400,
            rateConfirmed = false, usbSelected = ObdUsbIdentity("/dev/bus/usb/001/002", 2, 0x0403, 0x6001), usbPending = ObdUsbIdentity("/dev/bus/usb/001/002", 2, 0x0403, 0x6001))
            .navigate(DonglePage.PHYSICAL).navigate(DonglePage.USB_ACCESS)
        val restored = DongleDraft.from(draft.json().toString())
        assertEquals(draft, restored)
        assertEquals(DonglePage.PHYSICAL, restored.back().page)
        assertFalse(ready(restored, usb = true)) // An unresolved Android prompt blocks even an allowed attachment.
        assertFalse(ready(restored.copy(usbPending = null), usb = false))
        assertTrue(ready(restored.copy(usbPending = null), usb = true))
    }
    @Test fun savedReceiptNeverSubstitutesForCurrentBluetoothOrUsbAccess() {
        val classic = DongleDraft(address = mac, receipt = DongleReceipt("classic", "Adapter", mac, "", "35000", 115200))
        assertFalse(ready(classic, phone = false, paired = true))
        assertFalse(ready(classic, paired = false))
        assertFalse(ready(classic, paired = true, pending = true))
        assertTrue(ready(classic, paired = true))
        val cx = classic.copy(transport = "ble")
        assertFalse(ready(cx, paired = true, cx = false))
        assertTrue(ready(cx, paired = false, cx = true))
        assertFalse(ready(cx, cx = true, pending = true))
        assertFalse(ready(classic.copy(address = "bad"), paired = true))
    }
    @Test fun wifiRequiresExplicitNetworkAcknowledgementAndDocumentedEndpoint() {
        val wifi = DongleDraft(transport = "tcp", host = "192.168.0.10")
        assertFalse(ready(wifi))
        assertTrue(ready(wifi.copy(wifiAcknowledged = true)))
        assertFalse(ready(wifi.copy(wifiAcknowledged = true, port = "65536")))
        assertFalse(ready(wifi.copy(wifiAcknowledged = true, host = "adapter.local")))
    }
    @Test fun malformedPersistedDraftFallsBackAndUnknownPagesDoNotLoseChoices() {
        val fallback = DongleDraft(transport = "tcp", host = "192.168.0.10")
        assertEquals(fallback, DongleDraft.from("invalid json", fallback))
        val restored = DongleDraft.from(fallback.json().put("page", "removed-page").put("baud", 12345).toString())
        assertEquals(DonglePage.OVERVIEW, restored.page)
        assertEquals(fallback.host, restored.host)
        assertEquals(115200, restored.baud)
    }
    @Test fun obsoleteConnectionReviewReturnsToOverviewWithoutLosingValidSettings() {
        val current = DongleDraft(transport = "tcp", host = "192.168.0.10", port = "35001")
        val restored = DongleDraft.from(current.json().put("page", "REVIEW").toString())
        assertEquals(DonglePage.OVERVIEW, restored.page)
        assertEquals(current.host, restored.host); assertEquals(current.port, restored.port)
    }
    private fun ready(d: DongleDraft, phone: Boolean = true, paired: Boolean = false,
        pending: Boolean = false, usb: Boolean = false, cx: Boolean = false) =
        dongleConfigurationReady(d, phone, paired, pending, usb, cx)
}
