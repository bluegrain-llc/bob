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
    localConsent: Boolean = false, onClick: () -> Unit,
) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Button(onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)
            .uiHelp(label, name = label, localConsent = localConsent)) {
            GarageAidIcon(icon, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(label)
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
@Composable internal fun AdapterConnectionChoices(enabled: Boolean, choose: (DongleTransport) -> Unit) {
    SetupHeading("Choose connection type")
    DongleTransport.connectionChoices.forEach { transport ->
        val detail = if (transport == DongleTransport.CLASSIC) "Classic or Bluetooth Low Energy" else transport.detail
        SettingRow(adapterTransportIcon(transport.id), transport.title, detail, { choose(transport) }, enabled,
            Modifier.uiHelp("Use ${transport.title} for this adapter.", localConsent = true))
        HorizontalDivider()
    }
}

@Composable internal fun SetupHeading(title: String, copy: String = "") {
    Text(title, style = MaterialTheme.typography.headlineSmall)
    if (copy.isNotBlank()) Text(copy, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    openMetrics: () -> Unit,
    setupRunRequested: String? = null,
    consumeSetupRequest: () -> Unit = {},
    onRegistrationRemoved: () -> Unit = {},
) {
    val context = LocalContext.current
    val d = connection.draft
    val illustrated = DonglePage.PHYSICAL in d.backStack || d.page == DonglePage.PHYSICAL
    var connecting by rememberSaveable(prefs.obdScope) { mutableStateOf(illustrated) }
    UiLocation("${LocalUiBasePath.current}/${d.page.name.lowercase()}", d.page.title, "Dongle setup: ${d.page.name.lowercase().replace('_', ' ')}. Android permission, pairing, connection and read consent remain separate.")
    val available = connection.busy.isBlank()
    val accessHistory = remember(context) { context.getSharedPreferences("obd_android_access", android.content.Context.MODE_PRIVATE) }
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
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        connection.refresh()
    }
    fun go(page: DonglePage) { validation = ""; connection.navigate(page) }
    fun settings(action: String) {
        if (!openRecoverySettings(context, action)) connection.message("Open this setting in Android, then return here.", true)
    }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        connection.refresh()
    }
    fun phoneAccess() {
        connection.refresh()
        when (bluetoothAccessIssue(connection.phone, connection.restricted)) {
            AdapterIssue.BLUETOOTH_UNSUPPORTED -> go(DonglePage.TYPE)
            AdapterIssue.BLUETOOTH_ACCESS, AdapterIssue.BLUETOOTH_LOCATION_ACCESS -> {
                val permissions = ObdBluetoothPolicy.permissions(Build.VERSION.SDK_INT, true)
                val activity = context as? android.app.Activity
                val missing = permissions.filter {
                    androidx.core.content.ContextCompat.checkSelfPermission(context, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                val blocked = missing.any {
                    activity?.shouldShowRequestPermissionRationale(it) != true && accessHistory.getBoolean(it, false)
                }
                if (blocked) settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                else if (missing.isNotEmpty()) {
                    accessHistory.edit().apply { missing.forEach { putBoolean(it, true) } }.apply()
                    permission.launch(missing.toTypedArray())
                }
            }
            AdapterIssue.BLUETOOTH_OFF -> runCatching { enable.launch(android.content.Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                .onFailure { settings(Settings.ACTION_BLUETOOTH_SETTINGS) }
            AdapterIssue.BLUETOOTH_LOCATION -> settings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            else -> settings(Settings.ACTION_BLUETOOTH_SETTINGS)
        }
    }
    fun confirmNetwork() {
        connection.refresh()
        if (connection.wifi.connected == false) return
        connection.change { it.copy(wifiAcknowledged = true,
            adapter = if (it.transport == "udp") "WiCAN PRO Wi-Fi UDP" else "Wi-Fi OBD adapter") }
        go(DonglePage.ENDPOINT)
    }
    fun guideControl(action: String) {
        when (action) {
            "phone_access" -> phoneAccess()
            "scan" -> connection.scan()
            "pair" -> connection.pairOrCheckCx()
            "check_pairing" -> connection.checkPairing()
            "usb_access" -> connection.grantUsb()
            "check_usb" -> { connection.checkUsbAccess(); settings("android.settings.USB_SETTINGS") }
            "wifi_settings" -> settings(Settings.ACTION_WIFI_SETTINGS)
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
    fun guidedTarget(): JSONObject = obdConnectionInvestigation(prefs, connection)
        .put("adapter_label", if (workshop) prefs.workshopAdapters
            .firstOrNull { it.id == prefs.selectedWorkshopAdapter }?.name ?: d.adapter else d.adapter)
    LaunchedEffect(setupRunRequested, connection) {
        if (setupRunRequested != null) {
            connection.refresh()
            val adapter = obdConfiguredAdapterDigest(prefs)
            if (ObdReportStore(context, prefs.accountKey).setupRun(adapter)?.optString("id") == setupRunRequested) {
                investigation = guidedTarget().put("adapter_sha256", adapter).toString()
            }
            consumeSetupRequest()
        }
    }
    fun back() {
        if (!connection.back()) close()
        if (connection.draft.page in setOf(DonglePage.OVERVIEW, DonglePage.DETAILS, DonglePage.TYPE)) connecting = false
    }
    investigation?.let { target ->
        WorkspaceUpHandler { investigation = null }
        if (BuildConfig.OBD_TRIALS_ENABLED) {
            val selected = remember(target) { JSONObject(target) }
            GuidedAdapterSetup(prefs, connection, selected, { investigation = null }, openMetrics) {
                fun choose(page: DonglePage) { investigation = null; go(page) }
                when (connection.issue) {
                    AdapterIssue.BLUETOOTH_ACCESS, AdapterIssue.BLUETOOTH_LOCATION_ACCESS,
                    AdapterIssue.BLUETOOTH_OFF, AdapterIssue.BLUETOOTH_UNKNOWN, AdapterIssue.BLUETOOTH_LOCATION,
                    AdapterIssue.BLUETOOTH_STARTING, AdapterIssue.BLUETOOTH_RESTRICTED -> {
                        val issue = connection.issue
                        DeviceAccessRow("Bluetooth", issue?.instructions.orEmpty(),
                            if (issue == AdapterIssue.BLUETOOTH_UNKNOWN || issue == AdapterIssue.BLUETOOTH_STARTING)
                                AccessStatus.UNKNOWN else AccessStatus.NEEDED, R.drawable.ui_bluetooth, available, ::phoneAccess)
                    }
                    AdapterIssue.NOT_PAIRED -> DongleAction("Pair adapter", available, localConsent = true, onClick = connection::pairOrCheckCx)
                    AdapterIssue.PAIRING_UNKNOWN -> DongleAction("Check pairing status", available, localConsent = true, onClick = connection::checkPairing)
                    AdapterIssue.USB_ACCESS, AdapterIssue.USB_PENDING -> UsbAccess()
                    AdapterIssue.WIFI_OFF, AdapterIssue.WIFI_NETWORK -> DongleAction("Open Wi-Fi settings", available,
                        localConsent = true) { settings(Settings.ACTION_WIFI_SETTINGS) }
                    AdapterIssue.WIFI_CONFIRM -> DongleAction("Confirm adapter network", available) { choose(DonglePage.NETWORK) }
                    AdapterIssue.WIFI_ENDPOINT -> DongleAction("Enter address and port", available) { choose(DonglePage.ENDPOINT) }
                    AdapterIssue.CHOOSE_TYPE, AdapterIssue.BLUETOOTH_UNSUPPORTED ->
                        DongleAction("Choose your adapter", available) { choose(DonglePage.TYPE) }
                    AdapterIssue.USB_MISSING, AdapterIssue.USB_SELECT, AdapterIssue.USB_UNKNOWN, AdapterIssue.CHOOSE_BLUETOOTH ->
                        DongleAction("Choose your adapter", available) { choose(DonglePage.DEVICES) }
                    else -> Unit
                }
            }
        } else ObdReports(prefs, null, JSONObject(target)) { investigation = null }
        return
    }
    val fresh = d.adapter.isBlank() && !d.transportChosen
    val choicePage = d.page == DonglePage.TYPE || d.page == DonglePage.OVERVIEW && fresh
    val savedOverview = d.page == DonglePage.OVERVIEW && !fresh
    var consumedCompletion by remember(connection) { mutableIntStateOf(connection.setupCompletion) }
    LaunchedEffect(connection.setupCompletion, available) {
        if (connection.setupCompletion != consumedCompletion && available) {
            consumedCompletion = connection.setupCompletion
            if (connecting && connection.ready) readings()
            connecting = false
        }
    }
    var nameRevision by remember { mutableIntStateOf(0) }
    val registration = remember(prefs.accountKey, prefs.selectedWorkshopAdapter, workshop, nameRevision) {
        if (workshop) runCatching {
            prefs.workshopAdapters.firstOrNull { it.id == prefs.selectedWorkshopAdapter }
        }.getOrNull() else null
    }
    var nameEdit by rememberSaveable(registration?.id) { mutableStateOf<String?>(null) }
    val enteredName = nameEdit
    if (registration != null && enteredName != null) AlertDialog(
        onDismissRequest = { nameEdit = null },
        title = { Text("Rename adapter") },
        text = {
            OutlinedTextField(enteredName, { nameEdit = it.take(80) },
                label = { Text("Adapter name") }, singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching { prefs.renameWorkshopAdapter(registration.id, enteredName) }
                    .onSuccess { nameEdit = null; nameRevision++ }
                    .onFailure { connection.message("Couldn’t rename the adapter. Try again.", true); nameEdit = null }
            }, enabled = enteredName.isNotBlank()) { Text("Rename") }
        },
        dismissButton = { TextButton(onClick = { nameEdit = null }) { Text("Cancel") } },
    )
    var removing by remember(registration?.id) { mutableStateOf(false) }
    val resetTarget = if (BuildConfig.OBD_TRIALS_ENABLED && d.page == DonglePage.DETAILS &&
        guidedAdapterReportExists(context, prefs, connection)) guidedTarget().getString("adapter_sha256") else null
    var requestedReset by rememberSaveable { mutableStateOf<String?>(null) }
    val recording by ObdMonitoringService.active.collectAsState()
    val starting by ObdMonitoringService.starting.collectAsState()
    val canChange = available && recording == null && starting == null
    if (removing && registration != null) DeleteRecordDialog(
        "Delete ${registration.name}?",
        "This removes the registration and its connection settings. Android pairing and saved vehicle readings are kept.",
        { removing = false },
    ) {
        removing = false
        runCatching { prefs.removeWorkshopAdapter(registration.id) }
            .onSuccess { onRegistrationRemoved() }
            .onFailure { connection.message(it.message ?: "Could not delete the registration. Try again.", true) }
    }

    if (resetTarget != null && requestedReset == resetTarget) ResetAdapterSetupDialog(onDismiss = { requestedReset = null }) {
        requestedReset = null
        runCatching { connection.resetSetup(resetTarget) }
            .onFailure { connection.message(it.message ?: "Could not reset adapter setup. Try again.", true) }
    }

    @Composable fun BluetoothRecovery(issue: AdapterIssue) {
        SetupHeading(issue.title, issue.instructions)
        if (issue.action.isNotEmpty()) DongleAction(issue.action, canChange, localConsent = true) {
            if (connection.guideProposal?.action == "phone_access") confirmGuide() else phoneAccess()
        }
    }
    @Composable fun SetupAdapterAction() {
        if (BuildConfig.OBD_TRIALS_ENABLED) DongleAction("Set up this adapter", canChange) {
            investigation = guidedTarget().toString()
        }
    }
    @Composable fun Recovery(issue: AdapterIssue) {
        if (issue in setOf(AdapterIssue.BLUETOOTH_OFF, AdapterIssue.BLUETOOTH_ACCESS, AdapterIssue.BLUETOOTH_LOCATION_ACCESS,
                AdapterIssue.BLUETOOTH_LOCATION, AdapterIssue.BLUETOOTH_STARTING,
                AdapterIssue.BLUETOOTH_UNKNOWN, AdapterIssue.BLUETOOTH_UNSUPPORTED, AdapterIssue.BLUETOOTH_RESTRICTED)) {
            BluetoothRecovery(issue)
            return
        }
        SetupHeading(issue.title, if (issue == AdapterIssue.CONNECTION_FAILED) adapterLinkRecovery(d.transport) else issue.instructions)
        when (issue) {
            AdapterIssue.USB_ACCESS, AdapterIssue.USB_PENDING -> UsbAccess()
            else -> DongleAction(issue.action, canChange,
                localConsent = issue in setOf(AdapterIssue.NOT_PAIRED, AdapterIssue.CHECK_BLE, AdapterIssue.CONNECTION_FAILED,
                    AdapterIssue.WIFI_OFF, AdapterIssue.WIFI_NETWORK)) {
                when (issue) {
                    AdapterIssue.CHOOSE_BLUETOOTH, AdapterIssue.USB_UNKNOWN, AdapterIssue.USB_MISSING, AdapterIssue.USB_SELECT -> go(DonglePage.DEVICES)
                    AdapterIssue.NOT_PAIRED, AdapterIssue.CHECK_BLE -> connection.pairOrCheckCx()
                    AdapterIssue.PAIRING_UNKNOWN -> connection.checkPairing()
                    AdapterIssue.WIFI_OFF -> settings(Settings.ACTION_WIFI_SETTINGS)
                    AdapterIssue.WIFI_NETWORK -> settings(Settings.ACTION_WIFI_SETTINGS)
                    AdapterIssue.WIFI_CONFIRM -> go(DonglePage.NETWORK)
                    AdapterIssue.WIFI_ENDPOINT -> go(DonglePage.ENDPOINT)
                    AdapterIssue.CONNECTION_FAILED -> if (d.transport == "ble" && !connection.ready) connection.pairOrCheckCx() else connection.checkAdapterLink()
                    AdapterIssue.CHOOSE_TYPE -> go(DonglePage.TYPE)
                    else -> Unit
                }
            }
        }
    }
    val insideAdapter = workshop || d.page != DonglePage.OVERVIEW || !available || connection.guideExpanded
    RecoveryPage(::back, onUp = if (insideAdapter) ::back else null) {
        val title = when {
            savedOverview && registration != null -> registration.name
            savedOverview && d.adapter.isNotBlank() -> d.adapter
            (workshop && choicePage) || registration != null && d.page in setOf(DonglePage.DEVICES, DonglePage.PAIR, DonglePage.NETWORK, DonglePage.USB_ACCESS, DonglePage.SERIAL, DonglePage.ENDPOINT) -> "Add adapter"
            else -> d.page.title
        }
        DongleScaffold(title, ::back, scrollKey = d.page, contentTopPadding = 24.dp,
            progress = if (illustrated || choicePage) .25f else null,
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
                } else when (d.page) {
                    DonglePage.PHYSICAL -> DongleAction("Adapter is plugged in") { go(DongleTransport.from(d.transport).setupPage) }
                    DonglePage.SERIAL -> DongleAction(if (connecting) "Continue to vehicle test" else "Done") { connection.finishSetup() }
                    DonglePage.ENDPOINT -> if (!savedOverview) DongleAction(if (connecting) "Continue to vehicle test" else "Done") {
                        if (TaskReadiness.tcpConfigured(hostText, portText.toIntOrNull() ?: 0)) connection.finishSetup()
                        else validation = "Check the IPv4 address and port against your adapter’s manual."
                    }
                    DonglePage.ADDRESS -> DongleAction("Use this address") {
                        if (!BluetoothReadiness.validAddress(addressText)) validation = "Enter six pairs, such as AA:BB:CC:DD:EE:FF."
                        else { connection.refresh(); go(DonglePage.PAIR) }
                    }
                    else -> Unit
                }
            }) {
            if (illustrated || choicePage) Text("1 of 4 · Connect the adapter",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when {
                choicePage -> AdapterConnectionChoices(canChange) {
                    connecting = true
                    connection.chooseTransport(it.id, illustrated = true)
                }
                savedOverview -> {
                    val issue = connection.issue
                    if (!BuildConfig.OBD_TRIALS_ENABLED && issue != null) Recovery(issue)
                    SettingRow(adapterTransportIcon(d.transport), "Connection", DongleTransport.from(d.transport).title, { go(DonglePage.DETAILS) })
                    HorizontalDivider()
                    if (BuildConfig.OBD_TRIALS_ENABLED) SetupAdapterAction()
                    if (connection.ready && (issue == null || issue == AdapterIssue.CONNECTION_FAILED)) {
                        if (d.transport != "udp" && connection.linkCheck != AdapterLinkCheck.REACHED) {
                            SettingRow(R.drawable.ui_obd, "Check adapter connection", "", connection::checkAdapterLink, canChange,
                                Modifier.uiHelp("Check the adapter without testing the vehicle.", localConsent = true))
                            HorizontalDivider()
                        }
                        SettingRow(R.drawable.ui_car, "Test vehicle connection", "", readings, canChange)
                    }
                }
                else -> when (d.page) {
                    DonglePage.PHYSICAL -> {
                        SetupHeading("Plug in your adapter", "Find the OBD port, usually below the steering wheel. Park safely and follow the adapter’s ignition instructions.")
                        ConnectionDiagram(d.transport == "usb")
                        DongleDisclosure("Before you continue") { Detail(dongleGuideExplanation(d.page, d.transport)) }
                    }
                    DonglePage.ACCESS, DonglePage.DEVICES -> {
                        if (d.transport == "usb") {
                            SetupHeading("Choose a USB adapter")
                            val rows = connection.usbRows
                            if (connection.inventoryFailure.isNotBlank()) Detail(AdapterIssue.USB_UNKNOWN.instructions)
                            else if (rows.isEmpty()) Detail(AdapterIssue.USB_MISSING.instructions)
                            rows.forEach { row ->
                                val detail = "%04X:%04X · %s".format(row.identity.vendor, row.identity.product, row.identity.name)
                                if (row.profile != null) {
                                    SettingRow(R.drawable.ui_devices, row.label, detail, { connection.selectUsb(row) }, canChange)
                                    HorizontalDivider()
                                } else TextButton(onClick = { investigation = obdConnectionInvestigation(prefs, connection, row).toString() },
                                    enabled = available, modifier = Modifier.uiNavigates().heightIn(min = 48.dp)) {
                                    Text(if (BuildConfig.OBD_TRIALS_ENABLED) "Set up this adapter · $detail"
                                        else "Investigate unsupported USB device · $detail")
                                }
                            }
                            TextButton(onClick = connection::refresh, enabled = available, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Refresh attached USB devices")
                            }
                        } else {
                            val access = bluetoothAccessIssue(connection.phone, connection.restricted)
                            if (access != null) BluetoothRecovery(access)
                            else {
                                SetupHeading("Choose a Bluetooth adapter")
                                val paired = connection.pairedDevices
                                val found = connection.found
                                val nearby = found.filter { device -> paired.none { it.address == device.address } }
                                @Composable fun DeviceRow(device: ObdBluetoothDevice) {
                                    SettingRow(R.drawable.ui_bluetooth, device.name, "Address ending ${device.address.takeLast(5)}",
                                        { connection.selectBluetooth(found.firstOrNull { it.address == device.address } ?: device) }, canChange)
                                    HorizontalDivider()
                                }
                                if (paired.isNotEmpty()) {
                                    SectionTitle("Paired devices")
                                    paired.forEach { DeviceRow(it) }
                                }
                                if (nearby.isNotEmpty()) {
                                    SectionTitle("Nearby devices")
                                    nearby.forEach { DeviceRow(it) }
                                }
                                if (connection.scanStatus.isNotBlank()) Detail(connection.scanStatus)
                                else if (paired.isEmpty() && nearby.isEmpty() && available) Detail("Power the adapter, then scan to find nearby devices.")
                                DongleAction(if (found.isEmpty() && connection.scanStatus.isBlank()) "Scan for adapters" else "Scan again",
                                    canChange, localConsent = true) {
                                    if (connection.guideProposal?.action == "scan") confirmGuide() else connection.scan()
                                }
                                DongleDisclosure("Adapter not listed?") {
                                    TaskAction({ go(DonglePage.ADDRESS) }, enabled = canChange, label = "Enter a known Bluetooth address", primary = false)
                                    if (!BuildConfig.OBD_TRIALS_ENABLED) TextButton(onClick = { investigation = obdConnectionInvestigation(prefs, connection).toString() },
                                        enabled = available, modifier = Modifier.uiNavigates().heightIn(min = 48.dp)) { Text("Investigate connection") }
                                }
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
                        Detail(d.adapter.ifBlank { d.address })
                        val issue = connection.issue
                        if (issue != null) {
                            Recovery(issue)
                            if (BuildConfig.OBD_TRIALS_ENABLED && connection.guidedTestReady) SetupAdapterAction()
                        }
                        else DongleAction("Continue", available) { connection.finishSetup() }
                    }
                    DonglePage.NETWORK -> {
                        val wifi = connection.wifi
                        val issue = if (wifi.enabled == false) AdapterIssue.WIFI_OFF else AdapterIssue.WIFI_NETWORK
                        if (wifi.connected == true) {
                            SetupHeading("Use the adapter’s Wi-Fi network", wifi.name ?: "Confirm that Android is connected to the adapter’s network.")
                            DongleAction("Use this network", canChange) { confirmNetwork() }
                            TextButton(onClick = { settings(Settings.ACTION_WIFI_SETTINGS) }, enabled = canChange,
                                modifier = Modifier.heightIn(min = 48.dp).uiHelp("Open Android Wi-Fi settings", localConsent = true)) {
                                Text("Choose another Wi-Fi network")
                            }
                        } else {
                            SetupHeading(issue.title, issue.instructions)
                            DongleAction(issue.action, canChange, localConsent = true) { settings(Settings.ACTION_WIFI_SETTINGS) }
                            if (wifi.connected == null) TextButton(onClick = ::confirmNetwork, enabled = canChange) {
                                Text("I’ve selected the adapter network")
                            }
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
                        if (registration != null) {
                            SettingRow(R.drawable.ui_edit, "Adapter name", registration.name, { nameEdit = registration.name }, canChange)
                            HorizontalDivider()
                        }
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
                                bluetoothAccessIssue(connection.phone, connection.restricted)?.let { BluetoothRecovery(it) }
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
            if (!savedOverview && !choicePage && d.page != DonglePage.HELP && d.page != DonglePage.DETAILS) {
                TextButton(onClick = { connection.guideExpanded = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Setup help") }
            }
            if (validation.isNotBlank()) Text(validation, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (d.error && d.status.isNotBlank()) DongleNote(d.status, error = true)
            if (resetTarget != null) {
                HorizontalDivider()
                EditorAction({ requestedReset = resetTarget }, enabled = canChange,
                    label = "Reset adapter setup", text = "Reset adapter setup", style = EditorActionStyle.Destructive)
            }
            if (registration != null) {
                HorizontalDivider()
                EditorAction({ removing = true }, enabled = canChange,
                    label = "Delete registration for ${registration.name}", text = "Delete registration", style = EditorActionStyle.Destructive)
            }
        }
        ObdGuideHelp(prefs, connection)
    }
}
