package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import android.bluetooth.BluetoothAdapter
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
        if (help == null) PageBar(title, back)
        else PageBar(title, back, actions = {
            TaskAction(onClick = help, modifier = Modifier.heightIn(min = 48.dp), label = "Help", primary = false)
        })
        if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(3.dp))
        Column(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth().align(Alignment.CenterHorizontally).verticalScroll(scroll).padding(horizontal = 24.dp).padding(top = contentTopPadding, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            content()
            if (large) actions()
        }
        if (!large) Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(horizontal = 24.dp, vertical = 12.dp),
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
@Composable internal fun DongleAction(
    label: String, enabled: Boolean = true, icon: Int = if (label == "Done") R.drawable.ui_check else taskActionIcon(label).let { if (it == R.drawable.ui_settings) R.drawable.ui_arrow else it },
    onClick: () -> Unit,
) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Button(onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)
            .uiHelp(label, name = label)) {
            GarageAidIcon(icon, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(label)
        }
    }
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
    OutlinedCard(modifier = Modifier.fillMaxWidth().selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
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
@Composable internal fun ConnectionDiagram(usb: Boolean) {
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
    workshop: Boolean = false,
    onRegistrationRemoved: () -> Unit = {},
) {
    val context = LocalContext.current
    val d = connection.draft
    UiLocation("${UiFilesystem.basePath()}/${d.page.name.lowercase()}", d.page.title, "Dongle setup: ${d.page.name.lowercase().replace('_', ' ')}. Android permission, pairing, connection and read consent remain separate.")
    val available = connection.busy.isBlank()
    var denied by rememberSaveable(prefs.accountKey) { mutableStateOf(false) }
    var validation by rememberSaveable(d.page) { mutableStateOf("") }
    var investigation by rememberSaveable(prefs.obdScope) { mutableStateOf<String?>(null) }
    var hostText by remember(d.page) { mutableStateOf(d.host) }
    var portText by remember(d.page) { mutableStateOf(d.port) }
    var addressText by remember(d.page) { mutableStateOf(d.address) }
    LaunchedEffect(d.host, d.port, d.address) { hostText = d.host; portText = d.port; addressText = d.address }
    fun endpoint(host: String, port: String) {
        hostText = host; portText = port
        if (TaskReadiness.tcpConfigured(host, port.toIntOrNull() ?: 0)) {
            validation = ""; connection.change { it.copy(host = host, port = port, adapter = it.adapter.ifBlank { "Wi-Fi OBD adapter" }) }
        }
    }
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
            else -> settings(Settings.ACTION_BLUETOOTH_SETTINGS)
        }
    }
    fun confirmNetwork() { connection.change { it.copy(wifiAcknowledged = true,
        adapter = if (it.transport == "udp") "WiCAN PRO Wi-Fi UDP" else "Wi-Fi OBD adapter") }; go(DonglePage.ENDPOINT) }
    fun guideControl(action: String) {
        when (action) {
            "phone_access" -> phoneAccess()
            "scan" -> connection.scan()
            "pair" -> connection.pairOrCheckCx()
            "check_pairing" -> connection.checkPairing()
            "usb_access" -> connection.grantUsb()
            "check_usb" -> { connection.checkUsbAccess(); settings("android.settings.USB_SETTINGS") }
            "wifi_settings" -> { networkOpened = settings(Settings.ACTION_WIFI_SETTINGS) }
            "confirm_network" -> confirmNetwork()
        }
    }
    fun confirmGuide() {
        runCatching { guideControl(connection.confirmGuideProposal()) }.onFailure {
            connection.message((it as? Exception)?.userMessage("The guide changed. Review this page and ask again.") ?: "Review this page and ask again.", true)
        }
    }
    @Composable fun UsbAccess() {
        val selected = connection.selectedUsb
        val pending = d.usbPending != null
        val status = if (pending || selected == null) AccessStatus.UNKNOWN else AccessStatus.from(connection.usbAllowed)
        DeviceAccessRow("Selected USB device", selected?.label.orEmpty(), status, R.drawable.ui_devices,
            available && (selected != null || pending)) {
            if (connection.guideProposal?.action in setOf("usb_access", "check_usb")) confirmGuide()
            else when {
                pending -> { connection.checkUsbAccess(); settings("android.settings.USB_SETTINGS") }
                connection.usbAllowed -> settings("android.settings.USB_SETTINGS")
                else -> connection.grantUsb()
            }
        }
        if (pending) Detail("Review the previous Android decision with this control before requesting access again.")
    }
    fun back() { if (!connection.back()) close() }
    investigation?.let { target ->
        WorkspaceUpHandler { investigation = null }
        ObdReports(prefs, null, JSONObject(target)) { investigation = null }
        return
    }
    val fresh = d.adapter.isBlank()
    val choicePage = d.page == DonglePage.TYPE || d.page == DonglePage.OVERVIEW && fresh
    val pages = when (d.transport) {
        "tcp", "udp" -> listOf(DonglePage.TYPE, DonglePage.PHYSICAL, DonglePage.NETWORK, DonglePage.ENDPOINT)
        "usb" -> listOf(DonglePage.TYPE, DonglePage.PHYSICAL, DonglePage.DEVICES, DonglePage.USB_ACCESS, DonglePage.SERIAL)
        else -> listOf(DonglePage.TYPE, DonglePage.PHYSICAL, DonglePage.ACCESS, DonglePage.DEVICES, DonglePage.PAIR)
    }
    val stage = if (choicePage) 0 else pages.indexOf(d.page)
    val savedOverview = d.page == DonglePage.OVERVIEW && !fresh
    val registration = if (workshop && d.page == DonglePage.OVERVIEW) {
        prefs.workshopAdapters.firstOrNull { it.id == prefs.selectedWorkshopAdapter }
    } else null
    var removing by remember(registration?.id) { mutableStateOf(false) }
    val recording by ObdMonitoringService.active.collectAsState()
    val starting by ObdMonitoringService.starting.collectAsState()
    if (removing && registration != null) DeleteRecordDialog(
        "Remove ${registration.name}?",
        "This removes the registration and its connection settings. Saved vehicle readings are kept.",
        { removing = false },
    ) {
        removing = false
        runCatching { prefs.removeWorkshopAdapter(registration.id) }
            .onSuccess { onRegistrationRemoved() }
            .onFailure { connection.message(it.message ?: "Could not remove the adapter. Try again.", true) }
    }
    val insideAdapter = workshop || d.page != DonglePage.OVERVIEW || !available || connection.guideExpanded
    RecoveryPage(::back, onUp = if (insideAdapter) ::back else null) {
        DongleScaffold(d.page.title, ::back, help = if (savedOverview || d.page == DonglePage.DETAILS) null else ({ connection.guideExpanded = true }), scrollKey = d.page, contentTopPadding = 24.dp,
            progress = if (stage >= 0) (stage + 1).toFloat() / pages.size else null,
            stepLabel = if (stage >= 0) "Step ${stage + 1} of ${pages.size} · ${DongleTransport.from(d.transport).title}" else null,
            footer = {
                val proposal = connection.guideProposal
                if (!available) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(connection.busy, style = MaterialTheme.typography.bodyMedium)
                    TaskAction(onClick = connection::cancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), label = "Cancel waiting; keep progress", primary = false)
                } else if (proposal != null) {
                    Detail("AI suggests: ${proposal.label}. ${proposal.explanation}")
                    if (proposal.action !in setOf("phone_access", "usb_access", "check_usb")) DongleAction("Confirm: ${proposal.label}", onClick = ::confirmGuide)
                    else Detail(if (proposal.action == "phone_access") "Use the Bluetooth access button above to continue." else "Use the selected USB access button above to continue.")
                    TaskAction(onClick = connection::dismissGuideProposal, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), label = "Dismiss suggestion", primary = false)
                } else when {
                    choicePage -> DongleAction("Continue") { go(DonglePage.PHYSICAL) }
                    savedOverview -> Unit
                    else -> when (d.page) {
                        DonglePage.PHYSICAL -> DongleAction("Adapter is plugged in") { go(when { d.bluetooth -> DonglePage.ACCESS; d.transport == "usb" -> DonglePage.DEVICES; else -> DonglePage.NETWORK }) }
                        DonglePage.ACCESS -> DongleAction("Continue to adapters", connection.phone.canScan) { go(DonglePage.DEVICES) }
                        DonglePage.DEVICES -> {
                            val selected = if (d.bluetooth) BluetoothReadiness.validAddress(d.address) && (connection.found + connection.pairedDevices).any { it.address == d.address } else connection.selectedUsb != null
                            DongleAction(if (selected) "Use selected adapter" else if (d.bluetooth) "Scan for adapters" else "Refresh attached USB devices") {
                                if (selected) go(if (d.bluetooth) DonglePage.PAIR else DonglePage.USB_ACCESS)
                                else if (d.bluetooth) connection.scan() else connection.refresh()
                            }
                        }
                        DonglePage.USB_ACCESS -> DongleAction("Continue to serial speed", connection.usbAllowed && d.usbPending == null) { go(DonglePage.SERIAL) }
                        DonglePage.SERIAL -> DongleAction("Done") { go(DonglePage.OVERVIEW) }
                        DonglePage.PAIR -> when {
                            connection.pairUnknown -> DongleAction("Check pairing status", onClick = connection::checkPairing)
                            !BluetoothReadiness.validAddress(d.address) -> DongleAction("Choose your adapter") { go(DonglePage.DEVICES) }
                            connection.phone.power != BluetoothPower.ON -> DongleAction("Check phone access") { go(DonglePage.ACCESS) }
                            connection.ready -> DongleAction("Done") { go(DonglePage.OVERVIEW) }
                            else -> DongleAction(if (d.transport == "ble") "Connect selected CX" else "Pair selected adapter", onClick = connection::pairOrCheckCx)
                        }
                        DonglePage.NETWORK -> DongleAction(if (networkOpened || d.wifiAcknowledged) "I’ve selected the adapter network" else "Open Android Wi-Fi settings") {
                            if (networkOpened || d.wifiAcknowledged) confirmNetwork() else networkOpened = settings(Settings.ACTION_WIFI_SETTINGS)
                        }
                        DonglePage.ENDPOINT -> DongleAction("Done") {
                            if (TaskReadiness.tcpConfigured(hostText, portText.toIntOrNull() ?: 0)) go(DonglePage.OVERVIEW)
                            else validation = "Check the IPv4 address and port against your adapter’s manual."
                        }
                        DonglePage.ADDRESS -> DongleAction("Use this address") {
                            if (!BluetoothReadiness.validAddress(addressText)) validation = "Enter six pairs, such as AA:BB:CC:DD:EE:FF."
                            else { connection.refresh(); go(DonglePage.PAIR) }
                        }
                        DonglePage.HELP, DonglePage.DETAILS -> Unit
                        else -> Unit
                    }
                }
            }) {
            if (registration != null && !savedOverview) Text(registration.name, style = MaterialTheme.typography.titleMedium)
            when {
                choicePage -> {
                    if (fresh && d.page == DonglePage.OVERVIEW) SetupHeading("Connect an adapter")
                    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DongleTransport.available.forEach { transport ->
                            DongleChoice(transport.title, when (transport) {
                                DongleTransport.CLASSIC -> "ELM-compatible adapters"
                                DongleTransport.BLE -> "OBDLink CX only"
                                DongleTransport.TCP -> "The adapter’s own network"
                                DongleTransport.UDP -> "A configured ELM327 UDP connection"
                                DongleTransport.USB -> "Supported FTDI adapters"
                            }, d.transport == transport.id, available, icon = when (transport) {
                                DongleTransport.TCP, DongleTransport.UDP -> R.drawable.ui_wifi
                                DongleTransport.USB -> R.drawable.ui_devices
                                else -> R.drawable.ui_bluetooth
                            }) { connection.selectTransport(transport.id) }
                        }
                    }
                }
                savedOverview -> {
                    AdapterIdentity(registration?.name ?: d.adapter,
                        listOfNotNull(d.adapter.takeIf { registration != null && d.transport != "usb" && it != registration.name },
                            d.connectionIdentity().takeIf(String::isNotBlank)).joinToString(" · "), d.transport)
                    SettingRow(adapterTransportIcon(d.transport), "Connection", DongleTransport.from(d.transport).title, { go(DonglePage.DETAILS) })
                    HorizontalDivider()
                    SettingRow(R.drawable.ui_car, "Test vehicle connection", "", readings)
                }
                else -> when (d.page) {
                    DonglePage.PHYSICAL -> {
                        SetupHeading("Plug in your adapter", "Find the OBD port, usually below the steering wheel. Park safely and follow the adapter’s ignition instructions.")
                        ConnectionDiagram(d.transport == "usb")
                        DongleDisclosure("Before you continue") { Detail(dongleGuideExplanation(d.page, d.transport)) }
                    }
                    DonglePage.ACCESS -> {
                        SetupHeading("Bluetooth access", "Review phone access here. Scanning, pairing and vehicle reads remain separate actions.")
                        BluetoothAccessRow(available, onAccess = if (connection.guideProposal?.action == "phone_access") ({ confirmGuide() }) else null)
                        DongleDisclosure("Why this access?") {
                            Detail(if(Build.VERSION.SDK_INT == 30) "Android 11 needs Location permission and services for discovery. GarageAid does not derive your location." else "Nearby devices access applies to supported adapters. Change it in Android app permissions.")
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
                            connection.usbRows.filter { it.profile == null }.forEach { row ->
                                TextButton(onClick = { investigation = obdConnectionInvestigation(prefs, connection, row).toString() },
                                    enabled = available, modifier = Modifier.uiNavigates().heightIn(min = 48.dp)) {
                                    Text("Investigate connection · %04X:%04X".format(row.identity.vendor, row.identity.product))
                                }
                            }
                            DongleDisclosure("Adapter not listed?") {
                                Detail(if (BuildConfig.OBD_TRIALS_ENABLED)
                                    "Use a USB data cable and a phone that supports USB accessories. This build can test FTDI 0403:6001, FTDI 0403:6015 and single-port CDC/ACM. The vehicle test checks ECU replies separately."
                                else "Use a USB data cable and a phone that supports USB accessories. Supported USB serial interfaces include FTDI 0403:6001 and FTDI 0403:6015. The vehicle test checks ECU replies separately.")
                                Detail("If identical bridges are attached, unplug only the intended adapter when idle, refresh, reconnect and select its new attachment explicitly.")
                                TaskAction(onClick = connection::refresh, enabled = available, modifier = Modifier.heightIn(min = 48.dp), label = "Refresh devices", primary = false)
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
                                TaskAction(onClick = { connection.scan() }, enabled = available, modifier = Modifier.heightIn(min = 48.dp), label = "Scan again", primary = false)
                                TaskAction(onClick = { go(DonglePage.ADDRESS) }, enabled = available, modifier = Modifier.heightIn(min = 48.dp), label = "Enter a known Bluetooth address", primary = false)
                                TextButton(onClick = { investigation = obdConnectionInvestigation(prefs, connection).toString() },
                                    enabled = available, modifier = Modifier.uiNavigates().heightIn(min = 48.dp)) { Text("Investigate connection") }
                            }
                        }
                    }
                    DonglePage.USB_ACCESS -> {
                        SetupHeading("Selected USB access", "Access belongs to this exact attachment and ends when it disconnects.")
                        UsbAccess()
                        SettingRow(R.drawable.ui_devices, "Selected attachment", connection.selectedUsb?.label ?: "Choose an attached adapter", { go(DonglePage.DEVICES) })
                    }
                    DonglePage.SERIAL -> {
                        SetupHeading("Check the serial speed", "Choose the speed documented for your USB adapter.")
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            SettingRow(R.drawable.ui_settings, "Serial speed", "${d.baud} baud", { menu = true }, available)
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                ObdUsbProfiles.baudRates.forEach { baud -> DropdownMenuItem(text = { Text("$baud baud") }, onClick = { connection.change { it.copy(baud = baud, rateConfirmed = true) }; menu = false }) }
                            }
                        }
                        DongleDisclosure("About this setting") { Detail("The app starts at 115200 baud. Check against the adapter manual; this is the phone-to-adapter speed. USB uses 8N1 without flow control. Change it later in OBD settings.") }
                    }
                    DonglePage.PAIR -> {
                        SetupHeading(if (connection.pairUnknown) "Check what happened" else if (d.transport == "ble") "Connect your CX" else "Pair with your adapter",
                            if (connection.pairUnknown) "The last pairing result is uncertain. Check its status before doing anything else." else if (d.transport == "ble") "I’ll check its Bluetooth LE service. Android may also ask you to pair." else "Android will handle pairing. Use the PIN from your adapter’s instructions if asked.")
                        Identity(d.adapter.ifBlank { "Selected adapter" }, d.address.ifBlank { "Not selected" })
                        DongleDisclosure("What happens next?") {
                            Detail(if (d.transport == "ble") "OBDLink CX only: FFF0 service, FFF1 notifications and FFF2 writes. CX has no Pair button. Other BLE layouts and J1850 are unsupported." else "This uses Bluetooth Classic SPP. Pairing does not establish vehicle communication.")
                            TaskAction(onClick = { settings(Settings.ACTION_BLUETOOTH_SETTINGS) }, enabled = available, modifier = Modifier.heightIn(min = 48.dp), label = "Open Android Bluetooth settings", primary = false)
                        }
                    }
                    DonglePage.NETWORK -> {
                        SetupHeading("Join the adapter’s Wi-Fi", "Open Android Wi-Fi settings and select the network named in your adapter’s manual.")
                        ConnectionDiagram(false)
                        Detail("Android may say “No internet”. Stay connected to the adapter network.")
                        DongleDisclosure("Already joined the network?") {
                            Detail("Confirm only after selecting the adapter’s network yourself. AI may be unavailable without internet; local instructions remain useful.")
                            TaskAction(onClick = ::confirmNetwork, enabled = available, modifier = Modifier.heightIn(min = 48.dp), label = "I’ve selected the adapter network", primary = false)
                            TaskAction(onClick = { networkOpened = settings(Settings.ACTION_WIFI_SETTINGS) }, enabled = available, modifier = Modifier.heightIn(min = 48.dp), label = "Open Android Wi-Fi settings", primary = false)
                        }
                    }
                    DonglePage.ENDPOINT -> {
                        val protocol = if (d.transport == "udp") "UDP" else "TCP"
                        SetupHeading("Add its network address", "Enter the adapter’s IPv4 address and configured $protocol port.")
                        OutlinedTextField(hostText, { value -> endpoint(value.take(15), portText) }, label = { Text("Adapter IPv4 address") }, singleLine = true, enabled = available, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(portText, { value -> endpoint(hostText, value.take(5)) }, label = { Text("$protocol port") }, singleLine = true, enabled = available, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                        DongleDisclosure("About these settings") { Detail("There is no universal adapter address. The initial port is 35000; your adapter may differ. IPv4 has four numbers from 0 to 255, and the port must be 1–65535. Change these later in OBD settings.") }
                    }
                    DonglePage.DETAILS -> {
                        SettingRow(adapterTransportIcon(d.transport), "Connection type", DongleTransport.from(d.transport).title, { go(DonglePage.TYPE) })
                        HorizontalDivider()
                        when (d.transport) {
                            "usb" -> {
                                SettingRow(R.drawable.ui_devices, "USB adapter", connection.selectedUsb?.label.orEmpty(), { go(DonglePage.DEVICES) })
                                SettingRow(R.drawable.ui_settings, "Serial speed", "${d.baud} baud", { go(DonglePage.SERIAL) })
                                UsbAccess()
                            }
                            "tcp", "udp" -> {
                                SettingRow(R.drawable.ui_wifi, "Adapter Wi-Fi network", "", { go(DonglePage.NETWORK) })
                                SettingRow(R.drawable.ui_edit, if (d.transport == "udp") "IPv4 address and UDP port" else "IPv4 address and TCP port", d.connectionIdentity(), { go(DonglePage.ENDPOINT) })
                            }
                            else -> {
                                val adapterDetails = if (BluetoothReadiness.validAddress(d.address)) {
                                    Modifier.uiHelp("Choose the Bluetooth adapter. ${d.adapter} · Bluetooth address ${d.address}.")
                                } else Modifier
                                SettingRow(R.drawable.ui_bluetooth, "Selected adapter", d.adapter, { go(DonglePage.DEVICES) },
                                    modifier = adapterDetails)
                                BluetoothAccessRow(available)
                            }
                        }
                        var packageExpanded by rememberSaveable { mutableStateOf(false) }
                        SettingRowContent(icon = R.drawable.ui_devices, title = "Device package", value = "",
                            modifier = Modifier.uiNavigates(safeLink = true)
                                .semantics { stateDescription = if (packageExpanded) "Expanded" else "Collapsed" }
                                .clickable(role = Role.Button) { packageExpanded = !packageExpanded }) {
                            GarageAidIcon(R.drawable.ui_arrow, modifier = Modifier.size(18.dp)
                                .rotate(if (packageExpanded) 270f else 90f))
                        }
                        if (packageExpanded) Detail(when (d.transport) {
                            "usb" -> "FTDI 0403:6001 or 0403:6015, one vendor serial interface and matching 64-byte bulk endpoints. Fixed 8N1, no flow control. Cameras, composite devices and other serial chips are unsupported. A bridge match does not verify vehicle support."
                            "tcp" -> "ELM-compatible TCP over the adapter’s Wi-Fi network. Selecting a network is separate from testing vehicle communication."
                            "udp" -> "In WiCAN PRO’s settings, connect the OBD chip to a UDP port. Enter that port and join the adapter’s Wi-Fi here."
                            "ble" -> "OBDLink CX only: FFF0 service, FFF1 notifications and FFF2 writes. Other BLE layouts and J1850 are unsupported."
                            else -> "ELM-compatible Bluetooth Serial Port Profile (SPP). Pair before opening the serial connection. Device names do not prove compatibility."
                        })
                    }
                    DonglePage.ADDRESS -> {
                        SetupHeading("Enter the Bluetooth address", "Manual entry does not verify proximity or compatibility.")
                        OutlinedTextField(addressText, { value ->
                            addressText = value.uppercase().take(17)
                            if (BluetoothReadiness.validAddress(addressText)) connection.change { it.copy(address = addressText, adapter = "Manually entered adapter") }
                        }, label = { Text("Bluetooth MAC address") }, supportingText = { Text("Six pairs: AA:BB:CC:DD:EE:FF") }, singleLine = true, enabled = available, modifier = Modifier.fillMaxWidth())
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
            if (registration != null) {
                EditorAction({ removing = true }, enabled = available && recording == null && starting == null,
                    label = "Remove registered adapter", text = "Delete", style = EditorActionStyle.Destructive)
            }
        }
        ObdGuideHelp(prefs, connection)
    }
}
