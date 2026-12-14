package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*
import com.bluegrain.garageaid.R

import android.animation.ValueAnimator
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.snapFlingBehavior
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val GarageAidLight = lightColorScheme(primary=Color(0xFF2458D5), onPrimary=Color.White,
    primaryContainer=Color(0xFFE8EFFF), onPrimaryContainer=Color(0xFF15376F),
    secondary=Color(0xFF2458D5), secondaryContainer=Color(0xFFE8EFFF), onSecondaryContainer=Color(0xFF15376F),
    background=Color.White, surface=Color.White, onSurface=Color(0xFF192941),
    onSurfaceVariant=Color(0xFF59677B), surfaceContainer=Color(0xFFF2F5FA),
    surfaceContainerLow=Color(0xFFF8FAFF), outlineVariant=Color(0xFFE4E9F0), error=Color(0xFFA52C3C))
private val GarageAidDark = darkColorScheme(primary=Color(0xFFAFC6FF), onPrimary=Color(0xFF082D78),
    primaryContainer=Color(0xFF25457C), onPrimaryContainer=Color(0xFFDFE9FF),
    secondary=Color(0xFFAFC6FF), secondaryContainer=Color(0xFF25457C), onSecondaryContainer=Color(0xFFDFE9FF),
    background=Color(0xFF111821), surface=Color(0xFF111821), onSurface=Color(0xFFE2E8F3),
    onSurfaceVariant=Color(0xFFB7C3D7), surfaceContainer=Color(0xFF202A38),
    surfaceContainerLow=Color(0xFF18212E), outlineVariant=Color(0xFF3D495C), error=Color(0xFFFFB3BC))
@Composable fun GarageAidTheme(appearance: String = "system", content:@Composable ()->Unit) {
    MaterialTheme(colorScheme=if(appearance == "dark" || appearance == "system" && isSystemInDarkTheme()) GarageAidDark else GarageAidLight, content=content)
}
@Composable internal fun GarageAidIcon(@DrawableRes icon:Int, label:String?=null, modifier:Modifier=Modifier, tint:Color=LocalContentColor.current) {
    Icon(painterResource(icon),label,modifier.size(24.dp), tint = tint)
}
@Composable internal fun GarageAidIconButton(@DrawableRes icon:Int,label:String,onClick:()->Unit,enabled:Boolean=true,modifier:Modifier=Modifier,tint:Color=Color.Unspecified) {
    IconButton(onClick,enabled=enabled,modifier=modifier.size(48.dp)) { GarageAidIcon(icon,label,tint = if (tint == Color.Unspecified) LocalContentColor.current else tint) }
}
/** Reflect voice control without implying that sleep mode turns off wake-word listening. */
@Composable internal fun VoiceToolbarButton(state: GarageAidState, onClick: () -> Unit, enabled: Boolean = true) {
    val phase = state.voiceChatPhase(capturePaused = !enabled)
    val available = enabled && phase !in setOf(VoiceChatPhase.STARTING, VoiceChatPhase.STOPPING,
        VoiceChatPhase.SAVING_VIDEO, VoiceChatPhase.PAUSED_FOR_VIN)
    val awake = state.running && !state.textOnly && state.mode == ListeningMode.AWAKE && state.voiceInput != VoiceInputPhase.UNAVAILABLE
    val active = awake && enabled
    val processing = phase == VoiceChatPhase.THINKING || phase == VoiceChatPhase.TRANSCRIBING
    val colors = MaterialTheme.colorScheme
    val icon = when {
        processing -> R.drawable.ui_more
        phase == VoiceChatPhase.REPLYING -> R.drawable.ui_volume
        phase in setOf(VoiceChatPhase.OFF, VoiceChatPhase.UNAVAILABLE, VoiceChatPhase.PAUSED_FOR_CAPTURE,
            VoiceChatPhase.PAUSED_FOR_VIN, VoiceChatPhase.STOPPING) -> R.drawable.ui_mic_off
        else -> R.drawable.ui_mic
    }
    IconToggleButton(checked = active, onCheckedChange = { onClick() }, enabled = available,
        modifier = Modifier.size(48.dp).semantics {
            contentDescription = if (awake) "Stop" else "Talk"
            stateDescription = phase.label(state.helperName)
        },
        colors = IconButtonDefaults.iconToggleButtonColors(
            contentColor = colors.onSurfaceVariant,
            checkedContainerColor = when {
                processing -> colors.surfaceContainer
                phase == VoiceChatPhase.HEARING_AUDIO || phase == VoiceChatPhase.REPLYING -> colors.primary
                else -> colors.primaryContainer
            },
            checkedContentColor = when {
                processing -> colors.onSurface
                phase == VoiceChatPhase.HEARING_AUDIO || phase == VoiceChatPhase.REPLYING -> colors.onPrimary
                else -> colors.onPrimaryContainer
            })) {
        GarageAidIcon(icon, modifier = if (processing) Modifier.rotate(90f) else Modifier)
    }
}

@Composable internal fun VoiceChatStatus(
    state: GarageAidState,
    viewRevision: Long,
    capturePaused: Boolean = false,
    showIdle: Boolean = true,
) {
    val phase = state.voiceChatPhase(capturePaused)
    if (phase == VoiceChatPhase.OFF && !showIdle) return
    val report = state.agentStatus?.takeIf {
        phase == VoiceChatPhase.THINKING && it.viewRevision == viewRevision
    }
    val label = if (report == null) phase.label(state.helperName) else report.detail ?: report.short
    Text(
        label,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = if (phase == VoiceChatPhase.UNAVAILABLE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}
internal class WorkspaceTitles {
    var filter by mutableStateOf<RecordFilterAction?>(null)
    private data class Entry(
        val title: State<String>, val action: State<(@Composable () -> Unit)?>,
        val toolbarAction: State<(@Composable () -> Unit)?>,
    )
    private val entries = mutableStateListOf<Entry>()
    val title: String get() = entries.lastOrNull()?.title?.value ?: UiCatalog.HOME
    val titleAction: (@Composable () -> Unit)? get() = entries.lastOrNull()?.action?.value
    val toolbarAction: (@Composable () -> Unit)? get() = entries.lastOrNull()?.toolbarAction?.value
    fun add(title: State<String>, action: State<(@Composable () -> Unit)?>, toolbarAction: State<(@Composable () -> Unit)?>) {
        entries.add(Entry(title, action, toolbarAction))
    }
    fun remove(title: State<String>) { entries.removeAll { it.title === title } }
}
internal val LocalWorkspaceTitles = staticCompositionLocalOf<WorkspaceTitles?> { null }

internal class WorkspaceUp {
    private val handlers = mutableStateListOf<() -> Unit>()
    val action: (() -> Unit)? get() = handlers.lastOrNull()

    fun register(handler: () -> Unit) { handlers.add(handler) }
    fun unregister(handler: () -> Unit) { handlers.remove(handler) }
}

internal val LocalWorkspaceUp = staticCompositionLocalOf<WorkspaceUp?> { null }

@Composable internal fun WorkspaceUpHandler(onUp: (() -> Unit)?) {
    val workspace = LocalWorkspaceUp.current
    val action by rememberUpdatedState(onUp)
    if (workspace != null && onUp != null) DisposableEffect(workspace) {
        val handler = { action?.invoke(); Unit }
        workspace.register(handler)
        onDispose { workspace.unregister(handler) }
    }
}

/** Navigation and the current task title share one toolbar. */
@Composable internal fun WorkspaceTopBar(
    onBack: (() -> Unit)? = null, pinned: Boolean? = null, onPin: (Boolean) -> Unit = {},
    title: String? = null,
    titleAction: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if(onBack != null) GarageAidIconButton(R.drawable.ui_back, "Back", onBack, modifier = Modifier.uiNavigates())
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (title != null) Text(title, Modifier.weight(1f, fill = false).padding(horizontal = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            titleAction?.invoke()
        }
        actions()
        if(pinned != null) IconToggleButton(checked = pinned, onCheckedChange = onPin, modifier = Modifier.size(48.dp).uiHelp("Pin or unpin this screen on the phone.", localConsent = true),
            colors = IconButtonDefaults.iconToggleButtonColors(checkedContainerColor = MaterialTheme.colorScheme.primaryContainer, checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
            GarageAidIcon(R.drawable.ui_pin, if(pinned) "Unpin UI" else "Pin UI")
        }
    }
    HorizontalDivider()
}

@Composable internal fun PageBar(title:String,onBack:(()->Unit)?=null,subtitle:String?=null,onUp:(()->Unit)?=null,titleAction:(@Composable ()->Unit)?=null,toolbarAction:(@Composable ()->Unit)?=null,actions:(@Composable RowScope.()->Unit)?=null) {
    androidx.activity.compose.BackHandler(onBack != null) { onBack?.invoke() }
    WorkspaceUpHandler(onUp)
    val workspaceTitles = LocalWorkspaceTitles.current
    val currentTitle = rememberUpdatedState(title)
    val currentTitleAction = rememberUpdatedState(titleAction)
    val currentToolbarAction = rememberUpdatedState(toolbarAction)
    if (workspaceTitles != null) DisposableEffect(workspaceTitles) {
        workspaceTitles.add(currentTitle, currentTitleAction, currentToolbarAction)
        onDispose { workspaceTitles.remove(currentTitle) }
    }
    if (workspaceTitles == null || subtitle != null || actions != null) Row(Modifier.fillMaxWidth().heightIn(min=if(workspaceTitles == null) 72.dp else 48.dp).padding(start=24.dp,end=12.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical=12.dp)) {
            if (workspaceTitles == null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                titleAction?.invoke()
            }
            if(subtitle!=null)Text(subtitle,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=4.dp))
        }
        if (workspaceTitles == null) toolbarAction?.invoke()
        actions?.invoke(this)
    }
}
/** A single task heading with bounded, scrollable content on phones and tablets. */
@Composable internal fun WorkspacePage(title: String, onBack: () -> Unit, onUp: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageBar(title, onBack, onUp = onUp)
        Column(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
            .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }
}

@Composable internal fun SettingRow(@DrawableRes icon:Int,title:String,value:String,onClick:()->Unit,enabled:Boolean=true,modifier:Modifier=Modifier) {
    SettingRowContent(icon,title,value,
        modifier.uiLink(title,"Open the $title setting. $value").clickable(enabled=enabled,onClick=onClick)) {
        GarageAidIcon(R.drawable.ui_arrow,modifier=Modifier.size(18.dp))
    }
}

@Composable internal fun SettingRowContent(
    @DrawableRes icon: Int, title: String, value: String, modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 80.dp).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        GarageAidIcon(icon, modifier = Modifier.width(32.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (value.isNotBlank()) Text(value, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp))
        }
        trailing()
    }
}
@Composable internal fun SectionTitle(text:String) { Text(text,style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(bottom=8.dp)) }
@Composable internal fun EmptyState(title:String,detail:String,modifier:Modifier=Modifier) {
    Column(modifier.fillMaxWidth().padding(vertical=40.dp,horizontal=16.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(title,style=MaterialTheme.typography.titleMedium);Text(detail,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
internal fun dateLabel(time:Long,pattern:String="dd.MM · HH:mm")=SimpleDateFormat(pattern,Locale.forLanguageTag("en")).format(Date(time))
internal fun durationLabel(ms:Long)="%02d:%02d".format(ms/60000,ms/1000%60)

@Composable internal fun Conversation(
    state: GarageAidState, chatLayout: Boolean = false, recovery: @Composable (RecoveryRequest) -> Unit = {},
) {
    val list=rememberLazyListState()
    // Keep requests durable, but never render an empty audio attempt as a message.
    val history = state.history.filter { it.text.isNotBlank() || org.json.JSONArray(it.attachments).length() > 0 }
    LaunchedEffect(state.selectedDialog,history.size,state.answer,state.recovery) { if(list.layoutInfo.totalItemsCount>0)list.animateScrollToItem(list.layoutInfo.totalItemsCount-1) }
    LazyColumn(state=list,modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(24.dp),verticalArrangement=Arrangement.spacedBy(24.dp)) {
        if (history.isEmpty() && state.answer.isBlank()) {
            item {
                if (chatLayout) {
                    Box(Modifier.fillParentMaxHeight(0.84f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("What are we working on?", Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center)
                    }
                } else {
                    EmptyState(if(state.mode==ListeningMode.AWAKE)"What are we working on?" else "GarageAid nearby",if(state.running)if(state.mode==ListeningMode.AWAKE)"Ask a question or show a part." else "Say: ${state.helperName}, wake up" else "Tap the microphone to start GarageAid.")
                }
            }
        }
        val requests = state.recoveryHistory.filter { it.session == state.selectedDialog }
        items(history,key={it.id}) { message ->
            val user=message.role=="user"
            Column(Modifier.fillMaxWidth(),horizontalAlignment=if(user)Alignment.End else Alignment.Start) {
                if(!user)Text("GarageAid",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary,modifier=Modifier.padding(bottom=10.dp))
                if (message.text.isNotBlank()) {
                    val bubbleWidth = if (chatLayout) Modifier.widthIn(max = 448.dp).fillMaxWidth(0.85f)
                        .wrapContentWidth(Alignment.End) else Modifier.widthIn(max = 320.dp)
                    Text(message.text, style = MaterialTheme.typography.bodyLarge,
                        modifier = if (user) bubbleWidth.clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer).padding(16.dp) else Modifier.fillMaxWidth())
                }
                if(org.json.JSONArray(message.attachments).length() > 0)Row(Modifier.padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) { GarageAidIcon(R.drawable.ui_attach,modifier=Modifier.size(16.dp));Text("Dialog attachments",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant) }
                requests.filter { it.message == message.id }.forEach { request ->
                    Spacer(Modifier.height(12.dp))
                    if (request.reviewed) Text("Recovery reviewed · ${dateLabel(request.checkedAt)} · Request the task again when ready", style=MaterialTheme.typography.bodySmall)
                    else recovery(request)
                }
            }
        }
        requests.filter { it.message == null || state.history.none { message -> message.id == it.message } }.forEach { request ->
            item(key=request.id) { if (request.reviewed) Text("Recovery reviewed · ${dateLabel(request.checkedAt)}", style=MaterialTheme.typography.bodySmall) else recovery(request) }
        }
        state.selectedDialog?.let { dialog -> item(key="obd-views") { ObdConversationViews(dialog,GarageAidPreferences(LocalContext.current)) } }
        if(state.answer.isNotBlank()&&history.lastOrNull()?.text!=state.answer)item { Text(state.answer,style=MaterialTheme.typography.bodyLarge) }
    }
}

internal data class RailAction(val id:String,@DrawableRes val icon:Int,val title:String,val phrase:String)
@Composable internal fun ActionRail(state:GarageAidState,onAction:(String)->Unit,hintsEnabled:Boolean=true) {
    val actions=listOf(
        RailAction("photo",R.drawable.ui_photo,"Take photo","${state.helperName}, photo"),
        RailAction("video",R.drawable.ui_video,if(state.activity==InteractionActivity.RECORDING)"Stop video" else "Record video",if(state.activity==InteractionActivity.RECORDING)"${state.helperName}, stop video" else "${state.helperName}, video"),
        RailAction("voice",R.drawable.ui_mic,if(state.textOnly)"Enable voice input" else if(!state.running)"Start GarageAid" else if(state.mode==ListeningMode.ASLEEP)"Wake GarageAid" else "Sleep mode",if(state.textOnly)"Tap to enable the microphone" else if(!state.running)"Tap to enable the microphone" else if(state.mode==ListeningMode.ASLEEP)"${state.helperName}, wake up" else "${state.helperName}, sleep"),
        RailAction("typing",R.drawable.ui_keyboard,"Type a question","${state.helperName}, text"),
        RailAction("attach",R.drawable.ui_attach,"Attach files","Choose from Android Files"),
        RailAction("vehicles",R.drawable.ui_car,"Cars","Choose, add or edit a car"))
    val list=rememberLazyListState(initialFirstVisibleItemIndex=2)
    var savedFocus by rememberSaveable { mutableIntStateOf(2) }
    val focused=savedFocus.takeIf { it in actions.indices } ?: 2
    val scope=rememberCoroutineScope()
    val animationsEnabled=ValueAnimator.areAnimatorsEnabled()
    val settleMillis=if(animationsEnabled)140 else 0
    val fling=remember(list,settleMillis) {
        val centered=SnapLayoutInfoProvider(list,SnapPosition.Center)
        snapFlingBehavior(object:SnapLayoutInfoProvider {
            // A short action strip should settle directly, without a long inertial approach.
            override fun calculateApproachOffset(velocity:Float,decayOffset:Float)=0f
            override fun calculateSnapOffset(velocity:Float)=centered.calculateSnapOffset(velocity)
        },exponentialDecay(),tween(settleMillis,easing=LinearOutSlowInEasing))
    }
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.let { info -> val center=(info.viewportStartOffset+info.viewportEndOffset)/2;info.visibleItemsInfo.minByOrNull { abs(it.offset+it.size/2-center) }?.index } }
            .distinctUntilChanged().collect { it?.let { savedFocus=it } }
    }
    val action=actions[focused]
    var hintVisible by remember(action) { mutableStateOf(false) }
    LaunchedEffect(action,hintsEnabled) {
        hintVisible=hintsEnabled
        if(hintsEnabled) {
            delay(5_000)
            hintVisible=false
        }
    }
    val hintGap=with(LocalDensity.current) { 8.dp.roundToPx() }
    val hintPosition=remember(hintGap) {
        object:PopupPositionProvider {
            override fun calculatePosition(anchorBounds:IntRect,windowSize:IntSize,layoutDirection:LayoutDirection,popupContentSize:IntSize)=
                IntOffset(anchorBounds.center.x-popupContentSize.width/2,(anchorBounds.top-popupContentSize.height-hintGap).coerceAtLeast(0))
        }
    }
    Column(Modifier.fillMaxWidth().padding(top=8.dp,bottom=12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val side=(maxWidth-80.dp)/2
            LazyRow(state=list,flingBehavior=fling,contentPadding=PaddingValues(horizontal=side.coerceAtLeast(0.dp)),modifier=Modifier.fillMaxWidth().height(104.dp).semantics { contentDescription="Quick actions. Scroll left or right" },verticalAlignment=Alignment.CenterVertically) {
                items(actions.size,key={actions[it].id}) { index ->
                    val action=actions[index];val active=index==focused
                    val targetSize=if(active)88.dp else 56.dp
                    val size=if(animationsEnabled)animateDpAsState(targetSize,animationSpec=tween(100,easing=LinearOutSlowInEasing),label="Focused action size").value else targetSize
                    Box(Modifier.width(80.dp).height(104.dp),contentAlignment=Alignment.Center) {
                        FilledIconButton(onClick={if(active&&!list.isScrollInProgress)onAction(action.id) else scope.launch {
                            val info=list.layoutInfo
                            val target=info.visibleItemsInfo.firstOrNull { it.index==index }
                            if(target!=null) {
                                val distance=(target.offset+target.size/2-(info.viewportStartOffset+info.viewportEndOffset)/2).toFloat()
                                if(animationsEnabled)list.animateScrollBy(distance,tween(settleMillis,easing=LinearOutSlowInEasing)) else list.scrollBy(distance)
                            }
                        }},modifier=Modifier.requiredSize(size).semantics { selected=active },colors=IconButtonDefaults.filledIconButtonColors(containerColor=if(active)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,contentColor=if(active)MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)) {
                            GarageAidIcon(action.icon,action.title,Modifier.size(if(active)32.dp else 24.dp))
                        }
                    }
                }
            }
            if(hintsEnabled&&hintVisible) Popup(popupPositionProvider=hintPosition,properties=PopupProperties(focusable=false,dismissOnBackPress=false,dismissOnClickOutside=false)) {
                Surface(modifier=Modifier.padding(horizontal=16.dp).widthIn(max=360.dp).semantics(mergeDescendants=true){liveRegion=LiveRegionMode.Polite},shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.inverseSurface,contentColor=MaterialTheme.colorScheme.inverseOnSurface) {
                    Column(Modifier.padding(horizontal=20.dp,vertical=12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Text(action.title,style=MaterialTheme.typography.labelMedium,textAlign=TextAlign.Center)
                        Text(if(state.running||focused!=2)"«${action.phrase}»" else action.phrase,style=MaterialTheme.typography.bodyLarge,fontWeight=FontWeight.Medium,textAlign=TextAlign.Center,modifier=Modifier.padding(top=4.dp))
                    }
                }
            }
        }
    }
}

@Composable internal fun Composer(
    state: GarageAidState,
    prefs: GarageAidPreferences,
    onSend: (String) -> Unit,
    placeholder: String = "Ask GarageAid…",
    chatLeading: (@Composable () -> Unit)? = null,
) {
    // Preferences already persist each edit under its account and dialog.
    // Saved Compose state cannot safely restore text without that identity.
    var text by remember(prefs.accountKey, state.selectedDialog) { mutableStateOf(prefs.draft(state.selectedDialog)) }
    LaunchedEffect(state.activity, state.selectedDialog, state.history) { text = prefs.draft(state.selectedDialog) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var inputFocused by remember { mutableStateOf(false) }
    if (chatLeading == null) {
        LaunchedEffect(Unit) { focus.requestFocus() }
    } else {
        val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        var keyboardWasVisible by remember { mutableStateOf(false) }
        LaunchedEffect(inputFocused, keyboardVisible) {
            when {
                !inputFocused -> keyboardWasVisible = false
                keyboardVisible -> keyboardWasVisible = true
                keyboardWasVisible -> focusManager.clearFocus()
            }
        }
    }
    val canSend = state.activity == InteractionActivity.IDLE && !state.importingAttachments
    fun send() {
        if (text.isNotBlank() && canSend) {
            onSend(text)
            text = ""
            if (chatLeading != null) {
                keyboard?.hide()
                focusManager.clearFocus()
            }
        }
    }
    val field: @Composable (Modifier) -> Unit = { modifier ->
        androidx.compose.foundation.text.BasicTextField(
            value = text,
            onValueChange = { text = it; prefs.draft(state.selectedDialog, it) },
            modifier = modifier.focusRequester(focus).onFocusChanged { inputFocused = it.isFocused }
                .padding(horizontal = if (chatLeading == null) 16.dp else 8.dp, vertical = 14.dp)
                .heightIn(max = 140.dp),
            maxLines = if (chatLeading != null && !inputFocused) 1 else Int.MAX_VALUE,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            decorationBox = { inner ->
                if (text.isEmpty()) Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge)
                inner()
            },
        )
    }
    val sendButton: @Composable () -> Unit = {
        FilledIconButton(onClick = ::send, enabled = canSend && text.isNotBlank(), modifier = Modifier.size(48.dp)) {
            GarageAidIcon(if (chatLeading == null) R.drawable.ui_send else R.drawable.ui_send_up, "Send question")
        }
    }
    if (chatLeading == null) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.weight(1f)) {
                field(Modifier.fillMaxWidth())
            }
            sendButton()
        }
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp, top = 4.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                chatLeading()
                field(Modifier.weight(1f))
                sendButton()
            }
        }
    }
}

@Composable internal fun Configuration(prefs:GarageAidPreferences,revision:Int,cameraLabel:String,onSetting:(String)->Unit) {
    SettingsOverview(prefs, revision, cameraLabel, onSetting)
}

@Composable internal fun Dialogs(
    state: GarageAidState, onSelect: (String) -> Unit, onNew: (String) -> Unit,
    onSearch: (String) -> Unit, onBack: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var closed by rememberSaveable { mutableStateOf(false) }
    var filtering by rememberSaveable { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var title by rememberSaveable { mutableStateOf("") }
    val available = state.activity !in setOf(InteractionActivity.RECORDING, InteractionActivity.FINALIZING)
    val filtered = closed || query.isNotBlank()
    fun cancelCreation() { title = ""; creating = false }
    if (creating) UiLocation("/library/conversations/new", "New dialog", "Name and create a new local conversation.")
    Column(Modifier.fillMaxSize()) {
        PageBar(if (creating) "New dialog" else "Conversations",
            if (creating) ::cancelCreation else onBack, onUp = if (creating) ::cancelCreation else null)
        RecordListFilter("Filter conversations", filtered, if (creating) null else ({ filtering = true }))
        if (creating) {
            Column(Modifier.weight(1f).widthIn(max = RecordListWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
                .padding(RecordListPadding), verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
                OutlinedTextField(title, { title = it.take(160) }, label = { Text("What are we working on?") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            EditorFooter {
                EditorAction(::cancelCreation, label = "Cancel")
                EditorAction({ val name = title.trim(); cancelCreation(); onNew(name) },
                    enabled = title.isNotBlank(), label = "Create", style = EditorActionStyle.Primary)
            }
        } else {
            val sessions = state.sessions.filter { session ->
                !session.configuration && session.closed == closed &&
                    (query.isBlank() || session.title.contains(query, true) ||
                        state.dialogPreviews[session.id].orEmpty().contains(query, true) ||
                        CommandRouter.normalized(query) == state.dialogSearchQuery && session.id in state.dialogSearchMatches)
            }
            LazyColumn(Modifier.weight(1f).widthIn(max = RecordListWidth).fillMaxWidth().align(Alignment.CenterHorizontally).uiName("Scroll page"),
                contentPadding = RecordListPadding, verticalArrangement = Arrangement.spacedBy(RecordListSpacing)) {
                item { AddRecordCard("New dialog") { creating = true } }
                if (sessions.isEmpty() && filtered) item { Text("No conversations match these filters.") }
                items(sessions, key = { it.id }) { item ->
                    val current = item.id == state.selectedDialog
                    RecordLink(item.title, state.dialogPreviews[item.id].orEmpty(),
                        (if (current) "Current · " else "") + dateLabel(item.created), selected = current,
                        enabled = available, explicit = true) { onSelect(item.id) }
                }
            }
        }
    }
    if (filtering && !creating) {
        var draftQuery by rememberSaveable { mutableStateOf(query) }
        var draftClosed by rememberSaveable { mutableStateOf(closed) }
        fun apply(search: Boolean = false) {
            query = draftQuery.trim()
            closed = draftClosed
            filtering = false
            if (search && query.isNotBlank()) onSearch(query)
        }
        AlertDialog(
            onDismissRequest = { filtering = false },
            title = { Text("Filter conversations") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(draftQuery, { draftQuery = it.take(160) }, label = { Text("Find dialog") },
                        singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { apply(search = available) }))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!draftClosed, { draftClosed = false }, { Text("Open") })
                        FilterChip(draftClosed, { draftClosed = true }, { Text("Closed") })
                    }
                    TextButton({ apply(search = true) }, enabled = available && draftQuery.isNotBlank()) { Text("Search messages") }
                }
            },
            confirmButton = { TextButton({ apply() }) { Text("Apply filters") } },
            dismissButton = { TextButton({ filtering = false }) { Text("Cancel") } },
        )
    }
}

@Composable internal fun AttachmentTray(state:GarageAidState,importing:Boolean,onDetach:(LibraryDatabase.Media)->Unit) {
    val staged = state.media.filter { it.staged && it.stagedSession == state.selectedDialog }
    if (importing || staged.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(horizontal=16.dp)) {
        if(importing) Text("Adding files…",style=MaterialTheme.typography.labelMedium,modifier=Modifier.padding(8.dp))
        if(staged.isNotEmpty()) {
            Text("Attached locally · sent with your next question",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                items(staged,key={it.id}) { item ->
                    InputChip(selected=true,onClick={onDetach(item)},enabled=state.activity==InteractionActivity.IDLE&&!importing,
                        label={Text(item.label,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.widthIn(max=200.dp))},
                        trailingIcon={GarageAidIcon(R.drawable.ui_close,"Remove ${item.label}")})
                }
            }
        }
    }
}
