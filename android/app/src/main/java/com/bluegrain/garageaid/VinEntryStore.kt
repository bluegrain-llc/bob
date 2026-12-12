package com.bluegrain.garageaid

import android.content.Context
import org.json.JSONObject

/** Private editor state is separate from saved profiles and never synchronizes implicitly. */
internal class VinEntryStore(context: Context, owner: String, view: AppView?) {
    constructor(context: Context, prefs: GarageAidPreferences) : this(context, prefs.accountKey, prefs.appView)

    private val account = "$owner:${view?.name ?: AppView.PERSONAL.name}"
    private val data = context.getSharedPreferences("vehicle-editor", Context.MODE_PRIVATE)
    init {
        synchronized(lock) {
            // The pre-split editor was shared. Its client field also existed in Personal drafts.
            val legacy = data.getString("draft:$owner", null)
            if (legacy != null && !data.contains("draft:$account")) {
                check(data.edit()
                    .putString("draft:$account", legacy)
                    .putString("authorized:$account", data.getString("authorized:$owner", null))
                    .putLong("revision:$account", data.getLong("revision:$owner", 0))
                    .remove("draft:$owner").remove("authorized:$owner").remove("invitation:$owner")
                    .remove("revision:$owner").commit())
            }
        }
    }

    fun load(): JSONObject = JSONObject(data.getString("draft:$account", "{}").orEmpty())
    val revision: Long get() = data.getLong("revision:$account", 0)
    // Keep the wire value an exact integer in JSON and reserve one range per app-view revision.
    fun assistantRevision(viewRevision: Long): Long = viewRevision * (1L shl 32) + revision
    fun save(draft: JSONObject) = synchronized(lock) { if(data.getString("draft:$account", "{}") != draft.toString()) check(data.edit().putString("draft:$account", draft.toString()).putLong("revision:$account", revision + 1).commit()) }
    fun saveIfCurrent(draft: JSONObject, expected: Long): Boolean = synchronized(lock) {
        if (revision != expected) false else { save(draft); true }
    }
    fun authorize(id: String) { check(data.edit().putString("authorized:$account", id).commit()) }
    fun authorized(id: String) = data.getString("authorized:$account", null) == id
    fun clear() = synchronized(lock) { if(data.contains("draft:$account")) check(data.edit().remove("draft:$account").remove("authorized:$account").putLong("revision:$account", revision + 1).commit()) }
    fun invite(id: String) { check(data.edit().putString("invitation:$account", id).commit()); invitations.value += 1 }
    companion object { val lock = Any(); val invitations = kotlinx.coroutines.flow.MutableStateFlow(0L) }
    fun takeInvitation(): String? = data.getString("invitation:$account", null)?.also { check(data.edit().remove("invitation:$account").commit()) }
}
