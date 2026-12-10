package com.bluegrain.garageaid

import android.content.Context
import org.json.JSONObject

/** Private editor state is separate from saved profiles and never synchronizes implicitly. */
internal class VinEntryStore(context: Context, private val account: String) {
    private val data = context.getSharedPreferences("vehicle-editor", Context.MODE_PRIVATE)
    fun load(): JSONObject = JSONObject(data.getString("draft:$account", "{}").orEmpty())
    val revision: Long get() = data.getLong("revision:$account", 0)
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
