package com.bluegrain.garageaid

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit

internal object CarKnowledgeDownloads {
    suspend fun load(context: Context, prefs: GarageAidPreferences, car: ObdVehicle, update: Boolean = false, expectedEpoch: Long? = null): CarKnowledgeSnapshot = withContext(Dispatchers.IO) {
        val account = prefs.accountKey
        val store = CarKnowledgeStore(context, account)
        if (!update) runCatching { store.installed(car) }.getOrNull()?.let { return@withContext it }
        val epoch = expectedEpoch ?: store.epoch(car)
        val client = BackendClient(prefs)
        try {
            withTimeout(60_000) {
                check(prefs.accountKey == account) { "Account changed" }
                val catalog = store.catalog(client.knowledgeBytes("/v1/knowledge/catalog", CarKnowledgeStore.CATALOG_LIMIT))
                val snapshot = store.install(car, catalog, epoch) { digest, length ->
                    check(prefs.accountKey == account) { "Account changed" }
                    client.knowledgeBytes("/v1/knowledge/objects/$digest", length)
                }
                check(prefs.accountKey == account) { "Account changed" }
                store.recordUpdate(car, null)
                CarKnowledgeWorker.schedule(context, account)
                snapshot
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            store.recordUpdate(car, e.message ?: "Could not update car knowledge. Saved data is retained.")
            throw e
        } finally { client.close() }
    }
}

/** Only installed car packages are refreshed. Removing a package removes its subscription. */
class CarKnowledgeWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val prefs = GarageAidPreferences(applicationContext)
        val account = inputData.getString("account") ?: return Result.failure()
        if (prefs.accountKey != account) return Result.success()
        val store = CarKnowledgeStore(applicationContext, account)
        var failed = false
        try {
            for (car in store.installedCars()) {
                currentCoroutineContext().ensureActive()
                if (prefs.accountKey != account) return Result.success()
                // Recheck after the preceding car's network work: the user may have removed this one.
                val ticket = store.updateTicket(car) ?: continue
                try { CarKnowledgeDownloads.load(applicationContext, prefs, car, update = true, expectedEpoch = ticket) }
                catch (_: Exception) { currentCoroutineContext().ensureActive(); failed = true }
            }
        } catch (_: Exception) { currentCoroutineContext().ensureActive(); failed = true }
        return if (failed) Result.retry() else Result.success()
    }
    companion object {
        fun schedule(context: Context, account: String) {
            val request = PeriodicWorkRequestBuilder<CarKnowledgeWorker>(12, TimeUnit.HOURS)
                .setInputData(workDataOf("account" to account))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("car-knowledge-${CarKnowledgeStore.sha(account.toByteArray())}", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
