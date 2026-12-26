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
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput

val types=ItemType.entries.zip(listOf("景点","美食","住宿","车船","市内交通","购物","活动","休息","机动","笔记")).toMap()
fun ItemEntity.progress()=when(status) {
    ItemStatus.PLANNED -> "计划"
    ItemStatus.ACTIVE -> if(arrivedAt!=null) "已到达" else "进行中"
    ItemStatus.COMPLETED -> "已完成"
    ItemStatus.SKIPPED -> "已跳过"
}
private data class SegmentLabel(val mode:String?,val text:String,val late:Boolean)
internal fun ItemEntity.arrival()=sourceType?.substringAfter("｜抵达","").orEmpty().trim()
private fun Book.segmentLabel(s:ItemEntity,next:ItemEntity):SegmentLabel {
    val gap=gapTo(s,next)
    val slack=next.approach?.let{gap?.minus(next.requiredTravel())}
    val mode=next.arrival().substringBefore(" ").ifBlank{null}
    val distance=next.arrival().substringAfter("OSRM · ","").substringBefore("，").takeIf{it.endsWith(" 米")}
    val text=listOfNotNull(mode,distance,next.approach?.let{"预计 $it 分"},
        next.extraMinutes?.let{"缓冲 $it 分"} ?: "交通待核".takeIf{next.approach==null},
        slack?.let{if(it<0)"缺 ${-it} 分" else "余 $it 分"} ?: gap?.let{"间隔 $it 分"}).joinToString("  ·  ")
    return SegmentLabel(mode,text,(slack ?: gap ?: 0)<0)
}

@Composable fun Schedule(vm:MainViewModel,b:Book) {
    val weatherPrefs=remember{vm.context.getSharedPreferences("layers04",0)}
    var online by remember{mutableStateOf(vm.context.publicInfoEnabled())}
    DisposableEffect(weatherPrefs){
        val callback=android.content.SharedPreferences.OnSharedPreferenceChangeListener{p,_ ->online=vm.context.publicInfoEnabled()}
        weatherPrefs.registerOnSharedPreferenceChangeListener(callback)
        onDispose{weatherPrefs.unregisterOnSharedPreferenceChangeListener(callback)}
    }
    val canUndo by remember(b.trip.id){vm.db.dao().canUndo(b.trip.id,false)}.collectAsState(false)
    val day=b.day(vm.dayId) ?: b.days.firstOrNull()
    if(day==null) { Sheet { Action("返回"){vm.back()}; Menu("添加第一天"){vm.edit("day")} };return }
    LaunchedEffect(day.id) { if(vm.dayId!=day.id) vm.select(day.id) }
    var overview by rememberSaveable{mutableStateOf(false)}
    var detail by rememberSaveable{mutableStateOf(false)}
    var reorder by rememberSaveable(day.id){mutableStateOf(false)}
    var timing by remember { mutableStateOf<ItemEntity?>(null) }
    var leg by remember { mutableStateOf<ItemEntity?>(null) }
    var fraction by rememberSaveable{mutableFloatStateOf(.32f)}
    var restore by rememberSaveable{mutableFloatStateOf(.32f)}
    var oldDay by rememberSaveable{mutableStateOf<String?>(null)}
    var oldFocus by rememberSaveable{mutableStateOf<String?>(null)}
    val stops=remember(b,day,overview){if(overview)b.route else b.on(day.id)}
    val dayNumbers=remember(stops){stops.groupBy{it.dayId}.values.flatMap{rows->rows.mapIndexed{i,s->s.id to i+1}}.toMap()}
    val segments=remember(stops,b,overview){if(overview)emptyList() else stops.zipWithNext { from,to -> b.segmentLabel(from,to) }}
    val scroll=rememberLazyListState()
    val positions=rememberSaveable { hashMapOf<String,Int>() }
    val offsets=rememberSaveable { hashMapOf<String,Int>() }
    val app=LocalContext.current.applicationContext
    LaunchedEffect(stops,b.trip,app,overview){
        if(overview)return@LaunchedEffect
        snapshotFlow{scroll.firstVisibleItemIndex/4}.collectLatest{block->
            withContext(Dispatchers.Default){
                for(i in (block*4-2).coerceAtLeast(0) until minOf(stops.size,block*4+11)){
                    ensureActive()
                    val s=stops[i]
                    val cover=s.gallery(app,b.trip,b.day(s.dayId)?.primaryCity).firstOrNull()
                    val art=s.art(b.trip)
                    if(Album.peek("${cover?.uri ?: art.name}-false")==null)Album.load(app,art,false,cover?.uri)
                }
            }
        }
    }
    val dates=rememberLazyListState()
    var last by rememberSaveable { mutableIntStateOf(-1) }

    val task=rememberCoroutineScope()
    fun tab(d:DayEntity?){
        positions[if(overview)"all" else day.id]=scroll.firstVisibleItemIndex
        offsets[if(overview)"all" else day.id]=scroll.firstVisibleItemScrollOffset
        overview=d==null
        val list=if(d==null)b.route else b.on(d.id)
        val pos=(positions[d?.id ?: "all"] ?: 0).coerceIn(0,list.lastIndex.coerceAtLeast(0))
        vm.select(d?.id ?: b.days.first().id,null)
        task.launch{scroll.scrollToItem(pos,offsets[d?.id ?: "all"] ?: 0)}
        if(fraction>.5f)fraction=.32f
    }
    var dragging by remember{mutableStateOf(false)}
    val upper=if(detail).08f else .145f
    val lower=if(detail).70f else .82f
    fun settle(velocity:Float){
        val target=fraction+(velocity/10000f).coerceIn(-.24f,.24f)
        dragging=false
        fraction=when{target<(upper+.32f)/2->upper;target>(lower+.32f)/2->lower;else->.32f}
    }
    val visual by androidx.compose.animation.core.animateFloatAsState(if(reorder).105f else fraction,
        if(dragging)androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring(stiffness=520f,dampingRatio=.91f),label="面板高度")
    fun show(s:ItemEntity){
        if(!detail){restore=fraction;oldDay=day.id;oldFocus=vm.focus}
        vm.select(s.dayId,s.id);fraction=.32f;detail=true
    }
    fun hide(){
        detail=false;fraction=restore
        vm.select(oldDay,oldFocus)
    }
    LaunchedEffect(vm.openMap){if(vm.openMap){detail=false;overview=false;fraction=.6f;vm.openMap=false}}
    LaunchedEffect(vm.anchor,detail) {
        if(!detail && last!=vm.anchor){
            if(last>=0 && overview && vm.dayId!=null)overview=false
            val i=(if(overview)b.route else b.on(day.id)).indexOfFirst{it.id==vm.focus}
            if(i>=0)scroll.scrollToItem(i)
            last=vm.anchor
        }
    }
    LaunchedEffect(overview,day.id,detail){
        if(!detail)dates.scrollToItem(if(overview)0 else (day.dayIndex-2).coerceAtLeast(0))
    }
    fun move(i:Int,j:Int) {
        if(j !in stops.indices || i==j)return
        val a=stops[i]
        val rows=stops.subList(minOf(i,j),maxOf(i,j)+1)
        if(rows.any{it.dayId!=a.dayId || it.protected()}){vm.report("无法跨过锁定项，请先核对日期和车次");return}
        val slots=rows.map{it.sortOrder to it.startLocalTime}
        val ordered=rows.toMutableList().apply{remove(a);add(if(i<j)size else 0,a)}
        val ops=ordered.mapIndexed{k,x->Op("stop",x.id,mapOf(
            "sortOrder" to slots[k].first.toString(),"startLocalTime" to slots[k].second.orEmpty()))}
        vm.change(b,ops,true)
    }
    val active=stops.indexOfFirst { it.id==vm.focus }.coerceAtLeast(0)
    val chosen=stops.getOrNull(active)
    BackHandler(detail || reorder || fraction>.6f){when{detail->hide();reorder->reorder=false;else->fraction=.32f}}
    val small=LocalDensity.current.fontScale>1.18f || LocalConfiguration.current.screenWidthDp<340
    // Switching tabs need not resize the sheet. Give the map its own composition
    // identity, keeping the list, sheet and per-day camera outside that lifetime.
    val mapStops=if(detail)b.on(day.id) else stops
    val mapId=when {
        detail -> "poi/${day.id}"
        overview -> "all"
        else -> day.id
    }
    val cameras=rememberSaveableStateHolder()
    BoxWithConstraints(Modifier.fillMaxSize().background(Tint)) {
        val full=constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val h=(maxHeight.value*visual).toInt().coerceAtLeast(1)
        if(!reorder)key(b.trip.id,mapId){
            // Replace the render layer as well as the camera when switching days.
            // Reusing a same-sized clipped parent can retain the previous map.
            val fade=remember{androidx.compose.animation.core.Animatable(.86f)}
            LaunchedEffect(Unit){fade.animateTo(1f,androidx.compose.animation.core.tween(150))}
            Box(Modifier.height((h+16).dp).graphicsLayer{alpha=fade.value}){
                cameras.SaveableStateProvider(b.trip.id+"/"+mapId){
                    World(vm,b,mapStops,h,mapId){s->if(overview && !detail)tab(b.day(s.dayId)) else show(s)}
                }
            }
        }
        if(!detail || fraction>.1f)Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
            RoundIcon(Icons.Rounded.ArrowBack,"返回",C.surface,Ink,48){when{detail->hide();reorder->reorder=false;else->vm.back()}}
            Space(10)
            if(reorder)Head("编辑行程",18)
            Spacer(Modifier.weight(1f))
            if(!detail && !reorder){
                RoundIcon(Icons.Rounded.ConfirmationNumber,"票宿",C.surface,Ink,48){vm.go("票宿")}
                Space();RoundIcon(Icons.Rounded.Tune,"行程工具",C.surface,Ink,48){vm.go("总览")}
            }
        }
        fun drag(delta:Float):Float{
            val prev=fraction
            fraction=(prev+delta/full).coerceIn(upper,lower)
            dragging=true
            return (fraction-prev)*full
        }
        val nested=remember(full,detail,reorder){
            object:NestedScrollConnection{
                override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset{
                    if(!reorder && available.y<0 && fraction>upper+.001f && source==NestedScrollSource.UserInput)return Offset(0f,drag(available.y))
                    return Offset.Zero
                }
                override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
                    if(!reorder && available.y>0 && source==NestedScrollSource.UserInput)return Offset(0f,drag(available.y))
                    return Offset.Zero
                }
                override suspend fun onPreFling(available:Velocity):Velocity{
                    if(dragging){settle(available.y);return if(fraction<=upper && available.y<0)Velocity.Zero else available}
                    return Velocity.Zero
                }
            }
        }
        val shape=RoundedCornerShape(topStart=23.dp,topEnd=23.dp)
        val handle=Modifier.draggable(rememberDraggableState{drag(it)},Orientation.Vertical,enabled=!reorder,onDragStopped={settle(it)})
        val sheetStyle=if(android.os.Build.VERSION.SDK_INT<=28)
            Modifier.background(C.surface,shape) else Modifier.shadow(5.dp,shape).background(C.surface)
        Column(Modifier.padding(top=h.dp).fillMaxSize().then(sheetStyle).nestedScroll(nested)){
            Box(Modifier.fillMaxWidth().height(23.dp).then(handle).clickable{fraction=if(fraction>.5f).32f else if(fraction>.25f)upper else lower},contentAlignment=Alignment.Center){
                Box(Modifier.size(34.dp,4.dp).background(Sub.copy(.35f),CircleShape))
            }
            if(detail){
                val s=b.stop(vm.focus)
                if(s!=null){
                    Row(Modifier.fillMaxWidth().then(handle).padding(start=18.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(s.title,Modifier.weight(1f),fontSize=19.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                        IconButton(onClick={hide()}){Icon(Icons.Rounded.Close,"关闭详情")}
                    }
                    Box(Modifier.weight(1f)){key(s.id){Guide(vm,b,true)}}
                    Row(Modifier.fillMaxWidth().padding(6.dp),horizontalArrangement=Arrangement.SpaceEvenly){
                        Action("编辑",Icons.Rounded.Edit){vm.edit("stop",s.id)}
                        Action("导航",Icons.Rounded.NearMe){vm.navigate(s)}
                        Action("问 AI",Icons.Rounded.AutoAwesome,true){vm.openAssistant(s.id,"此项")}
                    }
                }else LaunchedEffect(Unit){hide()}
            }else{
            if(overview && !reorder && fraction<.62f)Column(Modifier.fillMaxWidth().then(handle).padding(horizontal=19.dp)){
                Text(b.trip.name,fontWeight=FontWeight.Bold,fontSize=21.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                Caption(b.trip.span())
                Caption(b.daysLabel())
            }
            LazyRow(state=dates,modifier=Modifier.fillMaxWidth(),contentPadding=PaddingValues(horizontal=7.dp)){
                item{DayTab("总览",overview){tab(null)}}
                items(b.days,key={it.id}){d->
                    DayTab(listOfNotNull("D${d.dayIndex}",d.primaryCity,d.date?.takeLast(5)?.replace("-",".")).joinToString("  "),!overview && d==day){tab(d)}
                }
            }
            Line()
            if(stops.isEmpty()){
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp)){
                    Head("第一站，去哪儿？");Gap()
                    Menu("从收藏挑选",icon=Icons.Rounded.BookmarkBorder){vm.go("收藏")}
                    Menu("从攻略添加",icon=Icons.Rounded.ContentPaste){vm.newWish(true,true)}
                }
            }else if(overview && !reorder){
                val summaryScroll=rememberLazyListState()
                LazyColumn(state=summaryScroll,modifier=Modifier.weight(1f),contentPadding=PaddingValues(horizontal=18.dp,vertical=8.dp)){
                    item{TravelHint(vm,b)}
                    items(b.days,key={it.id}){d->
                        val rows=remember(b,d){b.on(d.id)}
                        val cities=remember(rows){rows.mapNotNull{it.mapCity()}.distinct().joinToString(" → ").ifBlank{d.primaryCity.orEmpty()}}
                        val highlights=remember(rows){rows.filter{it.layout() in setOf(StopLayout.VISIT,StopLayout.EVENT)}.take(3).joinToString("  ·  "){it.title}}
                        val same=rows.filter{it.dateShift==null || it.dateShift==0}
                        Column(Modifier.fillMaxWidth().padding(vertical=6.dp).background(Tint,RoundedCornerShape(19.dp)).clip(RoundedCornerShape(19.dp)).clickable{tab(d)}.padding(15.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Badge("D${d.dayIndex}");Space()
                                Box(Modifier.weight(1f)){Head(dayLabel(d),16)}
                                Icon(Icons.Rounded.ChevronRight,null,tint=Sub)
                            }
                            if(cities.isNotBlank()){Gap(7);Head(cities,18)}
                            if(highlights.isNotEmpty()){Gap(5);Text(highlights,lineHeight=21.sp,fontSize=14.sp)}
                            Gap(7)
                            val hours=listOfNotNull(same.firstOrNull()?.startLocalTime,same.lastOrNull()?.finishLabel()).joinToString(" – ")
                            Caption(listOf(hours,"${rows.size} 段").filter{it.isNotBlank()}.joinToString("   ·   "))
                            rows.filter{it.service!=null && ((it.dateShift ?: 0)!=0 || it.finishLabel()?.startsWith("次日")==true)}.forEach{row->
                                Menu("跨夜   ${row.service}",row.title+"   "+row.dayLabel()+row.startLocalTime.orEmpty()+" → "+row.finishLabel().orEmpty()){show(row)}
                            }
                        }
                    }
                    item{Gap(18)}
                }
            }else LazyColumn(state=scroll,modifier=Modifier.weight(1f),contentPadding=PaddingValues(horizontal=16.dp,vertical=4.dp)){
                itemsIndexed(stops,key={_,s->s.id},contentType={_,s->s.type}){i,s->
                    val d=b.day(s.dayId) ?: day
                    val prev=stops.getOrNull(i-1)
                    val next=stops.getOrNull(i+1)
                    val v=remember(s){s.visit()}
                    var dy by remember{mutableFloatStateOf(0f)}
                    val n=if(overview)dayNumbers.getValue(s.id) else i+1
                    Column(Modifier.fillMaxWidth().then(if(reorder)Modifier.animateItem() else Modifier)){
                        if(!reorder && prev?.dayId!=d.id)Column(Modifier.fillMaxWidth().then(handle)){
                            if(online && d.date!=null && d.primaryCity!=null){
                                val weather by produceState<String?>(null,d,online){
                                    value=runCatching{PublicData.forecast(vm.context,d.primaryCity,LocalDate.parse(d.date))}.getOrNull()
                                }
                                weather?.let{Caption(it+" · Open-Meteo · 北京时间")}
                            }
                            if(overview)Head(dayLabel(d)+"  "+d.primaryCity.orEmpty(),18)
                        }
                        if(!reorder && s.section!=null && s.section!=prev?.section)Text(s.section,Modifier.padding(top=6.dp,bottom=5.dp),fontSize=14.sp,fontWeight=FontWeight.Medium,color=Blue)
                        val change=vm.lastAuto.firstOrNull{it.id==s.id}
                        if(change!=null)Caption("已调整  "+change.before?.str("startLocalTime")+" → "+s.startLocalTime+"  ·  "+s.durationMinutes+" 分",Blue)
                        if(!reorder)StopCard(s,b.trip,d,n,s.id==vm.focus || change!=null,{show(s)},{if(v!=null)show(s) else timing=s})
                        else Row(Modifier.fillMaxWidth().clickable{vm.select(d.id,s.id)}.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Caption("$n  ·  "+s.startLocalTime.orEmpty())
                                Head(s.title,16)
                            }
                            if(reorder)Icon(Icons.Rounded.DragIndicator,"长按换位",Modifier.size(48.dp).pointerInput(stops){
                                detectDragGesturesAfterLongPress(
                                    onDragStart={dy=scroll.layoutInfo.visibleItemsInfo.find{it.key==s.id}?.let{it.offset+it.size/2f} ?: it.y},
                                    onDragCancel={dy=0f},onDragEnd={
                                        val visible=scroll.layoutInfo.visibleItemsInfo
                                        val before=visible.firstOrNull{dy<it.offset+it.size/2f}
                                        val slot=before?.index ?: ((visible.lastOrNull()?.index ?: i)+1)
                                        move(i,(if(slot>i)slot-1 else slot).coerceIn(stops.indices))
                                        dy=0f
                                    }){c,o->
                                        c.consume();dy+=o.y
                                        val edge=44.dp.toPx()
                                        val info=scroll.layoutInfo
                                        if(dy<info.viewportStartOffset+edge)scroll.dispatchRawDelta(-edge/4)
                                        if(dy>info.viewportEndOffset-edge)scroll.dispatchRawDelta(edge/4)
                                    }
                            }.padding(10.dp))
                        }
                        if(next!=null && !reorder && s.dayId==next.dayId){
                            val segment=segments[i]
                            val gap=remember(s,next,b){b.gapTo(s,next)}
                            if((gap!=0L || next.approach!=null) && segment.text!="交通待核")Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{leg=next}.padding(start=67.dp),verticalAlignment=Alignment.CenterVertically){
                                Box(Modifier.size(2.dp,42.dp).background(Blue.copy(.25f)));Space(12)
                                Caption(if(v!=null && gap!=null && gap>0)"换乘或机动 $gap 分" else segment.text,if(segment.late)C.error else Sub)
                            }else Gap(8)
                        }
                    }
                }
            }
            if(fraction<.7f)Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceEvenly){
                if(reorder){
                    Action("上移",enabled=active>0){move(active,active-1)}
                    Action("下移",enabled=active<stops.lastIndex){move(active,active+1)}
                    Action("编辑"){chosen?.let{vm.edit("stop",it.id)}}
                    Action("完成",filled=true){reorder=false}
                }else{
                    Row(Modifier.weight(1f).background(Tint,Curve),horizontalArrangement=Arrangement.SpaceEvenly){
                        Action("添加",Icons.Rounded.Add){vm.edit("stop",seed=mapOf("dayId" to day.id))}
                        Action("编辑",Icons.Rounded.Edit){if(overview)tab(day);reorder=true}
                        if(canUndo && !small)IconButton(onClick={vm.undo()}){Icon(Icons.Rounded.Undo,"撤销")}
                    }
                    Space(10)
                    Row(Modifier.background(Blue,Curve).clip(Curve).clickable{vm.openAssistant(null,if(overview)"全程" else "当天")}.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Rounded.AutoAwesome,null,Modifier.size(18.dp),C.onPrimary);Space();Head("问 AI",14,C.onPrimary)
                    }
                }
            }
            }
        }
    }
    timing?.let{s->
        var time by remember{mutableStateOf(s.startLocalTime.orEmpty())}
        var mins by remember{mutableStateOf(s.durationMinutes?.toString().orEmpty())}
        AlertDialog(onDismissRequest={timing=null},title={Head(s.title)},text={Column{
            Field(time,"到达 HH:mm"){time=it};Gap();Field(mins,"停留分钟",numeric=true){mins=it}
            Strip{listOf(30,45,60,90).forEach{m->Action("$m 分"){mins=m.toString()}}}
        }},confirmButton={Action("预览调整",filled=true){vm.change(b,listOf(Op("stop",s.id,mapOf("startLocalTime" to time,"durationMinutes" to mins))),true);timing=null}},
            dismissButton={Action("更多编辑"){timing=null;vm.edit("stop",s.id)}})
    }
    leg?.let{s->
        val from=stops.getOrNull(stops.indexOf(s)-1)
        val a=from?.let{it.confirmedPoint(vm.context,b.day(it.dayId)?.primaryCity)}
        val z=s.confirmedPoint(vm.context,b.day(s.dayId)?.primaryCity)
        val task=rememberCoroutineScope()
        var mins by remember{mutableStateOf(s.approach?.toString().orEmpty())}
        var mode by remember(s.id){mutableStateOf(s.arrival().substringBefore(" ").takeIf{it in listOf("步行","骑行","驾车","公交")} ?: "步行")}
        var info by remember(s.id){mutableStateOf(s.arrival().substringAfter(" ","").takeIf{it.startsWith("OSRM · ")}.orEmpty())}
        var pending by remember{mutableStateOf(false)}
        AlertDialog(onDismissRequest={leg=null},title={Head("到 "+s.title)},text={Column(Modifier.verticalScroll(rememberScrollState())){
            Strip{listOf("步行","骑行","驾车","公交").forEach{m->DayTab(m,mode==m){if(!pending){mode=m;mins="";info=""}}}}
            Field(mins,"预计在路上几分钟",numeric=true){if(!pending){mins=it;info=""}}
            if(a!=null && z!=null && mode!="公交"){
                Caption("查询会发送两个地标的坐标至 routing.openstreetmap.de，路线按地标中心计算。")
                Action(if(pending)"查询中" else "查询${mode}路网",enabled=!pending){
                    pending=true
                    task.launch{
                        runCatching{vm.openAtlas.routes(a,z,mode)}.onSuccess{
                            mins=it.durationMinutes.toString()
                            info="OSRM · ${it.distanceMeters} 米，约 $mins 分钟"
                        }.onFailure{info="路网暂时不可用，请手动填写"}
                        pending=false
                    }
                }
                Caption(info)
            }else Caption(if(mode=="公交")"班次待查，请按实际出行填写" else "缺少 WGS84 坐标，先在地点详情核对。")
        }},confirmButton={Action("预览调整",filled=true,enabled=!pending){
            vm.change(b,listOf(Op("stop",s.id,mapOf("approach" to mins,"sourceType" to (s.sourceType.orEmpty().substringBefore("｜抵达")+"｜抵达"+mode+info.takeIf{it.startsWith("OSRM · ")}?.let{" $it"}.orEmpty())))),true)
            leg=null
        }},dismissButton={Action("导航"){vm.navigate(s,true)}})
    }
}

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
