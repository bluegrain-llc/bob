package com.bluegrain.garageaid

import org.json.JSONObject

/** Stored connection choices identify a registration, never a hardware permission or a test result. */
internal data class ObdAdapterRegistration(val id: String, val name: String, val settings: DongleDraft) {
    fun json() = JSONObject().put("id", id).put("name", name).put("settings", settings.json())
    companion object {
        fun from(json: JSONObject) = ObdAdapterRegistration(json.getString("id"), json.getString("name"),
            DongleDraft.from(json.getJSONObject("settings").toString()))
    }
}
