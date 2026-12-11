package com.bluegrain.garageaid

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** Monitoring survives voice shutdown and navigation, but never restarts after process death. */
internal class ObdMonitoringService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handoff = ObdMonitorRunQueue<Triple<Intent,Int,Int>>()
    private val work get() = handoff.work
    private var latestStartId = 0
    @Volatile private var stopRequested=false
    @Volatile private var once=false
    private lateinit var prefs: GarageAidPreferences
    private lateinit var store: ObdTelemetry
    private var account = ""
    private var wake: android.os.PowerManager.WakeLock? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); prefs = GarageAidPreferences(this); account = prefs.accountKey; store = ObdTelemetry(this,account); store.recover() }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == "stop") { stopMonitoring(); return START_NOT_STICKY }
        if (intent != null && handoff.defer(Triple(Intent(intent),flags,startId))) {
            if (work?.isActive == true && !intent.getBooleanExtra("once",false)) once=false
            return START_NOT_STICKY
        }
        if (work != null) return START_NOT_STICKY
        stopRequested = false
        val dialog = intent?.getStringExtra("dialog") ?: run { stopSelf(); return START_NOT_STICKY }
        val id = intent.getStringExtra("session") ?: run { stopSelf(); return START_NOT_STICKY }
        val vehicle = store.vehicle(id)
        if (store.session(id)?.optString("dialog") != dialog || prefs.accountKey != account) {
            store.state(id,"interrupted"); stopSelf(); return START_NOT_STICKY
        }
        active.value = id
        if (starting.value == id) starting.value = null
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("obd-monitor", "OBD monitoring", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this,1,Intent(this,ObdMonitoringService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(this,"obd-monitor").setSmallIcon(R.drawable.ui_obd).setContentTitle("OBD monitoring active")
            .setContentText("${vehicle?.name ?: "No car selected"} · Readings are saved").setContentIntent(open).setOngoing(true).addAction(0,"Stop",stop).build()
        try { ServiceCompat.startForeground(this,41,notification,if(Build.VERSION.SDK_INT>=29)ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0) }
        catch(e: Exception) { store.state(id,"interrupted"); active.value=null; stopSelf(); return START_NOT_STICKY }
        wake = getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK,"GarageAid:OBD").apply { acquire(10*60*1000L) }
        once=intent.getBooleanExtra("once",false)
        val automaticAddress = intent.getStringExtra("automatic_classic_address")
        val transport=if (automaticAddress != null) "classic" else prefs.obdTransport
        val host=prefs.obdHost; val port=prefs.obdPort; val address=automaticAddress ?: prefs.obdBluetoothAddress; val baud=prefs.obdUsbBaud
        val registeredUsb = prefs.obdUsbIdentity
        ObdSyncWorker.schedule(this,account)
        val current = scope.launch(start=CoroutineStart.LAZY) {
            var knowledge: CarKnowledgeSnapshot? = null
            val decoder = try {
                if (vehicle == null) ObdDecoder.load(this@ObdMonitoringService) else {
                    // A car supplies context; it must never gate standard OBD acquisition.
                    try {
                        knowledge = CarKnowledgeStore(this@ObdMonitoringService, account).installed(vehicle)
                        knowledge?.let(ObdDecoder::fromKnowledge) ?: ObdDecoder.load(this@ObdMonitoringService)
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        knowledge = null
                        GarageAidRuntime.status("Car knowledge is unavailable. Standard OBD readings remain available.")
                        ObdDecoder.load(this@ObdMonitoringService)
                    }
                }
            } catch (e: Exception) {
                if (e !is CancellationException && !stopRequested) GarageAidRuntime.status(e.message ?: "Standard OBD definitions are unavailable.")
                store.state(id,if(stopRequested) "stopped" else if(e is CancellationException) "interrupted" else "decoder_unavailable")
                active.value=null; revision.value++; ObdSyncWorker.schedule(this@ObdMonitoringService,account)
                store.close(); return@launch
            }
            knowledgeSnapshot.value = knowledge
            knowledgeAccount = account
            var completed=false
            var usbIdentity: String? = null
            var segment = 0
            var backoff = 1000L
            try {
                while(isActive) {
                    check(prefs.accountKey == account) { "Account changed" }
                    try {
                        val connector = when(transport) {
                            "tcp" -> ObdDrivers.connector(this@ObdMonitoringService,ObdDriverTarget("elm_tcp",host=host,port=port))
                            "classic", "ble" -> ObdDrivers.connector(this@ObdMonitoringService,ObdDriverTarget(if(transport=="ble") ObdCxProfile.ID else "elm_spp",address=address,automaticCandidate=automaticAddress!=null))
                            "usb" -> {
                                val rows = ObdUsb.inventory(this@ObdMonitoringService).filter { it.profile!=null && it.permitted }
                                val chosen = if (registeredUsb != null) rows.singleOrNull { it.identity == registeredUsb }
                                    else rows.singleOrNull()
                                check(chosen != null) { "Select the registered USB attachment and grant access before monitoring" }
                                if(usbIdentity==null) usbIdentity=chosen.identity.toString()
                                check(usbIdentity==chosen.identity.toString()) { "The selected USB attachment changed. Stop monitoring and select it again" }
                                ObdDrivers.connector(this@ObdMonitoringService,ObdDriverTarget("elm_ftdi",usb=chosen.identity,baud=baud))
                            }
                            else -> error("Choose an OBD adapter")
                        }
                        store.state(id,"connecting"); segment++
                        ObdReader.monitor(connector, { selectedMetrics.value }, sample = { event, ecu, status ->
                            check(prefs.accountKey==account)
                            val sample = JSONObject().put("observed_at",event.observedAt).put("protocol",event.protocol).put("request",event.request)
                                .put("raw_reply",event.text).put("ecu",ecu?.address ?: JSONObject.NULL).put("status",status).put("segment",segment).put("decoder_version",decoder.version)
                            knowledge?.let { sample.put("knowledge_package_sha256", it.digest) }
                            if (event.adapterEvidence.isNotEmpty()) sample.put("adapter_evidence", JSONObject(event.adapterEvidence))
                            if(ecu!=null && status=="reply_retained_unverified") {
                                val reply = ObdPlan.replies(event.text,event.protocol,event.request).singleOrNull { ObdPlan.matchesEcu(ecu.protocol,it.ecu,ecu.address) }
                                if(reply!=null) sample.put("reading",decoder.decode(event.request,reply.payload))
                            }
                            if(ecu!=null && event.request in ObdBasicFaults.requests) sample.put("faults",ObdBasicFaults.decode(event,ecu))
                            store.append(id,sample); store.state(id,"monitoring"); revision.value++; backoff=1000
                            if(wake?.isHeld!=true) wake?.acquire(10*60*1000L)
                        }, continueReading={ !once }, includeFaults=true)
                        if(once) { completed=true; break }
                    } catch(e: Exception) {
                        currentCoroutineContext().ensureActive()
                        if(e is android.database.sqlite.SQLiteException) { GarageAidRuntime.status("OBD monitoring stopped because readings could not be saved. Free storage and restart."); throw e }
                        if(prefs.accountKey!=account) break
                        store.state(id,"reconnecting"); revision.value++
                        store.append(id,JSONObject().put("observed_at",java.time.Instant.now().toString()).put("status","connection_gap").put("reason",e.message?.take(240) ?: "Connection unavailable").put("segment",segment))
                        if(once) throw e // A finite read never replays an uncertain request by reconnecting.
                        delay(backoff); backoff=(backoff*2).coerceAtMost(30000)
                    }
                }
            } catch(e: Exception) {
                runCatching { store.state(id,"interrupted") }
            } finally { runCatching { store.state(id,if(stopRequested)"stopped" else if(once && completed)"complete" else "interrupted") }; active.value=null; revision.value++; ObdSyncWorker.schedule(this@ObdMonitoringService,account); store.close() }
        }
        handoff.install(current)
        current.invokeOnCompletion {
            scope.launch(Dispatchers.Main.immediate) {
                if (work !== current) return@launch
                val next = handoff.complete(current)
                if (wake?.isHeld == true) wake?.release()
                wake = null
                knowledgeSnapshot.value = null; knowledgeAccount = ""
                if (next != null) onStartCommand(next.first,next.second,next.third)
                else stopSelfResult(latestStartId)
            }
        }
        current.start()
        return START_NOT_STICKY
    }
    private fun stopMonitoring() { handoff.clearPending(); stopRequested=true; work?.cancel(); if(work==null) stopSelfResult(latestStartId) }
    override fun onDestroy() { work?.cancel(); scope.cancel(); if(wake?.isHeld==true)wake?.release(); active.value=null; starting.value=null; knowledgeSnapshot.value=null; knowledgeAccount=""; revision.value++; super.onDestroy() }
    companion object {
        val active = MutableStateFlow<String?>(null)
        val starting = MutableStateFlow<String?>(null)
        val sourceBusy get() = active.value != null || starting.value != null
        val knowledgeSnapshot = MutableStateFlow<CarKnowledgeSnapshot?>(null)
        @Volatile var knowledgeAccount: String = ""
        val revision = MutableStateFlow(0L)
        val defaultMetrics = ObdPlan.metrics.filter { it.request in setOf("010C","0105","0104","0142") }
        val selectedMetrics = MutableStateFlow(defaultMetrics)
        fun start(context: Context, dialog: String, session: String, once: Boolean=false, automaticClassicAddress: String? = null) {
            if (active.value == null) starting.value = session
            try { androidx.core.content.ContextCompat.startForegroundService(context,Intent(context,ObdMonitoringService::class.java).putExtra("dialog",dialog).putExtra("session",session).putExtra("once",once).putExtra("automatic_classic_address",automaticClassicAddress)) }
            catch (e: Exception) { if (starting.value == session) starting.value = null; throw e }
        }
        fun stop(context: Context) { context.startService(Intent(context,ObdMonitoringService::class.java).setAction("stop")) }
    }
}
