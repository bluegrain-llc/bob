package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** All task actions share geometry; labels remain accessible names and hints. */
@Suppress("UNUSED_PARAMETER")
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun TaskAction(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    shape: Shape = CircleShape, colors: ButtonColors? = null, elevation: ButtonElevation? = null,
    border: BorderStroke? = null, contentPadding: PaddingValues = PaddingValues(0.dp),
    interactionSource: MutableInteractionSource? = null, label: String, primary: Boolean = false,
    icon: Int = taskActionIcon(label),
    navigates: Boolean = false,
) {
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { androidx.compose.material3.Text(label) } }, state = rememberTooltipState(),
        modifier = modifier.wrapContentSize(Alignment.CenterStart)) {
        val actionModifier = if (navigates) Modifier.uiNavigates() else Modifier
        if(primary) FilledIconButton(onClick, enabled = enabled, modifier = actionModifier.size(48.dp)) { GarageAidIcon(icon, label) }
        else GarageAidIconButton(icon, label, onClick, enabled, actionModifier)
    }
}

internal fun taskActionIcon(label: String): Int = when {
    label.contains("cancel", true) || label.contains("dismiss", true) || label.contains("decline", true) -> R.drawable.ui_close
    label.contains("delete", true) || label.contains("remove", true) -> R.drawable.ui_trash
    label.contains("stop", true) || label.contains("finish video", true) -> R.drawable.ui_stop
    label.contains("photo", true) -> R.drawable.ui_photo
    label.contains("video", true) || label.contains("record", true) -> R.drawable.ui_video
    label.contains("attach", true) || label.contains("files", true) -> R.drawable.ui_attach
    label.contains("download", true) || label.contains("sync", true) -> R.drawable.ui_knowledge_download
    label.contains("edit", true) -> R.drawable.ui_edit
    label.contains("save", true) || label.contains("confirm", true) || label.contains("allow", true) || label.contains("use ", true) || label.contains("create", true) -> R.drawable.ui_check
    label.contains("new", true) || label.contains("add ", true) -> R.drawable.ui_plus
    label.contains("search", true) || label.contains("scan", true) -> R.drawable.ui_search
    label.contains("speak", true) || label.contains("play", true) || label.contains("test", true) -> R.drawable.ui_play
    label.contains("back", true) || label.contains("return", true) -> R.drawable.ui_back
    label.contains("next", true) || label.contains("continue", true) -> R.drawable.ui_arrow
    label.contains("type", true) -> R.drawable.ui_keyboard
    else -> R.drawable.ui_settings
}
