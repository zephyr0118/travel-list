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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput

import androidx.compose.animation.core.*
import androidx.compose.ui.layout.onSizeChanged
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
    val stop:ItemEntity?=null,val next:ItemEntity?=null,val previousStay:ItemEntity?=null,val add:Boolean=false)
private fun Book.entries(closed:List<String>):List<TimelineEntry> = buildList {
    val grouped=items.groupBy{it.dayId}
    var stay:ItemEntity?=null
    for(day in days+listOf(null)){
        val key=day?.id ?: POOL
        val rows=grouped[day?.id].orEmpty().sortedBy{it.sortOrder}
        add(TimelineEntry("header/$key",key,day,previousStay=stay.takeIf{day!=null && key !in closed}))
        if(key !in closed){
            rows.forEachIndexed{i,s->add(TimelineEntry("item/${s.id}",key,day,s,rows.getOrNull(i+1)))}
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

@OptIn(ExperimentalFoundationApi::class)
@Composable fun Schedule(vm:MainViewModel,b:Book) {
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
    var photos by remember {mutableStateOf<Pair<List<Photo>,Int>?>(null)}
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
    val summary=rememberLazyListState()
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
        val top=entries.getOrNull(scroll.firstVisibleItemIndex-2)
        if(top?.group==dayKey){
            positions[dayKey]=top.key
            offsets[dayKey]=scroll.firstVisibleItemScrollOffset
        }
    }
    fun goTo(id:String?,target:String?=null,restore:Boolean=true){
        val k=id ?: POOL
        rememberDay()
        moveJob?.cancel()
        jumping=true
        selectedDay=k
        overview=false
        vm.select(id,target)
        if(k in collapsed)collapsed=collapsed-k
        val dest=if(target!=null)"item/$target" else if(restore)positions[k] else null
        val rows=if(k in collapsed || entries.none{it.group==k && it.add})b.entries(collapsed) else entries
        val saved=rows.indexOfFirst{it.group==k && it.key==dest}
        val idx=if(saved<0)rows.indexOfFirst{it.group==k && it.stop==null} else saved
        moveJob=scope.launch {
            try {
                withFrameNanos{}
                val offset=if(saved>=0 && target==null)offsets[k] ?: 0 else -tabHeight
                scroll.scrollToItem((idx+2).coerceAtLeast(0),offset)
                withFrameNanos{}
            } finally { if(isActive)jumping=false }
        }
    }
    fun show(s:ItemEntity) {
        if(b.stop(s.id)==null)return
        if(s.face()==StopFace.NOTE && s.attachments().isEmpty() && s.sourceVisit==null) {noteId=s.id;return}
        if(!detail){previousDock=dock;oldDay=dayId;oldFocus=vm.focus}
        vm.select(s.dayId,s.id)
        detail=true;dock=1
    }
    fun hide(){
        val mapSelection=selected?.takeIf { previousDock==2 && !overview && it.dayId==oldDay }?.id
        detail=false;dock=previousDock
        vm.select(oldDay,mapSelection ?: oldFocus?.takeIf{b.stop(it)!=null})
    }
    fun finishEdit(){reorder=false;orderPick=null}
    fun close(){when{detail->hide();reorder->finishEdit();dock==2->dock=1;else->vm.back()}}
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
    BoxWithConstraints(Modifier.fillMaxSize().background(Tint)) {
        val density=LocalDensity.current
        val topInset=with(density){WindowInsets.statusBars.getTop(this).toDp()}.coerceAtLeast(40.dp)
        val bottom=with(density){WindowInsets.navigationBars.getBottom(this).toDp()}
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
            detail->full-152f
            overview->full-(76f+bottom.value.coerceAtLeast(0f))
            else->space.lower
        }.coerceAtLeast(upper)
        val middle=(full*if(detail).40f else .41f).coerceIn(upper,lower)
        val anchors=listOf(upper,middle,lower)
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
        // Keep the subcomposition slot stable across day, map and detail changes.
        Box(Modifier.fillMaxWidth().then(sideClearance).height(if(detail)maxHeight else (h+18).dp)) {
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
        Box(Modifier.fillMaxWidth().height(topInset+if(landscape)42.dp else 64.dp)
            .background(Brush.verticalGradient(listOf(paper.copy(if(detail).44f else veil),
                paper.copy(if(detail)0f else veil*.9f),paper.copy(if(detail)0f else veil*.68f),
                paper.copy(if(detail)0f else veil*.42f),Color.Transparent)))) {
        if(!detail)Row(Modifier.fillMaxWidth().then(sideClearance).padding(top=topInset,start=4.dp,end=8.dp)
            .height(if(landscape)42.dp else 64.dp),verticalAlignment=Alignment.CenterVertically){
            if(reorder){
                Space(12);Head("选择地点",20)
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
        val shape=RoundedCornerShape(topStart=if(compact)32.dp else 24.dp,topEnd=if(compact)32.dp else 24.dp)
        Column(Modifier.padding(top=h.dp).fillMaxSize()
            .graphicsLayer { translationY=size.height*(1f-(entrance?.value ?: 1f)) }
            .shadow(6.dp,shape,spotColor=Color.Black.copy(.13f))
            .background(paper).then(sideClearance).nestedScroll(nested)){
            Box(Modifier.fillMaxWidth().height(24.dp).testTag("sheet-handle")
                .draggable(gripState,Orientation.Vertical,enabled=!reorder,onDragStopped={settleLatest(it)})
                .clickable(enabled=!reorder,onClickLabel="调整抽屉高度"){
                    if(dock==2 && !overview && !detail)goTo(dayId,vm.focus)
                    dock=if(dock==0)2 else if(dock==2)1 else 0
                },contentAlignment=Alignment.Center){
                Box(Modifier.size(35.dp,3.dp).background(if(paper==Color.White)Color(0xffcccccc) else Sub,CircleShape))
            }
            if(detail && selected!=null) {
                Row(Modifier.fillMaxWidth().draggable(remember(position,scale){ DraggableState { drag(it) } },
                    Orientation.Vertical,onDragStopped={settleLatest(it)}).padding(start=24.dp,end=12.dp),
                    verticalAlignment=Alignment.Top){
                    Text(selected.title,Modifier.weight(1f).padding(top=7.dp,bottom=7.dp),
                        fontSize=if(h<=upper+3)20.sp else 24.sp,lineHeight=29.sp,
                        color=Ink,fontWeight=FontWeight.Medium,maxLines=if(landscape)1 else 3,overflow=TextOverflow.Ellipsis)
                    Box(Modifier.size(48.dp).clickable{hide()},contentAlignment=Alignment.TopCenter){
                        Icon(Icons.Outlined.Close,"关闭详情",Modifier.padding(top=3.dp).size(20.dp),coal)
                    }
                }
                Box(Modifier.weight(1f)) {key(selected.id){Guide(vm,b,true)}}
                DetailActions(vm,b,selected,{moreId=selected.id})
            } else if(compact && landscape && !overview) {
                ShortDayDrawer(vm,b,dayId,stops,numbers,bottom,space.sideBySide,::tab,::all,::show){beginAdd(dayId)}
            } else if(compact) {
                DateRail(b.days,dayId,overview,{vm.edit("day")},::tab,::all)
                if(!overview)key(dayKey) {MapCards(vm,b,stops,numbers,::show){beginAdd(dayId)}}
            } else {
                val order=orderPick?.let{b.stop(it)}
                LazyColumn(Modifier.fillMaxSize().testTag("journey-stream"),state=list,
                    contentPadding=PaddingValues(bottom=(full.dp-145.dp).coerceAtLeast(130.dp))) {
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
                                if(reorder)OrderRow(vm,b,s,n,order?.id==s.id,scroll,
                                    {orderPick=if(order?.id==s.id)null else s.id})
                                else StopCard(s,b.trip,d ?: poolDay,n,vm.lastAuto.any{it.id==s.id},
                                    {show(s)},{noteId=s.id},{moreId=s.id},{idx->
                                        photos=s.attachments().map {Photo(it,"个人备注照片")} to idx
                                    })
                                val next=entry.next
                                if(next!=null && d!=null && s.face()!=StopFace.NOTE && next.face()!=StopFace.NOTE)
                                    LegRow(vm,b,d,s,next,reorder){legId=next.id}
                                else Gap(if(reorder)10 else if(next!=null)12 else 8)
                            }
                        }
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).then(sideClearance)){
        if(!detail && !compact && !reorder){
            FloatingTools(overview,{beginAdd(dayId)},::editOrder){vm.openAssistant(null,if(overview)"全程" else "当天")}
        }
        }
        if(reorder)b.stop(orderPick)?.let { s->
            Box(Modifier.align(Alignment.BottomCenter)){OrderTools(vm,b,s){orderPick=null}}
        }
    }
    if(tools)TripTools(vm,b,canUndo,{tools=false},{if(dock==0)dock=1;layers=true})
    adding?.let {id-> AddPanel(vm,b,id.takeUnless{it==POOL}){adding=null} }
    b.stop(noteId)?.let {s->NotePanel(vm,b,s){noteId=null}}
    b.stop(moreId)?.let {s->StationTools(vm,b,s,{moreId=null},{noteId=s.id})}
    b.stop(legId)?.let {to->
        val rows=b.on(to.dayId)
        val from=rows.getOrNull(rows.indexOfFirst{it.id==to.id}-1)
        if(from!=null)LegPanel(vm,b,from,to){legId=null} else LaunchedEffect(Unit){legId=null}
    }
    photos?.let{ (images,idx)->PhotoViewer(images,idx){photos=null} }
}
