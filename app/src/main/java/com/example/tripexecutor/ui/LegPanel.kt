package com.example.tripexecutor.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import java.time.*
import kotlinx.coroutines.*

internal fun legIcon(name:String?):ImageVector = when(name){
    "步行"->JourneyIcons.walk
    "骑行"->JourneyIcons.bike
    "公交","公共交通"->JourneyIcons.bus
    "驾车"->JourneyIcons.car
    "打车"->JourneyIcons.taxi
    else->Icons.Outlined.Schedule
}

@Composable internal fun LegRow(vm:MainViewModel,b:Book,d:DayEntity,from:ItemEntity,to:ItemEntity,
    edit:Boolean,open:()->Unit){
    val recheck = b.skippedOrigin(to)
    val route = if (recheck) null else rememberLeg(vm, from, to, from.city ?: d.primaryCity,
        to.city ?: d.primaryCity)?.takeIf { it.isNetworkRoute }
    val view = remember(from, to, d, route, b.trip.defaultTimezoneId, recheck) {
        b.connectionView(from, to, route?.mode, route?.distanceMeters, route?.durationMinutes)
    }
    val directions = if (edit || recheck) null else rememberPassage(vm, from, to, d)?.title
    val timing = remember(from, to, d, route, b.trip.defaultTimezoneId, recheck) {
        b.legTiming(from, to, route?.durationMinutes ?: b.plannedApproach(to))
    }
    LegConnection(from, to, timing, view, route != null, directions, edit, open, recheck)
}

private val legModes = listOf("步行","骑行","打车","驾车","公交")

internal fun initialLegSelection(initialMode:String?,saved:String?):String? =
    initialMode?.takeIf { it in legModes } ?: saved?.takeIf { it in legModes }

@Composable internal fun LegPanel(vm:MainViewModel,b:Book,from:ItemEntity,to:ItemEntity,
    initialMode:String?=null,close:()->Unit){
    val skipped = b.skippedOrigin(to)
    val compareOnly = skipped || (initialMode != null && b.departureFor(to)?.id != from.id)
    val target = remember(to, compareOnly) { if (compareOnly) to.withoutIncomingLeg() else to }
    // Dispose any in-progress edit for a previous pair before reusing a sheet.
    key(from.id, to.id, compareOnly) {
        LegPanelBody(vm, b, from, target, initialMode, skipped, compareOnly, close)
    }
}

@Composable private fun LegPanelBody(vm: MainViewModel, b: Book, from: ItemEntity, to: ItemEntity,
    initialMode: String?, skipped: Boolean, compareOnly: Boolean, close: () -> Unit) {
    val cityFrom=from.city ?: b.day(from.dayId)?.primaryCity
    val cityTo=to.city ?: b.day(to.dayId)?.primaryCity
    val route=if (compareOnly) null else rememberLeg(vm,from,to,cityFrom,cityTo)?.takeIf{it.isNetworkRoute}
    val revision=rememberLegRevision(from,to,cityFrom,cityTo)
    val indexed by CityAtlas.indexed.collectAsState()
    val points by key(from,to,cityFrom,cityTo,revision){produceState(LegOrigins(),indexed) {
        value=withContext(Dispatchers.Default) {
            val startCity=from.mapCity() ?: cityFrom
            val endCity=to.mapCity() ?: cityTo
            val sheets=loadForRoute(vm.context,listOf(startCity,endCity,to.ticketCity(to.boarding,cityTo)))
            val start=from.confirmedPoint(vm.context,startCity,sheets)
            val end=if(to.boarding!=null) to.boardingPoint(cityTo,sheets) else to.confirmedPoint(vm.context,endCity,sheets)
            LegOrigins(start,end,!from.isAreaMarker(vm.context,startCity,sheets) && from.datum!="示意",
                (to.boarding!=null || !to.isAreaMarker(vm.context,endCity,sheets)) && to.datum!="示意",
                from.dropoff ?: from.title,to.boarding ?: to.title)
        }
    }}
    var startAccess by remember(from.id,points.start){mutableStateOf<RoadAccess?>(null)}
    var endAccess by remember(to.id,points.end){mutableStateOf<RoadAccess?>(null)}
    val a=startAccess?.point ?: points.start
    val z=endAccess?.point ?: points.end
    val precise=(points.startPrecise || startAccess!=null) && (points.endPrecise || endAccess!=null)
    val alternative=startAccess!=null || endAccess!=null
    val picker=remember(points){mutableStateOf<Boolean?>(null)}
    // Never route a district or lake centroid as a boarding point. Let the
    // traveller choose an entrance, with name search still available in details.
    val chooseAccess=when{
        a==null || z==null || !a.canPlot() || !z.canPlot() -> null
        !points.startPrecise && startAccess==null -> true
        !points.endPrecise && endAccess==null -> false
        else -> null
    }
    val scope=rememberCoroutineScope()
    val wideText=LocalDensity.current.fontScale>1.3f || journeyWidth() < 312.dp
    val modes=legModes
    val saved=to.arrival().substringBefore(" ").takeIf{it in modes}
    var selected by rememberSaveable(from.id,to.id,initialMode){mutableStateOf(initialLegSelection(initialMode,saved))}
    val mode=selected ?: route?.mode ?: "步行"
    val profile=if(mode=="打车")"驾车" else mode
    var late by rememberSaveable(from.id,to.id){mutableIntStateOf(0)}
    var edit by rememberSaveable{mutableStateOf(false)}
    var expanded by rememberSaveable{mutableStateOf(false)}
    var disclosure by remember(a,z,profile){mutableStateOf(false)}
    var querying by remember(a,z,profile){mutableStateOf(false)}
    var error by remember(a,z,profile){mutableStateOf("")}
    var task by remember{mutableStateOf<Job?>(null)}
    DisposableEffect(a,z,profile) { onDispose { task?.cancel() } }
    var manual by rememberSaveable(from.id,to.id){mutableStateOf(to.approach?.toString().orEmpty())}
    val validPoint=a!=null && z!=null && a!=z && precise && a.canPlot() && z.canPlot()
    fun compare() {
        val start=startAccess?.let { from.copy(title=it.name,dropoff=null,address=null) } ?: from
        val end=endAccess?.let { to.copy(title=it.name,boarding=null,address=null) } ?: to
        close()
        vm.compareRoute(start,end,mode,a.takeIf{validPoint},z.takeIf{validPoint})
    }
    val roads by vm.openAtlas.roads.collectAsState()
    val profiles=listOf("步行","骑行","驾车")
    LaunchedEffect(a,z,validPoint) {
        if(validPoint)for(p in profiles)vm.openAtlas.suggest(RoadKey(a!!,z!!,p),false,false)
    }
    var expiry by remember { mutableLongStateOf(0L) }
    val known=remember(roads,a,z,validPoint,expiry){
        if(!validPoint)emptyMap() else profiles.mapNotNull{p->
            roads[RoadKey(a!!,z!!,p)]?.takeIf{!it.source.isRemoteRoad() ||
                System.currentTimeMillis()-it.checkedAt in 0L until 86_400_000L}?.let{p to it}
        }.toMap()
    }
    val nextExpiry = known.values.filter { it.source.isRemoteRoad() }.minOfOrNull { it.checkedAt + 86_400_000L }
    LaunchedEffect(nextExpiry) {
        if (nextExpiry != null) {
            delay((nextExpiry - System.currentTimeMillis()).coerceAtLeast(1L))
            expiry++
        }
    }
    val active=known[profile]
    // Keep a planner's mode-neutral estimate until a particular route is selected.
    // Opening the sheet alone must not reinterpret it as a walking estimate.
    val usePlan = selected == null && route == null && !alternative && to.approach != null
    val travel = if (usePlan) to.approach else active?.durationMinutes
        ?: to.approach?.takeIf { saved == mode && !alternative }
    val canQuery=validPoint && profile in profiles
    val chosenPassage = if (compareOnly || edit || alternative || disclosure) null else rememberPassage(vm, from, to, b.day(to.dayId))
    val loaded = points.startName != null || points.endName != null
    val straight = remember(a, z, validPoint) {
        if (validPoint) a!!.distanceTo(z!!).toInt().takeIf { it > 0 }?.let { legDistanceText(it) } else null
    }
    val timeline = remember(b, from, to, travel, late, alternative) {
        b.legTiming(from, to, travel, late, alternative)
    }
    val previous:(()->Unit)?=when {
        disclosure -> { {disclosure=false} }
        edit -> { {edit=false} }
        expanded -> { {expanded=false} }
        else -> null
    }
    Panel(close,leg=true,previous=previous){
        Row(Modifier.heightIn(min=40.dp),verticalAlignment=Alignment.CenterVertically){
            Text("交通信息", Modifier.weight(1f), color = coal, fontWeight = FontWeight.Bold,
                fontSize = if (wideText) 19.sp else 23.sp, lineHeight = 28.sp)
            Space(12)
            if (!compareOnly) TripCapsule(if(edit)"返回" else "偏好", if(wideText) null else Icons.Outlined.Tune,height=44){
                if(!querying){
                    if (!edit) manual = travel?.toString().orEmpty()
                    edit=!edit
                    disclosure=false
                }
            }
            Space(8)
            Box(Modifier.size(48.dp).background(chalk,CircleShape)
                .clickable(role=Role.Button,onClick=close),contentAlignment=Alignment.Center){
                Icon(Icons.Outlined.Check,"关闭交通信息",Modifier.size(19.dp),tint=coal)
            }
        }
        Gap(9)
        listOf("起" to from,"终" to to).forEach{(label,s)->
            Row(Modifier.padding(vertical=3.dp),verticalAlignment=Alignment.CenterVertically){
                Text(label,Modifier.background(if(paper==Color.White)Color(0xfff1f1f1) else Tint,CircleShape).padding(3.dp),fontSize=10.sp,lineHeight=12.sp,color=coal,fontWeight=FontWeight.SemiBold)
                Space(9)
                val name=if(label=="起")s.dropoff ?: s.title else s.boarding ?: s.title
                val chosen=if(label=="起")startAccess else endAccess
                val leaving=label=="起"
                val point=if(leaving)points.start else points.end
                val needsAccess=point?.canPlot()==true && chosen==null &&
                    !(if(leaving)points.startPrecise else points.endPrecise)
                Text(if(chosen==null)name else "$name · ${chosen.name}",Modifier.weight(1f),
                    fontSize=14.sp,lineHeight=19.sp,color=Sub)
                if(needsAccess && !edit && !disclosure) {
                    val action=if(leaving)"选出发点" else "选抵达点"
                    Space(6)
                    Row(Modifier.testTag(if(leaving)"leg-start-access" else "leg-end-access")
                        .clickable(enabled=!querying,role=Role.Button,onClickLabel=action){
                            expanded=true;picker.value=leaving
                        }.heightIn(min = 44.dp).padding(horizontal=4.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Text(action,color=Blue,fontSize=13.sp,lineHeight=19.sp)
                        Icon(Icons.Outlined.ChevronRight,null,Modifier.size(14.dp),tint=Blue)
                    }
                }
            }
        }
        if (compareOnly) {
            Gap(6)
            Caption(if (skipped) "中途有站已跳过，按当前两站重新查路，不改原安排" else
                "按选定的起点查路，不改原安排", journeyBlue)
        }
        if (chosenPassage != null && (chosenPassage.destinationName == null || mode == "步行")) {
            PassageNote(vm, chosenPassage) { gate ->
                // A name search in a map chooser. Never manufacture coordinates,
                // change the trip, or treat an area centroid as a real entrance.
                close()
                val start = chosenPassage.originName?.let { name ->
                    from.copy(title = name, address = null, boarding = null, dropoff = null)
                } ?: from
                vm.compareRoute(start, to.copy(title = gate, address = null, boarding = null), "步行", null, null)
            }
        }
        if (!edit && !disclosure && chooseAccess != null && chosenPassage == null) {
            Caption(if (chooseAccess) "先选离开的位置，再查到下一站的路线" else "先选抵达的位置，再查到入口的路线", journeyBlue)
        }
        val previewMinutes = if (edit) manual.toIntOrNull()?.takeIf { it in 0..10080 } else travel
        val source = when {
            edit -> "试算路程 "
            usePlan -> "计划路程 "
            active != null -> mode + " · 路网约 "
            else -> mode + " · 计划 "
        }
        TimingPreview(vm, b, from, to, previewMinutes, alternative, source, mode, late, { late = it }, close)
        if (!edit && !disclosure && straight != null && known.isEmpty() && travel == null) {
            Text("两点直线约 " + straight + "，实际路程待查", color = muted, fontSize = 13.sp, lineHeight = 19.sp,
                modifier = Modifier.padding(bottom = 9.dp))
        }
        if(!edit) {
            modes.forEachIndexed { index,name->
                if (index > 0) HorizontalDivider(color = hairline, thickness = .6.dp)
                val isOn = mode == name && !usePlan
                Row(Modifier.fillMaxWidth().testTag("leg-mode-" + name).heightIn(min = 52.dp)
                    .background(if (isOn) chalk else paper)
                    .selectable(selected=isOn,enabled=!querying,role=Role.RadioButton) {
                        selected=name;error="";expanded=false;disclosure=false
                    }.padding(horizontal=10.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Icon(legIcon(name),null,Modifier.size(21.dp),if(isOn) journeyBlue else muted)
                    Space(10)
                    val title=if(name=="公交")"公共交通" else name
                    val result=known[if(name=="打车")"驾车" else name]
                    val status=when {
                        isOn && !loaded -> "正在核对两端位置"
                        isOn && chooseAccess == false && name == "步行" &&
                            chosenPassage?.destinationName != null -> "按门名查步行路线"
                        isOn && chooseAccess != null -> if(chooseAccess)"起点只确定到区域" else "终点只确定到区域"
                        isOn && a != null && a == z -> "两地定位重合"
                        else -> legModeHint(name, loaded, chooseAccess != null, validPoint)
                    }
                    val outcome:@Composable ()->Unit = {
                        when {
                            result!=null -> {
                                val length = legDistanceText(result.distanceMeters)
                                val eta = shortMinutes(result.durationMinutes.toLong())
                                val room = timeline.travelBudget?.minus(result.durationMinutes)
                                Column(Modifier.widthIn(max = if (wideText) 280.dp else 178.dp),
                                    horizontalAlignment = if (wideText) Alignment.Start else Alignment.End) {
                                    Text("$length · 约 $eta", color = coal, style = numberStyle, fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold, lineHeight = 20.sp)
                                    val side = listOfNotNull(
                                        when {
                                            room == null -> null
                                            room < 0L -> "缺 " + shortMinutes(-room)
                                            room == 0L -> "没有余量"
                                            else -> "余 " + shortMinutes(room)
                                        }, if (name == "打车") "不含等车" else null,
                                        if (name == "驾车") "不含停车" else null
                                    ).joinToString(" · ")
                                    if (side.isNotEmpty()) Text(side, fontSize = 12.sp, lineHeight = 18.sp,
                                        color = if (room != null && room < 0L) C.error else muted)
                                }
                            }
                            name==saved && to.approach!=null && !alternative -> Caption("计划 "+shortMinutes(to.approach.toLong()),coal)
                            else -> Text(status, color = muted, fontSize = 13.sp, lineHeight = 19.sp,
                                modifier = Modifier.widthIn(max = if (wideText) 280.dp else 170.dp))
                        }
                    }
                    if(wideText)Column(Modifier.weight(1f)) {
                        Text(title,color=coal,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                        outcome()
                    }else{
                        Text(title,color=coal,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                        Space();Spacer(Modifier.weight(1f))
                        outcome()
                    }
                    if (isOn) {
                        Space(6)
                        Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = journeyBlue)
                    }
                }
            }
        }else{
            Strip{modes.forEach{ m->DayTab(m,mode==m && !usePlan){if(!querying){
                selected=m; error=""
                manual=known[if(m=="打车")"驾车" else m]?.durationMinutes?.toString().orEmpty()
            }}}}
            Field(manual,"预计路程（分钟）",numeric=true){manual=it}
            Gap()
        }
        if(expanded && !edit) {
            Gap(12)
            if(active!=null) {
                Caption(active.source+" · 两端地标间路网估算，不含等车、排队或进站")
                val hints=listOfNotNull(
                    "有台阶".takeIf{active.stairs},"有坡道".takeIf{active.slopes},
                    "起点距路网 ${active.startOffset} 米".takeIf{active.startOffset>30},
                    "终点距路网 ${active.endOffset} 米".takeIf{active.endOffset>30})
                if(hints.isNotEmpty())Caption(hints.joinToString(" · "))
                Gap(8)
                LegMap(vm,a,z,mode,startAccess?.name ?: from.dropoff ?: from.title,
                    endAccess?.name ?: to.boarding ?: to.title)
            }else if(chooseAccess!=null) {
                Caption("可选附近的门、车站或停车场。换位置查路不会修改行程。")
                TextButton({ compare() }, enabled = !querying, contentPadding = PaddingValues(0.dp)) {
                    Text("按名称找终点", color = journeyBlue)
                }
            }
            else if(!validPoint)Caption("请先确认两端的位置和出入口，可在地图中按名称查找。")
            else if(mode=="公交")Caption("请在地图中核对具体线路、发车时间及换乘。")
            else if(error.isEmpty())Caption("尚未取得可验证的路网结果。")
        }
        if(error.isNotEmpty()) { Gap(8); Caption(error,C.error) }
        if(!edit && !disclosure && (expanded || error.isNotEmpty() || alternative)) {
            RoadAccessControls(points,from.mapCity() ?: cityFrom,
                CityAtlas.city(to.boarding) ?: to.mapCity() ?: cityTo,startAccess,endAccess,!querying,picker) { leaving, choice ->
                if(leaving)startAccess=choice else endAccess=choice
                error="";disclosure=false;manual="";expanded=true
            }
        }
        if(disclosure) {
            Gap(12)
            Caption("查询会将两端地标坐标发送至 routing.openstreetmap.de。路程不含等车、排队与进站。")
        }
        Gap(16)
        Row(verticalAlignment=Alignment.CenterVertically){
            if(edit || disclosure) {
                Action("导航"){if(alternative)compare() else {close();vm.navigate(to,true)}}
                Space(12)
            }else{
                Column(Modifier.widthIn(min=52.dp).heightIn(min=48.dp)
                    .clickable(role=Role.Button,onClickLabel="路线和时间明细"){expanded=!expanded},
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                    Text(if(expanded)"收起" else if(active!=null)"看路线" else "看明细",color=Sub,fontSize=12.sp,lineHeight=15.sp)

                }
                Space(12)
            }
            TripCapsule(when{
                querying->"正在查询"
                edit->"预览调整"
                chooseAccess!=null->"选出入口"
                usePlan -> if (wideText) "修改路程" else "修改计划路程"
                !validPoint->if (wideText) "找终点" else "按名称找终点"
                canQuery && active==null->if(disclosure)"同意并查询" else if(wideText)"查$profile" else "查询${profile}路网"
                else->if(wideText)"地图查看" else "在地图中查看"
            },when { wideText -> null; usePlan || edit -> JourneyIcons.note; else -> JourneyIcons.navigation },
                black=true,modifier=Modifier.weight(1f)){
                if(!querying)when {
                    edit->{
                        if(manual.isNotEmpty() && manual.toIntOrNull() !in 0..10080)error="请输入有效分钟数"
                        else {
                            val verified=known[profile]?.takeIf{it.durationMinutes==manual.toIntOrNull()}
                            val proof=verified?.let{" ${it.source} · ${it.distanceMeters} 米，约 ${it.durationMinutes} 分钟"}.orEmpty()
                            val access=if(verified!=null && alternative)
                                "（"+(startAccess?.name ?: "原起点")+" → "+(endAccess?.name ?: "原终点")+"）" else ""
                            val source = to.sourceType.orEmpty().substringBefore("｜抵达") +
                                if (usePlan) "" else "｜抵达" + mode + proof + access
                            close();vm.change(b,listOf(Op("stop",to.id,mapOf("approach" to manual,"sourceType" to source))),true)
                        }
                    }
                    chooseAccess!=null->{
                        expanded=true
                        picker.value=chooseAccess
                    }
                    usePlan -> { manual = to.approach?.toString().orEmpty(); edit = true; error = "" }
                    canQuery && active==null && !disclosure->disclosure=true
                    canQuery && active==null->{
                        querying=true;error=""
                        task=scope.launch {
                            try{
                                val answer=vm.openAtlas.routes(a!!,z!!,profile)
                                manual=answer.durationMinutes.toString()
                                disclosure=false;expanded=true
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){
                                disclosure=false;expanded=true
                                error=routeFailureMessage(e)
                            }
                            finally{querying=false}
                        }
                    }
                    else->compare()
                }
            }
        }
    }
}
