package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

internal enum class AccessStatus(val label: String) {
    CONFIGURED("Configured"), NEEDED("Access needed"), UNKNOWN("Cannot verify access");
    companion object { fun from(allowed: Boolean?) = when(allowed) { true -> CONFIGURED; false -> NEEDED; null -> UNKNOWN } }
}

/** A status observation never requests permission or starts the capability. */
@Composable internal fun DeviceAccessRow(title: String, detail: String, status: AccessStatus, icon: Int,
    enabled: Boolean = true, onAccess: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        GarageAidIcon(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(status.label, style = MaterialTheme.typography.labelMedium)
        }
        TaskAction(onAccess, modifier = Modifier.uiHelp("Open Android settings or device consent. Only the user can authorize access.", localConsent = true), enabled = enabled, label = "$title: ${status.label}. Open Android access settings",
            icon = when(status) { AccessStatus.CONFIGURED -> R.drawable.ui_check; AccessStatus.NEEDED -> R.drawable.ui_settings; AccessStatus.UNKNOWN -> R.drawable.ui_knowledge_pending })
    }
    HorizontalDivider()
}

@Composable internal fun PermissionAccessRow(title: String, detail: String, permission: String, icon: Int,
    enabled: Boolean = true, privacyBlocked: Boolean = false) {
    val context = LocalContext.current
    val revision = readinessRevision()
    val allowed = remember(revision, permission, privacyBlocked) { runCatching {
        !privacyBlocked && ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }.getOrNull() }
    DeviceAccessRow(title, detail, AccessStatus.from(allowed), icon, enabled) {
        openRecoverySettings(context, if(privacyBlocked) Settings.ACTION_PRIVACY_SETTINGS else Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}

@Composable internal fun CameraAccessRow(source: String, enabled: Boolean = true) {
    val context = LocalContext.current
    if(source.startsWith("usb:")) {
        val revision = readinessRevision()
        val appAllowed = remember(revision) { ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED }
        val usbAllowed = remember(revision, source) { UsbCameraSource.accessAllowed(context, source) }
        val allowed = if(!appAllowed) false else usbAllowed
        DeviceAccessRow("USB camera", "Android camera permission and consent for the selected attachment only.", AccessStatus.from(allowed), R.drawable.ui_photo, enabled) {
            if(!appAllowed) openRecoverySettings(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            else if(usbAllowed == true) openRecoverySettings(context, "android.settings.USB_SETTINGS")
            else runCatching { UsbCameraSource.requestPermission(context, source) }.onFailure { GarageAidRuntime.status("Reconnect the selected USB camera and review access again.") }
        }
    } else PermissionAccessRow("Camera", "One permission for photos, video and VIN scanning.", Manifest.permission.CAMERA, R.drawable.ui_photo, enabled)
}

@Composable internal fun BluetoothAccessRow(enabled: Boolean = true, onAccess: (() -> Unit)? = null) {
    val context = LocalContext.current
    val revision = readinessRevision()
    val phone = remember(revision) { TaskReadiness.bluetooth(context, "") }
    val status = when(phone.power) {
        BluetoothPower.ON -> AccessStatus.from(phone.scanPermission && phone.locationEnabled != false)
        BluetoothPower.UNKNOWN, BluetoothPower.UNSUPPORTED -> AccessStatus.UNKNOWN
        else -> AccessStatus.NEEDED
    }
    DeviceAccessRow("Bluetooth", "Nearby-device access and radio availability. Pairing and vehicle communication are separate.", status, R.drawable.ui_bluetooth, enabled) {
        if (onAccess != null) onAccess() else openRecoverySettings(context, when {
            phone.power == BluetoothPower.PERMISSION_REQUIRED || !phone.scanPermission -> Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            phone.locationEnabled == false -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            else -> Settings.ACTION_BLUETOOTH_SETTINGS
        })
    }
}
