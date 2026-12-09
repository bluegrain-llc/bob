package com.bluegrain.garageaid

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

internal object CarKnowledgeActions {
    fun context(context: Context, prefs: GarageAidPreferences): JSONObject {
        val car = runCatching { ObdCaptureStore(context, prefs.accountKey).workingVehicle(prefs) }.getOrNull()
        val summary = car?.let { runCatching { CarKnowledgeStore(context, prefs.accountKey).summary(it) }.getOrNull() }
        return JSONObject().put("vehicle", car?.json() ?: JSONObject.NULL).put("installed", summary ?: JSONObject.NULL)
            .put("active_package_sha256", ObdMonitoringService.knowledgeSnapshot.value?.takeIf { ObdMonitoringService.knowledgeAccount == prefs.accountKey }?.digest ?: JSONObject.NULL)
    }
    suspend fun execute(context: Context, prefs: GarageAidPreferences, name: String, args: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val account = prefs.accountKey
        val car = ObdCaptureStore(context, account).workingVehicle(prefs) ?: error("Choose a car in Vehicles first")
        val store = CarKnowledgeStore(context, account)
        val reports = CarKnowledgeReports(context, account)
        if (name == "knowledge.query") {
            val pinned = ObdMonitoringService.knowledgeSnapshot.value?.takeIf { ObdMonitoringService.knowledgeAccount == account }
            val snapshot = pinned?.takeIf { it.manifest.getString("dataset") == car.dataset && it.manifest.getInt("year") == car.year }
                ?: CarKnowledgeDownloads.load(context, prefs, car)
            return@withContext snapshot.query(args.getString("section"), args.getString("query"), args.getInt("offset"))
        }
        require(name == "knowledge.report")
        when (args.getString("operation")) {
            "list" -> JSONObject().put("reports", JSONArray(reports.list(car).take(20).map { doc ->
                JSONObject().put("id", doc.getString("id")).put("summary", doc.getString("summary"))
                    .put("package_sha256", doc.opt("package_sha256")).put("submitted", reports.submitted(doc.getString("id")))
            }))
            "draft" -> {
                val pinned = ObdMonitoringService.knowledgeSnapshot.value?.takeIf { ObdMonitoringService.knowledgeAccount == account }
                val snapshot = pinned?.takeIf { it.manifest.getString("dataset") == car.dataset && it.manifest.getInt("year") == car.year }
                    ?: runCatching { store.installed(car) }.getOrNull()
                val draft = reports.draft(car, snapshot, args.getString("summary"), args.getString("details"), "ai_assisted", args.getString("component_sha256"),
                    packageDigest = snapshot?.digest ?: store.summary(car)?.getString("sha256"))
                JSONObject().put("draft", draft).put("submitted", false)
                    .put("next_step", "Review these notes and version claims with the person. Submit only after they say Submit package issue, or use the manual package issue controls in Vehicles.")
            }
            "submit" -> {
                val id = args.getString("report_id")
                val doc = reports.read(id)
                require(doc.getString("dataset") == car.dataset && doc.getInt("year") == car.year)
                val client = BackendClient(prefs)
                try { withTimeout(20_000) { reports.submit(id) { exact ->
                    check(prefs.accountKey == account)
                    JSONObject(client.json("/v1/knowledge/reports", exact))
                } } } finally { client.close() }
            }
            else -> error("Unknown knowledge operation")
        }
    }
}
