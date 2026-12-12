package com.bluegrain.garageaid.ui.tablet

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp

@Composable
internal fun EditorFooter(content: @Composable RowScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.widthIn(max = RecordListWidth).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

internal enum class EditorActionStyle { Secondary, Primary, Destructive }

@Composable
internal fun EditorAction(
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: EditorActionStyle = EditorActionStyle.Secondary,
    text: String = label,
) {
    val control = modifier.heightIn(min = 48.dp)
    val padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    val caption: @Composable RowScope.() -> Unit = {
        Text(text, Modifier.clearAndSetSemantics { contentDescription = label })
    }
    when (style) {
        EditorActionStyle.Primary -> Button(onClick, control, enabled, contentPadding = padding, content = caption)
        EditorActionStyle.Secondary -> OutlinedButton(onClick, control, enabled, contentPadding = padding, content = caption)
        EditorActionStyle.Destructive -> OutlinedButton(
            onClick, control, enabled,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            contentPadding = padding, content = caption,
        )
    }
}
