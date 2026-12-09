package com.bluegrain.garageaid

import android.content.Context
import androidx.work.*
import org.json.JSONObject
import kotlinx.coroutines.ensureActive
import java.util.concurrent.TimeUnit

/** Bounded durable batches; retries resend the same immutable sequence identities. */
internal class ObdSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context,parameters) {
    override suspend fun doWork(): Result {
        val prefs=GarageAidPreferences(applicationContext)
        val account=inputData.getString("account") ?: return Result.failure()
        if(prefs.accountKey!=account) return Result.success()
        val checkpoints=applicationContext.getSharedPreferences("obd-sync-${account.take(24)}",Context.MODE_PRIVATE)
        val client=BackendClient(prefs)
        val deadline=android.os.SystemClock.elapsedRealtime()+6*60*1000
        try {
            ObdTelemetry(applicationContext,account).use { store ->
                val remote=JSONObject(client.json("/v1/obd/sessions")).getJSONArray("sessions")
                for(r in 0 until remote.length()) {
                    check(prefs.accountKey==account)
                    val remoteSession=remote.getJSONObject(r)
                    val id=remoteSession.getString("id")
                    val cursorKey="history-before-$id"
                    syncObdHistory(checkpoints.getLong(cursorKey,0).takeIf { it>0 },checkpoints.getBoolean("history-complete-$id",false),
                        load={ before ->
                            check(prefs.accountKey==account)
                            check(android.os.SystemClock.elapsedRealtime()<=deadline) { "OBD history will resume in the next synchronization" }
                            JSONObject(client.json("/v1/obd/sessions/$id"+(before?.let { "?before=$it" } ?: "")))
                        }, known={ seq -> store.sample(id,seq)!=null },
                        retain={ detail ->
                            val session=JSONObject(remoteSession.toString()).put("state",detail.getString("state"))
                            store.importSession(session,detail.getJSONArray("samples"),detail.optJSONArray("views") ?: org.json.JSONArray())
                            store.saveChecks(id,detail.optJSONArray("checks") ?: org.json.JSONArray())
                        }, checkpoint={ next ->
                            val edit=checkpoints.edit()
                            if(next==null) edit.remove(cursorKey).putBoolean("history-complete-$id",true) else edit.putLong(cursorKey,next)
                            check(edit.commit())
                        })
                }
                var remaining=false
                val sessions=store.sessions(all=true)
                for(i in 0 until sessions.length()) {
                    val session=obdSessionTransport(sessions.getJSONObject(i)); val id=session.getString("id")
                    // Manual OBD acquisition can create a local dialog before voice is started.
                    val dialog = LocalLibrary(applicationContext,prefs).use { it.index.session(session.getString("dialog")) }
                    if(dialog!=null) client.syncSession(dialog)
                    for(batch in 0 until 2000) {
                        if(android.os.SystemClock.elapsedRealtime()>deadline) { remaining=true; break }
                        check(prefs.accountKey==account)
                        val rows=store.batch(id,checkpoints.getLong(id,0))
                        val receipt=JSONObject(client.json("/v1/obd/sessions/$id",JSONObject().put("schema_version",1).put("dialog",session.getString("dialog")).put("state",session.getString("state")).put("update_state",store.ownsState(id)).put("vehicle",session.optJSONObject("vehicle") ?: JSONObject.NULL).put("samples",rows).put("views",store.allViews(id))))
                        check(receipt.getBoolean("accepted"))
                        store.saveChecks(id,receipt.optJSONArray("checks") ?: org.json.JSONArray())
                        if(rows.length()>0) check(checkpoints.edit().putLong(id,rows.getJSONObject(rows.length()-1).getLong("seq")).commit())
                        if(rows.length()==0 || !store.hasSamplesAfter(id,rows.getJSONObject(rows.length()-1).getLong("seq"))) break
                    }
                }
                if(remaining) return Result.retry()
            }
            return Result.success()
        } catch(e: Exception) { kotlinx.coroutines.currentCoroutineContext().ensureActive(); return Result.retry() }
        finally { client.close() }
    }
    companion object {
        fun schedule(context: Context,account: String) {
            val data=workDataOf("account" to account)
            val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val manager=WorkManager.getInstance(context)
            manager.enqueueUniqueWork("obd-upload-$account",ExistingWorkPolicy.KEEP,OneTimeWorkRequestBuilder<ObdSyncWorker>().setInputData(data).setConstraints(constraints).build())
            manager.enqueueUniquePeriodicWork("obd-periodic-$account",ExistingPeriodicWorkPolicy.KEEP,PeriodicWorkRequestBuilder<ObdSyncWorker>(15,TimeUnit.MINUTES).setInputData(data).setConstraints(constraints).build())
        }
    }
}
