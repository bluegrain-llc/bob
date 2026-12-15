package com.bluegrain.garageaid

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

internal enum class PhoneActivity(val label: String) {
    OBD("OBD data"), VIDEO("Video"), BLUETOOTH("Bluetooth")
}

internal enum class ActivityPhase(val label: String, val terminal: Boolean = false) {
    CONNECTING("Connecting"), CONNECTED("Connected"), READING("Reading"),
    RECORDING("Recording"), STOPPING("Stopping"), SAVING("Saving"),
    STOPPED("Stopped", true), SAVED("Saved", true), INTERRUPTED("Interrupted", true),
    FAILED("Failed", true), DISCONNECTED("Disconnected", true), UNKNOWN("Unknown", true)
}

internal data class ActivityStatus(
    val kind: PhoneActivity,
    val phase: ActivityPhase,
    val id: String,
    val endedAt: Long? = null,
    val assistant: Boolean = false,
) {
    fun expiresAt(minutes: Int): Long? = endedAt?.plus(minutes * 60_000L)
    fun visible(now: Long, minutes: Int): Boolean =
        endedAt?.let { now >= it && now < requireNotNull(expiresAt(minutes)) } ?: true
}

internal const val TABLET_MIN_WIDTH_DP = 600

internal fun Context.usesPhoneActivities() =
    resources.configuration.smallestScreenWidthDp < TABLET_MIN_WIDTH_DP

/** Live states come from their owners. Only terminal events survive a process restart. */
internal object PhoneActivities {
    const val DEFAULT_MINUTES = 10
    const val MAX_MINUTES = 60
    val revision = MutableStateFlow(0L)
    private val live = mutableMapOf<Pair<String, PhoneActivity>, ActivityStatus>()

    private fun storage(context: Context) = context.getSharedPreferences("activity_status", Context.MODE_PRIVATE)
    private fun boot(context: Context) = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private fun key(account: String, kind: PhoneActivity) = "$account:${kind.name}"

    fun minutes(context: Context) = storage(context).getInt("minutes", DEFAULT_MINUTES).coerceIn(1, MAX_MINUTES)

    fun setMinutes(context: Context, minutes: Int) {
        require(minutes in 1..MAX_MINUTES)
        storage(context).edit().putInt("minutes", minutes).apply()
        revision.update { it + 1 }
    }

    @Synchronized
    fun clear(context: Context, account: String, kind: PhoneActivity, cancelledId: String?) {
        val slot = account to kind
        if (cancelledId != null && live[slot]?.id == cancelledId) live.remove(slot)
        storage(context).edit().remove(key(account, kind)).apply()
        revision.update { it + 1 }
    }

    @Synchronized
    fun report(context: Context, account: String, kind: PhoneActivity, id: String,
               phase: ActivityPhase, assistant: Boolean = false) {
        val slot = account to kind
        val current = live[slot]
        val prefs = storage(context)
        val key = key(account, kind)
        if (phase.terminal) {
            // Late or duplicate completion cannot replace a newer event or extend retention.
            if (current?.id != id) return
            live.remove(slot)
            val record = JSONObject().put("phase", phase.name).put("id", id)
                .put("boot", boot(context)).put("elapsed", SystemClock.elapsedRealtime())
            prefs.edit().putString(key, record.toString()).apply()
        } else {
            val next = ActivityStatus(kind, phase, id, assistant = assistant)
            if (next == current) return
            if (current?.id == id && current.phase == ActivityPhase.STOPPING) return
            live[slot] = next
            if (prefs.contains(key)) prefs.edit().remove(key).apply()
        }
        revision.update { it + 1 }
    }

    @Synchronized
    fun snapshot(context: Context, account: String): List<ActivityStatus> {
        val prefs = storage(context)
        val now = SystemClock.elapsedRealtime()
        val boot = boot(context)
        return PhoneActivity.entries.mapNotNull { kind ->
            live[account to kind] ?: runCatching {
                val key = key(account, kind)
                val raw = prefs.getString(key, null) ?: return@runCatching null
                val record = JSONObject(raw)
                val row = ActivityStatus(kind, ActivityPhase.valueOf(record.getString("phase")),
                    record.getString("id"), record.getLong("elapsed"))
                if (boot >= 0 && record.getInt("boot") == boot && row.visible(now, MAX_MINUTES)) row
                else {
                    prefs.edit().remove(key).apply()
                    null
                }
            }.getOrNull()
        }
    }
}
