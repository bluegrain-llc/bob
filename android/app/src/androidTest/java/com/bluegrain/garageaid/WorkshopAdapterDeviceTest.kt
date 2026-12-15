package com.bluegrain.garageaid

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class WorkshopAdapterDeviceTest {
    private fun fixture(test: (Context, GarageAidPreferences) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val key = "adapter-test-${UUID.randomUUID()}"
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(key, mode)
        }
        try { test(context, GarageAidPreferences(context)) }
        finally { base.deleteSharedPreferences(key) }
    }
    @Test fun registrationsAndSelectionPersistAndPersonalSettingsStayIndependent() = fixture { context, prefs ->
        prefs.appView = AppView.PERSONAL
        val personal = DongleDraft(transport = "tcp", adapter = "My adapter", host = "192.168.1.10", port = "35001")
        prefs.applyObdConnection(personal)
        prefs.appView = AppView.WORKSHOP
        prefs.migrateWorkshopAdapter()
        assertTrue(prefs.workshopAdapters.isEmpty())
        val first = prefs.registerWorkshopAdapter("Wi-Fi bench")
        prefs.applyObdConnection(DongleDraft(transport = "tcp", adapter = "Bench TCP", host = "192.168.0.10", port = "35002", wifiAcknowledged = true))
        val second = prefs.registerWorkshopAdapter("Bluetooth trolley")
        prefs.applyObdConnection(DongleDraft(adapter = "ELM fixture", address = "AA:BB:CC:DD:EE:FF"))
        val restored = GarageAidPreferences(context)
        assertEquals(listOf(first, second), restored.workshopAdapters.map { it.id })
        assertEquals(second, restored.selectedWorkshopAdapter)
        restored.selectWorkshopAdapter(first)
        assertEquals("192.168.0.10", restored.obdHost); assertEquals(35002, restored.obdPort)
        assertFalse(DongleDraft.from(restored.obdSetupDraft).wifiAcknowledged)
        restored.appView = AppView.PERSONAL
        assertEquals(personal.host, restored.obdHost); assertEquals(35001, restored.obdPort)
        assertFalse(UiCatalog.available(AppView.PERSONAL).any { it.route in setOf("clients", "worklog") })
        restored.appView = AppView.WORKSHOP
        assertEquals(first, restored.selectedWorkshopAdapter)
        assertEquals("192.168.0.10", restored.obdHost)
        restored.selectWorkshopAdapter(second)
        assertEquals("classic", restored.obdTransport); assertEquals("AA:BB:CC:DD:EE:FF", restored.obdBluetoothAddress)
        assertEquals("", restored.obdPairingPending)
    }
    @Test fun deletingASavedProfileNeverSelectsAnotherProfile() = fixture { context, prefs ->
        prefs.appView = AppView.WORKSHOP
        val inactive = prefs.registerWorkshopAdapter("Inactive")
        val active = prefs.registerWorkshopAdapter("Active")
        prefs.applyObdConnection(DongleDraft(transport = "tcp", host = "192.168.1.10"))
        val before = prefs.obdSetupDraft
        prefs.removeWorkshopAdapter(inactive)
        assertEquals(active, prefs.selectedWorkshopAdapter)
        assertEquals(before, prefs.obdSetupDraft)
        val workbench = prefs.registerWorkshopAdapter("Workbench")
        prefs.selectWorkshopAdapter(active)
        prefs.removeWorkshopAdapter(active)
        val restored = GarageAidPreferences(context)
        assertEquals(listOf(workbench), restored.workshopAdapters.map { it.id })
        assertEquals("", restored.selectedWorkshopAdapter)
        assertEquals("", restored.obdHost)
    }
    @Test fun activeRecordingBlocksAdapterAndViewSwitchesWithoutChangingSettings() = fixture { _, prefs ->
        prefs.appView = AppView.WORKSHOP
        val first = prefs.registerWorkshopAdapter("First")
        val second = prefs.registerWorkshopAdapter("Second")
        val before = prefs.obdSetupDraft
        val previous = ObdMonitoringService.active.value
        try {
            ObdMonitoringService.active.value = "fixture-recording"
            assertTrue(runCatching { prefs.selectWorkshopAdapter(first) }.isFailure)
            assertTrue(runCatching { prefs.registerWorkshopAdapter("Third") }.isFailure)
            assertTrue(runCatching { prefs.appView = AppView.PERSONAL }.isFailure)
            assertEquals(AppView.WORKSHOP, prefs.appView); assertEquals(second, prefs.selectedWorkshopAdapter)
            assertEquals(before, prefs.obdSetupDraft)
            ObdMonitoringService.active.value = null
            ObdMonitoringService.starting.value = "fixture-starting"
            assertTrue(runCatching { prefs.selectWorkshopAdapter(first) }.isFailure)
            assertTrue(runCatching { prefs.appView = AppView.PERSONAL }.isFailure)
        } finally { ObdMonitoringService.active.value = previous; ObdMonitoringService.starting.value = null }
    }
    @Test fun legacyUnsavedDraftDoesNotReplaceActiveConnectionAndTokensChangeOnAdapterSwitch() = fixture { context, prefs ->
        prefs.appView = AppView.WORKSHOP
        prefs.obdTransport = "tcp"; prefs.obdHost = "192.168.0.10"; prefs.obdPort = 35000
        prefs.obdSetupDraft = DongleDraft(transport = "tcp", host = "10.0.0.1", port = "1234",
            receipt = DongleReceipt("tcp", "Existing adapter", "", "192.168.0.10", "35000", 115200)).json().apply { remove("direct_settings") }.toString()
        prefs.migrateWorkshopAdapter()
        val first = prefs.selectedWorkshopAdapter
        assertEquals("192.168.0.10", prefs.workshopAdapters.single().settings.host)
        val scope = CoroutineScope(Dispatchers.Main)
        try {
            val connection = ObdConnectionState(context, prefs, scope)
            val fingerprint = connection.fingerprint
            prefs.registerWorkshopAdapter("Other")
            assertFalse(connection.ready)
            assertTrue(runCatching { connection.change { it.copy(host = "10.0.0.2") } }.isFailure)
            val other = ObdConnectionState(context, prefs, scope)
            assertNotEquals(fingerprint, other.fingerprint)
            prefs.selectWorkshopAdapter(first)
            assertEquals("192.168.0.10", prefs.obdHost)
        } finally { scope.cancel() }
    }
}
