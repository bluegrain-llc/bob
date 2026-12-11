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
                val canContinue = { android.os.SystemClock.elapsedRealtime()<=deadline }
                var remoteIndex: JSONObject? = null
                suspend fun remoteSessions(): JSONObject = remoteIndex ?: JSONObject(client.json("/v1/obd/sessions")).also { remoteIndex = it }
                val uploadFirst=checkpoints.getBoolean("upload-first",false)
                val complete=syncObdDirections(uploadFirst,checkpoint={ first ->
                    check(checkpoints.edit().putBoolean("upload-first",first).commit())
                },download={
                    if(!canContinue()) return@syncObdDirections false
                    val remote=remoteSessions().getJSONArray("sessions")
                    val sessions=(0 until remote.length()).associate { r ->
                        val session=remote.getJSONObject(r); session.getString("id") to session
                    }.filterKeys { !store.isDeleted(it) }
                    syncObdRound(sessions.keys.toList(),checkpoints.getString("history-next-session",null),canContinue,
                        checkpoint={ id -> check(checkpoints.edit().putString("history-next-session",id).commit()) },sync={ id ->
                            check(prefs.accountKey==account)
                            if(store.isDeleted(id)) return@syncObdRound true
                            val remoteSession=sessions.getValue(id)
                            val cursorKey="history-before-$id"
                            syncObdHistory(checkpoints.getLong(cursorKey,0).takeIf { it>0 },checkpoints.getBoolean("history-complete-$id",false),
                                load={ before ->
                                    check(prefs.accountKey==account)
                                    JSONObject(client.json("/v1/obd/sessions/$id"+(before?.let { "?before=$it" } ?: "")))
                                }, known={ seq -> store.sample(id,seq)!=null },
                                retain={ detail ->
                                    val session=JSONObject(remoteSession.toString()).put("state",detail.getString("state"))
                                    for (key in listOf("started_at", "ended_at")) if (detail.has(key)) session.put(key, detail.get(key))
                                    store.importSession(session,detail.getJSONArray("samples"),detail.optJSONArray("views") ?: org.json.JSONArray())
                                    store.saveChecks(id,detail.optJSONArray("checks") ?: org.json.JSONArray())
                                }, checkpoint={ next ->
                                    val edit=checkpoints.edit()
                                    if(next==null) edit.remove(cursorKey).putBoolean("history-complete-$id",true) else edit.putLong(cursorKey,next)
                                    check(edit.commit())
                                },canLoad=canContinue)
                        })
                },upload={
                    val local=store.sessions(all=true)
                    val sessions=(0 until local.length()).associate { i ->
                        val session=obdSessionTransport(local.getJSONObject(i)); session.getString("id") to session
                    }
                    val syncTimes = sessions.isNotEmpty() && remoteSessions().optBoolean("recording_timestamps")
                    syncObdRound(sessions.keys.toList(),checkpoints.getString("upload-next-session",null),canContinue,
                        checkpoint={ id -> check(checkpoints.edit().putString("upload-next-session",id).commit()) },sync={ id ->
                            check(prefs.accountKey==account)
                            if(store.isDeleted(id)) return@syncObdRound true
                            val session=sessions.getValue(id)
                            // Manual OBD acquisition can create a local dialog before voice is started.
                            val dialog = LocalLibrary(applicationContext,prefs).use { it.index.session(session.getString("dialog")) }
                            if(dialog!=null) client.syncSession(dialog)
                            var uploaded=false
                            for(batch in 0 until 2000) {
                                if(!canContinue()) break
                                check(prefs.accountKey==account)
                                if(store.isDeleted(id)) return@syncObdRound true
                                val rows=store.batch(id,checkpoints.getLong(id,0))
                                val current = store.session(id) ?: return@syncObdRound true
                                val payload = JSONObject().put("schema_version",1).put("dialog",session.getString("dialog"))
                                    .put("state",current.getString("state")).put("update_state",store.ownsState(id))
                                    .put("vehicle",session.optJSONObject("vehicle") ?: JSONObject.NULL).put("samples",rows).put("views",store.allViews(id))
                                if (syncTimes) payload.put("started_at",current.opt("started_at")).put("ended_at",current.opt("ended_at"))
                                val receipt=JSONObject(client.json("/v1/obd/sessions/$id",payload))
                                check(receipt.getBoolean("accepted"))
                                store.saveChecks(id,receipt.optJSONArray("checks") ?: org.json.JSONArray())
                                if(rows.length()>0) check(checkpoints.edit().putLong(id,rows.getJSONObject(rows.length()-1).getLong("seq")).commit())
                                if(rows.length()==0 || !store.hasSamplesAfter(id,rows.getJSONObject(rows.length()-1).getLong("seq"))) { uploaded=true; break }
                            }
                            uploaded
                        })
                })
                if(!complete) return Result.retry()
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
