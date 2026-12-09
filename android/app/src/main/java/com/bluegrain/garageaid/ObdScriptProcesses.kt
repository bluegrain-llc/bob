package com.bluegrain.garageaid

import android.os.IBinder

/** A dead/stuck runtime cannot accumulate replacement processes. */
internal object ObdScriptProcesses {
    private var binder: IBinder? = null
    private var validate: (() -> Unit)? = null
    private var revoke: (() -> Unit)? = null
    @Synchronized fun alive() = binder?.isBinderAlive == true
    @Synchronized fun claim(next: IBinder, validateState: () -> Unit, stop: () -> Unit) {
        check(!alive()) { "Previous OBD runtime has not stopped" }
        binder = next; validate = validateState; revoke = stop
        next.linkToDeath({ synchronized(this) { if (binder === next) { binder = null; validate = null; revoke = null } } }, 0)
    }
    fun recheck() {
        val (checkState, stop) = synchronized(this) { validate to revoke }
        try { checkState?.invoke() } catch (_: Exception) { stop?.invoke() }
    }
}
