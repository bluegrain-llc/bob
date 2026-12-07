package com.bluegrain.garageaid

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ParkedHeadsetDeviceTest {
    @Test fun parkedEntryPointsCannotAccessBluetoothOrWifi() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertFalse(BuildConfig.HEADSET_ENABLED)
        assertTrue(HeadsetConnection.devices(context).isEmpty())
        @Suppress("DEPRECATION")
        val permissions = context.packageManager.getPackageInfo(context.packageName,
            android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toSet()
        assertTrue(permissions.none { it.startsWith("android.permission.BLUETOOTH") })
        assertFalse("android.permission.NEARBY_WIFI_DEVICES" in permissions)
        assertFalse("android.permission.CHANGE_WIFI_STATE" in permissions)
        assertFalse("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" in permissions)
        val source = "headset:AA:BB:CC:DD:EE:FF"
        val connection = HeadsetConnection(context, source.removePrefix("headset:"))
        try {
            val calls: List<suspend () -> Unit> = listOf(
                { connection.connect() },
                { HeadsetSource(context, source).use { it.capture() }; Unit },
                { HeadsetTransfer.open(context, connection).close(); Unit },
            )
            calls.forEach { call ->
                val error = runCatching { call() }.exceptionOrNull()
                assertTrue(error is IllegalStateException)
                assertEquals("Headset support is disabled", error?.message)
            }
        } finally { connection.close() }
    }
}
