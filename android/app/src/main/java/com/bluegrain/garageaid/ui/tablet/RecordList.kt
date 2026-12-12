package com.bluegrain.garageaid.ui.tablet

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bluegrain.garageaid.R
import com.bluegrain.garageaid.uiHelp
import com.bluegrain.garageaid.uiLink
import com.bluegrain.garageaid.uiNavigates

internal val RecordListWidth = 720.dp
internal val RecordListPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
internal val RecordListSpacing = 8.dp

@Composable
internal fun RecordCard(selected: Boolean = false, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    OutlinedCard(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = if (selected) colors.primaryContainer else colors.surface),
    ) {
        Row(
            Modifier.fillMaxWidth().height((88 * scale).dp).then(modifier),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
internal fun AddRecordCard(label: String, enabled: Boolean = true, add: () -> Unit) {
    RecordCard {
        Box(
            Modifier.fillMaxSize().uiNavigates().uiHelp(label, name = label)
                .clickable(enabled = enabled, role = Role.Button, onClick = add),
            contentAlignment = Alignment.Center,
        ) {
            GarageAidIcon(
                R.drawable.ui_plus,
                tint = if (enabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            )
        }
    }
}

@Composable
internal fun RowScope.RecordSummary(
    title: String,
    detail: String = "",
    extra: String = "",
    @DrawableRes icon: Int? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        Modifier.weight(1f).fillMaxHeight().then(modifier).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) GarageAidIcon(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                maxLines = if (detail.isBlank() || extra.isBlank()) 2 else 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (extra.isNotBlank()) Text(extra, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun RecordLink(
    title: String, detail: String = "", extra: String = "", @DrawableRes icon: Int? = null,
    selected: Boolean = false, enabled: Boolean = true, explicit: Boolean = false, open: () -> Unit,
) {
    val navigation = if (explicit) Modifier.uiNavigates(explicit = true).uiHelp("Open this record.", name = title)
    else Modifier.uiLink(title, detail)
    RecordCard(selected, navigation.clickable(enabled = enabled, onClick = open)) {
        RecordSummary(title, detail, extra, icon)
        GarageAidIcon(R.drawable.ui_arrow, modifier = Modifier.padding(end = 12.dp))
    }
}

internal data class RecordFilterAction(val label: String, val active: Boolean, val open: () -> Unit)

@Composable
internal fun RecordFilterButton(filter: RecordFilterAction) {
    val state = if (filter.active) "Filters applied" else "No filters applied"
    GarageAidIconButton(R.drawable.ui_filter, filter.label,
        filter.open, modifier = Modifier.semantics { stateDescription = state },
        tint = if (filter.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun RecordListFilter(label: String, active: Boolean = false, open: (() -> Unit)?) {
    val workspace = LocalWorkspaceTitles.current
    val currentOpen by rememberUpdatedState(open)
    if (open == null) return
    if (workspace != null) DisposableEffect(workspace, label, active) {
        val filter = RecordFilterAction(label, active) { currentOpen?.invoke() }
        workspace.filter = filter
        onDispose { if (workspace.filter === filter) workspace.filter = null }
    } else Row(Modifier.fillMaxWidth().padding(end = 12.dp), horizontalArrangement = Arrangement.End) {
        RecordFilterButton(RecordFilterAction(label, active, open))
    }
}

@Composable
internal fun RecordSearchDialog(title: String, hint: String, query: String, close: () -> Unit, apply: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(query) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            OutlinedTextField(draft, { draft = it.take(160) }, label = { Text(hint) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = { TextButton({ apply(draft.trim()) }) { Text("Apply filters") } },
        dismissButton = {
            TextButton(close) { Text("Cancel") }
            if (query.isNotEmpty()) TextButton({ apply("") }) { Text("Clear filters") }
        },
    )
}

@Composable
internal fun DeleteRecordDialog(title: String, consequence: String, close: () -> Unit, delete: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Text(consequence) },
        confirmButton = {
            TextButton(delete, modifier = Modifier.uiHelp(consequence, localConsent = true, name = "Delete permanently")) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}
