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
    fun warmupGraph() = data.getBoolean("warmup_graph", true)
    fun saveWarmupGraph(graph: Boolean) { data.edit().putBoolean("warmup_graph", graph).apply() }

    fun layouts(): List<ObdMetricLayout> = runCatching {
        val saved = data.getString("layouts", null)
        if (saved == null) {
            val legacySelection = selection()
            val migrated = if (data.contains("selection") && legacySelection.isNotEmpty()) {
                listOf(ObdMetricLayout("migrated", "My metrics", legacySelection, graphs().intersect(legacySelection.toSet())))
            } else emptyList()
            saveLayouts(migrated)
            return migrated
        }
        val array = JSONArray(saved)
        (0 until array.length()).map { index ->
            val layout = array.getJSONObject(index)
            val requests = layout.getJSONArray("requests")
            val graphs = layout.getJSONArray("graphs")
            ObdMetricLayout(layout.getString("id"), layout.getString("name"),
                ObdMetricsModel.selection((0 until requests.length()).map(requests::getString)),
                ObdMetricsModel.selection((0 until graphs.length()).map(graphs::getString)).toSet())
        }
    }.getOrDefault(emptyList())

    fun saveLayouts(layouts: List<ObdMetricLayout>) {
        val saved = layouts.map { layout ->
            JSONObject().put("id", layout.id).put("name", layout.name)
                .put("requests", JSONArray(layout.requests)).put("graphs", JSONArray(layout.graphs.toList()))
        }
        data.edit().putString("layouts", JSONArray(saved).toString()).apply()
    }
    fun lastSession() = data.getString("session", "").orEmpty()
    fun saveSession(id: String) { data.edit().putString("session", id).apply() }
    fun context(): JSONObject = JSONObject().put("panels", JSONArray(ObdMetricPanel.all(layouts()).map {
        JSONObject().put("id", it.id).put("title", it.title).put("requests", JSONArray(it.requests))
    }))
}
