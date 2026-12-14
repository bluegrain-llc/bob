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
                            val panel = if (lens == ObdLens.OVERVIEW) ObdLens.SIGNALS else lens
                            view.getString("session_id") to panel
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
                            ConversationReading(view, lens, store.vehicle(session), rows, support, cursor, held)
                        }
                }
            }
            delay(1000)
        }
    }
    if (cards.isEmpty()) return
    val layouts = remember(account) { ObdMetricPreferences(context, account).layouts() }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        cards.forEach { card ->
            key(card.view.getString("id")) {
                ConversationReadingCard(card, account, prefs.appViewRevision, layouts)
            }
        }
    }
}

@Composable private fun ConversationReadingCard(
    card: ConversationReading,
    account: String,
    viewRevision: Long,
    layouts: List<ObdMetricLayout>,
) {
    val context = LocalContext.current
    val view = card.view
    val id = view.getString("id")
    val session = view.getString("session_id")
    val selection = ObdMetricView(view, layouts)
    val metrics = card.lens in setOf(ObdLens.OVERVIEW, ObdLens.SIGNALS)
    val title = if (metrics) selection.title else card.lens.label
    val vehicle = card.vehicle
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val open = {
        if (metrics) {
            GarageAidRuntime.state.update {
                it.copy(navigationRequest = NavigationRequest("obd-metrics:$session:$id", viewRevision = viewRevision))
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
                    vehicle?.let {
                        Text("${it.name} · ${it.year}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                TaskAction(open, navigates = true, label = "Open $title", icon = R.drawable.ui_arrow)
            }
            if (metrics) {
                if (card.rows.any { it.optString("origin") == "simulator" }) {
                    Text("Simulator data", style = MaterialTheme.typography.labelSmall)
                }
                if (card.held) {
                    Text("Readings held for decoder review", color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                val traces = ObdMetricsModel.previewTraces(selection.requests(card.rows), card.rows, card.support, card.cursor)
                if (traces.isEmpty()) {
                    Text("No metrics to display.", modifier = Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall)
                }
                traces.take(3).forEach { trace ->
                    key(trace.key) {
                        HorizontalDivider()
                        CompactMetricWidget(
                            trace, card.rows, card.support, card.cursor, card.held, selection.format,
                            onSelect = { seq ->
                                ObdTelemetry(context, account).use { store ->
                                    val latest = store.savedView(id) ?: return@use
                                    latest.put("selected_seq", seq).put("cutoff_seq", card.rows.last().getLong("seq"))
                                    store.focus(latest)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
    if (expanded && !metrics) {
        val store = remember(account) { ObdTelemetry(context, account) }
        DisposableEffect(store) { onDispose { store.close() } }
        val requested = selection.requests(card.rows)
        val evidenceRows = if (requested.isEmpty()) card.rows else card.rows.filter { it.optString("request") in requested }
        Dialog(onDismissRequest = { expanded = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    WorkspaceTopBar(onBack = { expanded = false }, title = title)
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ObdEvidenceSummary(card.lens, view.optString("audience") == "mechanic", store, view,
                            vehicle, evidenceRows, card.held)
                    }
                }
            }
        }
    }
}
