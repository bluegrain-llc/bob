package com.bluegrain.garageaid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Dashboard choices are private to this account and never start/restart acquisition. */
internal class ObdMetricPreferences(context: Context, account: String) {
    private val data = context.getSharedPreferences("obd-metrics-${account.take(24)}", Context.MODE_PRIVATE)
    fun selection(): List<String> = runCatching {
        val saved = data.getString("selection", null) ?: return ObdMonitoringService.defaultMetrics.map { it.request }
        val array = JSONArray(saved)
        ObdMetricsModel.selection((0 until array.length()).map { array.getString(it) })
    }.getOrElse { ObdMonitoringService.defaultMetrics.map { it.request } }
    fun saveSelection(selection: List<String>) { data.edit().putString("selection", JSONArray(ObdMetricsModel.selection(selection)).toString()).apply() }
    fun graphs(): Set<String> = runCatching {
        val array = JSONArray(data.getString("graphs", "[]"))
        ObdMetricsModel.selection((0 until array.length()).map { array.getString(it) }).toSet()
    }.getOrDefault(emptySet())
    fun saveGraphs(graphs: Set<String>) { data.edit().putString("graphs", JSONArray(graphs.toList()).toString()).apply() }
    fun lastSession() = data.getString("session", "").orEmpty()
    fun saveSession(id: String) { data.edit().putString("session", id).apply() }
    fun context(): JSONObject = JSONObject().put("ordered_requests",JSONArray(selection())).put("graph_requests",JSONArray(graphs().toList()))
}
