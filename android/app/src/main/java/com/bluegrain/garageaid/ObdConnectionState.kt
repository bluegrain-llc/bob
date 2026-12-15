package com.bluegrain.garageaid

import android.bluetooth.BluetoothDevice
import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Owns real observations and explicit operations; no persisted UI flag grants hardware access. */
@Stable internal class ObdConnectionState(
    private val context: Context, private val prefs: GarageAidPreferences, private val scope: CoroutineScope,
) {
    private val account = prefs.accountKey
    private val settingsScope = prefs.obdScope
    private val guideInstance = java.util.UUID.randomUUID().toString()
    private var guideRevision = 0L
    var guideProposal by mutableStateOf<DongleGuideProposal?>(null); private set
    var guideReply by mutableStateOf("")
    var guideQuestion by mutableStateOf("")
    var guideExpanded by mutableStateOf(false)
    private val guideToken get() = "$guideInstance:$guideRevision:$fingerprint:${draft.page}:$busy:${phone.power}:${phone.bond}:${phone.scanPermission}:${phone.locationEnabled}:$usbAllowed:$pendingPairAddress:${wifi.enabled}:${wifi.connected}:$restricted"

    private val legacyConfigured = when (prefs.obdTransport) {
        "classic", "ble" -> prefs.obdBluetoothAddress.isNotBlank()
        "usb" -> true
        else -> prefs.obdHost.isNotBlank()
    }
    private val legacyAdapter = if (!legacyConfigured) "" else when (prefs.obdTransport) {
        "usb" -> "USB adapter"
        "tcp", "udp" -> DongleTransport.from(prefs.obdTransport).title
        else -> prefs.obdBluetoothAddress
    }
    private val legacy = DongleDraft(transport = if (legacyConfigured) prefs.obdTransport else "classic", address = prefs.obdBluetoothAddress,
        adapter = legacyAdapter, host = prefs.obdHost, port = prefs.obdPort.toString(), baud = prefs.obdUsbBaud,
        receipt = if (legacyConfigured) DongleReceipt(prefs.obdTransport, legacyAdapter,
            prefs.obdBluetoothAddress, prefs.obdHost, prefs.obdPort.toString(), prefs.obdUsbBaud) else null)
    private val restored = DongleDraft.from(prefs.obdSetupDraft, legacy)
    // Legacy drafts were never applied. Migrate the active values, keeping unresolved OS intents.
    private val direct = runCatching { JSONObject(prefs.obdSetupDraft).optBoolean("direct_settings") }.getOrDefault(false)
    var draft by mutableStateOf(if (direct) restored else restored.copy(transport = legacy.transport, address = legacy.address,
        adapter = legacy.adapter, host = legacy.host, port = legacy.port, baud = legacy.baud,
        receipt = null, page = DonglePage.OVERVIEW, backStack = emptyList(), status = "", error = false)); private set
    var phone by mutableStateOf(TaskReadiness.bluetooth(context, draft.address)); private set
    var wifi by mutableStateOf(AdapterWifi.observe(context)); private set
    var restricted by mutableStateOf(bluetoothRestricted(context)); private set
    var linkCheck by mutableStateOf<AdapterLinkCheck?>(null); private set
    var usbRows by mutableStateOf(emptyList<ObdUsbRow>()); private set
    var selectedUsb by mutableStateOf<ObdUsbRow?>(null); private set
    var inventoryFailure by mutableStateOf(""); private set
    var found by mutableStateOf(emptyList<ObdBluetoothDevice>()); private set
    var pairedDevices by mutableStateOf(emptyList<ObdBluetoothDevice>()); private set
    var scanStatus by mutableStateOf(""); private set
    var busy by mutableStateOf(""); private set
    var revision by mutableIntStateOf(0); private set
    var setupCompletion by mutableIntStateOf(0); private set
    private var cxChecked: String? by mutableStateOf(null)
    private var pendingRevision by mutableIntStateOf(0)
    private var job: Job? = null
    val pendingPairAddress: String get() { pendingRevision; return prefs.obdPairingPending }
    val pairUnknown get() = pendingPairAddress.isNotBlank()
    val usbAllowed get() = selectedUsb?.let { chosen -> usbRows.any { it.identity == chosen.identity && it.profile != null && it.permitted } } == true
    private var authorizedBleFix by mutableStateOf(false)
    val ready get() = prefs.accountKey == account && prefs.obdScope == settingsScope && dongleConfigurationReady(draft,
        phone.power == BluetoothPower.ON, phone.paired, pairUnknown, usbAllowed, cxChecked == draft.address || authorizedBleFix)
    val issue get() = adapterIssue(draft, phone, restricted, wifi, pairUnknown,
        usbRows.any { it.profile != null }.takeIf { inventoryFailure.isEmpty() },
        selectedUsb != null, usbAllowed, linkCheck, requireBleCheck = !ready)
    val fingerprint get() = "$settingsScope|${draft.target}|${selectedUsb?.identity}|$revision"
    val retryIdentity get() = (if (prefs.appView == AppView.WORKSHOP) "$settingsScope|" else "") + "${draft.target}|${selectedUsb?.identity?.toString().orEmpty()}"
    fun change(update: (DongleDraft) -> DongleDraft) {
        check(prefs.accountKey == account && prefs.obdScope == settingsScope) { "The account changed. Reopen dongle setup." }
        val next = update(draft)
        if (next.target != draft.target) { revision++; cxChecked = null; linkCheck = null; authorizedBleFix = false }
        if (next != draft) { guideRevision++; guideProposal = null }
        prefs.applyObdConnection(next)
        draft = next
    }
    fun navigate(page: DonglePage) { change { it.navigate(page) } }
    fun message(text: String, error: Boolean = false) { change { it.copy(status = text, error = error) } }
    fun back(): Boolean {
        if (busy.isNotBlank()) cancel()
        if (draft.page == DonglePage.OVERVIEW) return false
        change { it.back() }; return true
    }
    fun selectTransport(id: String) {
        if (busy.isNotBlank()) return
        if (id != draft.transport) {
            selectedUsb = null; found = emptyList(); pairedDevices = emptyList(); scanStatus = ""; cxChecked = null; revision++
            change { it.copy(transport = id, address = "", adapter = "", usbSelected = null, rateConfirmed = true,
                wifiAcknowledged = false, status = "", error = false) }
        }
        refresh()
    }
    fun chooseTransport(id: String, illustrated: Boolean = false) {
        if (busy.isNotBlank()) return
        selectTransport(id)
        change { it.copy(transportChosen = true).navigate(if (illustrated) DonglePage.PHYSICAL else DongleTransport.from(id).setupPage) }
    }
    fun finishSetup() {
        change { it.copy(page = DonglePage.OVERVIEW, backStack = emptyList()) }
        setupCompletion++
    }
    fun completeGuidedSetup() {
        if (draft.transport == "ble") cxChecked = draft.address
        message("")
        finishSetup()
    }
    fun recordGuidedLinkCheck(check: AdapterLinkCheck?) {
        linkCheck = check
    }
    fun resetSetup(adapter: String = obdConnectionInvestigation(prefs, this).getString("adapter_sha256")) {
        check(prefs.accountKey == account && prefs.obdScope == settingsScope) { "Reopen the current adapter before resetting setup." }
        check(adapter == obdConnectionInvestigation(prefs, this).getString("adapter_sha256")) {
            "The selected adapter changed. Reopen adapter setup."
        }
        check(busy.isEmpty() && !ObdMonitoringService.sourceBusy && !ObdSetupController.isChecking(account, adapter)) {
            "Stop the active adapter operation before resetting setup."
        }
        val reports = ObdReportStore(context, account)
        val runId = runCatching { reports.setupRun(adapter)?.getString("id") }.getOrNull()
        ObdTrialStore(context, account).resetBridge(adapter)
        reports.clearSetupRun(adapter)
        ObdSetupController.clearPending(account, adapter)
        if (runId != null) ObdSetupWorker.cancelSetup(context, runId)
        PhoneObdLink.clearSelection(context, account)
        cxChecked = null
        linkCheck = null
        revision++
        change { it.copy(status = "", error = false) }
        refresh()
    }
    /** Observation only, including on OS return. Never resumes an interrupted action. */
    fun refresh() {
        if (prefs.accountKey != account || prefs.obdScope != settingsScope) return
        authorizedBleFix = BuildConfig.OBD_TRIALS_ENABLED && draft.transport == "ble" &&
            runCatching {
                val digest = obdAdapterDigest(settingsScope, "ble", draft.address, "", 0, 0, null)
                ObdTrialStore(context, account).active(prefs.deviceId, digest)?.selection != null
            }.getOrDefault(false)
        val previousRows = usbRows
        val previousPaired = pairedDevices
        val previous = phone
        phone = TaskReadiness.bluetooth(context, draft.address)
        val currentWifi = AdapterWifi.observe(context)
        val currentRestriction = bluetoothRestricted(context)
        if (wifi != currentWifi || restricted != currentRestriction) {
            guideRevision++; guideProposal = null
            if (draft.transport in setOf("tcp", "udp")) linkCheck = null
            wifi = currentWifi
            restricted = currentRestriction
        }
        pendingRevision++
        if (previous.power == BluetoothPower.ON && phone.power != BluetoothPower.ON || previous.paired && !phone.paired) {
            cxChecked = null; linkCheck = null; revision++
        }
        pairedDevices = if (phone.power == BluetoothPower.ON) runCatching { ObdBluetooth.paired(context) }.getOrDefault(emptyList()) else emptyList()
        val inventory = runCatching { ObdUsb.inventory(context) }
        inventoryFailure = inventory.exceptionOrNull()?.message.orEmpty()
        usbRows = inventory.getOrDefault(emptyList())
        if (previous.copy(checkedAt = 0) != phone.copy(checkedAt = 0) || previousRows != usbRows || previousPaired != pairedDevices) { guideRevision++; guideProposal = null }
        selectedUsb?.let { chosen ->
            if (usbRows.none { it.identity == chosen.identity && it.profile != null }) {
                selectedUsb = null; linkCheck = null; revision++
                message("USB adapter disconnected. Your saved configuration and captures are kept. Reconnect, select the device and check access again.", true)
            }
        }
    }
    fun selectUsb(row: ObdUsbRow, advance: Boolean = true) {
        if (busy.isNotBlank() || row.profile == null) return
        selectedUsb = row; linkCheck = null; revision++
        change { it.copy(adapter = row.label, usbSelected = row.identity, rateConfirmed = true, status = "", error = false) }
        if (advance) navigate(if (usbAllowed) DonglePage.SERIAL else DonglePage.USB_ACCESS)
    }
    fun selectBluetooth(row: ObdBluetoothDevice, advance: Boolean = true) {
        if (busy.isNotBlank()) return
        cxChecked = null; revision++
        change { it.copy(transport = row.transport, address = row.address, adapter = row.name, status = "", error = false) }
        refresh()
        if (advance) {
            if (ready) finishSetup() else navigate(DonglePage.PAIR)
        }
    }
    private fun operate(kind: String, block: suspend () -> Unit) {
        if (busy.isNotBlank()) return
        busy = kind
        job = scope.launch {
            try { block() }
            catch (cancelled: CancellationException) {
                if (prefs.accountKey == account && prefs.obdScope == settingsScope) message("Stopped waiting. Choices and evidence are kept. Check any uncertain Android result before another attempt.", true)
                throw cancelled
            } catch (e: Exception) {
                ensureActive()
                if (prefs.accountKey == account && prefs.obdScope == settingsScope) message(if (e is ObdTransportException) e.message ?: "Connection failed. Check the adapter and try again." else e.userMessage("Connection failed. Your choices are kept."), true)
            } finally { busy = ""; refresh() }
        }
    }
    fun cancel() { job?.cancel() }
    fun scan() {
        refresh()
        if (bluetoothAccessIssue(phone, restricted) != null) return
        operate("Looking for Bluetooth adapters…") {
            found = emptyList()
            scanStatus = ""
            val result = ObdBluetooth.scanBoth(context)
            guideRevision++; guideProposal = null
            found = result.devices
            scanStatus = when {
                result.partial -> "Only part of Bluetooth discovery completed. You can scan again."
                found.none { foundDevice -> pairedDevices.none { it.address == foundDevice.address } } ->
                    "No additional devices found. Check the adapter’s power and discovery mode, then scan again."
                else -> ""
            }
        }
    }
    fun pairOrCheckCx() {
        refresh()
        if (pairUnknown) { message("Check pairing status before another attempt. No pairing request was repeated.", true); return }
        if (phone.power != BluetoothPower.ON || !BluetoothReadiness.validAddress(draft.address)) { navigate(DonglePage.ACCESS); return }
        val address = draft.address
        val ble = draft.transport == "ble"
        if (!ble && phone.paired) { finishSetup(); return }
        // Durable reservation precedes any Android effect, including BLE-triggered pairing.
        prefs.obdPairingPending = address; pendingRevision++
        operate(if (ble) "Checking the selected BLE service…" else "Waiting for Android pairing…") {
            if (ble) {
                try {
                    withContext(Dispatchers.IO) {
                        val family = if (BuildConfig.OBD_SCRIPTS_ENABLED) {
                            runCatching { ObdScriptPackages(context).selectedPayload().family }.getOrNull()
                        } else null
                        val sharedMatch = family?.transport == "ble" &&
                            ObdBluetoothConnector(context, address, true, scriptDiscovery = true).open().use {
                                family.matches("ble.gatt", (it as ObdConfigurableLink).services())
                            }
                        if (!sharedMatch) ObdBluetoothConnector(context, address, true).open().use { /* No ELM or vehicle command. */ }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    linkCheck = AdapterLinkCheck.FAILED
                    throw error
                }
                cxChecked = address
                linkCheck = AdapterLinkCheck.REACHED
            } else ObdBluetooth.pair(context, address)
            check(prefs.accountKey == account && prefs.obdScope == settingsScope)
            prefs.obdPairingPending = ""; pendingRevision++
            message(if (ble) "BLE service checked. The test connection was closed. A vehicle test opens a fresh connection only when you ask."
                else "Android pairing confirmed. Vehicle communication has not been tested.")
            finishSetup()
        }
    }
    fun checkPairing() {
        refresh()
        if (phone.power != BluetoothPower.ON) { navigate(DonglePage.ACCESS); return }
        val pending = prefs.obdPairingPending
        val observed = TaskReadiness.bluetooth(context, pending.ifBlank { draft.address })
        if (observed.bond == BluetoothDevice.BOND_BONDING || observed.bond == null) {
            message("Android has not confirmed the outcome. Finish or dismiss its prompt, then check again. No request was repeated.", true); return
        }
        prefs.obdPairingPending = ""; pendingRevision++
        message(if (observed.paired) "Android reports paired for ${pending.ifBlank { draft.address }}. Vehicle communication is not tested; CX service checking remains separate."
            else "Android reports not paired. A new attempt requires your explicit action.")
    }
    fun grantUsb() {
        refresh()
        if (draft.usbPending != null) { message("Dismiss any remaining Android prompt, then Check USB access before requesting again.", true); return }
        val selected = selectedUsb ?: return
        if (usbAllowed) { navigate(DonglePage.SERIAL); return }
        change { it.copy(usbPending = selected.identity) }
        operate("Waiting for Android USB access…") {
            ObdUsb.grant(context, selected.identity)
            change { it.copy(usbPending = null) }
            refresh()
            if (usbAllowed && draft.page == DonglePage.USB_ACCESS) navigate(DonglePage.SERIAL)
        }
    }
    fun checkUsbAccess() {
        // The user has explicitly reconciled/dismissed any old prompt. Check without requesting permission.
        refresh()
        val pending = draft.usbPending
        val observed = usbRows.firstOrNull { it.identity == pending }
        change { it.copy(usbPending = null) }
        message(when {
            observed == null -> "The previous USB attachment is no longer present. Choose the reconnected device; nothing was requested again."
            observed.permitted -> "Android reports USB access allowed for that attachment. Choose it if it is not currently selected."
            else -> "Android reports USB access not allowed. You can explicitly request access to your selected device."
        })
    }

    fun checkAdapterLink() {
        refresh()
        if (!ready || draft.transport == "udp" || ObdMonitoringService.sourceBusy) return
        operate("Checking the adapter connection…") {
            message("")
            val checked = fingerprint
            try {
                buildConnector(null, transportOnly = true, authorize = {}).open().use {
                    // The vehicle test sends diagnostic commands separately.
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (prefs.accountKey == account && prefs.obdScope == settingsScope) {
                    linkCheck = AdapterLinkCheck.FAILED
                    if (error is ObdTransportException) error.message?.let { message(it, error = true) }
                }
            }
        }
    }

    fun connector(script: ObdSelectedScript? = null, authorize: () -> Unit = {}): ObdConnector =
        buildConnector(script, transportOnly = false, authorize)

    val guidedTestReady get() = when (draft.transport) {
        "ble" -> prefs.accountKey == account && prefs.obdScope == settingsScope && !pairUnknown &&
            phone.bond != android.bluetooth.BluetoothDevice.BOND_BONDING &&
            bluetoothAccessIssue(phone, restricted) == null && BluetoothReadiness.validAddress(draft.address)
        "tcp" -> ready && (issue == null || issue == AdapterIssue.CONNECTION_FAILED ||
            BuildConfig.DEBUG && draft.host.startsWith("127."))
        else -> ready && (issue == null || issue == AdapterIssue.CONNECTION_FAILED)
    }

    fun guidedConnector(script: ObdSelectedScript, authorize: () -> Unit,
        observeBle: (List<Map<String, Any?>>) -> Unit): ObdConnector =
        buildConnector(script, transportOnly = false, authorize = authorize, guided = true, observeBle = observeBle)

    private fun buildConnector(script: ObdSelectedScript?, transportOnly: Boolean, authorize: () -> Unit,
        guided: Boolean = false, observeBle: (List<Map<String, Any?>>) -> Unit = {}): ObdConnector {
        refresh()
        check(if (guided) guidedTestReady else ready) { "Complete adapter access and connection settings before a vehicle test." }
        val target = when (draft.transport) {
            "tcp" -> ObdDriverTarget("elm_tcp", host = draft.host, port = draft.port.toInt())
            "udp" -> ObdDriverTarget("wican_pro_udp", host = draft.host, port = draft.port.toInt())
            "usb" -> ObdDriverTarget("elm_ftdi", usb = requireNotNull(selectedUsb).identity, baud = draft.baud)
            else -> ObdDriverTarget(if (draft.transport == "ble") ObdCxProfile.ID else "elm_spp", address = draft.address)
        }
        val digest = obdAdapterDigest(settingsScope, draft.transport, draft.address, draft.host,
            draft.port.toIntOrNull() ?: 0, draft.baud, selectedUsb?.identity?.toString())
        val driver = ObdDrivers.connector(context, target, adapterDigest = digest, scriptOverride = script,
            transportOnly = transportOnly, authorize = authorize, observeBle = observeBle)
        // Opening the script connector only starts its runtime. Guided setup
        // records the physical link outcome after the actual adapter check.
        if (guided) return driver
        val checkedTarget = fingerprint
        val observable = draft.transport != "udp"
        return object : ObdConnector by driver {
            override suspend fun open(): ObdLink {
                try {
                    val link = driver.open()
                    if (observable && fingerprint == checkedTarget && prefs.obdScope == settingsScope)
                        linkCheck = AdapterLinkCheck.REACHED
                    return link
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (observable && fingerprint == checkedTarget && prefs.obdScope == settingsScope)
                        linkCheck = AdapterLinkCheck.FAILED
                    throw error
                }
            }
        }
    }
    /** Expose the same foreground page and identities that the person sees. */
    fun guideSnapshot(): JSONObject {
        refresh()
        val choices = org.json.JSONArray()
        if (draft.page == DonglePage.DEVICES) {
            if (draft.bluetooth) (found + pairedDevices).distinctBy { it.address }.forEach {
                choices.put(JSONObject().put("id", it.address).put("name", it.name)
                    .put("source", if (found.any { row -> row.address == it.address }) "historical_scan_result" else "android_paired_inventory")
                    .put("proximity_verified", false)
                    .put("paired", if (phone.power == BluetoothPower.ON) pairedDevices.any { row -> row.address == it.address } else JSONObject.NULL))
            } else usbRows.filter { it.profile != null }.forEach {
                choices.put(JSONObject().put("id", "${it.identity.deviceId}:${it.identity.name}").put("name", it.label).put("access_allowed", it.permitted))
            }
        }
        return snapshot().put("guide", JSONObject().put("token", guideToken).put("page", draft.page.name)
            .put("title", draft.page.title).put("explanation", dongleGuideExplanation(draft.page, draft.transport))
            .put("settings", draft.json()).put("ready", ready)
            .put("busy", busy).put("scan_status", scanStatus).put("devices", choices).put("allowed_operations", org.json.JSONArray(guideOperations()))
            .put("requestable_controls", org.json.JSONArray(guideControls()))
            .put("pending_confirmation", guideProposal?.label ?: JSONObject.NULL)
            .put("contract", "One page change per question. Explicitly requested valid settings take effect directly; request_action proposes a visible hardware control for the person to confirm. Never claim Android access, physical work or vehicle communication without its actual result."))
    }
    private fun guideOperations(): List<String> = listOf("status") + if (busy.isNotBlank()) emptyList() else
        listOf("back", "next") + when (draft.page) {
            DonglePage.OVERVIEW -> listOf("choose_transport", "edit_settings")
            DonglePage.TYPE -> listOf("choose_transport")
            DonglePage.DETAILS -> listOf("edit_settings")
            DonglePage.DEVICES -> listOf("select_device")
            DonglePage.ENDPOINT -> listOf("set_endpoint")
            DonglePage.SERIAL -> listOf("set_baud")
            DonglePage.ADDRESS -> listOf("enter_address")
            else -> emptyList()
        } + if (guideControls().isNotEmpty()) listOf("request_action") else emptyList()
    private fun guideControls(): List<String> = if (busy.isNotBlank()) emptyList() else when (draft.page) {
        DonglePage.ACCESS -> listOf("phone_access")
        DonglePage.DEVICES -> if (draft.bluetooth) {
            if (bluetoothAccessIssue(phone, restricted) == null) listOf("scan") else listOf("phone_access")
        } else emptyList()
        DonglePage.PAIR -> if (pairUnknown) listOf("check_pairing") else if (phone.power == BluetoothPower.ON && BluetoothReadiness.validAddress(draft.address) && !ready) listOf("pair") else emptyList()
        DonglePage.USB_ACCESS -> if (draft.usbPending != null) listOf("check_usb") else if (selectedUsb != null && !usbAllowed) listOf("usb_access") else emptyList()
        DonglePage.NETWORK -> listOf("wifi_settings") + if (wifi.connected != false) listOf("confirm_network") else emptyList()
        else -> emptyList()
    }
    fun invalidateGuideOwnership() { guideRevision++; guideProposal = null }
    fun dismissGuideProposal() { guideProposal = null }
    fun confirmGuideProposal(): String {
        refresh()
        val proposal = checkNotNull(guideProposal) { "The guide changed. Ask again or use this page’s controls." }
        guideProposal = null // Consume before any effect; cancellation or recreation never replays it.
        check(proposal.token == guideToken && proposal.action in guideControls()) { "The guide changed. Review the current step before continuing." }
        return proposal.action
    }
    fun guideAction(id: String, args: JSONObject): JSONObject {
        check(prefs.accountKey == account && prefs.obdScope == settingsScope)
        require(args.length() == 4 && listOf("token", "operation", "value", "detail").all { args.opt(it) is String })
        val operation = args.getString("operation")
        if (operation == "status") return guideSnapshot()
        refresh()
        check(args.getString("token") == guideToken) { "The page or hardware state changed. Read the current guide status and ask again; nothing was changed." }
        check(operation in guideOperations()) { "This operation is unavailable on the current guide page." }
        val accepted = org.json.JSONArray(prefs.obdGuideActions)
        check((0 until accepted.length()).none { accepted.getString(it) == id }) { "This guide action was already accepted. Check the current page; it was not repeated." }
        // Durable reservation precedes even settings navigation. No provider retry replays an accepted command.
        prefs.obdGuideActions = org.json.JSONArray((0 until accepted.length()).map { accepted.getString(it) }.takeLast(127) + id).toString()
        val value = args.getString("value"); val detail = args.getString("detail")
        when (operation) {
            "back" -> back()
            "choose_transport" -> {
                require(DongleTransport.available.any { it.id == value })
                selectTransport(value)
                change { it.copy(transportChosen = true).navigate(DonglePage.PHYSICAL) }
            }
            "select_device" -> if (draft.bluetooth) {
                val row = (found + pairedDevices).firstOrNull { it.address == value } ?: error("That device is no longer listed. Refresh and identify it again.")
                selectBluetooth(row)
            } else {
                val row = usbRows.firstOrNull { "${it.identity.deviceId}:${it.identity.name}" == value && it.profile != null } ?: error("That USB attachment is no longer listed. Select it again.")
                selectUsb(row)
            }
            "set_endpoint" -> { require(TaskReadiness.tcpConfigured(value, detail.toIntOrNull() ?: 0)); change { it.copy(host = value, port = detail) } }
            "set_baud" -> { val baud = value.toInt(); require(baud in ObdUsbProfiles.baudRates); change { it.copy(baud = baud, rateConfirmed = true) } }
            "enter_address" -> { require(BluetoothReadiness.validAddress(value)); change { it.copy(address = value.uppercase(), adapter = "Manually entered adapter") } }
            "edit_settings" -> navigate(when (value) {
                "connection" -> DonglePage.TYPE
                "endpoint" -> { check(draft.transport in setOf("tcp", "udp")); DonglePage.ENDPOINT }
                "address" -> { check(draft.bluetooth); DonglePage.ADDRESS }
                "baud" -> { check(draft.transport == "usb"); DonglePage.SERIAL }
                "access" -> unfinishedPage()
                else -> error("Choose connection, endpoint, address, baud or access.")
            })
            "request_action" -> proposeGuideAction(value)
            "next" -> when (draft.page) {
                DonglePage.OVERVIEW -> navigate(if (draft.adapter.isNotBlank()) DonglePage.DETAILS else DonglePage.TYPE)
                DonglePage.TYPE -> chooseTransport(draft.transport)
                DonglePage.PHYSICAL -> navigate(DongleTransport.from(draft.transport).setupPage)
                DonglePage.ACCESS -> if (phone.canScan) navigate(DonglePage.DEVICES) else proposeGuideAction("phone_access")
                DonglePage.PAIR -> if (ready) finishSetup() else proposeGuideAction(if (pairUnknown) "check_pairing" else "pair")
                DonglePage.USB_ACCESS -> if (usbAllowed && draft.usbPending == null) navigate(DonglePage.SERIAL) else proposeGuideAction(if (draft.usbPending != null) "check_usb" else "usb_access")
                DonglePage.SERIAL -> finishSetup()
                DonglePage.NETWORK -> proposeGuideAction("confirm_network")
                DonglePage.ENDPOINT -> { check(TaskReadiness.tcpConfigured(draft.host, draft.port.toIntOrNull() ?: 0)); finishSetup() }
                DonglePage.ADDRESS -> { check(BluetoothReadiness.validAddress(draft.address)); navigate(DonglePage.PAIR) }
                DonglePage.HELP, DonglePage.DETAILS -> back()
                DonglePage.DEVICES -> error("Identify and select your own listed adapter before continuing.")
            }
            else -> error("Unknown guide operation")
        }
        return guideSnapshot().put("message", if (guideProposal == null) "Guide updated. Explain this page and wait for the person’s next instruction." else "A control is proposed on this page. It has NOT run. Ask the person to review and confirm it here.")
    }
    fun unfinishedPage(): DonglePage = when {
        draft.transport == "usb" -> if (selectedUsb == null && draft.usbPending == null) DonglePage.DEVICES else if (!usbAllowed || draft.usbPending != null) DonglePage.USB_ACCESS else DonglePage.SERIAL
        draft.transport in setOf("tcp", "udp") -> if (!draft.wifiAcknowledged) DonglePage.NETWORK else DonglePage.ENDPOINT
        phone.power != BluetoothPower.ON -> DonglePage.ACCESS
        !BluetoothReadiness.validAddress(draft.address) -> DonglePage.DEVICES
        else -> DonglePage.PAIR
    }
    private fun proposeGuideAction(action: String) {
        check(action in guideControls()) { "That control is unavailable on this page. Check access and identify the adapter first." }
        val (label, explanation) = guideRequestLabel(action, draft.transport)
        guideProposal = DongleGuideProposal(action, guideToken, label, explanation)
    }
    fun snapshot() = ObdAssistant.status(context, prefs).put("transport", draft.transport).put("selected_address", draft.address)
        .put("selected_paired", if (draft.bluetooth) ObdAssistant.selectedPairingState(draft.address) { ObdBluetooth.isPaired(context, it) } ?: JSONObject.NULL else JSONObject.NULL)
        .put("wifi_host", draft.host).put("wifi_port", draft.port).put("operation_status", draft.status)
        .put("selected_usb", selectedUsb?.label ?: JSONObject.NULL).put("usb_access_granted", usbAllowed)
        .put("usb_access_outcome_unknown", draft.usbPending != null).put("cx_service_checked", cxChecked == draft.address)
}
