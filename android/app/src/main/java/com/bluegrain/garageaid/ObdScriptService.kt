package com.bluegrain.garageaid

import android.app.Service
import android.content.Intent
import android.os.*
import com.bluegrain.obdscript.RhinoHost
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** No permissions or device objects. The parent brokers every transport operation. */
class ObdScriptService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val started = AtomicBoolean()
    @Volatile private var generation = -1L
    @Volatile private var callback: IObdScriptCallback? = null
    private var host: RhinoHost? = null
    private fun owner() { check(Binder.getCallingUid() == applicationInfo.uid) { "Only the owning app may bind" } }
    private fun terminate(reason: String) {
        runCatching { callback?.onFailure(generation, reason) }
        if (Process.isIsolated()) Process.killProcess(Process.myPid())
    }
    private fun execute(action: () -> Unit) {
        val expired = watchdog.schedule({ terminate("script_watchdog") }, 500, TimeUnit.MILLISECONDS)
        worker.execute {
            try { action() } catch (error: Throwable) {
                if (BuildConfig.DEBUG) android.util.Log.e("ObdScriptRuntime", "Isolated runtime failed", error)
                terminate("script_failed")
            }
            finally { expired.cancel(false) }
        }
    }
    private val binder = object : IObdScriptRuntime.Stub() {
        override fun start(payload: ParcelFileDescriptor, sha256: String, gen: Long, cb: IObdScriptCallback) {
            owner()
            check(started.compareAndSet(false, true)) { "Runtime already initialized" }
            generation = gen; callback = cb
            execute {
                val bytes = ParcelFileDescriptor.AutoCloseInputStream(payload).use { input ->
                    val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(4096)
                    while (true) { val n = input.read(buffer); if (n < 0) break; require(out.size() + n <= 1024 * 1024); out.write(buffer, 0, n) }
                    out.toByteArray()
                }
                require(bytes.size <= 1024 * 1024)
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                require(digest == sha256)
                host = RhinoHost(bytes)
                cb.onActions(gen, "[]")
            }
        }
        override fun turn(gen: Long, method: String, input: String) {
            owner(); require(gen == generation && input.toByteArray().size <= RhinoHost.MAX_MESSAGE)
            execute { callback?.onActions(gen, checkNotNull(host).turn(method, input)) }
        }
        override fun stop(gen: Long) { owner(); if (gen == generation) terminate("closed") }
    }
    override fun onBind(intent: Intent): IBinder = binder
    override fun onDestroy() { worker.shutdownNow(); watchdog.shutdownNow(); host?.close(); super.onDestroy() }
}
