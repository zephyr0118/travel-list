package com.example.tripexecutor.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.json.*
import java.time.*
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.exp
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput

import androidx.compose.animation.core.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.distinctUntilChanged

val types=ItemType.entries.zip(listOf("景点","美食","住宿","车船","市内交通","购物","活动","休息","机动","笔记")).toMap()
fun ItemEntity.progress()=when(status) {
    ItemStatus.PLANNED -> "计划"
    ItemStatus.ACTIVE -> if(arrivedAt!=null) "已到达" else "进行中"
    ItemStatus.COMPLETED -> "已完成"
    ItemStatus.SKIPPED -> "已跳过"
}
internal fun ItemEntity.arrival()=sourceType?.substringAfter("｜抵达","").orEmpty().trim()

@Composable fun DayTab(label:String,on:Boolean,select:()->Unit) {
    Column(Modifier.semantics { selected=on }.clickable(onClick=select).padding(horizontal=11.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        Box(Modifier.heightIn(min=48.dp),contentAlignment=Alignment.Center) {
            Text(label,fontSize=15.sp,fontWeight=if(on)FontWeight.SemiBold else FontWeight.Normal,color=if(on)Ink else Sub)
        }
        Box(Modifier.size(26.dp,3.dp).background(if(on)Blue else Color.Transparent,CircleShape))
    }
}
@Composable fun Node(n:Int,selected:Boolean=true,done:Boolean=false){
    Box(Modifier.size(23.dp).background(if(done)Color(0xff007a6b) else if(selected)Blue else Tint,CircleShape),contentAlignment=Alignment.Center){
        if(done) Icon(Icons.Rounded.Check,"已完成",Modifier.size(16.dp),Color.White)
        else Head(n.toString(),12,if(selected)C.onPrimary else Sub)
    }
}

private const val POOL=":unscheduled:"
private data class TimelineEntry(val key:String,val group:String,val day:DayEntity?,
    val stop:ItemEntity?=null,val next:ItemEntity?=null,val previousStay:ItemEntity?=null,val add:Boolean=false,
    val context:StopContext=StopContext())
private fun Book.entries(closed:List<String>):List<TimelineEntry> = buildList {
    // Book.on already holds the stable per-day ordering for this snapshot.
    // Collapsing a day should not group and sort the entire trip again.
    val contexts = if (items.any { it.dayId != null && it.type == ItemType.HOTEL })
        route.stopContexts() else emptyMap()
    var stay:ItemEntity?=null
    for(day in days+listOf(null)){
        val key=day?.id ?: POOL
        val rows=this@entries.on(day?.id)
        add(TimelineEntry("header/$key",key,day,previousStay=stay.takeIf{day!=null && key !in closed}))
        if(key !in closed){
            rows.forEachIndexed{i,s->add(TimelineEntry("item/${s.id}",key,day,s,rows.getOrNull(i+1),context=contexts[s.id] ?: StopContext()))}
            add(TimelineEntry("add/$key",key,day,add=true))
        }
        stay=rows.lastOrNull{it.type==ItemType.HOTEL && it.nights!=null && it.nights>0 && it.status!=ItemStatus.SKIPPED}
    }
}

// A critically damped entrance. Only the sheet translates: its map is
// already framed on the selected stop, and the rows below never relayout.
private val detailEase=Easing { fraction ->
    val t=9f*fraction
    ((1f-(1f+t)*exp(-t))/(1f-10f*exp(-9f))).coerceIn(0f,1f)
}

// Long pulls from an outer stop get a small margin past the midpoint.
// This also covers dropped final move events during a cold map draw. Short
// drags still choose the closest anchor, and a reversal respects the finger.
internal fun settleDock(anchors:List<Float>,origin:Float,value:Float,projected:Float):Int {
    val last=anchors.lastIndex
    val range=anchors[last]-anchors[0]
    if(range>0) {
        val travel=(value-origin)/range
        if(travel<=-.70f && projected<=value)return 0
        if(travel>= .70f && projected>=value)return last
    }
    return anchors.indices.minByOrNull { kotlin.math.abs(anchors[it]-projected) } ?: 0
}

// A grip updates its rendered position synchronously. Only a settled anchor
// animates. Keeping gesture and display coordinates in separate async channels
// used to leave the compact cards at the top after closing a place.
@Stable private class SheetPosition(initial:Float) {
    private var origin=initial
    fun destination(anchors:List<Float>,velocity:Float):Int {
        val release=value+(velocity*.09f).coerceIn(-130f,130f)
        return settleDock(anchors,origin,value,release)
    }
    var value by mutableFloatStateOf(initial)
        private set
    var dragging by mutableStateOf(false)
        private set
    var release by mutableIntStateOf(0)
        private set

    fun move(delta:Float,low:Float,high:Float):Float {
        val before=value
        val after=(before+delta).coerceIn(low,high)
        if(after!=before) {
            if(!dragging)origin=before
            dragging=true
            value=after
        }
        return after-before
    }
    fun stop(){
        dragging=false
        release++
    }
    suspend fun settle(end:Float) {
        if(dragging || value==end)return
        val atRelease=release
        animate(value,end,animationSpec=tween(235,easing=FastOutSlowInEasing)){v,_ ->
            if(!dragging && atRelease==release)value=v
        }
    }
}

/** Screen insets are physical pixels. A schedule embedded in a shorter
 * pane may clear the navigation bar entirely. Reserve only the overlap
 * before converting it to this pane's density, including in split view. */
internal fun navigationOverlap(windowHeight: Int, contentBottom: Int, bar: Int): Int {
    val inset = bar.coerceAtLeast(0)
    if (windowHeight <= 0) return inset
    return (inset - (windowHeight - contentBottom).coerceAtLeast(0)).coerceAtLeast(0)
}

// A list may occupy only a pane of the window. Share the existing sheet
// constraints instead of subcomposing a BoxWithConstraints for every stop.
private val LocalJourneyWidth = staticCompositionLocalOf { Dp.Unspecified }

@Composable internal fun journeyWidth(): Dp {
    val pane = LocalJourneyWidth.current
    if (pane.isSpecified) return pane
    // Standalone guides and transfer dialogs have their own window.
    val px = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) { px.toDp() }
}

@Composable private fun JourneyBody(
    width: Dp, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(LocalJourneyWidth provides width) {
        Column(modifier, content = content)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable fun Schedule(vm:MainViewModel,b:Book) {
    TraceJourneyPass("schedule")
    if(b.days.isEmpty()){Sheet{ Gap(34);Action("返回"){vm.back()};Menu("添加第一天"){vm.edit("day")} };return }
    val scope=rememberCoroutineScope()
    val canUndo by remember(b.trip.id){vm.db.dao().canUndo(b.trip.id,false)}.collectAsState(false)
    var overview by rememberSaveable {mutableStateOf(false)}
    var detail by rememberSaveable {mutableStateOf(false)}
    var reorder by rememberSaveable {mutableStateOf(false)}
    var collapsed by rememberSaveable {mutableStateOf(emptyList<String>())}
    var oldDay by rememberSaveable {mutableStateOf<String?>(null)}
    var oldFocus by rememberSaveable {mutableStateOf<String?>(null)}
    var selectedDay by rememberSaveable {mutableStateOf(b.day(vm.dayId)?.id ?: b.days.first().id)}
    val dayKey=if(selectedDay==POOL || b.day(selectedDay)!=null) selectedDay else b.days.first().id
    var noteId by rememberSaveable {mutableStateOf<String?>(null)}
    var legId by rememberSaveable {mutableStateOf<String?>(null)}
    var moreId by rememberSaveable {mutableStateOf<String?>(null)}
    var photoStop by rememberSaveable(b.trip.id) { mutableStateOf<String?>(null) }
    var photoIndex by rememberSaveable(b.trip.id) { mutableIntStateOf(0) }
    var photoUris by rememberSaveable(b.trip.id) { mutableStateOf(emptyList<String>()) }
    // Update the inline strip only once when the full-screen viewer closes.
    // Swipes in the viewer must not recompose all visible schedule rows.
    var returnedTo by rememberSaveable(b.trip.id) { mutableStateOf<String?>(null) }
    var returnedPhoto by rememberSaveable(b.trip.id) { mutableStateOf<String?>(null) }
    val articles = rememberSaveableStateHolder()
    var trail by rememberSaveable(b.trip.id) { mutableStateOf(emptyList<String>()) }
    var trailHeights by rememberSaveable(b.trip.id) { mutableStateOf(emptyList<Int>()) }
    var mapReturn by rememberSaveable(b.trip.id) { mutableIntStateOf(-1) }
    var adding by rememberSaveable{mutableStateOf<String?>(null)}
    var tools by remember {mutableStateOf(false)}
    var layers by remember {mutableStateOf(false)}
    var orderPick by rememberSaveable {mutableStateOf<String?>(null)}
    var dock by rememberSaveable {mutableIntStateOf(0)}
    var previousDock by rememberSaveable {mutableIntStateOf(0)}
    var lastAnchor by rememberSaveable{mutableIntStateOf(-1)}
    val dayId=dayKey.takeUnless{it==POOL}
    val selected=b.stop(vm.focus)
    val mapDay=if(detail)selected?.dayId else dayId
    val allMap=overview && !detail
    val stops=remember(b,mapDay,allMap){if(allMap)b.route else b.on(mapDay)}
    val numbers=remember(b){b.items.sortedBy{it.sortOrder}.stationNumbers()}
    val entries=remember(b,collapsed){b.entries(collapsed)}
    val scroll=rememberLazyListState()
    val gesture = remember(reorder, b.trip.id) { StopDrag() }
    val summary=rememberLazyListState()
    val streams=rememberSaveableStateHolder()
    val list=if(overview) summary else scroll
    val positions=rememberSaveable {hashMapOf<String,String>()}
    val offsets=rememberSaveable {hashMapOf<String,Int>()}
    var tabHeight by remember {mutableIntStateOf(0)}
    var jumping by remember {mutableStateOf(false)}
    var moveJob by remember {mutableStateOf<Job?>(null)}
    val cameras=rememberSaveableStateHolder()
    val poolDay=remember(b.trip.id){DayEntity(POOL,b.trip.id,0,sortOrder=0)}
    fun rememberDay(){
        if(overview)return
        // A sticky date rail can conceal a complete preceding station. Only
        // remember the first row actually visible below it, by stable key.
        val top = scroll.layoutInfo.visibleItemsInfo.firstOrNull {
            it.index >= 2 && it.offset + it.size > tabHeight + 3
        } ?: return
        val row = entries.getOrNull(top.index - 2) ?: return
        if (row.group == dayKey && row.key == top.key) {
            positions[dayKey] = row.key
            offsets[dayKey] = -top.offset
        }
    }
    fun goTo(id:String?,target:String?=null,restore:Boolean=true){
        val k=id ?: POOL
        rememberDay()
        moveJob?.cancel()
        jumping=true
        selectedDay=k
        val fromOverview = overview
        overview=false
        vm.select(id,target)
        if(k in collapsed)collapsed=collapsed-k
        val dest=if(target!=null)"item/$target" else if(restore)positions[k] else null
        val rows=if(k in collapsed || entries.none{it.group==k && it.add})b.entries(collapsed) else entries
        val saved=rows.indexOfFirst{it.group==k && it.key==dest}
        val idx=if(saved<0)rows.indexOfFirst{it.group==k && it.stop==null} else saved
        val destination = (idx + 2).coerceAtLeast(0)
        val offset = if (saved >= 0 && target == null) offsets[k] ?: 0 else -tabHeight
        // The outgoing overview has one tall summary item. Do not perform
        // a synchronous scroll against that item's layout. Ask the day list
        // to apply the destination as soon as it is measured again.
        if (fromOverview) scroll.requestScrollToItem(destination, offset)
        moveJob = scope.launch {
            try {
                withFrameNanos {}
                if (!fromOverview) scroll.scrollToItem(destination, offset)
                withFrameNanos {}
            } finally { if (isActive) jumping = false }
        }
    }
    fun show(s:ItemEntity) {
        if(b.stop(s.id)==null)return
        if(s.face()==StopFace.NOTE && s.attachments().isEmpty() && s.sourceVisit==null) {noteId=s.id;return}
        if (!detail) {
            previousDock = dock
            oldDay = dayId
            oldFocus = vm.focus
            trail = emptyList()
            trailHeights = emptyList()
        } else if (selected != null && selected.id != s.id) {
            trail = (trail + selected.id).takeLast(12)
            trailHeights = (trailHeights + dock).takeLast(12)
        }
        mapReturn = -1
        vm.select(s.dayId, s.id)
        detail = true
        dock = 1
    }
    fun hide(){
        val mapSelection=selected?.takeIf { previousDock==2 && !overview && it.dayId==oldDay }?.id
        detail=false;dock=previousDock;mapReturn=-1
        vm.select(oldDay,mapSelection ?: oldFocus?.takeIf{b.stop(it)!=null})
    }
    fun finishEdit(){reorder=false;orderPick=null}
    fun close() {
        when {
            detail && mapReturn >= 0 && dock == 2 -> {
                dock = mapReturn
                mapReturn = -1
            }
            detail && trail.isNotEmpty() -> {
                val previous = b.stop(trail.last())
                val level = trailHeights.lastOrNull() ?: 1
                trail = trail.dropLast(1)
                trailHeights = trailHeights.dropLast(1)
                if (previous == null) hide() else {
                    vm.select(previous.dayId, previous.id)
                    dock = level
                }
            }
            detail -> hide()
            reorder -> finishEdit()
            dock == 2 -> dock = 1
            else -> vm.back()
        }
    }
    fun beginAdd(id:String?) {adding=id ?: POOL}
    fun tab(id:String?){
        if(dock==2){
            selectedDay=id ?: POOL;overview=false;vm.select(id,null)
        }else goTo(id,restore=(id ?: POOL)!=dayKey || overview)
    }
    fun all(){
        if(overview){scope.launch{summary.animateScrollToItem(0)};return}
        rememberDay();overview=true;reorder=false;vm.select(dayId,null)
    }
    fun editOrder(){
        if(overview)goTo(dayId)
        reorder=true;dock=0
    }
    LaunchedEffect(vm.anchor,b.trip.id) {
        if(lastAnchor!=vm.anchor){
            val initial=lastAnchor==-1
            lastAnchor=vm.anchor
            val dest=selected?.dayId ?: b.day(vm.dayId)?.id ?: b.days.first().id
            if(!initial || dest!=b.days.first().id || selected!=null){
                detail=false;dock=0;reorder=false
                goTo(dest,selected?.id,false)
            }else vm.select(dest)
        }
    }
    LaunchedEffect(vm.openMap){
        if(vm.openMap){detail=false;overview=false;dock=2;selectedDay=vm.dayId ?: dayKey;vm.openMap=false}
    }
    LaunchedEffect(detail,selected){if(detail && selected==null) hide()}
    LaunchedEffect(entries,overview,detail,dock,tabHeight) {
        if(overview || detail || dock==2)return@LaunchedEffect
        snapshotFlow {
            val cut=tabHeight+3
            val top=scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.index>=2 && it.offset+it.size>cut }
            top?.let { entries.getOrNull(it.index-2)?.group }
        }.distinctUntilChanged().collect{key->
            if(key!=null && selectedDay!=key && !jumping && scroll.isScrollInProgress) {
                selectedDay=key;vm.select(key.takeUnless{it==POOL})
            }
        }
    }
    BackHandler {close()}
    val windowHeight = LocalWindowInfo.current.containerSize.height
    var contentBottom by remember(windowHeight) { mutableIntStateOf(windowHeight) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Tint).onGloballyPositioned { bounds ->
        contentBottom = (bounds.positionInWindow().y + bounds.size.height).roundToInt()
    }) {
        val density=LocalDensity.current
        val topInset=with(density){WindowInsets.statusBars.getTop(this).toDp()}.coerceAtLeast(40.dp)
        val bottom = with(density) {
            navigationOverlap(windowHeight, contentBottom, WindowInsets.navigationBars.getBottom(this)).toDp()
        }
        val full=maxHeight.value
        val landscape=full<510
        val sides=if(landscape)WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).asPaddingValues()
            else PaddingValues(0.dp)
        val sideClearance=if(landscape)Modifier.padding(sides) else Modifier
        val available=maxWidth-sides.calculateLeftPadding(LocalLayoutDirection.current)-
            sides.calculateRightPadding(LocalLayoutDirection.current)
        val space=dayDockSpace(full,available.value,bottom.value,density.fontScale)
        val upper=if(detail) topInset.value else topInset.value+if(landscape)42 else 64
        val lower=when{
            detail->full - maxOf(152f, 110f + bottom.value + 21f * density.fontScale)
            overview->full-(76f+bottom.value.coerceAtLeast(0f))
            else->space.lower
        }.coerceAtLeast(upper)
        // Keep the first actionable lines visible even when the device rotates
        // under an open article or the system font is set to twice its size.
        val readingRoom = bottom.value + 256f + (density.fontScale - 1f).coerceAtLeast(0f) * 96f
        val middle=if (detail) minOf(full * .40f, full - readingRoom).coerceIn(upper, lower)
            else (full * .41f).coerceIn(upper, lower)
        val anchors = remember(upper, middle, lower) { listOf(upper, middle, lower) }
        val target=if(reorder)upper else anchors[dock]
        val position=remember(detail,reorder,upper,middle,lower){SheetPosition(target)}
        LaunchedEffect(position,target,position.dragging,position.release){position.settle(target)}
        // A freshly composed detail map must not initialize its sheet at the
        // final position. Animate only the rendering layer, never the list size.
        val entrance=if(detail)remember{Animatable(0f)} else null
        if(entrance!=null)LaunchedEffect(entrance) {
            entrance.animateTo(1f,tween(410,easing=detailEase))
        }
        val h=position.value.roundToInt().coerceIn(1,full.toInt().coerceAtLeast(1))
        val compact=!detail && !reorder && dock==2
        val sideTools = landscape && available >= 520.dp && !reorder && !compact
        val sideMargin = if (landscape || compact) 0.dp else ((available - 620.dp) / 2).coerceAtLeast(0.dp)
        val scale=density.density
        val drag=remember(position,scale) {
            { pixels:Float -> position.move(pixels/scale,upper,lower)*scale }
        }
        // A reference to a captured local function may still point at the
        // pre-detail position. Bind the current holder to each gesture.
        val settleLatest by rememberUpdatedState<(Float)->Unit> { velocity ->
            val old=dock
            dock=position.destination(anchors,velocity/scale)
            if(old==2 && dock!=2 && !overview && !detail) goTo(dayId,vm.focus)
            position.stop()
        }
        val nested=remember(position,dock,scale){
            object:NestedScrollConnection{
                override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset{
                    if(!reorder && available.y<0 && source==NestedScrollSource.UserInput &&
                        (detail || dock!=0 || position.dragging))return Offset(0f,drag(available.y))
                    return Offset.Zero
                }
                override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
                    if(!reorder && available.y>0 && source==NestedScrollSource.UserInput)return Offset(0f,drag(available.y))
                    return Offset.Zero
                }
                override suspend fun onPreFling(available:Velocity):Velocity {
                    if(position.dragging) {settleLatest(available.y);return available}
                    return Velocity.Zero
                }
            }
        }
        // Give the title and the grip independent gesture lifecycles. Removing
        // the title when closing details must not cancel the next grip drag.
        val gripState=remember(position,scale) { DraggableState { drag(it) } }
        val mapId=when{detail->"poi/$mapDay";overview->"all";else->dayKey}
        // Only the clipping edge moves with a day drawer. Keep the measured
        // map canvas stable so a one-pixel pull cannot restart its regional
        // renderer or move a panned camera. The exposed height still drives
        // controls, projection and touch coverage. Details have a separate
        // full-screen map for their entry transition.
        val mapFrame = when {
            detail -> Modifier.height(maxHeight)
            overview -> Modifier.height((h + 18).dp)
            else -> Modifier.height((h + 18).dp).clipToBounds()
                .wrapContentHeight(Alignment.Top, unbounded = true)
                .height((lower.roundToInt() + 18).dp.coerceAtMost(maxHeight))
        }
        Box(Modifier.fillMaxWidth().then(sideClearance).then(mapFrame)) {
            key(b.trip.id,mapId) {
                cameras.SaveableStateProvider(b.trip.id+"/"+mapId){
                    World(vm,b,stops,h,mapId,showLayers=layers,onLayersClosed={layers=false},
                        layoutHeight=if(landscape)full else null,drawerSettled=!position.dragging && kotlin.math.abs(position.value-target)<.51f) {s->
                        if(overview && !detail)tab(s.dayId) else show(s)
                    }
                }
            }
        }
        // Keep system icons and trip controls legible above geographic labels.
        val veil=if(reorder).90f else if(h<=upper+4).79f else .50f
        val surface = paper
        val shade = remember(surface, detail, veil) {
            Brush.verticalGradient(listOf(surface.copy(if (detail) .44f else veil),
                surface.copy(if (detail) 0f else veil * .9f), surface.copy(if (detail) 0f else veil * .68f),
                surface.copy(if (detail) 0f else veil * .42f), Color.Transparent))
        }
        Box(Modifier.fillMaxWidth().height(topInset+if(landscape)42.dp else 64.dp)
            .background(shade)) {
        if(!detail)Row(Modifier.fillMaxWidth().then(sideClearance).padding(top=topInset,start=4.dp,end=8.dp)
            .height(if(landscape)42.dp else 64.dp),verticalAlignment=Alignment.CenterVertically){
            if(reorder){
                Space(12);Head("调整顺序",20)
                Spacer(Modifier.weight(1f))
                TripCapsule("完成",icon=null,black=true,modifier=Modifier.widthIn(min=60.dp),height=36,perform=::finishEdit); Space(8)
            }else{
                IconButton(onClick={vm.back()}){Icon(Icons.Outlined.KeyboardArrowLeft,"返回",Modifier.size(32.dp),coal)}
                Spacer(Modifier.weight(1f))
                IconButton(onClick={vm.go("票宿")}){Icon(Icons.Outlined.ConfirmationNumber,"票宿",Modifier.offset(x=3.dp).size(23.dp).rotate(-26f),coal)}
                IconButton(onClick={tools=true}){
                    Box(contentAlignment=Alignment.Center) {
                        Icon(Icons.Outlined.Hexagon,"行程工具",Modifier.size(25.dp),coal)
                        Icon(Icons.Outlined.Circle,null,Modifier.size(9.dp),coal)
                    }
                }
            }
        }
        }
        val sheetShape = remember(compact) {
            val radius = if (compact) 32.dp else 24.dp
            RoundedCornerShape(topStart = radius, topEnd = radius)
        }
        JourneyBody(available - sideMargin * 2, Modifier.padding(top=h.dp).fillMaxSize()
            // Translation, clipping and the shadow share one render node.
            .graphicsLayer {
                translationY = size.height * (1f - (entrance?.value ?: 1f))
                shape = sheetShape
                clip = true
                shadowElevation = 6.dp.toPx()
                spotShadowColor = Color.Black.copy(.13f)
            }
            .background(surface).then(sideClearance).padding(horizontal=sideMargin).nestedScroll(nested)){
            // A drag can start anywhere across the grip. Keep the separate
            // tap target near its visible centre so the expanded touch area
            // does not cover the map controls on the left and right.
            Box(Modifier.fillMaxWidth().height(24.dp)
                .draggable(gripState,Orientation.Vertical,enabled=!reorder,onDragStopped={settleLatest(it)}),
                contentAlignment=Alignment.Center) {
                val name = when { detail -> "详情抽屉"; overview -> "总览抽屉"; else -> "行程抽屉" }
                val next = if (dock == 0) 2 else dock - 1
                val alternate = 3 - dock - next
                fun label(index: Int) = when (index) {
                    0 -> "完全展开"
                    1 -> "展开一半"
                    else -> "收起并查看地图"
                }
                fun moveTo(index: Int) {
                    if (dock == 2 && !overview && !detail) goTo(dayId, vm.focus)
                    dock = index
                }
                val action = if (reorder) Modifier else Modifier.semantics {
                    contentDescription = name
                    stateDescription = when (dock) { 0 -> "已展开"; 1 -> "半展开"; else -> "已收起" }
                    customActions = listOf(CustomAccessibilityAction(label(alternate)) {
                        moveTo(alternate)
                        true
                    })
                }.clickable(role = Role.Button, onClickLabel = label(next)) { moveTo(next) }
                Box(Modifier.width(120.dp).fillMaxHeight().testTag("sheet-handle").then(action),
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(35.dp,3.dp).background(if(paper==Color.White)Color(0xffcccccc) else Sub,CircleShape))
                }
            }
            if(detail && selected!=null) {
                val inlineTools = sideTools && dock != 2
                Row(Modifier.fillMaxWidth().draggable(remember(position,scale){ DraggableState { drag(it) } },
                    Orientation.Vertical,onDragStopped={settleLatest(it)}).padding(start=20.dp,end=12.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Text(selected.title,Modifier.weight(1f).padding(top=7.dp,bottom=7.dp),
                        fontSize=if(h<=upper+3)22.sp else 24.sp,lineHeight=30.sp,
                        color=coal,fontWeight=FontWeight.Bold,maxLines=if(landscape || dock==2)1 else 3,overflow=TextOverflow.Ellipsis)
                    if (inlineTools) DetailActions(vm, b, selected, compact = true) { moreId = selected.id }
                    Box(Modifier.size(48.dp).clickable{hide()},contentAlignment=Alignment.Center){
                        Icon(Icons.Outlined.Close,"关闭详情",Modifier.size(20.dp),coal)
                    }
                }
                Box(Modifier.weight(1f).then(if (inlineTools) Modifier.navigationBarsPadding() else Modifier)) {
                    articles.SaveableStateProvider(selected.id) {
                        Guide(vm, b, true, showMap = {
                            if (dock != 2) mapReturn = dock
                            dock = 2
                        }, showNext = ::show)
                    }
                }
                if (dock == 2) {
                    TextButton(onClick = { dock = if (mapReturn >= 0) mapReturn else 1; mapReturn = -1 },
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding().heightIn(min = 48.dp)) {
                        Text("展开详情", color = journeyBlue)
                        Icon(Icons.Outlined.ExpandLess, null, tint = journeyBlue)
                    }
                } else if (!inlineTools) DetailActions(vm,b,selected) { moreId=selected.id }
            } else if(compact && landscape && !overview) {
                ShortDayDrawer(vm,b,dayId,stops,numbers,bottom,space.sideBySide,::tab,::all,::show){beginAdd(dayId)}
            } else if(compact) {
                DateRail(b.days,dayId,overview,{vm.edit("day")},::tab,::all)
                if(!overview)key(dayKey) {MapCards(vm,b,stops,numbers,::show){beginAdd(dayId)}}
            } else {
                val order=orderPick?.let{b.stop(it)}
                Box(Modifier.weight(1f).fillMaxWidth()) {
                // Isolate the overview and day item providers as well as their
                // scroll states. Returning from a deeply scrolled summary must
                // never carry its offset into a different day's first card.
                // Days need enough runway to place even the final group
                // under the date rail. The overview only needs clearance
                // for the actions; extra padding could hide its entire body.
                val tail = when {
                    !overview -> (full.dp - 145.dp).coerceAtLeast(130.dp)
                    sideTools -> 12.dp
                    else -> bottom + 80.dp
                }
                streams.SaveableStateProvider(if (overview) "summary" else "days") {
                    LazyColumn(Modifier.fillMaxSize().then(if (sideTools) Modifier.padding(end = 66.dp)
                        .navigationBarsPadding() else Modifier).testTag("journey-stream"),state=list,
                        contentPadding = PaddingValues(bottom = tail)) {
                        item("trip-name"){
                            if(!reorder)TripHeading(b.trip,b.days.size){vm.edit("trip",b.trip.id)}
                        }
                        stickyHeader(key="dates"){
                            Box(Modifier.onSizeChanged {tabHeight=it.height}.background(paper)
                                .padding(vertical=if(reorder)5.dp else 0.dp)){
                                DateRail(b.days,dayId,overview,{vm.edit("day")},::tab,::all){reorder || list.firstVisibleItemIndex>0}
                            }
                        }
                        if(overview)item("summary"){SummaryContent(vm,b){goTo(it,restore=false)}}
                        else items(entries,key={it.key},contentType={when {
                            it.add->"append";it.stop==null->"day";reorder->"edit";else->"place"
                        }}){entry->
                            val d=entry.day
                            val s=entry.stop
                            val k=entry.group
                            when {
                                entry.add->AppendRow(reorder){beginAdd(d?.id)}
                                s==null->GroupHeading(d,k in collapsed,entry.previousStay,{
                                    collapsed=if(k in collapsed)collapsed-k else collapsed+k
                                },{if(d!=null)vm.edit("day",d.id)},reorder)
                                else->Column(Modifier.fillMaxWidth().padding(horizontal=20.dp)){
                                    val n=numbers[s.id] ?: 0
                                    if(reorder)OrderRow(vm,b,s,n,order?.id==s.id,scroll,gesture,
                                        {orderPick=if(order?.id==s.id)null else s.id})
                                    else StopCard(s,b.trip,d ?: poolDay,n,vm.lastAuto.any{it.id==s.id},
                                        {show(s)},{noteId=s.id},{moreId=s.id},{uris,idx->
                                            photoUris = uris
                                            photoIndex = idx
                                            photoStop = s.id
                                            returnedTo = null
                                        },entry.context, if (returnedTo == s.id) returnedPhoto else null)
                                    val next=entry.next
                                    val from = when {
                                        next == null || d == null || next.status == ItemStatus.SKIPPED -> null
                                        s.status == ItemStatus.SKIPPED -> remember(b, next) { b.departureFor(next) }
                                        else -> s
                                    }
                                    if (next != null && d != null && from != null &&
                                        from.face() != StopFace.NOTE && next.face() != StopFace.NOTE)
                                        LegRow(vm,b,d,from,next,reorder){legId=next.id}
                                    else Gap(if(reorder)10 else if(next!=null)12 else 8)
                                }
                            }
                        }
                    }
                }
                if (reorder) OrderFeedback(gesture, tabHeight)
                if (sideTools) Box(Modifier.align(Alignment.CenterEnd)) {
                    SideTools(overview, { beginAdd(dayId) }, ::editOrder) {
                        vm.openAssistant(null, if (overview) "全程" else "当天")
                    }
                }
                }
                if (reorder && order != null) OrderTools(vm, b, order) { orderPick = null }
                if (!reorder && !sideTools) {
                    FloatingTools(overview, {beginAdd(dayId)}, ::editOrder,
                        scrolling = list.isScrollInProgress || position.dragging) {
                        vm.openAssistant(null, if (overview) "全程" else "当天")
                    }
                }
            }
        }
    }
    if(tools)TripTools(vm,b,canUndo,{tools=false},{if(dock==0)dock=1;layers=true})
    adding?.let {id-> AddPanel(vm,b,id.takeUnless{it==POOL}){adding=null} }
    b.stop(noteId)?.let {s->NotePanel(vm,b,s){noteId=null}}
    b.stop(moreId)?.let {s->StationTools(vm,b,s,{moreId=null},{noteId=s.id})}
    b.stop(legId)?.let {to->
        val from = remember(b, to) { b.departureFor(to) }
        if(from!=null)LegPanel(vm,b,from,to){legId=null} else LaunchedEffect(Unit){legId=null}
    }
    b.stop(photoStop)?.let { item ->
        val images = remember(item, photoUris) {
            val available = item.attachments().toSet()
            photoUris.filter { it in available }.map { Photo(it, "个人备注照片") }
        }
        PhotoViewer(images, photoIndex, onPage = { shown ->
            photoIndex = images.indexOf(shown).coerceAtLeast(0)
        }) {
            returnedTo = item.id
            returnedPhoto = images.getOrNull(photoIndex)?.uri
            photoStop = null
            photoUris = emptyList()
        }
    }
}
