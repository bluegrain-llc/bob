package com.bluegrain.garageaid

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Retains uploads and polls for a signed repair. Hardware is owned by the foreground controller. */
class ObdSetupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!BuildConfig.OBD_TRIALS_ENABLED) return@withContext Result.success()
        val account = inputData.getString("account") ?: return@withContext Result.failure()
        val installation = inputData.getString("installation") ?: return@withContext Result.failure()
        val adapter = inputData.getString("adapter") ?: return@withContext Result.failure()
        val scope = inputData.getString("scope") ?: return@withContext Result.failure()
        val id = inputData.getString("run") ?: return@withContext Result.failure()
        val prefs = GarageAidPreferences(applicationContext)
        if (prefs.accountKey != account || prefs.deviceId != installation) return@withContext Result.success()
        val reports = ObdReportStore(applicationContext, account)
        fun phase() = reports.setupRun(adapter)?.takeIf { it.optString("id") == id }?.optString("phase")
        val waiting = setOf("repair", "testing", "archive")
        if (phase() !in waiting) return@withContext Result.success()
        val network = ObdSetupNetwork(applicationContext, prefs, account, installation, adapter)
        val message = try {
            if (phase() == "archive") "Open setup to finish saving the verified vehicle test."
            else if (phase() == "testing") "Reconnect the adapter and resume the vehicle check in GarageAid."
            else {
                val case = network.advance(id) ?: return@withContext Result.success()
                when {
                    network.trial(id) != null -> "Resume setup to verify the signed fix on your vehicle."
                    case.optBoolean("trial_expired") || network.downloadedBefore(id) ->
                        "The signed fix is no longer available. Open setup for details."
                    case.setupRepairStatus() in setOf("pending", "drafted", "validated") -> return@withContext Result.retry()
                    else -> "Open setup to see why a fix could not be prepared."
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: java.io.IOException) {
            if (runAttemptCount < 5) return@withContext Result.retry()
            "Open setup to check the repair service connection."
        } catch (_: Exception) {
            "Open setup to see what stopped the repair."
        }
        synchronized(notificationLock) {
            if (prefs.accountKey != account || phase() !in waiting) return@withContext Result.success()
            if (visible.containsKey("$account:$adapter")) return@withContext Result.retry()
            notify(id, scope, adapter, message)
            Result.success()
        }
    }

    private fun notify(id: String, scope: String, adapter: String, message: String) {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Adapter setup", NotificationManager.IMPORTANCE_DEFAULT))
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
        val notices = context.getSharedPreferences("obd-setup-notices", Context.MODE_PRIVATE)
        if (notices.getBoolean(id, false)) return
        val intent = Intent(context, MainActivity::class.java).setAction(OPEN)
            .setData(android.net.Uri.fromParts("garageaid-setup", id, null))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("scope", scope).putExtra("adapter", adapter)
        val open = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_garageaid).setContentTitle("GarageAid adapter setup")
            .setContentText(message).setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build()
        manager.notify(id, 1, notification)
        notices.edit().putBoolean(id, true).commit()
    }

    companion object {
        internal const val OPEN = "com.bluegrain.garageaid.OPEN_ADAPTER_SETUP"
        private const val CHANNEL = "adapter-setup"
        private val notificationLock = Any()
        internal val visible = ConcurrentHashMap<String, ObdSetupController>()

        internal fun cancelSetup(context: Context, id: String) {
            WorkManager.getInstance(context).cancelUniqueWork("adapter-setup-$id")
            synchronized(notificationLock) {
                context.getSystemService(NotificationManager::class.java).cancel(id, 1)
            }
        }

        internal fun schedule(context: Context, account: String, installation: String, scope: String,
            adapter: String, id: String) {
            val request = OneTimeWorkRequestBuilder<ObdSetupWorker>()
                .setInputData(workDataOf("account" to account, "installation" to installation,
                    "scope" to scope, "adapter" to adapter, "run" to id))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .setInitialDelay(15, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("adapter-setup-$id", ExistingWorkPolicy.KEEP, request)
        }
    }
}
