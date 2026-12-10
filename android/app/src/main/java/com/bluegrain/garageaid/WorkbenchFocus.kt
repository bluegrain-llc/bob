package com.bluegrain.garageaid

import org.json.JSONObject

/** Only foreground UI reports focus. No navigation/wake event changes camera lifetime. */
internal object WorkbenchFocus {
    @Volatile private var account = ""
    @Volatile private var page = ""
    @Volatile private var protected = false
    @Volatile private var task = ""
    @Synchronized fun set(currentPage: String, protect: Boolean, owner: String, currentTask: String = "") { account = owner; page = currentPage; protected = protect; task = currentTask }
    @Synchronized fun clear(owner: String) { if(account == owner) { account = ""; page = ""; protected = false; task = "" } }
    @Synchronized fun context(owner: String): JSONObject = if(account == owner) JSONObject().put("page",page).put("protected",protected).put("task",task) else JSONObject().put("page", "background").put("protected", true)
}
