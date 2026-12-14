package com.bluegrain.garageaid.ui.tablet

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R
import kotlinx.coroutines.launch

@Composable
internal fun ChatTopBar(openMenu: () -> Unit, voiceAction: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GarageAidIconButton(R.drawable.ui_menu, "Chat menu", openMenu, modifier = Modifier.uiNavigates())
        Text("GarageAid", Modifier.weight(1f).uiName("Chat").semantics { heading() },
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        voiceAction()
    }
}

@Composable
internal fun MainActivity.ChatNavigation(
    state: GarageAidState,
    content: @Composable (openMenu: () -> Unit) -> Unit,
) {
    val onChat = page == "chat" && setting == null
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val open = onChat && (drawer.isOpen || drawer.targetValue == DrawerValue.Open)
    fun dismiss() { scope.launch { drawer.close() } }
    fun choose(action: () -> Unit) {
        if (drawer.targetValue != DrawerValue.Open) return
        scope.launch {
            drawer.close()
            if (page == "chat" && setting == null) action()
        }
    }
    LaunchedEffect(onChat, prefs.accountKey, prefs.appViewRevision) {
        drawer.snapTo(DrawerValue.Closed)
    }
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = open,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.widthIn(max = 336.dp).fillMaxWidth(),
                drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                if (open) ChatMenu(
                    state = state,
                    dismiss = ::dismiss,
                    newChat = { choose { createDialog("New dialog") } },
                    openGarage = { choose { navigate("home") } },
                    openHistory = { choose { navigate("sessions") } },
                    openChat = { id -> choose { openSavedDialog(id) } },
                )
            }
        },
    ) {
        content {
            focus.clearFocus()
            scope.launch { drawer.open() }
        }
    }
    BackHandler(open, onBack = ::dismiss)
}

@Composable
private fun ChatMenu(
    state: GarageAidState,
    dismiss: () -> Unit,
    newChat: () -> Unit,
    openGarage: () -> Unit,
    openHistory: () -> Unit,
    openChat: (String) -> Unit,
) {
    val conversations = remember(state.sessions) { state.sessions.filterNot { it.configuration } }
    val canOpen = state.activity !in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)
    Column(Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            NavigationDrawerItem(
                label = { Text("New chat") },
                icon = { GarageAidIcon(R.drawable.ui_plus) },
                selected = false,
                modifier = Modifier.weight(1f).uiHelp("Create an empty local conversation."),
                onClick = newChat,
            )
            GarageAidIconButton(R.drawable.ui_close, "Close chat menu", dismiss)
        }
        NavigationDrawerItem(
            label = { Text("Garage") },
            icon = { GarageAidIcon(R.drawable.ui_garage) },
            selected = false,
            modifier = Modifier.uiNavigates(destination = "home"),
            onClick = openGarage,
        )
        NavigationDrawerItem(
            label = { Text("Conversation history") },
            icon = { GarageAidIcon(R.drawable.ui_history) },
            selected = false,
            modifier = Modifier.uiNavigates(destination = "sessions"),
            onClick = openHistory,
        )
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth().uiName("Saved conversations"),
            contentPadding = PaddingValues(bottom = 8.dp)) {
            if (conversations.isEmpty()) item {
                Text("No saved conversations", Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            items(conversations, key = { it.id }) { session ->
                val current = session.id == state.selectedDialog
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(if (current) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .uiNavigates(explicit = true)
                        .semantics { selected = current }
                        .clickable(enabled = canOpen, role = Role.Button) { openChat(session.id) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(session.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = when {
                            !canOpen -> MaterialTheme.colorScheme.onSurfaceVariant
                            current -> MaterialTheme.colorScheme.onPrimaryContainer
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
internal fun MainActivity.ChatWorkspace(state: GarageAidState, aiEnabled: Boolean, viewRevision: Long) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 704.dp).fillMaxWidth().weight(1f)) {
            Box(Modifier.weight(1f)) {
                Conversation(state, chatLayout = true) { ConversationRecovery(it) }
            }
            AttachmentTray(state, state.importingAttachments, ::detachFile)
            Composer(state, prefs, ::awakeCommand,
                placeholder = if (aiEnabled) "Ask GarageAid…" else "Enter a local command…",
                chatLeading = {
                    if (aiEnabled) {
                        ChatAttachmentMenu(state, viewRevision)
                    }
                })
        }
    }
}

@Composable
private fun MainActivity.ChatAttachmentMenu(state: GarageAidState, viewRevision: Long) {
    val enabled = !state.importingAttachments && state.activity == InteractionActivity.IDLE
    var expanded by remember(viewRevision, state.selectedDialog, enabled) {
        mutableStateOf(false)
    }
    Box {
        GarageAidIconButton(R.drawable.ui_plus, "Add attachment", { expanded = true },
            enabled = enabled,
            modifier = Modifier.uiHelp("Choose a file, photo or video to attach to the next question."))
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Attach a file") },
                leadingIcon = { GarageAidIcon(R.drawable.ui_attach) },
                modifier = Modifier.uiHelp("Open Android Files.", localConsent = true),
                onClick = { expanded = false; pickFiles() },
            )
            DropdownMenuItem(
                text = { Text("Take a photo") },
                leadingIcon = { GarageAidIcon(R.drawable.ui_photo) },
                modifier = Modifier.uiHelp("Open the photo viewfinder for this chat.", localConsent = true),
                onClick = { expanded = false; openChatCapture("photo") },
            )
            DropdownMenuItem(
                text = { Text("Take a video") },
                leadingIcon = { GarageAidIcon(R.drawable.ui_video) },
                modifier = Modifier.uiHelp("Open the video viewfinder for this chat.", localConsent = true),
                onClick = { expanded = false; openChatCapture("video") },
            )
        }
    }
}

@Composable
internal fun MainActivity.ConversationRecovery(request: RecoveryRequest) {
    if (request.task == RecoveryTask.STORAGE) {
        RecoveryCard("Check space for video", "Check available space before recording.", "Review recording", onAction = {
            navigate("capture")
            captureMode = "video"
        })
    } else RecoveryCard("Review access", "Your accepted work and conversation are kept.", "Open recovery", onAction = {
        navigate(when (request.task) {
            RecoveryTask.CAMERA -> "camera-recovery"
            RecoveryTask.VOICE -> "voice-check"
            else -> "connections"
        })
    })
}
