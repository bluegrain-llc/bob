package com.bluegrain.garageaid

import android.content.Context
import kotlinx.coroutines.*
import java.util.UUID

internal data class PhoneBluetoothTarget(
    val context: Context, val account: String, val address: String, val monitorSession: String? = null,
)

/** The adapter can be held explicitly or owned by an existing read. Both use the reader's lock. */
internal object PhoneObdLink {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idle: Job? = null
    private var idleTarget: PhoneBluetoothTarget? = null
    private var live: Observation? = null

    @Synchronized
    fun begin(target: PhoneBluetoothTarget, job: Job?): Observation {
        job?.ensureActive()
        return Observation(target, job).also {
            live = it
            it.report(ActivityPhase.CONNECTING)
        }
    }

    @Synchronized
    fun connect(context: Context, prefs: GarageAidPreferences) {
        if (idle?.isActive == true || live != null) return
        val transport = prefs.obdTransport
        val address = prefs.obdBluetoothAddress
        if (transport !in setOf("classic", "ble") || !BluetoothReadiness.validAddress(address)) return
        val app = context.applicationContext
        val target = PhoneBluetoothTarget(app, prefs.accountKey, address)
        idleTarget = target
        idle = scope.launch {
            try {
                val ble = transport == "ble"
                val profile = if (ble) ObdDrivers.catalog(app).profile(ObdCxProfile.ID) else null
                ObdReader.holdBluetooth(ObdBluetoothConnector(app, address, ble, profile), target)
            } catch (e: Exception) {
                ensureActive()
                GarageAidRuntime.status(e.obdMessage("Could not connect to the Bluetooth adapter."))
            }
        }
    }

    suspend fun releaseIdle() {
        val held = synchronized(this) { idle }
        held?.cancelAndJoin()
        synchronized(this) {
            if (idle === held) {
                idle = null
                idleTarget = null
            }
        }
    }

    @Synchronized
    fun releaseIfChanged(account: String, address: String) {
        if (idleTarget?.let { it.account != account || it.address != address } == true) idle?.cancel()
    }

    @Synchronized
    fun clearSelection(context: Context, account: String) {
        val released = idleTarget?.takeIf { it.account == account }
        val observation = live?.takeIf { it.target === released }
        if (observation != null) live = null
        if (released != null) idle?.cancel()
        PhoneActivities.clear(context, account, PhoneActivity.BLUETOOTH, observation?.id)
    }

    @Synchronized
    fun disconnect(account: String, id: String) {
        live?.takeIf { it.target.account == account && it.id == id }?.job?.cancel()
    }

    @Synchronized
    fun currentTarget(account: String): PhoneBluetoothTarget? = live?.target?.takeIf { it.account == account }

    internal class Observation(val target: PhoneBluetoothTarget, val job: Job?) {
        val id = UUID.randomUUID().toString()
        private fun publish(phase: ActivityPhase) =
            PhoneActivities.report(target.context, target.account, PhoneActivity.BLUETOOTH, id, phase)

        fun report(phase: ActivityPhase) = synchronized(PhoneObdLink) {
            if (live === this) publish(phase)
        }

        fun connected() = report(ActivityPhase.CONNECTED)

        fun ended(connected: Boolean, cancelled: Boolean) = synchronized(PhoneObdLink) {
            if (live !== this) return@synchronized
            live = null
            val phase = when {
                !ObdBluetooth.permitted(target.context) -> ActivityPhase.UNKNOWN
                connected || cancelled -> ActivityPhase.DISCONNECTED
                else -> ActivityPhase.FAILED
            }
            publish(phase)
        }
    }
}
