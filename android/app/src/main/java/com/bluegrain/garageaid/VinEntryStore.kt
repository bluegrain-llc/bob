package com.bluegrain.garageaid

import android.content.Context
import org.json.JSONObject

/** Private editor state is separate from saved profiles and never synchronizes implicitly. */
internal class VinEntryStore(context: Context, private val account: String) {
    private val data = context.getSharedPreferences("vehicle-editor", Context.MODE_PRIVATE)
    fun load(): JSONObject = JSONObject(data.getString("draft:$account", "{}").orEmpty())
    fun save(draft: JSONObject) { check(data.edit().putString("draft:$account", draft.toString()).commit()) }
    fun clear() { check(data.edit().remove("draft:$account").commit()) }
    fun invite(id: String) { check(data.edit().putString("invitation:$account", id).commit()); invitations.value += 1 }
    companion object { val invitations = kotlinx.coroutines.flow.MutableStateFlow(0L) }
    fun takeInvitation(): String? = data.getString("invitation:$account", null)?.also { check(data.edit().remove("invitation:$account").commit()) }
}
