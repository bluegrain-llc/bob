package com.bluegrain.garageaid

import android.content.Intent
import android.provider.Settings
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.UUID

@Composable internal fun ObdSettings(prefs: GarageAidPreferences, dismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val account = prefs.accountKey
    val store = remember(account) { ObdCaptureStore(context, account) }
    var host by rememberSaveable(account) { mutableStateOf(prefs.obdHost) }
    var port by rememberSaveable(account) { mutableStateOf(prefs.obdPort.toString()) }
    var transport by rememberSaveable(account) { mutableStateOf(prefs.obdTransport) }
    var address by rememberSaveable(account) { mutableStateOf(prefs.obdBluetoothAddress) }
    var transportMenu by remember { mutableStateOf(false) }
    var deviceMenu by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf(emptyList<ObdBluetoothDevice>()) }
    var permissionRevision by remember { mutableIntStateOf(0) }
    val readinessTick = readinessRevision()
    val phone = remember(permissionRevision, readinessTick, address) { TaskReadiness.bluetooth(context, address) }
    val bluetoothAllowed = phone.power == BluetoothPower.ON
    var showReadings by rememberSaveable(account) { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var pairingRevision by remember { mutableIntStateOf(0) }
    val pairingUnknown = remember(pairingRevision, readinessTick, address) { address.isNotBlank() && prefs.obdPairingPending == address }
    var scanState by rememberSaveable { mutableStateOf("") }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        permissionDenied = grants.values.any { !it }
        permissionRevision++
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) permissionRevision++ }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var usbRevision by remember { mutableIntStateOf(0) }
    var usbSelected by remember { mutableStateOf<ObdUsbRow?>(null) }
    var usbMenu by remember { mutableStateOf(false) }
    var usbBaud by rememberSaveable { mutableIntStateOf(prefs.obdUsbBaud) }
    val usbRows = remember(usbRevision, permissionRevision) { runCatching { ObdUsb.inventory(context) }.getOrDefault(emptyList()) }
    val usbReady = usbSelected?.let { chosen -> usbRows.any { it.identity == chosen.identity && it.permitted && it.profile != null } } == true
    val adapterReady = when (transport) { "tcp" -> TaskReadiness.tcpConfigured(host, port.toIntOrNull() ?: 0); "usb" -> usbReady; else -> bluetoothAllowed && BluetoothReadiness.validAddress(address) && !pairingUnknown && (transport == "ble" || phone.paired) }
    fun connector(): ObdConnector = when (transport) {
        "tcp" -> ObdTcpConnector(host, port.toIntOrNull() ?: 0)
        "usb" -> ObdUsb.connector(context, usbSelected?.identity ?: throw ObdTransportException("Select a USB adapter"), usbBaud)
        else -> ObdBluetoothConnector(context, address, transport == "ble")
    }
    var dataset by rememberSaveable(account) { mutableStateOf(prefs.obdDataset) }
    var year by rememberSaveable(account) { mutableStateOf(prefs.obdYear.toString()) }
    var name by rememberSaveable(account) { mutableStateOf("") }
    var selectedId by rememberSaveable(account) { mutableStateOf("") }
    var adding by rememberSaveable(account) { mutableStateOf(false) }
    var cars by remember(account) { mutableStateOf(emptyList<ObdVehicle>()) }
    var models by remember(account) { mutableStateOf(emptyList<String>()) }
    var carMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var discovered by rememberSaveable(account, stateSaver = androidx.compose.runtime.saveable.Saver<ObdDiscovery?, String>(
        save = { d -> d?.let { "${it.protocol}:" + it.ecus.joinToString(",") { ecu -> ecu.address } } ?: "" },
        restore = { raw -> raw.takeIf { it.isNotEmpty() }?.let { ObdDiscovery(it.substringBefore(':').toInt(), it.substringAfter(':').split(',').filter(String::isNotEmpty).map { address -> ObdEcu(it.substringBefore(':').toInt(), address) }) } }
    )) { mutableStateOf(null) }
    var ecu by rememberSaveable(account, stateSaver = androidx.compose.runtime.saveable.Saver<ObdEcu?, String>(
        save = { e -> e?.let { "${it.protocol}:${it.address}" } ?: "" },
        restore = { raw -> raw.takeIf { it.isNotEmpty() }?.let { ObdEcu(it.substringBefore(':').toInt(), it.substringAfter(':')) } }
    )) { mutableStateOf(null) }
    var ecuMenu by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var reportsOpen by rememberSaveable { mutableStateOf(false) }
    var pending by remember(account) { mutableStateOf<JSONObject?>(null) }
    var uploadState by remember(account) { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(pending) { uploadState = pending?.let { withContext(Dispatchers.IO) { store.uploadState(it) } } }
    var status by remember { mutableStateOf("Choose your adapter above. Add or select a car below when you’re ready for ECU discovery.") }
    LaunchedEffect(transport, permissionRevision, phone.power) {
        if (transport in listOf("classic", "ble") && bluetoothAllowed) devices = runCatching { ObdBluetooth.paired(context) }.getOrDefault(emptyList())
    }
    var syncStatus by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val selected = cars.firstOrNull { it.id == selectedId }
    DisposableEffect(context) {
        val listener = ObdUsb.watch(context) { detached ->
            usbRevision++
            if (detached != null && usbSelected?.identity == detached) {
                val affectsActive = usbDetachAffectsAcquisition(transport, usbSelected?.identity, detached)
                usbSelected = null
                if (affectsActive) {
                    discovered = null; ecu = null
                    status = "USB adapter disconnected. Reconnect, select and grant access again. Saved captures remain available."
                }
            }
        }
        onDispose { listener.close() }
    }

    suspend fun refresh() {
        syncing = true
        val client = BackendClient(prefs)
        suspend fun metadata(path: String, body: JSONObject? = null) = withTimeout(5_000) { client.json(path, body) }
        try {
            check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
            val rows = JSONObject(metadata("/v1/diagnostics/vehicles")).getJSONArray("vehicles")
            val remote = (0 until rows.length()).map { ObdVehicle.from(rows.getJSONObject(it)) }
            check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
            cars.filter { local -> remote.none { it.id == local.id } }.forEach { car ->
                check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
                metadata("/v1/diagnostics/vehicles", car.json())
            }
            val merged = (remote + cars).distinctBy { it.id }
            withContext(Dispatchers.IO) { store.saveVehicles(merged) }
            cars = merged
            if (selectedId.isEmpty()) selectedId = cars.firstOrNull()?.id.orEmpty()
            val catalog = JSONObject(metadata("/v1/diagnostics/models")).getJSONArray("models")
            check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
            models = (0 until catalog.length()).map { catalog.getJSONObject(it).getString("dataset") }
            syncStatus = if (models.isEmpty()) "The model catalog is empty. You can enter a model manually." else "The car list and model catalog are up to date."
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            syncStatus = e.obdMessage("Could not refresh the list. Check your internet connection and try again. Saved cars are available offline.")
        } finally { client.close(); syncing = false }
    }

    LaunchedEffect(store) {
        try {
            val saved = withContext(Dispatchers.IO) { store.vehicles() to store.load() }
            cars = saved.first; pending = saved.second
            if (selectedId.isEmpty()) selectedId = cars.firstOrNull()?.id.orEmpty()
            adding = adding || cars.isEmpty()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive(); error = true
            status = "Could not open local records. Close OBD-II and try again."
            return@LaunchedEffect
        }
        loaded = true
        if (prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank()) refresh()
    }
    fun close() { job?.cancel(); dismiss() }
    if (reportsOpen) {
        ObdReports(prefs, pending, cars) { reportsOpen = false }
        return
    }
    val phase = when {
        showReadings && ecu != null -> 4
        showReadings -> 3
        transport in setOf("classic", "ble") && phone.power != BluetoothPower.ON -> 0
        transport in setOf("classic", "ble") && !BluetoothReadiness.validAddress(address) -> 1
        transport in setOf("classic", "ble") && (!phone.paired || pairingUnknown) -> 2
        transport == "usb" && !usbReady -> 1
        transport == "tcp" && !adapterReady -> 1
        else -> 3
    }
    RecoveryPage(::close) {
      Column(Modifier.fillMaxSize()) {
        PageBar("Connect OBD dongle", ::close)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            LinearProgressIndicator(progress = { (phase + 1) / 5f }, modifier = Modifier.fillMaxWidth())
            Text("${phase + 1} of 5 · ${listOf("Phone access", "Choose dongle", "Pair if required", "Vehicle test", "Ready for readings")[phase]}", style = MaterialTheme.typography.labelMedium)
            if (!showReadings) {
            Text("Connect your dongle first, then choose a car for readings. Pairing does not start a read or upload.")
            Text("Connection", style = MaterialTheme.typography.titleMedium)
            Text(when (transport) {
                "classic", "ble" -> "Plug in and power your dongle. Allow Bluetooth access, scan, then select your adapter and tap Pair selected adapter. Confirm Android’s pairing prompt; use the PIN from your adapter’s instructions if asked."
                "usb" -> "Connect your supported FTDI adapter with a USB host cable. Select that device and grant Android access. USB does not need Bluetooth pairing."
                else -> "Join your adapter’s Wi-Fi network in Android settings, then enter the IPv4 address and TCP port from its instructions. Wi-Fi does not need Bluetooth pairing. You may need mobile data for AI help."
            })
            Box {
                OutlinedButton(onClick = { transportMenu = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(when (transport) { "classic" -> "Bluetooth Classic · ELM SPP"; "ble" -> "BLE · OBDLink CX"; "usb" -> "USB · FTDI serial ELM"; else -> "Wi-Fi · ELM TCP" })
                }
                DropdownMenu(transportMenu, { transportMenu = false }) {
                    listOf("tcp" to "Wi-Fi · ELM TCP", "classic" to "Bluetooth Classic · ELM SPP", "ble" to "BLE · OBDLink CX", "usb" to "USB · FTDI serial ELM").forEach { (id, label) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            transport = id; prefs.obdTransport = id; usbSelected = null; discovered = null; ecu = null; devices = emptyList(); transportMenu = false
                        })
                    }
                }
            }
            if (transport == "tcp") {
                ConnectionHealth(prefs)
                TextButton(enabled = !busy, onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { error = true; status = "Open Wi-Fi in Android settings and join your adapter’s network, then return here." }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open Android Wi-Fi settings") }
                OutlinedTextField(host, { host = it.take(15); prefs.obdHost = host; discovered = null; ecu = null }, label = { Text("Adapter IPv4 address") }, enabled = !busy,
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(port, { port = it.take(5); port.toIntOrNull()?.takeIf { value -> value in 1..65535 }?.let { value -> prefs.obdPort = value }; discovered = null; ecu = null }, label = { Text("TCP port") }, enabled = !busy,
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            } else if (transport == "usb") {
                Text("Prepared USB profiles: FTDI 0403:6001 and 0403:6015, one vendor serial interface, 8N1 with no flow control. Choose the UART rate documented for your ELM-compatible adapter. VID/PID identifies a bridge, not OBD or vehicle support; the actual protocol must be discovered.")
                Text("Grant access only to your chosen USB adapter. Android may ask again after reconnect. This does not change camera access, start a read or upload. Cameras, composite devices and other serial chips are unsupported.")
                Text(usbSelected?.label ?: "No USB adapter selected. Connect a supported adapter with a USB host cable.")
                Box {
                    OutlinedButton(onClick = { usbMenu = true; usbRevision++ }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Choose USB device (${usbRows.size} attached)") }
                    DropdownMenu(usbMenu, { usbMenu = false }) {
                        usbRows.forEach { row -> DropdownMenuItem(enabled = row.profile != null, text = { Text("${row.label} · ${if (row.profile == null) "unsupported" else if (row.permitted) "access granted" else "access needed"}") }, onClick = {
                            usbSelected = row; usbMenu = false; discovered = null; ecu = null
                        }) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ObdUsbProfiles.baudRates.forEach { baud -> FilterChip(selected = usbBaud == baud, enabled = !busy, onClick = {
                        usbBaud = baud; prefs.obdUsbBaud=baud; discovered = null; ecu = null
                    }, label = { Text("$baud") }) }
                }
                Text("115200 is the initial UART value; 38400 and 9600 are explicit alternatives. Changing it requires fresh ECU discovery. USB serial protocol capability is conditional ELM 1–9, never a claim about an unidentified bridge.", style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = !busy && usbSelected != null && !usbReady, onClick = {
                    val chosen = usbSelected ?: return@TextButton
                    busy = true; error = false; status = "Confirm access to the selected USB adapter in Android. Cancelling here stops waiting; dismiss any remaining Android prompt."
                    job = scope.launch {
                        try {
                            ObdUsb.grant(context, chosen.identity); usbRevision++
                            status = "USB access granted. You can now discover ECUs; no connection or read started."
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive(); error = true
                            status = e.obdMessage("USB access failed. Reconnect, select your adapter and grant access again.")
                        } finally { busy = false; usbRevision++ }
                    }
                }) { Text("Grant USB access") }
                TextButton(enabled = !busy, onClick = { usbRevision++ }) { Text("Refresh attached USB devices") }
                Text("After detach, reconnect and choose the device again. Identical bridges remain separate by their Android attachment address. No automatic reconnection, command replay or camera selection occurs.", style = MaterialTheme.typography.bodySmall)
            } else {
                Text(if (transport == "ble") "Supports the OBDLink CX BLE profile (FFF0/FFF1/FFF2). Other BLE layouts and J1850 are unsupported."
                    else "Requires an ELM-compatible Bluetooth Serial Port Profile (SPP) adapter. Device names do not prove compatibility.")
                Text("Nearby devices access is needed to scan and pair. It does not start a scan, read or upload." + if (android.os.Build.VERSION.SDK_INT == 30) " Android 11 also needs Location for scanning; GarageAid does not derive your location." else "")
                BluetoothAccessCard(prefs) { status = "Review your connection type or choose the selected adapter below." }
                TextButton(onClick = { advanced = !advanced }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (advanced) "Hide advanced connection details" else "Advanced connection details") }
                if (advanced) OutlinedTextField(address, { address = it.uppercase().take(17); prefs.obdBluetoothAddress = address; discovered = null; ecu = null },
                    label = { Text("Selected Bluetooth address") }, supportingText = { Text("Choose a device below, or enter its known address. Names are unverified.") },
                    enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (devices.isNotEmpty()) Box {
                    OutlinedButton(onClick = { deviceMenu = true }, enabled = !busy && bluetoothAllowed, modifier = Modifier.fillMaxWidth()) { Text("Choose Bluetooth device") }
                    DropdownMenu(deviceMenu, { deviceMenu = false }) {
                        devices.forEach { device -> DropdownMenuItem(text = { Text("${device.name} · ${device.address} · ${if (device.paired) "paired" else "not paired"}") }, onClick = {
                            address = device.address; prefs.obdBluetoothAddress = address; discovered = null; ecu = null; deviceMenu = false
                        }) }
                    }
                }
                if (phone.power == BluetoothPower.ON && !phone.scanPermission) Text("Allow discovery access before scanning. Android 11 requires Location access for discovery.")
                if (phone.locationEnabled == false) TextButton(onClick = { openRecoverySettings(context, Settings.ACTION_LOCATION_SOURCE_SETTINGS) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Enable Android 11 Location for scanning") }
                if (permissionDenied) TextButton(onClick = { openRecoverySettings(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open discovery permissions") }
                if (scanState.isNotBlank()) Text(scanState)
                TextButton(enabled = !busy && bluetoothAllowed && phone.locationEnabled != false, onClick = {
                    if (!ObdBluetooth.permitted(context, true)) {
                        permissionRequest.launch(ObdBluetoothPolicy.permissions(android.os.Build.VERSION.SDK_INT, true))
                    } else {
                        busy = true; error = false; status = "Scanning for nearby adapters…"
                        job = scope.launch {
                            try {
                                val found = ObdBluetooth.scan(context, transport == "ble")
                                devices = (found + ObdBluetooth.paired(context)).distinctBy { it.address }
                                scanState = if (found.isEmpty()) "Scan finished. No nearby adapters found. Check dongle power and the selected profile, then scan again. Previously paired devices do not prove proximity." else "${found.size} nearby devices found. Names do not prove compatibility."
                                status = scanState
                            } catch (e: Exception) {
                                currentCoroutineContext().ensureActive(); error = true; scanState = "Scan failed before completion. This does not mean your dongle is absent."; status = e.obdMessage("Bluetooth scan failed. Check Android Bluetooth settings.")
                            } finally { busy = false }
                        }
                    }
                }) { Text("Scan for adapters") }
                if (pairingUnknown) TextButton(enabled = !busy, onClick = {
                    val checked = TaskReadiness.bluetooth(context, address)
                    if (checked.bond in setOf(android.bluetooth.BluetoothDevice.BOND_BONDED, android.bluetooth.BluetoothDevice.BOND_NONE)) {
                        prefs.obdPairingPending = ""; pairingRevision++
                        status = if (checked.paired) "Pairing confirmed. Vehicle communication has not been tested." else "Android reports not paired. A new pairing requires an explicit request."
                    } else status = "Pairing outcome remains unknown. Check Android Bluetooth settings; no request was repeated."
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Check pairing status") }
                TextButton(enabled = !busy && phone.canPair && !pairingUnknown, onClick = {
                    val fresh = TaskReadiness.bluetooth(context, address)
                    if (!fresh.canPair || prefs.obdPairingPending == address) return@TextButton
                    prefs.obdPairingPending = address; pairingRevision++
                    busy = true; error = false; status = "Confirm pairing in Android. Cancelling here stops waiting; an Android pairing dialog may remain open."
                    job = scope.launch {
                        try {
                            ObdBluetooth.pair(context, address)
                            devices = ObdBluetooth.paired(context); prefs.obdPairingPending = ""; pairingRevision++
                            status = "Adapter paired. Vehicle communication has not been tested."
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive(); error = true; status = e.obdMessage("Pairing failed. You can retry in Android Bluetooth settings.")
                        } finally { busy = false }
                    }
                }) { Text("Pair selected adapter") }
                Text("After a disconnect, choose Discover ECUs or Read and save to create a fresh bounded connection. GarageAid never reconnects and replays commands automatically.", style = MaterialTheme.typography.bodySmall)
            }
            if (pending != null) TextButton(enabled = !busy, onClick = { showReadings = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Review saved capture") }
            if (adapterReady) Button(onClick = { showReadings = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Continue to vehicle test") }
            }
            if (showReadings) TextButton(enabled = !busy, onClick = { showReadings = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Review dongle connection") }
            Text(status, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            ObdSetupHelp(prefs) {
                ObdAssistant.status(context, prefs).put("transport", transport).put("selected_address", address)
                    .put("wifi_host", host).put("wifi_port", port).put("operation_status", status)
                    .put("selected_usb", usbSelected?.label ?: JSONObject.NULL).put("usb_access_granted", usbReady)
            }
            if (showReadings) {
            HorizontalDivider()
            Text("Car and readings", style = MaterialTheme.typography.titleMedium)
            if (cars.isNotEmpty()) Box {
                OutlinedButton(onClick = { carMenu = true }, enabled = loaded && !busy && !syncing,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(selected?.let { "${it.name} · ${it.dataset} · ${it.year}" } ?: "Select a car")
                }
                DropdownMenu(carMenu, { carMenu = false }) {
                    cars.forEach { car -> DropdownMenuItem(text = { Text("${car.name} · ${car.dataset} · ${car.year}") }, onClick = {
                        selectedId = car.id; adding = false; carMenu = false
                    }) }
                }
            }
            if (!adding) TextButton(onClick = { adding = true }, enabled = loaded && !busy && !syncing, modifier = Modifier.heightIn(min = 48.dp)) { Text("Add a car") }
            if (adding) {
                OutlinedTextField(name, { name = it.take(64) }, label = { Text("Car name") }, placeholder = { Text("Customer name or order number") },
                    enabled = loaded && !busy && !syncing, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(dataset, { dataset = it.take(128) }, label = { Text("Make and model") }, supportingText = { Text("Catalog identifier, for example Toyota-Camry") },
                    enabled = loaded && !busy && !syncing, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (models.isNotEmpty()) Box {
                    TextButton(onClick = { modelMenu = true }, enabled = !busy && !syncing, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose from the catalog") }
                    DropdownMenu(modelMenu, { modelMenu = false }) { models.forEach { model ->
                        DropdownMenuItem(text = { Text(model) }, onClick = { dataset = model; modelMenu = false })
                    } }
                }
                OutlinedTextField(year, { year = it.take(4) }, label = { Text("Model year (2000–2099)") }, enabled = loaded && !busy && !syncing,
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                Text("The name distinguishes cars of the same model. Records are available only in your account.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = loaded && !busy && !syncing, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                    val car = try { ObdVehicle(UUID.randomUUID().toString(), name.trim(), dataset.trim(), year.toIntOrNull() ?: 0) } catch (_: Exception) {
                        error = true; status = "Enter a name, a hyphenated model identifier using Latin letters, and a year from 2000 to 2099."; return@OutlinedButton
                    }
                    busy = true
                    job = scope.launch {
                        try {
                            val updated = listOf(car) + cars
                            withContext(Dispatchers.IO) { store.saveVehicles(updated) }
                            cars = updated; selectedId = car.id; adding = false; name = ""
                            prefs.obdDataset = car.dataset; prefs.obdYear = car.year
                            error = false; status = "The car is saved on your phone. It will be registered with GarageAid during synchronization or upload."
                            if (prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank()) refresh()
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive(); error = true; status = e.obdMessage("Could not save the car. Try again.")
                        } finally { busy = false }
                    }
                }) { Text("Save car") }
                if (cars.isNotEmpty()) TextButton(onClick = { adding = false }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel adding") }
            }
            TextButton(enabled = loaded && !busy && !syncing && prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank(),
                onClick = { scope.launch { refresh() } }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (syncing) "Refreshing…" else "Refresh from the server") }
            if (syncStatus.isNotEmpty()) Text(syncStatus, style = MaterialTheme.typography.bodySmall)
            Text("Model and year are supplied claims. Each parameter depends on the car and adapter.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled = loaded && selected != null && !adding && !busy && adapterReady, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                val car = selected ?: return@OutlinedButton
                busy = true; error = false; ecu = null; discovered = null
                status = "Discovering ECU support…"
                job = scope.launch {
                    try {
                        val found = ObdReader.discover(connector(), onRetained = { read ->
                            pending = withContext(Dispatchers.IO) { store.save(car, read) }
                            if (read.interrupted) status = "Discovery stopped. Its raw setup attempts are saved on your phone."
                        })
                        discovered = found
                        status = if (found.ecus.isEmpty()) "No complete ECU support replies. Check the adapter and try discovery again."
                            else "Protocol ${found.protocol}: select an ECU address. These are reported identities, not verified vehicle fitment."
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive(); error = true
                        status = e.obdMessage("Could not discover ECUs. Check the adapter and try again.")
                    } finally { busy = false }
                }
            }) { Text("Discover ECUs") }
            if (discovered != null) Box {
                OutlinedButton(onClick = { ecuMenu = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(ecu?.let { "Protocol ${it.protocol} · ECU ${it.address}" } ?: "Select an ECU")
                }
                DropdownMenu(ecuMenu, { ecuMenu = false }) {
                    discovered!!.ecus.forEach { candidate -> DropdownMenuItem(text = { Text(candidate.address) }, onClick = {
                        ecu = candidate; ecuMenu = false
                    }) }
                }
            }
            Button(enabled = loaded && selected != null && ecu != null && !adding && !busy && adapterReady, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                val car = selected ?: return@Button
                val selectedEcu = ecu ?: return@Button
                if (transport == "tcp") { prefs.obdHost = host; port.toIntOrNull()?.let { prefs.obdPort = it } }
                busy = true; error = false; status = "Connecting to the adapter…"
                job = scope.launch {
                    try {
                        val read = ObdReader.snapshot(connector(), selectedEcu,
                            progress = { message -> scope.launch { status = message } },
                            onRetained = { partial ->
                                val saved = withContext(Dispatchers.IO) { store.save(car, partial) }
                                pending = saved
                                if (partial.interrupted) status = "Partial capture saved on your phone, including any unfinished reply."
                            })
                        error = read.interrupted
                        status = if (read.interrupted) "${read.failure ?: "The read was interrupted"}. Received replies and setup attempts are saved on your phone."
                            else "The capture is saved on your phone. You can send it to GarageAid."
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive(); error = true; status = e.obdMessage("Could not read the adapter. Check its selected profile, permissions, connection and power.")
                    } finally { busy = false }
                }
            }) { Text("Read and save") }
            if (busy) TextButton(onClick = { job?.cancel() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel operation; keep received evidence") }
            if (pending != null) {
                pending!!.optJSONObject("acquisition")?.let { acquisition ->
                    val hasSelection = !acquisition.isNull("ecu")
                    val selection = if (hasSelection) "ECU ${acquisition.getString("ecu")}" else "Discovery · no ECU selected"
                    val protocol = if (acquisition.isNull("protocol")) "protocol not confirmed" else "protocol ${acquisition.getInt("protocol")}"
                    Text("$selection · $protocol · " + if (acquisition.getBoolean("interrupted")) "Interrupted capture"
                        else if (hasSelection) "Read plan finished" else "Discovery complete")
                    acquisition.optString("failure").takeIf { it.isNotEmpty() && it != "null" }?.let { Text(it) }
                    acquisition.optJSONArray("setup_events")?.let { Text("Setup command attempts retained: ${it.length()}", style = MaterialTheme.typography.bodySmall) }
                    val rows = acquisition.getJSONArray("results")
                    for (index in 0 until if (hasSelection) rows.length() else 0) {
                        val row = rows.getJSONObject(index)
                        val label = ObdPlan.metrics.firstOrNull { it.request == row.getString("request") }?.name ?: row.getString("request")
                        Text("$label: ${row.getString("status").replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(pending!!.getJSONObject("vehicle").let { v ->
                    val carName = cars.firstOrNull { it.reference == v.getString("reference") }?.name
                    "Latest capture: ${carName ?: v.getString("reference")} · ${v.getString("dataset")} · ${v.getInt("year")} · ${pending!!.getJSONArray("events").length()} replies"
                }, style = MaterialTheme.typography.bodySmall)
                if (uploadState?.optString("status") == "complete") Text("Upload confirmed. The local copy is retained. No second upload was sent.")
                else OutlinedButton(enabled = loaded && !busy && !syncing && prefs.serverUrl.isNotBlank() && prefs.token.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                    val capture = pending ?: return@OutlinedButton
                    val prior = uploadState
                    busy = true; error = false; status = if (prior != null) "Checking the existing upload…" else "Sending the saved capture…"
                    job = scope.launch {
                        val client = BackendClient(prefs)
                        try {
                            check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
                            if (prior != null && prior.optString("status") != "not_found") {
                                val checked = JSONObject(withTimeout(5000) { client.json("/v1/diagnostics/capture-uploads/${prior.getString("id")}") })
                                if (checked.optString("status") == "complete") {
                                    withContext(Dispatchers.IO) { store.uploadAccepted(capture, prior, checked.getJSONObject("receipt")) }
                                    uploadState = withContext(Dispatchers.IO) { store.uploadState(capture) }
                                    status = "Original upload confirmed. No second upload was sent."
                                } else if (checked.optString("status") == "not_found") {
                                    withContext(Dispatchers.IO) { store.uploadMissing(capture, prior) }
                                    uploadState = withContext(Dispatchers.IO) { store.uploadState(capture) }
                                    status = "The server has no accepted upload for this request. You can explicitly retry the saved capture; its original request ID is kept."
                                } else status = "Upload outcome is not confirmed. The capture is saved locally; no upload was repeated."
                                return@launch
                            }
                            val reference = capture.getJSONObject("vehicle").getString("reference")
                            if (reference.startsWith("vehicle:")) {
                                val car = cars.firstOrNull { it.reference == reference } ?: throw IllegalStateException("The capture car was not found. Refresh the list.")
                                client.json("/v1/diagnostics/vehicles", car.json())
                            }
                            check(prefs.accountKey == account) { "The account changed. Open OBD-II again." }
                            val operation = withContext(Dispatchers.IO) { if (prior != null) store.resumeUpload(capture, prior) else store.beginUpload(capture) }
                            uploadState = operation
                            val receipt = JSONObject(client.json("/v1/diagnostics/captures?upload_id=${operation.getString("id")}", capture))
                            withContext(Dispatchers.IO) { store.uploadAccepted(capture, operation, receipt) }
                            uploadState = withContext(Dispatchers.IO) { store.uploadState(capture) }
                            status = "The capture is available to GarageAid for analysis. ID: ${receipt.getString("capture_id")}. The local copy is retained."
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive(); error = true; status = e.obdMessage("The result is not confirmed. Check upload status before another attempt. The local capture is safe.")
                        } finally { client.close(); busy = false }
                    }
                }) { Text(when (uploadState?.optString("status")) { null -> "Send capture to GarageAid"; "not_found" -> "Retry saved capture upload"; else -> "Check upload status" }) }
            }
            }
            OutlinedButton(enabled = loaded && !busy && !syncing, onClick = { reportsOpen = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Review problem reports") }
            if (busy || syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (busy) TextButton(onClick = { job?.cancel(); status = "Stopped waiting. Received evidence and choices are kept. Check pairing status before another attempt." }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancel waiting; keep received evidence") }
      }
    }
}

private fun Exception.obdMessage(fallback: String): String =
    if (this is ObdTransportException) message ?: fallback else userMessage(fallback)
