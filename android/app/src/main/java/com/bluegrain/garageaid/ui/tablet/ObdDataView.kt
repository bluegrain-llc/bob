package com.bluegrain.garageaid.ui.tablet

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

private data class ConversationReading(
    val view: JSONObject,
    val lens: ObdLens,
    val vehicle: ObdVehicle?,
    val rows: List<JSONObject>,
    val support: Map<String, Map<String, Boolean?>>,
    val cursor: JSONObject?,
    val held: Boolean,
    val comparisonRows: List<JSONObject>,
)

@Composable internal fun ObdConversationViews(dialog: String, prefs: GarageAidPreferences) {
    val context = LocalContext.current
    val account = prefs.accountKey
    val cards by produceState(emptyList<ConversationReading>(), account, dialog) {
        value = emptyList()
        while (isActive) {
            value = withContext(Dispatchers.IO) {
                ObdTelemetry(context, account).use { store ->
                    store.views(dialog).sortedByDescending(ObdTelemetry::focusOrder)
                        .map { view -> view to (ObdLens.entries.firstOrNull { it.name == view.optString("lens") } ?: ObdLens.SIGNALS) }
                        .distinctBy { (view, lens) ->
                            view.getString("session_id") to if (ObdMetricPanel.isMetricLens(lens)) ObdLens.SIGNALS else lens
                        }
                        .map { (view, lens) ->
                            val session = view.getString("session_id")
                            val rows = ObdTelemetryActions.page(store, view)
                            val cursor = view.optLong("selected_seq").takeIf { it > 0 }?.let { store.sample(session, it) }
                            val support = rows.lastOrNull()?.let { last ->
                                ObdMetricsModel.support(store.supportSamples(session, cursor?.getLong("seq") ?: last.getLong("seq")))
                            }.orEmpty()
                            val held = rows.isNotEmpty() && ObdPresentation.hasMismatch(
                                store.checks(session, rows.first().getLong("seq"), rows.last().getLong("seq")),
                            )
                            val comparison = ObdTelemetryActions.comparisonRows(store, session, view.optString("comparison_session"))
                            ConversationReading(view, lens, store.vehicle(session), rows, support, cursor, held, comparison)
                        }
                }
            }
            delay(1000)
        }
    }
    if (cards.isEmpty()) return
    val choices = remember(account) { ObdMetricPreferences(context, account) }
    val definitions = ObdMetricPanel.all(choices.layouts())
    val visibleCards = cards.flatMap { card ->
        if (ObdMetricPanel.isMetricLens(card.lens)) {
            ObdMetricPanel.matching(card.view, card.rows, definitions).map { card to it }
        } else listOf(card to null)
    }.distinctBy { (card, panel) -> card.view.getString("session_id") to (panel?.id ?: card.lens.name) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        visibleCards.forEach { (card, panel) ->
            key(card.view.getString("id"), panel?.id) {
                ConversationReadingCard(card, panel, account, prefs.appViewRevision, choices)
            }
        }
    }
}

@Composable private fun ConversationReadingCard(
    card: ConversationReading,
    panel: ObdMetricPanel?,
    account: String,
    viewRevision: Long,
    choices: ObdMetricPreferences,
) {
    val context = LocalContext.current
    val view = card.view
    val id = view.getString("id")
    val session = view.getString("session_id")
    val title = panel?.title ?: card.lens.label
    val vehicle = card.vehicle
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val open = {
        if (panel != null) {
            GarageAidRuntime.state.update {
                it.copy(navigationRequest = NavigationRequest("obd-metrics:$session:$id:${panel.id}", viewRevision = viewRevision))
            }
        } else {
            ObdTelemetry(context, account).use { store -> store.savedView(id)?.let(store::focus) }
            expanded = true
        }
    }

    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    if (panel == null) vehicle?.let {
                        Text("${it.name} · ${it.year}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                TaskAction(open, navigates = true, label = "Open $title", icon = R.drawable.ui_arrow)
            }
            if (panel != null) {
                if (card.rows.any { it.optString("origin") == "simulator" }) {
                    Text("Simulator data", style = MaterialTheme.typography.labelSmall)
                }
                if (card.held) {
                    Text("Readings held for decoder review", color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                val traces = panel.traces(panel.requests, card.rows, card.support, card.cursor)
                val comparison = ObdMetricsModel.comparisonPairs(card.comparisonRows, card.rows, card.cursor, card.held)
                val selectSample: (Long) -> Unit = { seq ->
                    ObdTelemetry(context, account).use { store ->
                        val latest = store.savedView(id) ?: return@use
                        val cutoff = card.rows.lastOrNull()?.getLong("seq") ?: return@use
                        latest.put("selected_seq", seq).put("cutoff_seq", cutoff)
                        store.focus(latest)
                    }
                }
                if (traces.isEmpty()) {
                    Text("No metrics to display.", modifier = Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall)
                }
                panel.page?.let { page ->
                    FocusedMetricIntro(page, traces, card.rows, card.cursor, card.held, card.support,
                        onSelect = selectSample, warmupGraph = choices.warmupGraph(), compact = true)
                }
                if (comparison.isNotEmpty()) Text("Operating conditions have not been matched.",
                    style = MaterialTheme.typography.bodySmall)
                val graphs = choices.graphs()
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val columns = if (maxWidth >= 680.dp) 2 else 1
                    Column {
                        traces.chunked(columns).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                row.forEach { trace ->
                                    key(trace.key) {
                                        Column(Modifier.weight(1f)) {
                                            HorizontalDivider()
                                            MetricWidget(
                                                trace, card.rows, card.support, card.cursor, card.held,
                                                historical = card.cursor != null, graph = panel.showsGraph(trace.request, graphs),
                                                onSelect = selectSample, compact = true, comparison = comparison[trace.key],
                                            )
                                        }
                                    }
                                }
                                if (row.size < columns) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
    if (expanded && panel == null) {
        val store = remember(account) { ObdTelemetry(context, account) }
        DisposableEffect(store) { onDispose { store.close() } }
        val requests = view.optJSONArray("requests")
        val filter = (0 until (requests?.length() ?: 0)).mapNotNull { requests?.optString(it) }.toSet()
        val evidenceRows = if (filter.isEmpty()) card.rows else card.rows.filter { it.optString("request") in filter }
        Dialog(onDismissRequest = { expanded = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    WorkspaceTopBar(onBack = { expanded = false }, title = title)
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ObdEvidenceSummary(card.lens, view.optString("audience") == "mechanic", store, view,
                            vehicle, evidenceRows)
                    }
                }
            }
        }
    }
}
