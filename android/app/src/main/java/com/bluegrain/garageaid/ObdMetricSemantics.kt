package com.bluegrain.garageaid

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

private fun ObdMetricTrace.accessibleName() = listOfNotNull(name, source).joinToString(" ")
internal fun ObdMetricTrace.sourceLabel() = source ?: "ECU not reported"

internal fun Modifier.metricWidgetSemantics(trace: ObdMetricTrace) = semantics {
    contentDescription = "Metric widget ${trace.accessibleName()}"
}

internal fun Modifier.inspectMetricSemantics(trace: ObdMetricTrace) = semantics {
    contentDescription = "Inspect ${trace.accessibleName()}"
}

internal fun Modifier.metricDisplaySemantics(trace: ObdMetricTrace, graph: Boolean) = semantics {
    contentDescription = "Display mode for ${trace.accessibleName()}"
    stateDescription = if (graph) "Graph" else "Current value"
}

internal fun Modifier.metricPlotSemantics(
    traces: List<ObdMetricTrace>, heading: String?, held: Boolean, earliest: Long?, latest: Long?, onSelect: (Long) -> Unit,
) = semantics {
    val sources = traces.joinToString { trace ->
        if (heading == null && traces.size == 1) trace.sourceLabel() else "${trace.name} · ${trace.sourceLabel()}"
    }
    val status = when {
        held -> "Readings held for decoder review"
        earliest == null -> "No samples"
        else -> null
    }
    contentDescription = listOfNotNull("${heading ?: traces.first().name} time graph", sources, status).joinToString(". ")
    customActions = if (earliest == null || latest == null) emptyList() else listOf(
        CustomAccessibilityAction("Inspect earliest sample") { onSelect(earliest); true },
        CustomAccessibilityAction("Inspect latest sample") { onSelect(latest); true },
    )
}
