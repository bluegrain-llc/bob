package com.bluegrain.garageaid

import android.content.Context
import com.bluegrain.obdscript.Json
import com.bluegrain.obdscript.Trust
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** Shared foreground and background case operations. This layer has no adapter connector. */
internal class ObdSetupNetwork(context: Context, private val prefs: GarageAidPreferences,
    private val account: String, private val installation: String, private val adapter: String) {
    private val reports = ObdReportStore(context, account)
    private val trials = ObdTrialStore(context, account)

    fun trial(id: String): ObdTrial? = runCatching { trials.cached(id, installation, adapter) }.getOrNull()
    fun downloadedBefore(id: String): Boolean = trials.downloadedBefore(id)

    suspend fun advance(id: String, phase: (String) -> Unit = {}): JSONObject? = caseAccess.withLock {
        if (reports.setupRun(adapter)?.optString("id") != id) return@withLock null
        val report = checkNotNull(reports.setupReport(id))
        val target = report.getJSONObject("investigation")
        check(target.getString("installation_id") == installation && target.getString("adapter_sha256") == adapter)
        check(target.getJSONObject("setup").optInt("verification_version") == 2)
        if (reports.receipt(id) == null) {
            phase("Sending adapter diagnostics")
            send(report)
            phase("Diagnostics sent · Looking for a fix")
        }
        refresh(report, phase)
    }

    private suspend fun <T> network(task: suspend (BackendClient) -> T): T {
        check(prefs.accountKey == account) { "The GarageAid account changed." }
        val client = BackendClient(prefs)
        try { return withTimeout(20_000) { task(client) }.also { check(prefs.accountKey == account) { "The GarageAid account changed." } } }
        catch (_: TimeoutCancellationException) { throw java.io.IOException("GarageAid did not respond. Check internet access and retry.") }
        finally { client.close() }
    }

    private suspend fun send(report: JSONObject) {
        reports.submit(report) { payload -> network { JSONObject(it.json("/v1/diagnostics/reports", payload)) } }
    }

    private suspend fun refresh(report: JSONObject, phase: (String) -> Unit): JSONObject {
        val id = report.getString("id")
        val detail = network { JSONObject(it.json("/v1/diagnostics/reports/$id/investigation")) }
        reports.saveInvestigation(id, detail)
        trials.reconcile(id, detail)
        if (detail.optBoolean("trial_available") && trial(id) == null) {
            phase("Fix signed · Downloading and verifying")
            val bytes = network { it.knowledgeBytes("/v1/diagnostics/reports/$id/trial?installation_id=$installation", Trust.PACKAGE_LIMIT) }
            trials.download(detail, installation, bytes)
        }
        return detail
    }

    suspend fun sendResult(report: JSONObject, outcome: JSONObject): JSONObject {
        val id = report.getString("id")
        val submission = outcome.getJSONObject("submission")
        val attempt = submission.getString("id")
        val path = "/v1/diagnostics/reports/$id/trial-result"
        val receipt = network { JSONObject(it.json(path, submission)) }
        val readback = network { JSONObject(it.json("$path?installation_id=$installation&attempt_id=$attempt")) }
        check(obdSetupArchiveMatches(receipt, readback, id, submission)) {
            "The private archive could not be verified. Retry sending the same result."
        }
        outcome.put("archive", readback)
        return outcome
    }

    private companion object {
        val caseAccess = Mutex()
    }
}

internal fun obdSetupArchiveMatches(receipt: JSONObject, readback: JSONObject, id: String,
    submission: JSONObject): Boolean =
    Json.write(Json.parse(receipt.toString(), 32 * 1024)) == Json.write(Json.parse(readback.toString(), 32 * 1024)) &&
        readback.optString("status") == "archived" && readback.optString("case_id") == id &&
        readback.optString("attempt_id") == submission.getString("id") &&
        readback.optString("envelope_sha256") == submission.getString("envelope_sha256") &&
        readback.optString("package_sha256") == submission.getJSONObject("candidate").getString("package_sha256")
