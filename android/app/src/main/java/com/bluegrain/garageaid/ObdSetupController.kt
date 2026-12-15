package com.bluegrain.garageaid

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class ObdSetupController(
    private val context: Context, private val prefs: GarageAidPreferences,
    private val setup: ObdAdapterSetup, private val coroutineScope: CoroutineScope,
) {
    private val account = prefs.accountKey
    private val network = ObdSetupNetwork(context, prefs, account, prefs.deviceId, setup.adapter)
    private val key = "$account:${setup.adapter}"
    var run: JSONObject? = null
        private set
    val update = MutableStateFlow(0)
    val progress = MutableStateFlow("")
    var error: String = ""
        private set
    var internetError = false
        private set
    private var job: Job? = null
    var loaded = false
        private set
    val busy get() = job != null
    val blocked get() = setup.blocked
    val phase get() = run?.optString("phase").orEmpty()
    val case get() = run?.let(setup::approvedReport)?.let(setup::case)
    val trial get() = run?.optString("id")?.let(network::trial)
    val active get() = trial?.let { setup.active()?.envelopeDigest == it.envelopeDigest } == true

    private fun changed() { update.value++ }
    fun observe(lifecycle: Lifecycle, refresh: () -> Unit): AutoCloseable {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { refresh(); attach() }
                Lifecycle.Event.ON_PAUSE -> detach()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        return AutoCloseable { lifecycle.removeObserver(observer); detach() }
    }

    private fun attach() {
        ObdSetupWorker.visible[key] = this
        if (!loaded) {
            try { run = pending[key] ?: setup.run() }
            catch (_: Exception) { error = "Could not read this adapter’s saved setup. Start a fresh check." }
            loaded = true
            changed()
        }
        if (phase == "repair") {
            run?.let { ObdSetupWorker.schedule(context, account, prefs.deviceId, setup.scopeKey, setup.adapter, it.getString("id")) }
            launch { repair(allowTest = false) }
        }
        if (phase == "archive") launch { archive() }
    }

    private fun detach() {
        ObdSetupWorker.visible.remove(key, this)
        job?.cancel()
        if (phase in setOf("archive", "testing")) run?.let {
            ObdSetupWorker.schedule(context, account, prefs.deviceId, setup.scopeKey, setup.adapter, it.getString("id"))
        }
    }

    fun stop() { job?.cancel() }

    fun reset(connection: ObdConnectionState) {
        check(!busy) { "Stop the active adapter operation before resetting setup." }
        connection.resetSetup(setup.adapter)
        run = null
        error = ""
        internetError = false
        changed()
    }

    fun check(resume: Boolean) = launch {
        require(blocked == null) { blocked.orEmpty() }
        when {
            resume && phase == "repair" -> repair(allowTest = true)
            resume && phase == "testing" -> compare()
            else -> {
                if (!resume || phase != "checking") {
                    save(JSONObject().put("id", UUID.randomUUID().toString()).put("phase", "checking"))
                }
                val current = checkNotNull(run)
                val id = current.getString("id")
                progress.value = "Connecting to the adapter"
                // If the process stopped just after saving evidence, keep the original report ID.
                val existing = setup.approvedReport(current)
                val attempt = existing?.getJSONObject("investigation")?.getJSONObject("setup")
                    ?.getJSONObject("attempt") ?: setup.collect(id) { progress.value = "Checking vehicle response" }
                val saved = JSONObject(current.toString()).put("attempt", attempt)
                when {
                    attempt.optString("step") == "ready" -> save(saved.put("phase", "ready")
                        .put("reading", attempt.getJSONObject("reading")))
                    setup.approvedReport(current) != null -> {
                        save(saved.put("phase", "repair"))
                        ObdSetupWorker.schedule(context, account, prefs.deviceId, setup.scopeKey, setup.adapter, id)
                        repair(allowTest = true)
                    }
                    else -> save(saved.put("phase", "checked"))
                }
            }
        }
    }

    fun retrySaving() = launch {
        run?.let(::save)
        if (phase == "archive") archive()
    }

    private fun launch(action: suspend () -> Unit) {
        if (busy || isChecking(account, setup.adapter)) return
        val operation = coroutineScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                error = failure.userMessage("This step could not finish. Try again.")
            }
        }
        if (operations.putIfAbsent(key, operation) != null) {
            operation.cancel()
            return
        }
        error = ""
        internetError = false
        job = operation
        operation.invokeOnCompletion {
            progress.value = ""
            job = null
            operations.remove(key, operation)
            changed()
        }
        changed()
        operation.start()
    }

    private fun save(next: JSONObject) {
        run = next
        pending[key] = next
        try {
            setup.checkpoint(next)
            pending.remove(key, next)
        } catch (failure: java.io.IOException) {
            error("Could not save this setup on the phone. Retry saving the result.")
        } finally { changed() }
    }

    private suspend fun repair(allowTest: Boolean) {
        val current = checkNotNull(run)
        val id = current.getString("id")
        while (true) {
            val remote = try {
                withContext(Dispatchers.IO) { network.advance(id) { progress.value = it } }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                internetError = failure is java.io.IOException && failure !is BackendException
                error = if (internetError) "GarageAid can’t reach the repair service. Reconnect to the internet. Your adapter check is saved."
                    else failure.userMessage("GarageAid could not verify the downloaded fix.")
                changed()
                if (!internetError) {
                    save(JSONObject(current.toString()).put("phase", "rejected_fix"))
                    return
                }
                delay(10_000)
                continue
            } ?: return
            internetError = false
            error = ""
            changed()
            if (remote.optBoolean("trial_available") && trial != null) {
                if (allowTest) compare()
                return
            }
            when (remote.setupRepairStatus()) {
                "pending" -> progress.value = "Diagnostics sent · Looking for a fix"
                "drafted" -> progress.value = "Fix proposed · Validating"
                "validated" -> {
                    if (remote.optBoolean("trial_expired") || network.downloadedBefore(id)) {
                        save(JSONObject(current.toString()).put("phase", "expired"))
                        return
                    }
                    progress.value = "Fix validated · Waiting for signing"
                }
                else -> return
            }
            delay(5_000)
        }
    }

    private suspend fun compare() {
        val current = checkNotNull(run)
        val fix = trial ?: run {
            error = "The signed fix is expired or was withdrawn. Start a fresh check."
            save(JSONObject(current.toString()).put("phase", "expired"))
            return
        }
        require(blocked == null) { blocked.orEmpty() }
        val report = checkNotNull(setup.approvedReport(current))
        save(JSONObject(current.toString()).put("phase", "testing"))
        progress.value = "Rechecking the original adapter failure"
        val result = setup.test(report, fix) { progress.value = "Verifying a live vehicle reading" }
        val next = JSONObject(checkNotNull(run).toString()).put("comparison", result)
        when (result.optString("status")) {
            "Standard ready" -> {
                setup.finishStandard()
                save(next.put("phase", "ready").put("reading", result.getJSONObject("reading")))
            }
            "Worked" -> {
                save(next.put("phase", "archive"))
                archive()
            }
            "Interrupted" -> save(next)
            else -> save(next.put("phase", "failed_test"))
        }
    }

    private suspend fun archive() {
        val current = checkNotNull(run)
        if (pending.containsKey(key)) save(current)
        val report = checkNotNull(setup.approvedReport(current))
        val result = JSONObject(current.getJSONObject("comparison").toString())
        progress.value = "Live reading verified · Saving the passing test"
        val archived = if (result.has("archive")) result else {
            progress.value = "Live reading verified · Verifying the archive receipt"
            try { withContext(Dispatchers.IO) { network.sendResult(report, result) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: BackendException) {
                if (failure.code in setOf("trial_unavailable", "trial_inconclusive")) {
                    val status = if (failure.code == "trial_unavailable") "expired" else "failed_test"
                    val stopped = JSONObject(current.toString()).put("phase", status)
                    stopped.getJSONObject("comparison").put("detail",
                        "The repair service rejected the comparison. Start a fresh vehicle check.")
                    save(stopped)
                    return
                }
                throw failure
            } catch (_: java.io.IOException) {
                internetError = true
                error = "GarageAid can’t reach the archive service. Reconnect to the internet and retry saving this test."
                changed()
                return
            }
        }
        val verified = JSONObject(current.toString()).put("comparison", archived)
        save(verified)
        val fix = trial?.takeIf { it.envelopeDigest == archived.getString("envelope_sha256") }
        if (fix == null) {
            save(verified.put("phase", "expired"))
            return
        }
        progress.value = "Archive verified · Applying the fix"
        setup.use(fix, archived)
        save(verified.put("phase", "ready").put("reading", archived.getJSONObject("reading")).put("repaired", true))
    }

    companion object {
        // If a local storage write fails, retain the finished comparison while the process lives.
        private val pending = ConcurrentHashMap<String, JSONObject>()
        private val operations = ConcurrentHashMap<String, Job>()

        fun isChecking(account: String, adapter: String): Boolean =
            operations.containsKey("$account:$adapter")

        fun clearPending(account: String, adapter: String) {
            pending.remove("$account:$adapter")
        }
    }
}

internal fun JSONObject.setupRepairStatus(): String = optJSONObject("repair")?.optString("status").orEmpty()

internal enum class SetupAction(val label: String) {
    CHECK("Check adapter and fix issues"), RETRY("Run check again"), RESUME("Resume vehicle check"),
    SAVE("Retry saving the passing test"), METRICS("Open Metrics"), STOP("Stop"),
}

internal data class SetupRow(val title: String, val status: String, val icon: Int)
internal data class SetupView(val rows: List<SetupRow>, val current: Int, val title: String, val detail: String,
    val action: SetupAction?, val consent: Boolean = false)

internal fun ObdSetupController.presentation(connection: ObdConnectionState, progress: String): SetupView {
    val draft = connection.draft
    val paired = connection.phone.paired
    val pairing = connection.phone.bond == android.bluetooth.BluetoothDevice.BOND_BONDING ||
        connection.busy.startsWith("Waiting for Android pairing")
    val issue = connection.issue
    val attempt = run?.optJSONObject("attempt")
    val step = attempt?.optString("step").orEmpty()
    val command = attempt?.optString("failed_command").orEmpty().ifBlank {
        attempt?.optJSONArray("exchanges")?.let { it.optJSONObject(it.length() - 1)?.optString("command") }.orEmpty()
    }
    val comparison = run?.optJSONObject("comparison")
    val reading = run?.optJSONObject("reading")
    val applied = phase == "ready" && run?.optBoolean("repaired") == true && active
    val expired = phase == "ready" && run?.optBoolean("repaired") == true && !applied
    val repair = case?.setupRepairStatus()
    val fix = trial
    val waiting = progress.ifBlank { "Working on adapter setup" }
    val verified = phase == "ready" && reading != null && !expired
    val access = when {
        draft.bluetooth && bluetoothAccessIssue(connection.phone, connection.restricted) != null ->
            bluetoothAccessIssue(connection.phone, connection.restricted)?.title.orEmpty()
        draft.bluetooth && pairing -> "Bluetooth access granted · Pairing in progress"
        draft.bluetooth && issue == AdapterIssue.PAIRING_UNKNOWN -> "Bluetooth access granted · Pairing uncertain"
        draft.bluetooth && paired -> "Bluetooth access granted · Paired"
        draft.bluetooth && connection.phone.power == BluetoothPower.ON -> "Bluetooth access granted"
        draft.bluetooth -> "Bluetooth access unknown"
        draft.transport == "usb" && connection.usbAllowed -> "USB access granted"
        draft.transport == "usb" -> issue?.title ?: "USB access unknown"
        BuildConfig.DEBUG && draft.transport == "tcp" && draft.host.startsWith("127.") -> "Local test endpoint"
        blocked != null -> issue?.title ?: "Connection settings required"
        else -> "Wi-Fi settings ready"
    }
    val link = when {
        verified || phase == "archive" -> "Adapter replied during the check"
        step.isEmpty() -> if (progress == "Connecting to the adapter") "Connecting" else "Awaiting a check"
        else -> when (step) {
            "ready", "vehicle_reply", "invalid_reading", "unsupported_reading", "unsupported_protocol" -> "Adapter replied"
            "open" -> "Couldn’t open the connection"
            "initialization" -> if (command.isBlank()) "Link opened · Initialization failed" else "Link opened · $command failed"
            "ble_discovery" -> "Link opened · Service discovery incomplete"
            "ble_mapping" -> "Link opened · Bluetooth services unrecognized"
            "interrupted" -> "Adapter exchange incomplete"
            else -> "Result unavailable"
        }
    }
    val vehicle = when {
        verified -> "Live reading verified during the check"
        phase == "archive" -> "Live reading verified with the fix"
        progress == "Checking vehicle response" || progress == "Verifying a live vehicle reading" -> "Checking vehicle response"
        step == "vehicle_reply" -> "No vehicle reply"
        step == "invalid_reading" -> "Vehicle replied · Live reading unverified"
        step == "unsupported_reading" -> "No supported live reading found"
        step == "unsupported_protocol" -> "Vehicle protocol needs native support"
        phase in setOf("repair", "testing") -> "Live check follows the repair"
        else -> "Vehicle response unverified"
    }
    val repairSummary = when {
        applied -> "Fix applied"
        expired || phase == "expired" -> "Fix expired or withdrawn"
        phase == "failed_test" -> "Fix could not be verified"
        phase == "rejected_fix" -> "Downloaded fix could not be verified"
        phase == "archive" -> progress.ifBlank { "Passing test saved on this phone" }
        phase == "testing" -> "Fix verified · Vehicle test required"
        phase == "repair" && fix != null -> "Fix downloaded and verified"
        phase == "repair" -> progress.ifBlank { if (repair == "validated") "Fix validated" else "Checking the case" }
        phase == "ready" -> "No repair needed"
        phase == "checked" -> "No automatic repair available"
        else -> "Runs if the check finds a repairable issue"
    }
    val rows = listOf(
        SetupRow("Phone access", access, if (blocked == null) R.drawable.ui_check else R.drawable.ui_devices),
        SetupRow("Adapter connection", link, if (verified || phase == "archive") R.drawable.ui_check else when (step) {
            "open", "interrupted", "initialization", "ble_discovery", "ble_mapping" -> R.drawable.ui_knowledge_error
            "ready", "vehicle_reply", "invalid_reading", "unsupported_reading", "unsupported_protocol" -> R.drawable.ui_check
            else -> R.drawable.ui_obd
        }),
        SetupRow("Vehicle response", vehicle, if (vehicle.startsWith("Live reading verified")) R.drawable.ui_check else R.drawable.ui_car),
        SetupRow("Automatic repair", repairSummary, if (applied) R.drawable.ui_check else R.drawable.ui_knowledge_download),
    )
    fun view(row: Int, title: String, detail: String, action: SetupAction?, consent: Boolean = false) =
        SetupView(rows, row, title, detail, action, consent)
    fun accessNeeded() = view(0, issue?.title ?: "Complete connection settings",
        issue?.instructions?.takeIf(String::isNotBlank) ?: blocked.orEmpty(), null)
    if (!loaded) return view(0, "Opening adapter setup", "", null)
    if (busy) return view(
        when {
            phase in setOf("repair", "archive") -> 3
            phase == "testing" || progress == "Checking vehicle response" -> 2
            else -> 1
        }, waiting, if (internetError) "" else when (phase) {
            "testing" -> "Keep the adapter connected and the ignition on while GarageAid compares both bridges."
            "repair" -> "GarageAid can check for the repair in the background."
            else -> ""
        }, SetupAction.STOP)
    if (pairing) return view(0, "Pairing in Android", "Finish the Android pairing prompt to continue.", null)
    if (blocked != null) return accessNeeded()
    if (expired || phase == "expired") return view(3, "Fix expired or withdrawn",
        "Run a fresh check to see if a repair is still available for this adapter.", SetupAction.CHECK, true)
    if (phase == "rejected_fix") return view(3, "Repair verification stopped",
        "Run a fresh adapter check to request another repair.", SetupAction.CHECK, true)
    if (phase == "ready" && reading != null) {
        val unit = when (val source = reading.getString("unit")) {
            "celsius" -> "°C"
            "kilometersPerHour" -> "km/h"
            else -> source
        }
        val value = java.text.NumberFormat.getNumberInstance().format(reading.getDouble("value"))
        return view(if (applied) 3 else 2, if (applied) "Adapter ready" else "Last vehicle check passed",
            "${reading.getString("name")} · $value $unit", SetupAction.METRICS)
    }
    if (phase == "archive") return view(3, "Live reading verified", "GarageAid will retry the saved comparison.", SetupAction.SAVE)
    if (phase == "testing" || phase == "repair" && fix != null || phase == "checking" && error.isBlank()) {
        return view(2, "Continue the vehicle check", comparison?.optString("detail")?.takeIf(String::isNotBlank)
            ?: "Keep this adapter on the same vehicle and follow its ignition instructions.",
            SetupAction.RESUME)
    }
    if (phase == "repair") {
        if (repair in setOf("pending", "drafted", "validated") || case == null) {
            return view(3, "Repair check paused", "Resume the authorized run to check for a signed fix.", SetupAction.RESUME)
        }
        val finding = case?.optJSONObject("finding")
        val detail = when (repair) {
            "native_support_needed" -> "This adapter needs a native Android profile."
            "more_evidence_needed" -> "GarageAid needs a complete exchange. Check the adapter power and retry."
            "rejected" -> "The proposed fix did not pass independent validation."
            else -> finding?.optString("next_action").orEmpty().ifBlank { "GarageAid could not prepare a verified fix." }
        }
        return view(3, "Automatic repair unavailable", detail, SetupAction.CHECK, true)
    }
    if (phase == "failed_test") return view(3, "Fix did not pass the vehicle test",
        comparison?.optString("detail").orEmpty(), SetupAction.CHECK, true)
    return when (step) {
        "open" -> view(1, "Couldn’t connect to the adapter", adapterLinkRecovery(draft.transport), SetupAction.RETRY, true)
        "vehicle_reply" -> view(2, "No vehicle reply", "Check the ignition and make sure the adapter is fully plugged in.", SetupAction.RETRY, true)
        "invalid_reading" -> view(2, "Vehicle replied. Live reading could not be verified",
            "Keep the adapter connected and check ignition before trying again.", SetupAction.RETRY, true)
        "unsupported_reading" -> view(2, "No supported live reading found",
            "The responding ECU did not advertise engine speed, coolant temperature or vehicle speed.", SetupAction.RETRY, true)
        "unsupported_protocol" -> view(2, "Vehicle protocol needs native support",
            "This protocol cannot be verified by the repair service.", SetupAction.RETRY, true)
        "initialization" -> view(1, "Adapter initialization failed",
            "The adapter stopped at ${command.ifBlank { "a setup command" }}. Check power and try again.",
            SetupAction.RETRY, true)
        "ble_mapping" -> view(1, "Bluetooth services unrecognized",
            "GarageAid could not identify a supported service on this adapter. Check that the selected device is the OBD adapter.",
            SetupAction.RETRY, true)
        "ble_discovery" -> view(1, "Bluetooth service discovery did not finish",
            "Keep the adapter in range and close other OBD apps before retrying.", SetupAction.RETRY, true)
        "interrupted" -> view(1, "Adapter exchange incomplete",
            "Check power and the connection, then repeat the vehicle check.${if (command.isBlank()) "" else " The last command was $command."}",
            SetupAction.RETRY, true)
        else -> view(1, "Check the adapter", "Park safely and follow the vehicle and adapter instructions for ignition.", SetupAction.CHECK, true)
    }
}
