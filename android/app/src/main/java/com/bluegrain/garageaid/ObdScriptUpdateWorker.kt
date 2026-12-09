package com.bluegrain.garageaid

import android.content.Context
import androidx.work.*
import com.bluegrain.obdscript.Trust
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.concurrent.TimeUnit

class ObdScriptUpdateWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = ObdScriptPackages(applicationContext)
        val initial = store.trustState() ?: return@withContext Result.success() // No provisioned root: no unsigned/network fallback.
        try {
            val prefs = GarageAidPreferences(applicationContext)
            val base = prefs.serverUrl.toHttpUrl().newBuilder().encodedPath("/api/obd/scripts/v1/").query(null).fragment(null).build()
            require(base.isHttps) { "Script updates require HTTPS" }
            val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .callTimeout(30, TimeUnit.SECONDS).build()
            fun fetch(relative: String, limit: Int, optional: Boolean = false): ByteArray? {
                val request = Request.Builder().url(checkNotNull(base.resolve(relative)))
                    .header("Authorization", "Bearer ${prefs.token}").build()
                return client.newCall(request).execute().use { response ->
                    if (optional && response.code == 404) return@use null
                    check(response.isSuccessful) { "Script origin returned ${response.code}" }
                    val body = checkNotNull(response.body)
                    require(body.contentLength() in -1..limit.toLong())
                    val bytes = body.byteStream().use { input ->
                        val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(4096)
                        while (true) { val n = input.read(buffer); if (n < 0) break; require(out.size() + n <= limit); out.write(buffer, 0, n) }; out.toByteArray()
                    }
                    bytes
                }
            }
            var root = initial.first
            var rootBytes = store.embeddedRoot()
            // Persisted root is used even when a later app bundles an older root.
            val roots = mutableListOf<ByteArray>()
            for (n in 0 until 32) {
                val next = fetch("roots/${root.version + 1}.gaobd", Trust.ROOT_LIMIT, true) ?: break
                root = root.next(next); rootBytes = next; roots += next
            }
            if (roots.isEmpty()) rootBytes = store.currentRootBytes()
            val catalog = checkNotNull(fetch("catalog?channel=stable&bridge_major=1", Trust.CATALOG_LIMIT))
            store.accept(checkNotNull(rootBytes), catalog, roots) { digest, length -> checkNotNull(fetch("objects/$digest.gaobd", length)) }
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }
    companion object {
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ObdScriptUpdateWorker>(12, TimeUnit.HOURS)
                .setInitialDelay(java.security.SecureRandom().nextInt(901).toLong(), TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("obd-script-updates", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
