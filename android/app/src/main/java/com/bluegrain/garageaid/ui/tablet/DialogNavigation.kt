package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection

internal data class NavigationDestination(val id: String, val label: String, @DrawableRes val icon: Int)

internal val navigationDestinations = listOf(
    NavigationDestination("dialog", "Conversation", R.drawable.ui_chat),
    NavigationDestination("sessions", "Dialogs", R.drawable.ui_history),
    NavigationDestination("files", "Files", R.drawable.ui_media),
    NavigationDestination("vehicles", "Cars", R.drawable.ui_car),
    NavigationDestination("obd-metrics", UiCatalog.METRICS, R.drawable.ui_metrics_graph),
    NavigationDestination("devices", "Devices", R.drawable.ui_devices),
    NavigationDestination("configuration", "Settings", R.drawable.ui_settings),
)

/** Only the conversation and menu receive this gesture; the action strip owns its own swipes. */
@Composable
internal fun Modifier.navigationSwipe(enabled: Boolean = true, towardsLeft: Boolean, onSwipe: () -> Unit): Modifier {
    val callback = rememberUpdatedState(onSwipe)
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    return if (!enabled) this else pointerInput(towardsLeft, threshold) {
        var distance = 0f
        detectHorizontalDragGestures(
            onDragStart = { distance = 0f },
            onDragCancel = { distance = 0f },
            onDragEnd = {
                val crossedThreshold = if (towardsLeft) distance < -threshold else distance > threshold
                if (crossedThreshold) callback.value()
                distance = 0f
            },
            onHorizontalDrag = { _, amount -> distance += amount },
        )
    }
}

@Composable
internal fun NavigationHandle(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(width = 48.dp, height = 64.dp)
            .semantics { contentDescription = "Open navigation menu" }
            .clickable(role = Role.Button, onClick = onOpen),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(Modifier.padding(end = 12.dp).size(width = 4.dp, height = 32.dp)
            .background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp)))
    }
}

@Composable
internal fun DialogNavigation(
    state: GarageAidState,
    currentPage: String,
    drawerState: DrawerState,
    onNavigate: (String) -> Unit,
    onDismiss: () -> Unit,
    onStartStop: () -> Unit,
    content: @Composable () -> Unit,
) {
    val contentDirection = LocalLayoutDirection.current
    // Material's drawer places its sheet at the layout's start edge. Only that placement
    // uses RTL; restore the app's direction for the sheet contents and every screen.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        ModalNavigationDrawer(drawerState = drawerState, gesturesEnabled = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open, drawerContent = {
            CompositionLocalProvider(LocalLayoutDirection provides contentDirection) {
                ModalDrawerSheet(
                    modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().fillMaxHeight()
                        .semantics { paneTitle = "Menu" }.navigationSwipe(towardsLeft = false, onSwipe = onDismiss),
                    drawerShape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
                    drawerContainerColor = MaterialTheme.colorScheme.surface,
                ) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 24.dp)) {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, bottom = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Menu", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                            GarageAidIconButton(R.drawable.ui_close, "Close navigation menu", onDismiss)
                        }
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            navigationDestinations.forEach { destination ->
                                NavigationDrawerItem(
                                    label = { Text(destination.label) },
                                    icon = { GarageAidIcon(destination.icon) },
                                    selected = currentPage == destination.id,
                                    onClick = { onDismiss(); onNavigate(destination.id) },
                                    shape = RoundedCornerShape(16.dp),
                                )
                            }
                        }
                        Column(Modifier.padding(start = 16.dp, top = 24.dp)) {
                            Text(when {
                                !state.running -> "GarageAid stopped"
                                state.activity == InteractionActivity.RECORDING -> "GarageAid recording video"
                                state.activity == InteractionActivity.FINALIZING -> "GarageAid saving video"
                                state.activity == InteractionActivity.THINKING -> "GarageAid thinking"
                                state.activity == InteractionActivity.SPEAKING -> "GarageAid answering"
                                state.mode == ListeningMode.AWAKE -> "GarageAid listening"
                                else -> "GarageAid is asleep"
                            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TaskAction(onClick = { onDismiss(); onStartStop() }, colors = ButtonDefaults.textButtonColors(contentColor = if (state.running) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary), label = if (state.running) "Stop GarageAid" else "Start GarageAid", primary = false)
                        }
                    }
                }
            }
        }) {
            CompositionLocalProvider(LocalLayoutDirection provides contentDirection) {
                Surface(Modifier.fillMaxSize(), content = content)
            }
        }
    }
    androidx.activity.compose.BackHandler(drawerState.isOpen || drawerState.targetValue == DrawerValue.Open, onBack = onDismiss)
}
