package com.bluegrain.garageaid

import android.bluetooth.BluetoothAdapter
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable internal fun DongleScaffold(
    title: String, back: () -> Unit, help: (() -> Unit)? = null,
    footer: @Composable ColumnScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    val large = LocalConfiguration.current.fontScale >= 1.4f
    val scroll = rememberScrollState()
    LaunchedEffect(title) { scroll.scrollTo(0) }
    Column(Modifier.fillMaxSize()) {
        PageBar(title, back, actions = { if (help != null) TextButton(onClick = help, modifier = Modifier.heightIn(min = 48.dp)) { Text("Help") } })
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            content()
            if (large) footer()
        }
        if (!large) Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), content = footer)
    }
}
@Composable internal fun DongleHeading(title: String, copy: String = "") {
    Text(title, style = MaterialTheme.typography.headlineSmall)
    if (copy.isNotBlank()) Text(copy, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable internal fun DongleNote(text: String, error: Boolean = false) {
    Surface(color = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Text(text, Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, color = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable internal fun DongleAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(16.dp)) { Text(label) }
}
@Composable private fun Step(number: Int, title: String, copy: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Text(number.toString(), Modifier.padding(horizontal = 10.dp, vertical = 5.dp), style = MaterialTheme.typography.labelLarge)
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(copy, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
@Composable private fun Stage(n: Int, transport: String, title: String) {
    val total = if (transport == "tcp") 4 else 5
    Text("${n.coerceAtMost(total)} of $total · $title", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LinearProgressIndicator(progress = { n.coerceAtMost(total).toFloat() / total }, modifier = Modifier.fillMaxWidth())
}
@Composable private fun Identity(title: String, detail: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
@Composable internal fun DeviceChoice(title: String, detail: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedCard(onClick, enabled = enabled, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            RadioButton(selected, onClick = null, enabled = enabled)
        }
    }
}
/** Geometric connection diagram, with complete labels/text instead of product artwork. */
@Composable private fun ConnectionDiagram(usb: Boolean) {
    val ink = MaterialTheme.colorScheme.primary
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Canvas(Modifier.fillMaxWidth().height(90.dp).semantics {
                contentDescription = if (usb) "Vehicle OBD port, diagnostic adapter, USB adapter if needed, Android phone" else "Vehicle OBD port, wireless diagnostic adapter, Android phone"
            }) {
                val unit = size.width / 340f
                fun pt(x: Float, y: Float) = Offset(x * unit, y * size.height / 110f)
                val stroke = Stroke(2.dp.toPx())
                val port = Path().apply { moveTo(pt(4f, 35f).x, pt(4f, 35f).y); lineTo(pt(58f, 35f).x, pt(58f, 35f).y); lineTo(pt(52f, 65f).x, pt(52f, 65f).y); lineTo(pt(10f, 65f).x, pt(10f, 65f).y); close() }
                drawPath(port, ink, style = stroke)
                repeat(2) { row -> repeat(6) { column -> drawCircle(ink, 1.3.dp.toPx(), pt(15f + column * 6.5f, 45f + row * 9f)) } }
                drawLine(ink, pt(58f, 50f), pt(95f, 50f), stroke.width)
                drawRoundRect(ink, pt(95f, 24f), Size(54f * unit, size.height * 0.52f), CornerRadius(8f * unit), style = stroke)
                drawRoundRect(ink, pt(278f, 12f), Size(48f * unit, size.height * 0.75f), CornerRadius(8f * unit), style = stroke)
                drawLine(ink, pt(292f, 22f), pt(313f, 22f), stroke.width)
                if (usb) {
                    drawLine(ink, pt(149f, 50f), pt(218f, 50f), stroke.width)
                    drawRoundRect(ink, pt(218f, 43f), Size(22f * unit, size.height * 0.14f), CornerRadius(3f * unit), style = stroke)
                    drawLine(ink, pt(240f, 50f), pt(278f, 50f), stroke.width)
                } else repeat(3) { n -> drawArc(ink, -45f, 90f, false, pt(168f - n * 9f, 40f - n * 10f), Size((25f + n * 20f) * unit, (25f + n * 20f) * unit), style = stroke) }
            }
            if (LocalConfiguration.current.fontScale >= 1.4f) {
                Text(if (usb) "Left to right: OBD port, adapter, USB adapter, phone."
                    else "Left to right: OBD port, adapter, wireless connection, phone.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("OBD port", "Adapter", if (usb) "USB adapter" else "Wireless", "Phone").forEach {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text(if (usb) "Use a USB adapter for your phone if needed." else "Keep the phone near the powered adapter.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable internal fun ObdDongleSetup(
    prefs: GarageAidPreferences, connection: ObdConnectionState, close: () -> Unit, vehicle: () -> Unit, vehicleName: String,
) {
    val context = LocalContext.current
    val d = connection.draft
    val available = connection.busy.isBlank()
    var denied by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    var validation by rememberSaveable(d.page) { mutableStateOf("") }
    var helpTopic by rememberSaveable { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        denied = result.values.any { !it }; connection.refresh()
        connection.message(if (denied) "Access was not allowed. Your choices are kept; you can allow it in Android settings." else "Phone access checked. No scan or pairing started.", denied)
    }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        connection.refresh(); connection.message("Returned from Android. No scan, pairing or vehicle read started.")
    }
    fun go(page: DonglePage) { validation = ""; connection.navigate(page) }
    fun settings(action: String) { if (!openRecoverySettings(context, action)) connection.message("Open this setting in Android, then return here. Your choices are kept.", true) }
    fun phoneAccess() {
        connection.refresh()
        val phone = connection.phone
        when {
            phone.power == BluetoothPower.UNSUPPORTED -> go(DonglePage.TYPE)
            phone.power == BluetoothPower.PERMISSION_REQUIRED || !phone.scanPermission -> if (denied) settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) else permission.launch(ObdBluetoothPolicy.permissions(Build.VERSION.SDK_INT, true))
            phone.power == BluetoothPower.OFF -> runCatching { enable.launch(android.content.Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }.onFailure { settings(Settings.ACTION_BLUETOOTH_SETTINGS) }
            phone.locationEnabled == false -> settings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            phone.canScan -> go(DonglePage.DEVICES)
            else -> settings(Settings.ACTION_BLUETOOTH_SETTINGS)
        }
    }
    fun guideControl(action: String) {
        when (action) {
            "phone_access" -> phoneAccess()
            "scan" -> connection.scan()
            "pair" -> connection.pairOrCheckCx()
            "check_pairing" -> connection.checkPairing()
            "usb_access" -> connection.grantUsb()
            "check_usb" -> connection.checkUsbAccess()
            "wifi_settings" -> settings(Settings.ACTION_WIFI_SETTINGS)
            "confirm_network" -> { connection.change { it.copy(wifiAcknowledged = true, adapter = "Wi-Fi OBD adapter") }; go(DonglePage.ENDPOINT) }
            "confirm_baud" -> { connection.change { it.copy(rateConfirmed = true) }; go(DonglePage.REVIEW) }
            "save" -> connection.save()
        }
    }
    fun confirmGuide() {
        runCatching { guideControl(connection.confirmGuideProposal()) }.onFailure {
            connection.message((it as? Exception)?.userMessage("The guide changed. Review this page and ask again.") ?: "Review this page and ask again.", true)
        }
    }
    val nextPhysical = when { d.bluetooth -> DonglePage.ACCESS; d.transport == "usb" -> DonglePage.DEVICES; else -> DonglePage.NETWORK }
    val progress = when (d.page) { DonglePage.USB_ACCESS -> 3; DonglePage.SERIAL, DonglePage.PAIR -> 4; DonglePage.REVIEW -> 5; DonglePage.DEVICES -> if (d.transport == "usb") 2 else 3; DonglePage.ENDPOINT -> 3; else -> 2 }
    fun back() { if (!connection.back()) close() }
    RecoveryPage(::back) {
        DongleScaffold(if (d.page == DonglePage.PAIR && d.transport == "ble") "Connect OBDLink CX" else d.page.title, ::back,
            help = if (d.page != DonglePage.HELP) ({ go(DonglePage.HELP) }) else null,
            footer = {
                if (connection.guideProposal != null) {
                    DongleAction("Confirm: ${connection.guideProposal!!.label}", available, ::confirmGuide)
                } else if (!available) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(connection.busy, style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = connection::cancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancel waiting; keep progress") }
                } else when (d.page) {
                    DonglePage.OVERVIEW -> if (d.receipt != null || d.adapter.isNotBlank()) {
                        DongleAction(if (connection.ready) "Review connection" else "Continue dongle setup") { go(DonglePage.REVIEW) }
                    } else TextButton(onClick = { go(DonglePage.HELP) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Help me identify my adapter") }
                    DonglePage.TYPE -> DongleAction("Continue with ${DongleTransport.from(d.transport).title}") { go(DonglePage.PHYSICAL) }
                    DonglePage.PHYSICAL -> DongleAction(when { d.bluetooth -> "Check phone access"; d.transport == "usb" -> "Find attached USB devices"; else -> "Connect to adapter Wi-Fi" }) { go(nextPhysical) }
                    DonglePage.ACCESS -> {
                        val phone = connection.phone
                        val label = when {
                            phone.power == BluetoothPower.UNSUPPORTED -> "Choose another connection"
                            phone.power == BluetoothPower.PERMISSION_REQUIRED || !phone.scanPermission -> if (denied) "Open app permissions" else if (Build.VERSION.SDK_INT == 30) "Allow discovery access" else "Allow Nearby devices"
                            phone.power == BluetoothPower.OFF -> "Enable Bluetooth"
                            phone.power == BluetoothPower.TURNING_ON -> "Waiting for Android…"
                            phone.power == BluetoothPower.UNKNOWN -> "Open Bluetooth settings"
                            phone.locationEnabled == false -> "Open Location settings"
                            else -> "Find my dongle"
                        }
                        DongleAction(label, phone.power != BluetoothPower.TURNING_ON) {
                            connection.refresh()
                            when {
                                phone.power == BluetoothPower.UNSUPPORTED -> go(DonglePage.TYPE)
                                phone.power == BluetoothPower.PERMISSION_REQUIRED || !phone.scanPermission -> if (denied) settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) else permission.launch(ObdBluetoothPolicy.permissions(Build.VERSION.SDK_INT, true))
                                phone.power == BluetoothPower.OFF -> runCatching { enable.launch(android.content.Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }.onFailure { settings(Settings.ACTION_BLUETOOTH_SETTINGS) }
                                phone.locationEnabled == false -> settings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                phone.canScan -> { go(DonglePage.DEVICES); connection.scan() }
                                else -> settings(Settings.ACTION_BLUETOOTH_SETTINGS)
                            }
                        }
                    }
                    DonglePage.DEVICES -> if (d.bluetooth) DongleAction("Scan for adapters") { connection.scan() } else DongleAction("Refresh attached USB devices") { connection.refresh() }
                    DonglePage.USB_ACCESS -> {
                        when {
                            d.usbPending != null -> DongleAction("Check USB access", onClick = connection::checkUsbAccess)
                            connection.selectedUsb == null -> DongleAction("Choose USB device") { go(DonglePage.DEVICES) }
                            connection.usbAllowed -> DongleAction("Set serial speed") { go(DonglePage.SERIAL) }
                            else -> DongleAction("Open Android USB prompt", onClick = connection::grantUsb)
                        }
                    }
                    DonglePage.SERIAL -> DongleAction("Use ${d.baud} baud") { connection.change { it.copy(rateConfirmed = true) }; go(DonglePage.REVIEW) }
                    DonglePage.PAIR -> when {
                        connection.pairUnknown -> DongleAction("Check pairing status", onClick = connection::checkPairing)
                        !BluetoothReadiness.validAddress(d.address) -> DongleAction("Choose your adapter") { go(DonglePage.DEVICES) }
                        connection.phone.power != BluetoothPower.ON -> DongleAction("Check phone access") { go(DonglePage.ACCESS) }
                        connection.ready -> DongleAction("Review connection") { go(DonglePage.REVIEW) }
                        else -> DongleAction(if (d.transport == "ble") "Connect selected CX" else "Pair selected adapter", onClick = connection::pairOrCheckCx)
                    }
                    DonglePage.NETWORK -> {
                        DongleAction("Open Android Wi-Fi settings") { settings(Settings.ACTION_WIFI_SETTINGS) }
                        TextButton(onClick = { connection.change { it.copy(wifiAcknowledged = true, adapter = "Wi-Fi OBD adapter") }; go(DonglePage.ENDPOINT) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("I’ve selected the adapter network") }
                    }
                    DonglePage.ENDPOINT -> DongleAction("Review connection") {
                        if (TaskReadiness.tcpConfigured(d.host, d.port.toIntOrNull() ?: 0)) go(DonglePage.REVIEW)
                        else validation = "Enter an IPv4 address with four numbers from 0 to 255, and a TCP port from 1 to 65535."
                    }
                    DonglePage.REVIEW -> {
                        DongleAction("Save connection settings", connection.ready, connection::save)
                        if (connection.ready && d.receipt != null && connection.savedCurrent)
                            TextButton(onClick = vehicle, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Test vehicle connection") }
                        if (!connection.ready) TextButton(onClick = { go(connection.unfinishedPage()) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Continue unfinished setup") }
                    }
                    DonglePage.ADDRESS -> DongleAction("Use this address") {
                        if (!BluetoothReadiness.validAddress(d.address)) validation = "Enter all six pairs, for example AA:BB:CC:DD:EE:FF."
                        else { connection.change { it.copy(adapter = "Manually entered adapter") }; connection.refresh(); go(DonglePage.PAIR) }
                    }
                    DonglePage.HELP, DonglePage.DETAILS -> OutlinedButton(onClick = { back() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Return to setup") }
                }
            }) {
            if (d.page !in setOf(DonglePage.OVERVIEW, DonglePage.TYPE, DonglePage.HELP, DonglePage.DETAILS, DonglePage.ADDRESS))
                Stage(if (d.page == DonglePage.PHYSICAL) 1 else progress, d.transport, when (d.page) {
                    DonglePage.PHYSICAL -> "Physical connection"; DonglePage.ACCESS -> "Phone access"; DonglePage.DEVICES -> "Choose dongle"
                    DonglePage.PAIR -> if (d.transport == "ble") "CX connection" else "Android pairing"; DonglePage.USB_ACCESS -> "USB access"
                    DonglePage.SERIAL -> "Connection settings"; DonglePage.NETWORK -> "Adapter network"; DonglePage.ENDPOINT -> "TCP address"; else -> "Review"
                })
            Text(vehicleName, style = MaterialTheme.typography.titleMedium)
            when (d.page) {
                DonglePage.OVERVIEW -> {
                    if (d.receipt == null && d.adapter.isBlank()) {
                        DongleHeading("Connect your dongle", "Choose its connection. I’ll guide you through the setup.")
                        DongleTransport.entries.forEach { transport -> SettingRow(if (transport == DongleTransport.TCP) R.drawable.ui_wifi else if (transport == DongleTransport.USB) R.drawable.ui_devices else R.drawable.ui_bluetooth,
                            transport.title, transport.detail, { connection.chooseTransport(transport.id) }, available) }
                    } else {
                        DongleHeading(if (connection.savedCurrent) "Your adapter is configured" else if (d.receipt != null) "Review your changes" else "Continue your dongle setup", "Saved settings and current device access are separate. A vehicle test is always your next deliberate action.")
                        d.receipt?.let { Identity("Saved adapter", "${DongleTransport.from(it.transport).title} · ${it.adapter}") }
                        DongleNote(if (!connection.savedCurrent) "These changes are not saved yet. Review and save them before testing a vehicle." else if (connection.ready) "Phone-side configuration ready. Vehicle communication is not established by this page." else "Connection needs attention. Saved settings and captures are kept.")
                        SettingRow(R.drawable.ui_devices, "Connection type", DongleTransport.from(d.transport).title, { go(DonglePage.TYPE) })
                        SettingRow(R.drawable.ui_settings, "Connection details", "Address, serial speed and supported profiles", { go(DonglePage.DETAILS) })
                        SettingRow(R.drawable.ui_obd, "Vehicle & readings", "Test this vehicle or review saved captures", vehicle)
                    }
                }
                DonglePage.TYPE -> {
                    DongleHeading("How does it connect?", "Match the connection on your adapter. Bluetooth comes first; all four supported choices remain available.")
                    DongleTransport.entries.forEach { transport -> DeviceChoice(transport.title, transport.detail, d.transport == transport.id, available) { connection.chooseTransport(transport.id) } }
                    DongleNote("A USB socket used only for power does not make a wireless dongle a USB diagnostic adapter.")
                }
                DonglePage.PHYSICAL -> {
                    DongleHeading(if (d.transport == "usb") "Follow the cable" else "Start beside the vehicle")
                    ConnectionDiagram(d.transport == "usb")
                    Step(1, if (d.transport == "ble") "Plug the CX into the OBD port" else "Plug in and power the adapter", "The OBD port is usually under the driver’s dashboard. Park the vehicle and follow its manual and the adapter instructions for ignition.")
                    when (d.transport) {
                        "usb" -> { Step(2, "Connect the phone", "Plug the dongle’s USB cable into your phone. If it does not fit, use a USB adapter for your phone that carries data. A charge-only cable will not work."); Step(3, "Choose the attached device", "Android will ask for access to the device you select. USB does not need Bluetooth pairing.") }
                        "tcp" -> { Step(2, "Find its network name", "Use the network name and password printed on the adapter or in its instructions."); Step(3, "Keep its address instructions handy", "You’ll enter the documented IPv4 address and TCP port. There is no universal address.") }
                        "ble" -> { Step(2, "Keep the phone nearby", "OBDLink CX has no Pair button. Close another OBD app if it is using the adapter."); Step(3, "Choose the CX inside GarageAid", "Android may ask to pair when the app opens its BLE service. Respond using the CX instructions.") }
                        else -> { Step(2, "Get the phone ready", "Allow phone access and enable Bluetooth next. Before scanning, use the adapter’s instructions to enter pairing mode if required."); Step(3, "Use its own pairing instructions", "OBDLink LX and MX+ have a physical Pair button; generic ELM adapters differ. Do not hold a reset button or guess a PIN.") }
                    }
                }
                DonglePage.ACCESS -> {
                    DongleHeading("Get the phone ready", "Allow access before looking for your adapter.")
                    Identity("Bluetooth", when (connection.phone.power) { BluetoothPower.ON -> "On"; BluetoothPower.OFF -> "Off"; BluetoothPower.PERMISSION_REQUIRED -> "Access not allowed"; BluetoothPower.UNSUPPORTED -> "No Bluetooth hardware reported"; BluetoothPower.TURNING_ON -> "Turning on…"; BluetoothPower.UNKNOWN -> "Unknown · check Android settings" })
                    DongleNote(if (Build.VERSION.SDK_INT == 30) "Android 11 requires Location permission and Location services for scanning. GarageAid does not derive your location." else "Nearby devices access lets GarageAid find and connect to the dongle you choose. Allowing access does not start scanning or pairing.")
                    if (denied) TextButton(onClick = { settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open app permissions") }
                    TextButton(onClick = { go(DonglePage.TYPE) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose another connection") }
                }
                DonglePage.DEVICES -> {
                    DongleHeading(if (d.transport == "usb") "Which USB device is yours?" else "Choose your dongle", "Select the device you recognize. Its name alone does not prove compatibility.")
                    if (d.transport == "usb") {
                        if (connection.inventoryFailure.isNotBlank()) DongleNote("The phone could not provide USB devices. Check phone USB-accessory support and the cable, then refresh.", true)
                        else if (connection.usbRows.isEmpty()) DongleNote("No USB devices are attached. Check the USB adapter for your phone and the data cable, then refresh.")
                        if (connection.usbRows.groupBy { it.identity.vendor to it.identity.product }.any { it.value.size > 1 }) DongleNote("Identical bridges are attached. When no operation is active, unplug only the intended adapter and refresh to identify it. Reconnect and choose the new attachment explicitly.")
                        connection.usbRows.forEach { row -> DeviceChoice(row.profile?.label ?: "Unsupported USB device", "%04X:%04X · %s · %s".format(row.identity.vendor, row.identity.product, row.identity.name, if (row.profile == null) "Unsupported profile" else if (row.permitted) "Access granted" else "Access needed"), connection.selectedUsb?.identity == row.identity, available && row.profile != null) { connection.selectUsb(row) } }
                        DongleNote("Supported FTDI bridges are selectable. Cameras, composite devices and other serial chips are unsupported. Bridge identity does not verify OBD or vehicle support.")
                    } else {
                        if (d.transport == "classic") DongleNote("Before scanning: enter pairing mode if your adapter’s manual requires it. Press and release its Pair button only if that model has one. Pairing windows vary by model.")
                        if (connection.scanStatus.isNotBlank()) DongleNote(connection.scanStatus)
                        connection.found.forEach { row -> DeviceChoice(row.name, "${row.address} · Found in the last completed scan · ${if (row.paired) "Paired" else "Not paired"}", row.address == d.address, available) { connection.selectBluetooth(row) } }
                        if (connection.pairedDevices.isNotEmpty()) {
                            Text("Previously paired · proximity unknown", style = MaterialTheme.typography.titleSmall)
                            connection.pairedDevices.forEach { row -> DeviceChoice(row.name, row.address, row.address == d.address, available) { connection.selectBluetooth(row) } }
                        }
                        if (connection.found.isEmpty() && connection.scanStatus.isBlank()) DongleNote("No scan has run. Scanning is an explicit action; it never chooses or pairs a device automatically.")
                        TextButton(onClick = { go(DonglePage.ADDRESS) }, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) { Text("Enter a known Bluetooth address") }
                    }
                }
                DonglePage.USB_ACCESS -> {
                    DongleHeading(if (d.usbPending != null) "Check USB access before retrying" else "Allow this USB device", "Access belongs to one Android attachment. It is not a vehicle connection.")
                    Identity(connection.selectedUsb?.label ?: "No current attachment selected", if (connection.usbAllowed) "Android access allowed · checked on this page" else "Access not confirmed")
                    DongleNote(if (d.usbPending != null) "Waiting ended before access was confirmed. Dismiss any remaining Android prompt, then Check USB access. Checking does not send a new permission request." else "Android access ends when the device is disconnected. Reconnect, choose the attachment and check access again. Camera permissions stay separate.")
                    TextButton(onClick = { go(DonglePage.DEVICES) }, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose another USB device") }
                }
                DonglePage.SERIAL -> {
                    DongleHeading("Match the serial speed", "Use the rate in the adapter’s instructions. This is the phone-to-adapter speed, not the vehicle bus speed.")
                    ObdUsbProfiles.baudRates.forEach { baud -> DeviceChoice("$baud baud", if (baud == 115200) "Initial app value · not detected from hardware" else "Use only if documented for your adapter", d.baud == baud, available) { connection.change { it.copy(baud = baud, rateConfirmed = false) } } }
                    DongleNote("GarageAid will not try other speeds automatically. Changing the rate requires fresh ECU discovery. Serial format is fixed at 8 data bits, no parity, 1 stop bit and no flow control.")
                }
                DonglePage.PAIR -> {
                    DongleHeading(if (connection.pairUnknown) "Check pairing before retrying" else if (d.transport == "ble") "Connect to your selected CX" else "Pair your selected adapter")
                    Identity(d.adapter.ifBlank { "No adapter selected" }, d.address)
                    DongleNote(when {
                        connection.pairUnknown -> "The previous Android request was for ${connection.pendingPairAddress}. Its outcome is not confirmed. Check its status first; no pairing or BLE connection will be repeated automatically."
                        d.transport == "ble" -> "CX has no Pair button. The app will check its BLE service without sending vehicle commands. Android may request pairing; follow the CX instructions. The temporary test connection is then closed."
                        else -> "If Android asks for a PIN, use the one in your adapter’s instructions. Pairing lets the phone trust this adapter; it does not establish vehicle communication."
                    })
                    TextButton(onClick = { settings(Settings.ACTION_BLUETOOTH_SETTINGS) }, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open Android Bluetooth settings") }
                }
                DonglePage.NETWORK -> {
                    DongleHeading("Join the adapter’s Wi-Fi", "Use its network name and password from the adapter instructions.")
                    ConnectionDiagram(false)
                    ConnectionHealth(prefs)
                    DongleNote("Android network status and an adapter response are different observations. Confirm below only after selecting the adapter network yourself. AI may be unavailable on a network without internet; local commands remain useful.")
                }
                DonglePage.ENDPOINT -> {
                    DongleHeading("Use the adapter’s address", "Copy the values from its instructions. There is no universal adapter address.")
                    OutlinedTextField(d.host, { value -> connection.change { it.copy(host = value.take(15)) } }, label = { Text("Adapter IPv4 address") }, singleLine = true, enabled = available, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(d.port, { value -> connection.change { it.copy(port = value.take(5)) } }, label = { Text("TCP port") }, supportingText = { Text("1–65535. The initial app value is 35000; your adapter may differ.") }, singleLine = true, enabled = available, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                }
                DonglePage.REVIEW -> {
                    DongleHeading("Here’s what is set", "Saving configuration does not start ECU discovery, a diagnostic read or an upload.")
                    SettingRow(R.drawable.ui_devices, "Connection", DongleTransport.from(d.transport).title, { go(DonglePage.TYPE) })
                    Identity("Selected adapter", if (d.transport == "usb") connection.selectedUsb?.label ?: "No current USB attachment · saved settings kept" else d.adapter.ifBlank { d.address.ifBlank { "Not selected" } })
                    when (d.transport) {
                        "usb" -> { SettingRow(R.drawable.ui_devices, "USB access", if (d.usbPending != null) "Outcome unknown · check status" else if (connection.usbAllowed) "Allowed for current attachment" else "Needed", { go(DonglePage.USB_ACCESS) }); SettingRow(R.drawable.ui_settings, "Serial speed", "${d.baud} baud · ${if (d.rateConfirmed) "Confirmed by you" else "Not confirmed"}", { go(DonglePage.SERIAL) }) }
                        "tcp" -> SettingRow(R.drawable.ui_wifi, "Adapter address", "${d.host}:${d.port}", { go(DonglePage.ENDPOINT) })
                        else -> SettingRow(R.drawable.ui_bluetooth, if (d.transport == "ble") "CX service check" else "Android pairing", if (connection.pairUnknown) "Outcome unknown" else if (connection.ready) "Checked; vehicle not tested" else "Needs attention", { go(DonglePage.PAIR) })
                    }
                    DongleNote("Vehicle communication is not established by configuration or pairing. Previously saved captures are historical evidence, not proof of a current connection.")
                }
                DonglePage.DETAILS -> {
                    DongleHeading("Connection details", "Inspect the supported profile. Use only values documented for your adapter.")
                    SettingRow(R.drawable.ui_devices, "Connection type", DongleTransport.from(d.transport).title, { go(DonglePage.TYPE) })
                    when (d.transport) {
                        "usb" -> { SettingRow(R.drawable.ui_settings, "Serial speed", "${d.baud} baud", { go(DonglePage.SERIAL) }); DongleNote("FTDI 0403:6001 or 0403:6015 only, with one vendor serial interface and matching 64-byte bulk endpoints. Fixed 8N1, no flow control. Cameras, composite devices and other serial chips are excluded. A bridge match does not verify ELM or vehicle support.") }
                        "tcp" -> SettingRow(R.drawable.ui_wifi, "IPv4 address & TCP port", "${d.host}:${d.port}", { go(DonglePage.ENDPOINT) })
                        else -> { SettingRow(R.drawable.ui_bluetooth, "Bluetooth address", d.address.ifBlank { "Not selected" }, { go(DonglePage.ADDRESS) }); DongleNote(if (d.transport == "ble") "OBDLink CX only: FFF0 service, FFF1 notifications and FFF2 writes. Other BLE layouts and J1850 are unsupported." else "ELM-compatible Bluetooth Serial Port Profile (SPP). Pair before a serial connection. Device names do not establish compatibility.") }
                    }
                    DongleNote("Changing the transport, identity, address or speed invalidates prior ECU readiness. You can review saved evidence without repeating its acquisition.")
                }
                DonglePage.ADDRESS -> {
                    DongleHeading("Enter the Bluetooth address", "Manual entry does not verify the device is nearby or supports this profile.")
                    OutlinedTextField(d.address, { value -> connection.change { it.copy(address = value.uppercase().take(17)) } }, label = { Text("Bluetooth MAC address") }, supportingText = { Text("Six pairs, separated by colons: AA:BB:CC:DD:EE:FF") }, singleLine = true, enabled = available, modifier = Modifier.fillMaxWidth())
                }
                DonglePage.HELP -> {
                    DongleHeading("A hand with the hardware", "These local instructions remain available without AI.")
                    listOf("port" to "Where is the OBD port?", "usb" to "Which USB cable do I need?", "pair" to "Do I need to pair it?", "missing" to "Why isn’t it showing up?").forEach { (id, title) ->
                        TextButton(onClick = { helpTopic = id }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(title) }
                    }
                    if (helpTopic.isNotBlank()) DongleNote(when (helpTopic) {
                        "port" -> "Usually under the driver’s dashboard. Check the vehicle manual for its exact location. Do not force a connector that does not fit."
                        "usb" -> "Connect the dongle’s USB cable to your phone. If the plug does not fit, use a USB adapter for your phone that carries data. The phone must support USB accessories. No USB debugging or Windows driver is required."
                        "pair" -> "Classic Bluetooth uses Android pairing. CX uses an in-app BLE connection and may show an Android prompt; it has no Pair button. USB uses device access. Wi-Fi uses the adapter network."
                        else -> "Check power, the correct cable and the supported profile. For Bluetooth, check its model-specific pairing mode just before scanning. Another app may already be using the adapter."
                    })
                }
            }
            ObdGuideHelp(prefs, connection)
            if (validation.isNotBlank()) Text(validation, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (d.status.isNotBlank()) DongleNote(d.status, d.error)
        }
    }
}
