package com.bluegrain.garageaid

import org.json.JSONObject

/** Only foreground UI reports focus. No navigation/wake event changes camera lifetime. */
internal object WorkbenchFocus {
    @Volatile private var account = ""
    @Volatile private var page = ""
    @Volatile private var protected = false
    @Synchronized fun set(currentPage: String, protect: Boolean, owner: String) { account = owner; page = currentPage; protected = protect }
    @Synchronized fun clear(owner: String) { if(account == owner) { account = ""; page = ""; protected = false } }
    @Synchronized fun context(owner: String): JSONObject = if(account == owner) JSONObject().put("page",page).put("protected",protected) else JSONObject().put("page", "background").put("protected", true)
}
