package com.bluegrain.garageaid

import android.bluetooth.BluetoothAdapter
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp

@Composable internal fun DongleScaffold(
    title: String, back: () -> Unit, help: (() -> Unit)? = null,
    progress: Float? = null, stepLabel: String? = null, scrollKey: Any = title, contentTopPadding: Dp = 0.dp,
    footer: @Composable ColumnScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    val large = LocalConfiguration.current.fontScale >= 1.4f
    val scroll = rememberScrollState()
    LaunchedEffect(scrollKey) { scroll.scrollTo(0) }
    val actions: @Composable ColumnScope.() -> Unit = {
        if (stepLabel != null) Text(stepLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        footer()
    }
    Column(Modifier.fillMaxSize()) {
        PageBar(title, back, actions = { if (help != null) TextButton(onClick = help, modifier = Modifier.heightIn(min = 48.dp)) { Text("Help") } })
        if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(3.dp))
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 24.dp).padding(top = contentTopPadding, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            content()
            if (large) actions()
        }
        if (!large) Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), content = actions)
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
@Composable private fun Identity(title: String, detail: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
/** Shared readings choices retain their existing card presentation. */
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
@Composable private fun SetupHeading(title: String, copy: String = "") {
    Text(title, style = MaterialTheme.typography.headlineSmall)
    if (copy.isNotBlank()) Text(copy, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable private fun DongleChoice(title: String, detail: String, selected: Boolean, enabled: Boolean = true, icon: Int? = null, onClick: () -> Unit) {
    Surface(color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)) {
        Row(Modifier.heightIn(min = 80.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (icon != null) CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) { GarageAidIcon(icon) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium,
                    color = if (!enabled) MaterialTheme.colorScheme.onSurfaceVariant else if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
                if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodyMedium,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            RadioButton(selected, onClick = null, enabled = enabled)
        }
    }
}
@Composable internal fun DongleDisclosure(title: String, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable(title) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider()
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }) {
            Text(title, modifier = Modifier.weight(1f))
            GarageAidIcon(R.drawable.ui_arrow, modifier = Modifier.rotate(if (expanded) 270f else 90f))
        }
        if (expanded) Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}
@Composable private fun Detail(copy: String) {
    Text(copy, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable private fun ReviewValue(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
    HorizontalDivider()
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
    prefs: GarageAidPreferences, connection: ObdConnectionState, close: () -> Unit, readings: () -> Unit,
    quickAdapter: String? = null, readStarting: Boolean = false, readNow: () -> Unit = {},
) {
    val context = LocalContext.current
    val d = connection.draft
    UiLocation("${UiFilesystem.basePath()}/${d.page.name.lowercase()}", "Dongle setup: ${d.page.name.lowercase().replace('_', ' ')}. Android permission, pairing, connection and read consent remain separate.")
    val available = connection.busy.isBlank() && !readStarting
    var denied by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    var validation by rememberSaveable(d.page) { mutableStateOf("") }
    var networkOpened by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    LaunchedEffect(connection.phone.power, connection.phone.scanPermission) {
        if (denied && connection.phone.canScan) {
            denied = false
            if (connection.draft.status.startsWith("Access was not allowed.")) connection.message("Phone access checked. No scan or pairing started.")
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        denied = result.values.any { !it }; connection.refresh()
        connection.message(if (denied) "Access was not allowed. Your choices are kept; allow it in Android settings." else "Phone access checked. No scan or pairing started.", denied)
    }
    fun go(page: DonglePage) { validation = ""; connection.navigate(page) }
    fun settings(action: String): Boolean {
        val opened = openRecoverySettings(context, action)
        if (!opened) connection.message("Open this setting in Android, then return here. Your choices are kept.", true)
        return opened
    }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        connection.refresh(); connection.message("Returned from Android. No scan, pairing or vehicle read started.")
    }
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
    fun confirmNetwork() { connection.change { it.copy(wifiAcknowledged = true, adapter = "Wi-Fi OBD adapter") }; go(DonglePage.ENDPOINT) }
    fun guideControl(action: String) {
        when (action) {
            "phone_access" -> phoneAccess()
            "scan" -> connection.scan()
            "pair" -> connection.pairOrCheckCx()
            "check_pairing" -> connection.checkPairing()
            "usb_access" -> connection.grantUsb()
            "check_usb" -> connection.checkUsbAccess()
            "wifi_settings" -> { networkOpened = settings(Settings.ACTION_WIFI_SETTINGS) }
            "confirm_network" -> confirmNetwork()
            "confirm_baud" -> { connection.change { it.copy(rateConfirmed = true) }; go(DonglePage.REVIEW) }
            "save" -> connection.save()
        }
    }
    fun confirmGuide() {
        runCatching { guideControl(connection.confirmGuideProposal()) }.onFailure {
            connection.message((it as? Exception)?.userMessage("The guide changed. Review this page and ask again.") ?: "Review this page and ask again.", true)
        }
    }
    fun back() { if (!connection.back()) close() }
    val fresh = d.receipt == null && d.adapter.isBlank()
    val quickOverview = d.page == DonglePage.OVERVIEW && quickAdapter != null
    val choicePage = d.page == DonglePage.TYPE || d.page == DonglePage.OVERVIEW && fresh && !quickOverview
    val pages = when (d.transport) {
        "tcp" -> listOf(DonglePage.TYPE, DonglePage.PHYSICAL, DonglePage.NETWORK, DonglePage.ENDPOINT, DonglePage.REVIEW)
        "usb" -> listOf(DonglePage.TYPE, DonglePage.PHYSICAL, DonglePage.DEVICES, DonglePage.USB_ACCESS, DonglePage.SERIAL, DonglePage.REVIEW)
        else -> listOf(DonglePage.TYPE, DonglePage.PHYSICAL, DonglePage.ACCESS, DonglePage.DEVICES, DonglePage.PAIR, DonglePage.REVIEW)
    }
    val stage = if (choicePage) 0 else pages.indexOf(d.page)
    val savedOverview = d.page == DonglePage.OVERVIEW && !fresh
    RecoveryPage(::back) {
        DongleScaffold("OBD setup", ::back, help = { connection.guideExpanded = true }, scrollKey = d.page, contentTopPadding = 24.dp,
            progress = if (quickOverview) null else if (stage >= 0) (stage + 1).toFloat() / pages.size else if (savedOverview) 1f else null,
            stepLabel = if (stage >= 0) "Step ${stage + 1} of ${pages.size} · ${DongleTransport.from(d.transport).title}" else null,
            footer = {
                val proposal = connection.guideProposal
                if (readStarting) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Connecting to the dongle…", style = MaterialTheme.typography.bodyMedium)
                } else if (!available) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(connection.busy, style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = connection::cancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancel waiting; keep progress") }
                } else if (proposal != null) {
                    Detail("AI suggests: ${proposal.label}. ${proposal.explanation}")
                    DongleAction("Confirm: ${proposal.label}", onClick = ::confirmGuide)
                    TextButton(onClick = connection::dismissGuideProposal, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Dismiss suggestion") }
                } else when {
                    quickOverview -> {
                        DongleAction("Read $quickAdapter", onClick = readNow)
                        TextButton(onClick = { go(DonglePage.TYPE) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Connection settings") }
                    }
                    choicePage -> DongleAction("Continue") { go(DonglePage.PHYSICAL) }
                    savedOverview -> DongleAction(if (connection.savedCurrent && connection.ready) "Continue to vehicle test" else "Check connection") {
                        if (connection.savedCurrent && connection.ready) readings() else go(if (connection.ready) DonglePage.REVIEW else connection.unfinishedPage())
                    }
                    else -> when (d.page) {
                        DonglePage.PHYSICAL -> DongleAction("Adapter is plugged in") { go(when { d.bluetooth -> DonglePage.ACCESS; d.transport == "usb" -> DonglePage.DEVICES; else -> DonglePage.NETWORK }) }
                        DonglePage.ACCESS -> {
                            val phone = connection.phone
                            val label = when {
                                phone.power == BluetoothPower.UNSUPPORTED -> "Choose another connection"
                                phone.power == BluetoothPower.PERMISSION_REQUIRED || !phone.scanPermission -> if (denied) "Open app permissions" else if (Build.VERSION.SDK_INT == 30) "Allow discovery access" else "Allow Nearby devices"
                                phone.power == BluetoothPower.OFF -> "Enable Bluetooth"
                                phone.power == BluetoothPower.TURNING_ON -> "Waiting for Android…"
                                phone.power == BluetoothPower.UNKNOWN -> "Open Bluetooth settings"
                                phone.locationEnabled == false -> "Open Location settings"
                                else -> "Continue to adapters"
                            }
                            DongleAction(label, phone.power != BluetoothPower.TURNING_ON, ::phoneAccess)
                        }
                        DonglePage.DEVICES -> {
                            val selected = if (d.bluetooth) BluetoothReadiness.validAddress(d.address) && (connection.found + connection.pairedDevices).any { it.address == d.address } else connection.selectedUsb != null
                            DongleAction(if (selected) "Use selected adapter" else if (d.bluetooth) "Scan for adapters" else "Refresh attached USB devices") {
                                if (selected) go(if (d.bluetooth) DonglePage.PAIR else DonglePage.USB_ACCESS)
                                else if (d.bluetooth) connection.scan() else connection.refresh()
                            }
                        }
                        DonglePage.USB_ACCESS -> when {
                            d.usbPending != null -> DongleAction("Check USB access", onClick = connection::checkUsbAccess)
                            connection.selectedUsb == null -> DongleAction("Choose USB device") { go(DonglePage.DEVICES) }
                            connection.usbAllowed -> DongleAction("Set serial speed") { go(DonglePage.SERIAL) }
                            else -> DongleAction("Open Android USB prompt", onClick = connection::grantUsb)
                        }
                        DonglePage.SERIAL -> DongleAction("Use ${d.baud} baud") { connection.change { it.copy(rateConfirmed = true) }; go(DonglePage.REVIEW) }
                        DonglePage.PAIR -> when {
                            connection.pairUnknown -> DongleAction("Check pairing status", onClick = connection::checkPairing)
                            !BluetoothReadiness.validAddress(d.address) -> DongleAction("Choose your adapter") { go(DonglePage.DEVICES) }
                            connection.phone.power != BluetoothPower.ON -> DongleAction("Check phone access") { go(DonglePage.ACCESS) }
                            connection.ready -> DongleAction("Review settings") { go(DonglePage.REVIEW) }
                            else -> DongleAction(if (d.transport == "ble") "Connect selected CX" else "Pair selected adapter", onClick = connection::pairOrCheckCx)
                        }
                        DonglePage.NETWORK -> DongleAction(if (networkOpened || d.wifiAcknowledged) "I’ve selected the adapter network" else "Open Android Wi-Fi settings") {
                            if (networkOpened || d.wifiAcknowledged) confirmNetwork() else networkOpened = settings(Settings.ACTION_WIFI_SETTINGS)
                        }
                        DonglePage.ENDPOINT -> DongleAction("Review settings") {
                            if (TaskReadiness.tcpConfigured(d.host, d.port.toIntOrNull() ?: 0)) go(DonglePage.REVIEW)
                            else validation = "Check the IPv4 address and port against your adapter’s manual."
                        }
                        DonglePage.REVIEW -> if (connection.ready) DongleAction("Save connection settings", onClick = connection::save)
                            else DongleAction("Continue unfinished setup") { go(connection.unfinishedPage()) }
                        DonglePage.ADDRESS -> DongleAction("Use this address") {
                            if (!BluetoothReadiness.validAddress(d.address)) validation = "Enter six pairs, such as AA:BB:CC:DD:EE:FF."
                            else { connection.change { it.copy(adapter = "Manually entered adapter") }; connection.refresh(); go(DonglePage.PAIR) }
                        }
                        DonglePage.HELP, DonglePage.DETAILS -> DongleAction("Return to setup", onClick = ::back)
                        else -> Unit
                    }
                }
            }) {
            when {
                quickOverview -> {
                    SetupHeading("$quickAdapter is paired", "Switch the ignition on, then read vehicle data. GarageAid will find the vehicle protocol automatically.")
                    Detail("Readings and fault codes are saved on this phone. No car profile is required. This does not clear faults.")
                }
                choicePage -> {
                    SetupHeading("How does it connect?", "Choose your adapter’s connection. I’ll take you through the rest.")
                    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DongleTransport.entries.forEach { transport ->
                            DongleChoice(transport.title, when (transport) {
                                DongleTransport.CLASSIC -> "ELM-compatible adapters"
                                DongleTransport.BLE -> "OBDLink CX only"
                                DongleTransport.TCP -> "The adapter’s own network"
                                DongleTransport.USB -> "Supported FTDI adapters"
                            }, d.transport == transport.id, available, icon = when (transport) {
                                DongleTransport.TCP -> R.drawable.ui_wifi
                                DongleTransport.USB -> R.drawable.ui_devices
                                else -> R.drawable.ui_bluetooth
                            }) { connection.selectTransport(transport.id) }
                        }
                    }
                }
                savedOverview -> {
                    SetupHeading(if (connection.savedCurrent) "Adapter settings saved" else "Continue your setup",
                        if (connection.savedCurrent && connection.ready) "Next, check whether your vehicle responds. Start that test when you’re ready." else "Your choices are kept. Check access before continuing.")
                    Identity(d.adapter.ifBlank { DongleTransport.from(d.transport).title }, DongleTransport.from(d.transport).title)
                    Detail("No vehicle readings have been taken by setup.")
                    DongleDisclosure("Connection details") {
                        SettingRow(R.drawable.ui_devices, "Connection type", DongleTransport.from(d.transport).title, { go(DonglePage.TYPE) })
                        SettingRow(R.drawable.ui_settings, "Adapter settings", "Address, serial speed and supported profiles", { go(DonglePage.DETAILS) })
                        SettingRow(R.drawable.ui_obd, "OBD readings", "Test ECU support or review saved captures", readings)
                    }
                }
                else -> when (d.page) {
                    DonglePage.PHYSICAL -> {
                        SetupHeading("Plug in your adapter", "Find the OBD port, usually below the steering wheel. Park safely and follow the adapter’s ignition instructions.")
                        ConnectionDiagram(d.transport == "usb")
                        DongleDisclosure("Before you continue") { Detail(dongleGuideExplanation(d.page, d.transport)) }
                    }
                    DonglePage.ACCESS -> {
                        val phone = connection.phone
                        SetupHeading(if (denied) "Access is still needed" else "Get the phone ready", if (denied) "Your place is saved. Allow access in Android settings, then come back." else "Allow access before looking for your adapter.")
                        Identity("Bluetooth", when (phone.power) {
                            BluetoothPower.ON -> "On"; BluetoothPower.OFF -> "Off"; BluetoothPower.PERMISSION_REQUIRED -> "Access not allowed"
                            BluetoothPower.UNSUPPORTED -> "No Bluetooth hardware reported"; BluetoothPower.TURNING_ON -> "Turning on…"; BluetoothPower.UNKNOWN -> "Unknown · check Android settings"
                        })
                        DongleDisclosure("Why this access?") {
                            Detail(if (Build.VERSION.SDK_INT == 30) "Android 11 requires Location permission and Location services for scanning. GarageAid does not derive your location." else "Nearby devices access lets GarageAid find and connect to your chosen adapter. Allowing access starts no scan or pairing. Change access later in Android app permissions.")
                            TextButton(onClick = { go(DonglePage.TYPE) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose another connection") }
                        }
                    }
                    DonglePage.DEVICES -> {
                        SetupHeading("Choose your adapter", "Select the device you recognize.")
                        if (d.transport == "usb") {
                            if (connection.inventoryFailure.isNotBlank()) Detail("USB devices could not be checked. Check the cable and phone USB support, then refresh.")
                            else if (connection.usbRows.isEmpty()) Detail("No USB devices attached. Check your USB data cable, then refresh.")
                            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                connection.usbRows.forEach { row -> DongleChoice(row.profile?.label ?: "Unsupported USB device", "%04X:%04X · %s · %s".format(row.identity.vendor, row.identity.product, row.identity.name, if (row.profile == null) "Unsupported profile" else if (row.permitted) "Access granted" else "Access needed"), connection.selectedUsb?.identity == row.identity, available && row.profile != null) { connection.selectUsb(row, advance = false) } }
                            }
                            DongleDisclosure("Adapter not listed?") {
                                Detail("Use a USB data cable and a phone that supports USB accessories. Only FTDI 0403:6001 and 0403:6015 serial bridges are supported; a bridge identity does not verify OBD compatibility.")
                                Detail("If identical bridges are attached, unplug only the intended adapter when idle, refresh, reconnect and select its new attachment explicitly.")
                                TextButton(onClick = connection::refresh, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) { Text("Refresh devices") }
                            }
                        } else {
                            if (connection.scanStatus.isNotBlank()) Detail(connection.scanStatus)
                            else if (connection.found.isEmpty()) Detail("No scan has run. Scan when your adapter is ready to be found.")
                            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                connection.found.forEach { row -> DongleChoice(row.name, "${row.address} · Last completed scan · ${if (row.paired) "Paired" else "Not paired"}", row.address == d.address, available) { connection.selectBluetooth(row, advance = false) } }
                                val previous = connection.pairedDevices.filter { paired -> connection.found.none { it.address == paired.address } }
                                if (previous.isNotEmpty()) {
                                    Text("Previously paired · proximity unknown", style = MaterialTheme.typography.titleSmall)
                                    previous.forEach { row -> DongleChoice(row.name, row.address, row.address == d.address, available) { connection.selectBluetooth(row, advance = false) } }
                                }
                            }
                            DongleDisclosure("Adapter not listed?") {
                                Detail("Check power and model-specific pairing mode. Names and historical scan results do not prove compatibility or proximity. Never guess a PIN.")
                                TextButton(onClick = { connection.scan() }, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) { Text("Scan again") }
                                TextButton(onClick = { go(DonglePage.ADDRESS) }, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) { Text("Enter a known Bluetooth address") }
                            }
                        }
                    }
                    DonglePage.USB_ACCESS -> {
                        SetupHeading(if (d.usbPending != null) "Check what happened" else "Allow this USB adapter",
                            if (d.usbPending != null) "Dismiss any old Android prompt, then check its result before trying again." else "Android will ask for access to the selected USB device.")
                        Identity(connection.selectedUsb?.label ?: "No current attachment selected", if (connection.usbAllowed) "Android access allowed" else "Access not confirmed")
                        DongleDisclosure("Why this access?") {
                            Detail("Access belongs to this exact USB attachment and ends when it is disconnected. Reconnect and select it again. Checking an uncertain result never requests access again.")
                            TextButton(onClick = { go(DonglePage.DEVICES) }, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose another USB device") }
                        }
                    }
                    DonglePage.SERIAL -> {
                        SetupHeading("Check the serial speed", "Choose the speed documented for your USB adapter.")
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            OutlinedButton(onClick = { menu = true }, enabled = available, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("${d.baud} baud") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                ObdUsbProfiles.baudRates.forEach { baud -> DropdownMenuItem(text = { Text("$baud baud") }, onClick = { connection.change { it.copy(baud = baud, rateConfirmed = false) }; menu = false }) }
                            }
                        }
                        DongleDisclosure("About this setting") { Detail("The app starts at 115200 baud. Confirm against the adapter manual; this is the phone-to-adapter speed. USB uses 8N1 without flow control. Change it later in OBD settings.") }
                    }
                    DonglePage.PAIR -> {
                        SetupHeading(if (connection.pairUnknown) "Check what happened" else if (d.transport == "ble") "Connect your CX" else "Pair with your adapter",
                            if (connection.pairUnknown) "The last pairing result is uncertain. Check its status before doing anything else." else if (d.transport == "ble") "I’ll check its Bluetooth LE service. Android may also ask you to pair." else "Android will handle pairing. Use the PIN from your adapter’s instructions if asked.")
                        Identity(d.adapter.ifBlank { "Selected adapter" }, d.address.ifBlank { "Not selected" })
                        DongleDisclosure("What happens next?") {
                            Detail(if (d.transport == "ble") "OBDLink CX only: FFF0 service, FFF1 notifications and FFF2 writes. CX has no Pair button. Other BLE layouts and J1850 are unsupported." else "This uses Bluetooth Classic SPP. Pairing does not establish vehicle communication.")
                            TextButton(onClick = { settings(Settings.ACTION_BLUETOOTH_SETTINGS) }, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open Android Bluetooth settings") }
                        }
                    }
                    DonglePage.NETWORK -> {
                        SetupHeading("Join the adapter’s Wi-Fi", "Open Android Wi-Fi settings and select the network named in your adapter’s manual.")
                        ConnectionDiagram(false)
                        Detail("Android may say “No internet”. Stay connected to the adapter network.")
                        DongleDisclosure("Already joined the network?") {
                            Detail("Confirm only after selecting the adapter’s network yourself. AI may be unavailable without internet; local instructions remain useful.")
                            TextButton(onClick = ::confirmNetwork, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) { Text("I’ve selected the adapter network") }
                            TextButton(onClick = { networkOpened = settings(Settings.ACTION_WIFI_SETTINGS) }, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open Android Wi-Fi settings") }
                        }
                    }
                    DonglePage.ENDPOINT -> {
                        SetupHeading("Add its network address", "Use the IPv4 address and TCP port in your adapter’s manual.")
                        OutlinedTextField(d.host, { value -> connection.change { it.copy(host = value.take(15)) } }, label = { Text("Adapter IPv4 address") }, singleLine = true, enabled = available, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(d.port, { value -> connection.change { it.copy(port = value.take(5)) } }, label = { Text("TCP port") }, singleLine = true, enabled = available, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                        DongleDisclosure("About these settings") { Detail("There is no universal adapter address. The initial port is 35000; your adapter may differ. IPv4 has four numbers from 0 to 255, and the port must be 1–65535. Change these later in OBD settings.") }
                    }
                    DonglePage.REVIEW -> {
                        SetupHeading("Everything look right?", "Save these settings on your phone. Change them later in OBD settings.")
                        ReviewValue("Connection", DongleTransport.from(d.transport).title)
                        ReviewValue("Adapter", d.adapter.ifBlank { "Not selected" })
                        when (d.transport) {
                            "usb" -> ReviewValue("Serial speed", "${d.baud} baud · ${if (d.rateConfirmed) "Confirmed by you" else "Not confirmed"}")
                            "tcp" -> ReviewValue("Network address", "${d.host}:${d.port}")
                            else -> ReviewValue("Bluetooth address", d.address.ifBlank { "Not selected" })
                        }
                        Detail(if (connection.ready) "Vehicle communication hasn’t been tested. Saving won’t start a reading." else "Connection access needs attention before saving. Your choices are kept.")
                        DongleDisclosure("Edit connection details") {
                            SettingRow(R.drawable.ui_devices, "Connection type", DongleTransport.from(d.transport).title, { go(DonglePage.TYPE) })
                            SettingRow(R.drawable.ui_settings, "Connection details", "Address, speed and access", { go(DonglePage.DETAILS) })
                        }
                    }
                    DonglePage.DETAILS -> {
                        SetupHeading("Connection details", "Use only values documented for your adapter.")
                        SettingRow(R.drawable.ui_devices, "Connection type", DongleTransport.from(d.transport).title, { go(DonglePage.TYPE) })
                        when (d.transport) {
                            "usb" -> {
                                SettingRow(R.drawable.ui_settings, "Serial speed", "${d.baud} baud", { go(DonglePage.SERIAL) })
                                SettingRow(R.drawable.ui_devices, "USB access", if (connection.usbAllowed) "Allowed" else "Needs attention", { go(DonglePage.USB_ACCESS) })
                            }
                            "tcp" -> SettingRow(R.drawable.ui_wifi, "IPv4 address & TCP port", "${d.host}:${d.port}", { go(DonglePage.ENDPOINT) })
                            else -> {
                                SettingRow(R.drawable.ui_bluetooth, "Bluetooth address", d.address.ifBlank { "Not selected" }, { go(DonglePage.ADDRESS) })
                                SettingRow(R.drawable.ui_bluetooth, "Device access", if (connection.ready) "Checked" else "Needs attention", { go(connection.unfinishedPage()) })
                            }
                        }
                        DongleDisclosure("Supported profile") { Detail(when (d.transport) {
                            "usb" -> "FTDI 0403:6001 or 0403:6015, one vendor serial interface and matching 64-byte bulk endpoints. Fixed 8N1, no flow control. Cameras, composite devices and other serial chips are unsupported. A bridge match does not verify vehicle support."
                            "tcp" -> "ELM-compatible TCP over the adapter’s Wi-Fi network. Selecting a network is separate from testing vehicle communication."
                            "ble" -> "OBDLink CX only: FFF0 service, FFF1 notifications and FFF2 writes. Other BLE layouts and J1850 are unsupported."
                            else -> "ELM-compatible Bluetooth Serial Port Profile (SPP). Pair before opening the serial connection. Device names do not prove compatibility."
                        }) }
                    }
                    DonglePage.ADDRESS -> {
                        SetupHeading("Enter the Bluetooth address", "Manual entry does not verify proximity or compatibility.")
                        OutlinedTextField(d.address, { value -> connection.change { it.copy(address = value.uppercase().take(17)) } }, label = { Text("Bluetooth MAC address") }, supportingText = { Text("Six pairs: AA:BB:CC:DD:EE:FF") }, singleLine = true, enabled = available, modifier = Modifier.fillMaxWidth())
                    }
                    DonglePage.HELP -> {
                        SetupHeading("A hand with this step", "Local instructions work without AI.")
                        DongleLocalHelp(d.page, d.transport)
                    }
                    else -> Unit
                }
            }
            if (validation.isNotBlank()) Text(validation, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (d.error && d.status.isNotBlank() && !(d.page == DonglePage.ACCESS && denied && d.status.startsWith("Access was not allowed."))) DongleNote(d.status, error = true)
        }
        ObdGuideHelp(prefs, connection)
    }
}
