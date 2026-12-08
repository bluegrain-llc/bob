package com.bluegrain.garageaid

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
@Composable fun GarageAidTheme(content:@Composable ()->Unit) {
    MaterialTheme(colorScheme=if(isSystemInDarkTheme()) GarageAidDark else GarageAidLight, content=content)
}
@Composable internal fun GarageAidIcon(@DrawableRes icon:Int, label:String?=null, modifier:Modifier=Modifier) {
    Icon(painterResource(icon),label,modifier.size(24.dp))
}
@Composable internal fun GarageAidIconButton(@DrawableRes icon:Int,label:String,onClick:()->Unit,enabled:Boolean=true) {
    IconButton(onClick,enabled=enabled,modifier=Modifier.size(48.dp)) { GarageAidIcon(icon,label) }
}
@Composable internal fun PageBar(title:String,onBack:(()->Unit)?=null,subtitle:String?=null,actions:@Composable RowScope.()->Unit={}) {
    Row(Modifier.fillMaxWidth().heightIn(min=72.dp).padding(start=if(onBack==null)24.dp else 12.dp,end=12.dp),verticalAlignment=Alignment.CenterVertically) {
        if(onBack!=null){ GarageAidIconButton(R.drawable.ui_back,"Back",onBack); Spacer(Modifier.width(8.dp)) }
        Column(Modifier.weight(1f).padding(vertical=12.dp)) {
            Text(title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(subtitle!=null)Text(subtitle,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=4.dp))
        }
        actions()
    }
}
@Composable internal fun SettingRow(@DrawableRes icon:Int,title:String,value:String,onClick:()->Unit,enabled:Boolean=true) {
    Row(Modifier.fillMaxWidth().heightIn(min=80.dp).clickable(enabled=enabled,onClick=onClick).padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
        GarageAidIcon(icon,modifier=Modifier.width(32.dp)); Column(Modifier.weight(1f)) {
            Text(title,style=MaterialTheme.typography.bodyLarge,fontWeight=FontWeight.Medium)
            Text(value,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=4.dp))
        }; GarageAidIcon(R.drawable.ui_arrow,modifier=Modifier.size(18.dp))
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

@Composable internal fun Conversation(state:GarageAidState,onCommand:(String)->Unit) {
    val list=rememberLazyListState()
    LaunchedEffect(state.selectedDialog,state.history.size,state.answer) { if(list.layoutInfo.totalItemsCount>0)list.animateScrollToItem(list.layoutInfo.totalItemsCount-1) }
    LazyColumn(state=list,modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(24.dp),verticalArrangement=Arrangement.spacedBy(24.dp)) {
        if(state.history.isEmpty())item { EmptyState(if(state.mode==ListeningMode.AWAKE)"What are we working on?" else "GarageAid nearby",if(state.running)if(state.mode==ListeningMode.AWAKE)"Ask a question or show a part." else "Say: ${state.helperName}, wake up" else "Tap the microphone to start GarageAid.") }
        items(state.history,key={it.id}) { message ->
            val user=message.role=="user"
            Column(Modifier.fillMaxWidth(),horizontalAlignment=if(user)Alignment.End else Alignment.Start) {
                if(!user)Text("GarageAid",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary,modifier=Modifier.padding(bottom=10.dp))
                Text(message.text,style=MaterialTheme.typography.bodyLarge,modifier=if(user)Modifier.widthIn(max=320.dp).clip(RoundedCornerShape(16.dp,16.dp,4.dp,16.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(16.dp) else Modifier.fillMaxWidth())
                if(message.attachments!="[]")Row(Modifier.padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) { GarageAidIcon(R.drawable.ui_attach,modifier=Modifier.size(16.dp));Text("Dialog attachments",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant) }
                if(message.status in listOf("draft","interrupted")) { Text("Draft saved",style=MaterialTheme.typography.labelSmall);TextButton(enabled=state.running&&state.mode==ListeningMode.AWAKE,onClick={onCommand("@retry:${message.id}")}){Text("Send draft")} }
            }
        }
        if(state.answer.isNotBlank()&&state.history.lastOrNull()?.text!=state.answer)item { Text(state.answer,style=MaterialTheme.typography.bodyLarge) }
    }
}

internal data class RailAction(val id:String,@DrawableRes val icon:Int,val title:String,val phrase:String)
@Composable internal fun ActionRail(state:GarageAidState,onAction:(String)->Unit,hintsEnabled:Boolean=true) {
    val actions=listOf(
        RailAction("photo",R.drawable.ui_photo,"Take photo","${state.helperName}, photo"),
        RailAction("video",R.drawable.ui_video,if(state.activity==InteractionActivity.RECORDING)"Stop video" else "Record video",if(state.activity==InteractionActivity.RECORDING)"${state.helperName}, stop video" else "${state.helperName}, video"),
        RailAction("voice",R.drawable.ui_mic,if(!state.running)"Start GarageAid" else if(state.mode==ListeningMode.ASLEEP)"Wake GarageAid" else "Sleep mode",if(!state.running)"Tap to enable the microphone" else if(state.mode==ListeningMode.ASLEEP)"${state.helperName}, wake up" else "${state.helperName}, sleep"),
        RailAction("typing",R.drawable.ui_keyboard,"Type a question","${state.helperName}, text"))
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
    var hintVisible by remember(action) { mutableStateOf(true) }
    LaunchedEffect(action) {
        delay(3000)
        hintVisible=false
    }
    val hintGap=with(LocalDensity.current) { 8.dp.roundToPx() }
    val hintPosition=remember(hintGap) {
        object:PopupPositionProvider {
            override fun calculatePosition(anchorBounds:IntRect,windowSize:IntSize,layoutDirection:LayoutDirection,popupContentSize:IntSize):IntOffset {
                val left=anchorBounds.left+(anchorBounds.width-popupContentSize.width)/2
                val top=anchorBounds.top-popupContentSize.height-hintGap
                return IntOffset(left.coerceIn(0,(windowSize.width-popupContentSize.width).coerceAtLeast(0)),top.coerceAtLeast(0))
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(top=8.dp,bottom=12.dp)) {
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
        }
        if(hintVisible&&hintsEnabled)Popup(popupPositionProvider=hintPosition,properties=PopupProperties(focusable=false,dismissOnBackPress=false,dismissOnClickOutside=false)) {
            Surface(modifier=Modifier.padding(horizontal=16.dp).widthIn(max=360.dp).semantics(mergeDescendants=true){liveRegion=LiveRegionMode.Polite},shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.inverseSurface,contentColor=MaterialTheme.colorScheme.inverseOnSurface) {
                Column(Modifier.padding(horizontal=20.dp,vertical=12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(action.title,style=MaterialTheme.typography.labelMedium,textAlign=TextAlign.Center)
                    Text(if(state.running||focused!=2)"«${action.phrase}»" else action.phrase,style=MaterialTheme.typography.bodyLarge,fontWeight=FontWeight.Medium,textAlign=TextAlign.Center,modifier=Modifier.padding(top=4.dp))
                }
            }
        }
    }
}

@Composable internal fun Composer(state:GarageAidState,prefs:GarageAidPreferences,onBack:()->Unit,onSend:(String)->Unit) {
    // Preferences already persist each edit under its account and dialog.
    // Saved Compose state cannot safely restore text without that identity.
    var text by remember(prefs.accountKey, state.selectedDialog) { mutableStateOf(prefs.draft(state.selectedDialog)) }
    val keyboard=LocalSoftwareKeyboardController.current
    val focus=remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun send(){if(text.isNotBlank()&&state.running&&state.mode==ListeningMode.AWAKE){onSend(text);text="";prefs.draft(state.selectedDialog,"")}}
    Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Surface(shape=RoundedCornerShape(28.dp),color=MaterialTheme.colorScheme.surfaceContainer,modifier=Modifier.weight(1f)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                GarageAidIconButton(R.drawable.ui_back,"Return to voice actions",{keyboard?.hide();onBack()})
                androidx.compose.foundation.text.BasicTextField(text,{text=it;prefs.draft(state.selectedDialog,it)},modifier=Modifier.weight(1f).focusRequester(focus).padding(end=16.dp,top=14.dp,bottom=14.dp).heightIn(max=140.dp),textStyle=MaterialTheme.typography.bodyLarge.copy(color=MaterialTheme.colorScheme.onSurface),keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),keyboardActions=KeyboardActions(onSend={send()}),decorationBox={inner->if(text.isEmpty())Text("Ask GarageAid…",color=MaterialTheme.colorScheme.onSurfaceVariant);inner()})
            }
        }
        FilledIconButton(onClick={send()},enabled=state.running&&state.mode==ListeningMode.AWAKE&&text.isNotBlank(),modifier=Modifier.size(56.dp)){GarageAidIcon(R.drawable.ui_send,"Send question")}
    }
}

@Composable internal fun Configuration(prefs:GarageAidPreferences,revision:Int,onSetting:(String)->Unit) {
    @Suppress("UNUSED_VARIABLE") val refresh=revision
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=24.dp,vertical=12.dp)) {
        SectionTitle("Voice")
        SettingRow(R.drawable.ui_mic,"Helper name",prefs.helperName,{onSetting("helper-name")})
        if (prefs.voiceProvider == VoiceProvider.LOCAL) SettingRow(R.drawable.ui_mic,"Speech recognition",prefs.transcriptionEngine.label,{onSetting("recognition")})
        SettingRow(R.drawable.ui_chat,"GarageAid voice",if (prefs.voiceProvider == VoiceProvider.GEMINI_LIVE) "AI service · Paid" else "Local · English · ${prefs.ttsRate}×",{onSetting("tts")})
        Spacer(Modifier.height(32.dp));SectionTitle("Capture")
        SettingRow(R.drawable.ui_devices,"Cameras and devices","Photo and video sources",{onSetting("devices")})
        SettingRow(R.drawable.ui_video,"Video limits","${prefs.recordingSeconds} seconds · ${prefs.recordingMiB} MB",{onSetting("limits")})
        Spacer(Modifier.height(32.dp));SectionTitle("Connection")
        SettingRow(R.drawable.ui_settings,"Server","Address and access token",{onSetting("server")})
        TextButton(onClick={onSetting("voice-config")},modifier=Modifier.padding(top=24.dp)){GarageAidIcon(R.drawable.ui_mic);Spacer(Modifier.width(12.dp));Text("Configure by voice")}
    }
}

@Composable internal fun Dialogs(state:GarageAidState,onSelect:(String)->Unit,onNew:(String)->Unit,onClose:(String)->Unit,onDelete:(String)->Unit,onSearch:(String)->Unit) {
    var query by rememberSaveable { mutableStateOf("") };var closed by rememberSaveable { mutableStateOf(false) };var creating by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") };var menu by remember { mutableStateOf<String?>(null) }
    val available=state.running&&state.mode==ListeningMode.AWAKE&&state.activity !in setOf(InteractionActivity.RECORDING,InteractionActivity.FINALIZING)
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(query,{query=it},placeholder={Text("Find dialog")},leadingIcon={GarageAidIcon(R.drawable.ui_search)},modifier=Modifier.fillMaxWidth().padding(horizontal=24.dp,vertical=12.dp),shape=RoundedCornerShape(28.dp),singleLine=true,keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={onSearch(query)}),colors=OutlinedTextFieldDefaults.colors(unfocusedBorderColor=Color.Transparent,focusedBorderColor=MaterialTheme.colorScheme.primary,unfocusedContainerColor=MaterialTheme.colorScheme.surfaceContainer))
        Row(Modifier.padding(horizontal=24.dp,vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) { FilterChip(!closed,{closed=false},{Text("Open")});FilterChip(closed,{closed=true},{Text("Closed")}) }
        val sessions=state.sessions.filter { !it.configuration&&it.closed==closed&&(query.isBlank()||it.title.contains(query,true)||state.dialogPreviews[it.id].orEmpty().contains(query,true)||CommandRouter.normalized(query)==state.dialogSearchQuery&&it.id in state.dialogSearchMatches) }
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(horizontal=24.dp,vertical=16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(sessions.isEmpty())item { EmptyState(if(query.isBlank())"No dialogs yet" else "Nothing found",if(query.isBlank())"Create a dialog for your next task." else "Try another word or search conversation messages.");if(query.isNotBlank())TextButton(onClick={onSearch(query)},enabled=available){Text("Search messages")} }
            items(sessions,key={it.id}) { item ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if(item.id==state.selectedDialog)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable(enabled=available){onSelect(item.id)}.padding(12.dp)) {
                        Text(item.title,style=MaterialTheme.typography.bodyLarge,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                        state.dialogPreviews[item.id]?.takeIf { it.isNotBlank() }?.let { preview -> Text(preview,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=4.dp)) }
                        Text((if(item.id==state.selectedDialog)"Current · " else "")+dateLabel(item.created),style=MaterialTheme.typography.labelMedium,color=if(item.id==state.selectedDialog)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=8.dp))
                    }
                    Box { GarageAidIconButton(R.drawable.ui_more,"Actions: ${item.title}",{menu=item.id});DropdownMenu(menu==item.id,{menu=null}) {
                        DropdownMenuItem({Text("Open")},{menu=null;onSelect(item.id)},enabled=available)
                        if(!item.closed)DropdownMenuItem({Text("Finish")},{menu=null;onClose(item.id)},enabled=available)
                        DropdownMenuItem({Text("Delete…")},{menu=null;onDelete(item.id)},enabled=available)
                    } }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(24.dp,12.dp),horizontalArrangement=Arrangement.End){FilledTonalButton(onClick={creating=true},enabled=available,shape=RoundedCornerShape(16.dp),modifier=Modifier.heightIn(min=56.dp),colors=ButtonDefaults.filledTonalButtonColors(containerColor=MaterialTheme.colorScheme.primary,contentColor=MaterialTheme.colorScheme.onPrimary)){GarageAidIcon(R.drawable.ui_plus);Spacer(Modifier.width(12.dp));Text("New dialog")}}
    }
    if(creating)AlertDialog(onDismissRequest={creating=false},title={Text("New dialog")},text={OutlinedTextField(title,{title=it.take(160)},label={Text("What are we working on?")},singleLine=true)},confirmButton={TextButton(onClick={creating=false;onNew(title.trim());title=""},enabled=title.isNotBlank()&&available){Text("Create")}},dismissButton={TextButton(onClick={creating=false}){Text("Cancel")}})
}

@Composable internal fun MediaThumbnail(item:LibraryDatabase.Media,modifier:Modifier=Modifier,full:Boolean=false) {
    val bitmap by produceState<Bitmap?>(null,item.path,full) {
        value=withContext(Dispatchers.IO) { runCatching {
            if(item.type=="photo") {
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeFile(item.path,bounds)
                val max=if(full)1600 else 400
                var scale=1;while(bounds.outWidth/scale>max*2||bounds.outHeight/scale>max*2)scale*=2
                BitmapFactory.decodeFile(item.path,BitmapFactory.Options().apply{inSampleSize=scale})
            } else MediaMetadataRetriever().use { retriever->retriever.setDataSource(item.path);retriever.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,if(full)1000 else 400,if(full)750 else 300) }
        }.getOrNull() }
    }
    Box(modifier.background(if(full)Color(0xFF121B27) else MaterialTheme.colorScheme.surfaceContainer),contentAlignment=Alignment.Center) {
        val image=bitmap
        if(image!=null)Image(image.asImageBitmap(),item.label,Modifier.fillMaxSize(),contentScale=if(full)ContentScale.Fit else ContentScale.Crop)
        else GarageAidIcon(if(item.type=="photo")R.drawable.ui_photo else R.drawable.ui_video,"Image unavailable")
    }
}
@Composable internal fun MediaLibrary(state:GarageAidState,onView:(LibraryDatabase.Media)->Unit,onCapture:(Boolean)->Unit) {
    var kind by rememberSaveable{mutableStateOf("all")}
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal=24.dp,vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) { listOf("all" to "All","photo" to "Photo","video" to "Video").forEach{(value,label)->FilterChip(kind==value,{kind=value},{Text(label)})} }
        val media=state.media.filter{kind=="all"||it.type==kind}
        if(media.isEmpty())EmptyState("No files","Take a photo or record a video.",Modifier.weight(1f)) else LazyVerticalGrid(columns=GridCells.Adaptive(150.dp),modifier=Modifier.weight(1f),contentPadding=PaddingValues(24.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(24.dp)) {
            items(media,key={it.id}) { item ->
                Column(Modifier.clickable{onView(item)}.semantics{role=Role.Button}) {
                    Box { MediaThumbnail(item,Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)))
                        if(item.type=="video")Surface(color=Color(0xDD192941),contentColor=Color.White,shape=RoundedCornerShape(6.dp),modifier=Modifier.align(Alignment.BottomEnd).padding(8.dp)) {Row(Modifier.padding(horizontal=6.dp,vertical=3.dp),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically){GarageAidIcon(R.drawable.ui_play,modifier=Modifier.size(12.dp));Text(durationLabel(item.durationMs),style=MaterialTheme.typography.labelSmall)}}
                    }
                    Text(item.label,style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=10.dp))
                    Text((if(item.staged)"Attached · " else "")+dateLabel(item.created),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=4.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=24.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {GarageAidIcon(R.drawable.ui_phone,modifier=Modifier.size(16.dp));Text("Files stay on your phone. Sending is a separate action.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
        Row(Modifier.fillMaxWidth().padding(horizontal=24.dp,vertical=12.dp),horizontalArrangement=Arrangement.End){var menu by remember{mutableStateOf(false)};Box { Button(onClick={menu=true},enabled=state.running&&state.mode==ListeningMode.AWAKE,shape=RoundedCornerShape(16.dp),modifier=Modifier.heightIn(min=56.dp)){GarageAidIcon(R.drawable.ui_photo);Spacer(Modifier.width(12.dp));Text("Capture")};DropdownMenu(menu,{menu=false}){DropdownMenuItem({Text("Photo · «${state.helperName}, photo»")},{menu=false;onCapture(false)});DropdownMenuItem({Text("Video · «${state.helperName}, video»")},{menu=false;onCapture(true)})} }}
    }
}
