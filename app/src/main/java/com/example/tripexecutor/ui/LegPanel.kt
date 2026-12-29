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
    "步行","楼内步行"->JourneyIcons.walk
    "骑行"->JourneyIcons.bike
    "公交","公共交通","公交转地铁","地铁转公交","公交与地铁"->JourneyIcons.bus
    "地铁"->JourneyIcons.train
    "驾车"->JourneyIcons.car
    "打车"->JourneyIcons.taxi
    else->Icons.Outlined.Schedule
}

@Composable internal fun LegRow(vm:MainViewModel,b:Book,d:DayEntity,from:ItemEntity,to:ItemEntity,
    edit:Boolean,compact:Boolean=false,open:()->Unit){
    val recheck = b.skippedOrigin(to)
    val route = if (recheck) null else rememberLeg(vm, from, to, from.city ?: d.primaryCity,
        to.city ?: d.primaryCity, b)?.takeIf { it.isNetworkRoute }
    val measured=if(recheck)null else rememberMeasured(vm,from,to,b)
    val proof=measured?.proof
    val stamp=proof?.validUntil ?: b.clockFor(to)?.validUntil?.takeIf{route==null}
    val outdated=stamp?.let{rememberReceiptExpired(it)}==true
    val mode=route?.mode ?: if(recheck)null else rememberReceiptMode(vm,b,from,to)
    val view = remember(from,to,d,route,b.trip.defaultTimezoneId,recheck,mode) {
        b.connectionView(from,to,mode,route?.distanceMeters,route?.durationMinutes)
    }
    val timing=remember(from,to,d,route,b,recheck,outdated,measured){
        val planned=b.approachEvidence(from,to)?.minutes
        b.legTiming(from,to,route?.durationMinutes ?: planned,streetOnly=measured?.frontage?.isNotEmpty()).let{
            if(outdated)it.copy(spare=null,arrival=null,latestStart=null) else it
        }
    }
    LegConnection(from,to,timing,view,route!=null,proof,edit,open,recheck,route?.checkedAt ?: 0L,outdated,
        !recheck && route==null && vm.cloud.resources.readingRoute(to),compact)
}

@Composable internal fun PreviewLeg(vm:MainViewModel,book:Book,to:ItemEntity){
    val from=remember(book,to){book.departureFor(to)} ?: return
    val day=book.day(to.dayId) ?: return
    if(!hasLegEntry(vm,book,from,to))return
    var open by rememberSaveable(from.id,to.id){mutableStateOf(false)}
    LegRow(vm,book,day,from,to,false){open=true}
    if(open)LegPanel(vm,book,from,to){open=false}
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
    key(b.trip.id, from.id, to.id, compareOnly) {
        LegPanelBody(vm, b, from, target, initialMode, skipped, compareOnly, close)
    }
}

@Composable private fun LegPanelBody(vm: MainViewModel, b: Book, from: ItemEntity, to: ItemEntity,
    initialMode: String?, skipped: Boolean, compareOnly: Boolean, close: () -> Unit) {
    val cityFrom=from.city ?: b.day(from.dayId)?.primaryCity
    val cityTo=to.city ?: b.day(to.dayId)?.primaryCity
    val readOnly=b.trip.id=="preview"
    val route=if (compareOnly) null else rememberLeg(vm,from,to,cityFrom,cityTo,b)?.takeIf{it.isNetworkRoute}
    val segment=if(compareOnly)null else remember(vm,b,from,to){
        derivedStateOf{vm.cloud.resources.segment(b,from,to)}
    }.value
    val link=segment?.view?.link
    val canCompare=segment?.let { vm.cloud.resources.canCompare(it) }==true
    val repairable=canCompare && link?.repairableAccess==true
    val hasMeasurement=segment?.view?.known?.isNotEmpty()==true
    val retainAccess=!readOnly && !compareOnly && !hasMeasurement && from.dayId!=null && from.dayId==to.dayId
    val startCity=from.mapCity() ?: cityFrom
    val endCity=to.mapCity() ?: cityTo
    var reloadAccess by remember{mutableIntStateOf(0)}
    val revision=rememberLegRevision(from,to,cityFrom,cityTo)
    val indexed by CityAtlas.indexed.collectAsState()
    val points by key(from,to,cityFrom,cityTo,revision,link,repairable,hasMeasurement,reloadAccess){produceState(LegOrigins(),indexed) {
        value=withContext(Dispatchers.Default) {
            val sheets=legSheets(vm.context,from,to,startCity,endCity,cityTo)
            val start=from.confirmedPoint(vm.context,startCity,sheets)
            val end=if(to.boarding!=null) to.boardingPoint(cityTo,sheets) else to.confirmedPoint(vm.context,endCity,sheets)
            val areaStart=from.isAreaMarker(vm.context,startCity,sheets)
            val areaEnd=to.boarding==null && to.isAreaMarker(vm.context,endCity,sheets)
            // Do not substitute a local gate for a measured or queryable
            // segment. Explicit saved choices can still override a gap.
            val startChoice=if(start!=null && !hasMeasurement && !compareOnly)
                chosenAccess(vm.context,from,to,true,start,end,startCity,sheets,
                    areaStart && !repairable && (link==null || link.start.second==link.prior.point)) else null
            val endChoice=if(end!=null && !hasMeasurement && !compareOnly)
                chosenAccess(vm.context,from,to,false,end,start,endCity,sheets,
                    areaEnd && !repairable && (link==null || link.end.second==link.next.point)) else null
            LegOrigins(start,end,!areaStart && from.datum!="示意",!areaEnd && to.datum!="示意",
                from.dropoff ?: from.title,to.boarding ?: to.title,startChoice,endChoice)
        }
    }}
    var startAccess by remember(points,reloadAccess){mutableStateOf(points.startAccess)}
    var endAccess by remember(points,reloadAccess){mutableStateOf(points.endAccess)}
    val scope=rememberCoroutineScope()
    val wideText=LocalDensity.current.fontScale>1.3f || journeyWidth() < 312.dp
    val modes=legModes
    val saved=to.arrival().substringBefore(" ").takeIf{it in modes}
    var selected by rememberSaveable(from.id,to.id,initialMode){mutableStateOf(initialLegSelection(initialMode,saved))}
    val mode=selected ?: link?.mode ?: route?.mode ?: "步行"
    val alternative=startAccess!=null || endAccess!=null
    val comparable=segment?.takeIf{!alternative && canCompare}
    val eligible=comparable?.takeIf{it.view.link.allows(mode)}
    val streetStart=link?.streetStart==true && mode!="步行" && startAccess==null
    val streetEnd=link?.streetEnd==true && mode!="步行" && endAccess==null
    val query=remember(link?.stamp,segment?.job?.resultKey,segment?.view?.window,alternative){SegmentQuery()}
    DisposableEffect(query,comparable!=null){onDispose{query.cancel()}}
    val cloud=if(alternative)emptyMap() else segment?.view?.known.orEmpty()
    var expiry by remember { mutableLongStateOf(0L) }
    val choices=remember(cloud,expiry){SegmentChoices(cloud,System.currentTimeMillis())}
    val receipt=choices.measured(mode)
    val proof=receipt?.proof
    // A provider may have measured up to a different gate for this mode.
    // Never reuse another mode's pickup point as an exact entrance.
    val startName=if(streetStart)null else proof?.origin ?: link?.start?.first
    val endName=if(streetEnd)null else proof?.destination ?: link?.end?.first
    val a=if(streetStart)link?.prior?.point else startAccess?.point ?: receipt?.key?.from ?: link?.start?.second ?: points.start
    val z=if(streetEnd)link?.next?.point else endAccess?.point ?: receipt?.key?.to ?: link?.end?.second ?: points.end
    val startKnown=!streetStart && (receipt!=null || points.startPrecise || startAccess!=null ||
        link!=null && (!link.prior.approximate || link.start.second!=link.prior.point))
    val endKnown=!streetEnd && (receipt!=null || points.endPrecise || endAccess!=null ||
        link!=null && (!link.next.approximate || link.end.second!=link.next.point))
    val precise=startKnown && endKnown
    val picker=remember(points){mutableStateOf<Boolean?>(null)}
    // Do not issue navigation to a district or lake centroid.
    val chooseAccess=when{
        a==null || z==null || !a.canPlot() || !z.canPlot() -> null
        !startKnown -> true
        !endKnown -> false
        else -> null
    }
    val profile=if(mode=="打车")"驾车" else mode
    var late by rememberSaveable(from.id,to.id){mutableIntStateOf(0)}
    var edit by rememberSaveable{mutableStateOf(false)}
    var expanded by rememberSaveable{mutableStateOf(false)}
    var disclosure by remember(a,z,profile){mutableStateOf(false)}
    var localQuery by remember(a,z,profile){mutableStateOf(false)}
    val querying=localQuery || query.running
    val failure=query.failure?.takeIf{it.first==mode}?.second
    var error by remember(a,z,profile){mutableStateOf("")}
    var task by remember{mutableStateOf<Job?>(null)}
    DisposableEffect(a,z,profile) { onDispose { task?.cancel() } }
    var manual by rememberSaveable(from.id,to.id){mutableStateOf(to.approach?.toString().orEmpty())}
    val validPoint=a!=null && z!=null && a!=z && precise && a.canPlot() && z.canPlot()
    fun compare() {
        val start=(startAccess?.name ?: startName)?.let{from.copy(title=it,dropoff=null,address=null)} ?: from
        val end=(endAccess?.name ?: endName)?.let{to.copy(title=it,boarding=null,address=null)} ?: to
        close()
        vm.compareRoute(start,end,mode,a.takeIf{validPoint},z.takeIf{validPoint})
    }
    val roads by vm.openAtlas.roads.collectAsState()
    val profiles=listOf("步行","骑行","驾车")
    LaunchedEffect(a,z,validPoint,profile) {
        if(validPoint && profile in profiles)vm.openAtlas.suggest(RoadKey(a!!,z!!,profile),false,false)
    }
    val local=remember(roads,a,z,validPoint,expiry,link,alternative){
        if(!validPoint)emptyMap() else profiles.mapNotNull{p->
            if(!alternative && link?.allows(p)==false)return@mapNotNull null
            roads[RoadKey(a!!,z!!,p)]?.takeIf{!it.source.isRemoteRoad() ||
                System.currentTimeMillis()-it.checkedAt in 0L until 86_400_000L}?.let{p to it}
        }.toMap()
    }
    val known=choices.results(local)
    val byCar=mode=="打车" && choices.carTime
    val nextExpiry=listOfNotNull(choices.nextExpiry,
        local.values.filter{it.source.isRemoteRoad()}.minOfOrNull{it.checkedAt+86_400_000L}).minOrNull()
    LaunchedEffect(nextExpiry) {
        if (nextExpiry != null) {
            delay((nextExpiry - System.currentTimeMillis()).coerceAtLeast(1L))
            expiry++
        }
    }
    val active=known[mode]
    // Keep a planner's mode-neutral estimate until a particular route is selected.
    // Opening the sheet alone must not reinterpret it as a walking estimate.
    val usePlan = selected == null && route == null && !alternative && link==null && b.plannedApproach(to) != null
    val estimate=b.currentApproach(from,to)?.doorMinutes
    val travel = if(choices.expired(mode))null else if (usePlan) estimate else active?.durationMinutes
        ?: estimate?.takeIf { saved == mode && !alternative }
    val canQuery=validPoint && profile in profiles && eligible==null
    val requestRoute=eligible!=null && active==null && failure==null
    val chosenPassage = if (compareOnly || edit || alternative || disclosure || receipt!=null) null else rememberPassage(vm, from, to, b.day(to.dayId))
    val loaded = link!=null || points.startName != null || points.endName != null
    val straight = remember(a, z, validPoint) {
        if (validPoint) a!!.distanceTo(z!!).toInt().takeIf { it > 0 }?.let { legDistanceText(it) } else null
    }
    val streetOnly=receipt?.frontage?.isNotEmpty()
        ?: false.takeIf{mode!="步行" || alternative}
    val timeline = remember(b, from, to, travel, late, alternative, streetOnly) {
        b.legTiming(from, to, travel, late, alternative, streetOnly)
    }
    val previous:(()->Unit)?=when {
        disclosure -> { {disclosure=false} }
        edit -> { {edit=false} }
        expanded -> { {expanded=false} }
        else -> null
    }
    val controls:@Composable ColumnScope.()->Unit={
        Gap(16)
        Row(verticalAlignment=Alignment.CenterVertically){
            if(edit || disclosure) {
                Action("导航"){if(alternative || link!=null || readOnly)compare() else {close();vm.navigate(to,true)}}
                Space(12)
            }else{
                Column(Modifier.widthIn(min=52.dp).heightIn(min=48.dp)
                    .clickable(role=Role.Button,onClickLabel="路线和时间明细"){expanded=!expanded},
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                    Text(if(expanded)"收起" else if(active!=null)"看路线" else "看明细",color=Sub,fontSize=12.sp,lineHeight=15.sp)
                    b.ticketArrive(from)?.let { Text(it,color=muted,fontSize=12.sp,lineHeight=15.sp) }

                }
                Space(12)
            }
            TripCapsule(when{
                querying->"正在查询"
                edit->"预览调整"
                requestRoute && chooseAccess!=null && repairable -> "自动选点查路线"
                requestRoute -> "查询"+if(mode=="公交")"公共交通" else mode+"路线"
                chooseAccess!=null->"选出入口"
                usePlan && !readOnly -> if (wideText) "修改路程" else "修改计划路程"
                !validPoint->if (wideText) "找终点" else "按名称找终点"
                canQuery && active==null->if(disclosure)"同意并查询" else if(wideText)"查$profile" else "查询${profile}路网"
                active!=null && mode in setOf("步行","骑行","驾车")->mode+"导航"
                else->if(wideText)"地图查看" else "在地图中查看"
            },when { wideText -> null; usePlan && !readOnly || edit -> JourneyIcons.note; else -> JourneyIcons.navigation },
                black=true,modifier=Modifier.weight(1f),enabled=!querying){
                if(!querying)when {
                    edit && !readOnly->{
                        if(manual.isNotEmpty() && manual.toIntOrNull() !in 0..10080)error="请输入有效分钟数"
                        else {
                            val verified=known[mode]?.takeIf{it.durationMinutes==manual.toIntOrNull()}
                            val proof=verified?.let{" ${it.source} · ${it.distanceMeters} 米，约 ${it.durationMinutes} 分钟"+if(byCar)"（按驾车估算，不含等车）" else ""}.orEmpty()
                            val access=if(verified!=null && alternative)
                                "（"+(startAccess?.name ?: "原起点")+" → "+(endAccess?.name ?: "原终点")+"）" else ""
                            val source = to.sourceType.orEmpty().substringBefore("｜抵达") +
                                if (usePlan) "" else "｜抵达" + mode + proof + access
                            close();vm.change(b,listOf(Op("stop",to.id,mapOf("approach" to manual,"sourceType" to source))),true)
                        }
                    }
                    requestRoute->{
                        expanded=true
                        query.request(vm,eligible,mode,false)
                    }
                    chooseAccess!=null->{
                        expanded=true
                        picker.value=chooseAccess
                    }
                    usePlan && !readOnly -> { manual = to.approach?.toString().orEmpty(); edit = true; error = "" }
                    canQuery && active==null && !disclosure->disclosure=true
                    canQuery && active==null->{
                        localQuery=true;error=""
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
                            finally{localQuery=false}
                        }
                    }
                    else->compare()
                }
            }
        }
    }
    Panel(close,leg=true,previous=previous,footer=controls){
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
            Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically){
                Text("交通信息",Modifier.weight(1f,fill=false).offset(y=(-1).dp),color=coal,fontWeight=FontWeight.Bold,
                    fontSize=if(wideText)19.sp else 24.sp,lineHeight=28.sp)
                if(!compareOnly && !readOnly){
                    Space(if(wideText)6 else 12)
                    TripCapsule(if(edit)"返回" else "偏好",if(wideText)null else Icons.Outlined.Tune,
                        height=34,enabled=!querying){
                        if(!edit)manual=(travel ?: b.plannedApproach(to))?.toString().orEmpty()
                        edit=!edit
                        disclosure=false
                    }
                }
            }
            // True 48 dp targets contained by the title row. The 32 dp
            // check disc and the title still share the original baseline.
            val target = Modifier.size(48.dp)
            if(eligible!=null && !edit){
                IconButton(onClick={
                    expanded=true
                    query.request(vm,eligible,mode,true)
                },enabled=!querying,modifier=target.testTag("leg-refresh")){
                    Icon(Icons.Outlined.Refresh,"重新查询这段"+mode+"交通",Modifier.size(20.dp),tint=Sub)
                }
            }
            Box(target.clickable(role=Role.Button,onClick=close),contentAlignment=Alignment.Center){
                Box(Modifier.size(32.dp).background(if(paper==Color.White)Color(0xffeeeeee) else Tint,CircleShape),
                    contentAlignment=Alignment.Center){
                    Icon(Icons.Outlined.Check,"关闭交通信息",Modifier.size(19.dp),tint=coal)
                }
            }
        }
        Gap(5)
        listOf("起" to from,"终" to to).forEach{(label,s)->
            Row(Modifier.padding(vertical=3.dp),verticalAlignment=Alignment.CenterVertically){
                Text(label,Modifier.background(if(paper==Color.White)Color(0xfff1f1f1) else Tint,CircleShape).padding(3.dp),fontSize=10.sp,lineHeight=12.sp,color=coal,fontWeight=FontWeight.SemiBold)
                Space(9)
                val name=if(label=="起")startName ?: s.dropoff ?: s.title else endName ?: s.boarding ?: s.title
                val chosen=if(label=="起")startAccess else endAccess
                val leaving=label=="起"
                val point=if(leaving)points.start else points.end
                val needsAccess=point?.canPlot()==true && chosen==null && !(if(leaving)startKnown else endKnown)
                val meeting=if(leaving)(receipt?.prior ?: link?.prior)?.meeting(true)
                    else (receipt?.next ?: link?.next)?.meeting(false)
                val subject=(if(leaving)s.dropoff else s.boarding) ?: s.title
                val shown=when{
                    chosen!=null -> "$subject · "+chosen.name+if(chosen.automatic)"（推荐）" else ""
                    meeting==true -> "$name（集合点）"
                    else -> name
                }
                Text(shown,Modifier.weight(1f),
                    fontSize=14.sp,lineHeight=19.sp,color=Sub)
                if(needsAccess && !edit && !disclosure) {
                    val action=if(leaving)"选出发点" else "选抵达点"
                    Space(6)
                    Row(Modifier.testTag(if(leaving)"leg-start-access" else "leg-end-access")
                        .clickable(enabled=!querying,role=Role.Button,onClickLabel=action){
                            expanded=true;picker.value=leaving
                        }.padding(horizontal=4.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Text(action,color=Blue,fontSize=13.sp,lineHeight=19.sp)
                        Icon(Icons.Outlined.ChevronRight,null,Modifier.size(14.dp),tint=Blue)
                    }
                }
            }
        }
        if(!edit && (streetStart || streetEnd)){
            Gap(6)
            Caption("街道步行点仅用于步行，请另选可通行的"+if(streetStart)"起点。" else "终点。",journeyBlue)
        }
        if(!edit && failure!=null){
            Gap(6)
            Caption(failure,C.error)
        }else if(!edit && query.running){
            Gap(6)
            Caption("正在查询这段"+mode+"交通…",journeyBlue)
        }else if(!edit && choices.expired(mode)){
            Gap(6)
            Caption(if(eligible!=null)"已过期，仅供参考。点右上角刷新这段路线。" else "已过期，仅供参考，请在出发前核对。",Sub)
        }
        if (compareOnly) {
            Gap(6)
            Caption(if (skipped) "中途有站已跳过，按当前两站重新查路，不改原安排" else
                "按选定的起点查路，不改原安排", journeyBlue)
        }else if(alternative && !edit){
            estimate?.let {
                Gap(6)
                Caption("原计划路程 "+shortMinutes(it.toLong())+"，换点查路不会改动计划。")
            }
        }
        Gap(17)
        if (expanded && chosenPassage != null && (chosenPassage.destinationName == null || mode == "步行")) {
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
        if (!edit && !disclosure && chooseAccess != null && (chosenPassage == null || !expanded)) {
            Caption(when {
                requestRoute && repairable -> "查路线时会优先找可通行的门或游客中心，也可以手选。"
                chooseAccess -> "请选择实际离开的门或集合点，再查到下一站的路线。"
                else -> "请选择抵达的门或集合点，再查路线。"
            }, journeyBlue)
        }
        val previewMinutes = if (edit) manual.toIntOrNull()?.takeIf { it in 0..10080 } else travel
        val source = when {
            edit -> "试算路程 "
            usePlan -> "计划路程 "
            active != null && byCar -> "打车 · 按驾车估算约 "
            active != null -> mode + " · 路网约 "
            else -> mode + " · 计划 "
        }
        if (expanded || edit || timeline.conflict || timeline.travelBudget == 0L || timeline.gap == 0L || timeline.boarding || timeline.needsGate)
            TimingPreview(vm, b, from, to, previewMinutes, alternative, source, mode, late, { late = it }, close, streetOnly)
        if (expanded && !edit && !disclosure && straight != null && known.isEmpty() && travel == null) {
            Text("两点直线约 " + straight + "，实际路程待查", color = muted, fontSize = 13.sp, lineHeight = 19.sp,
                modifier = Modifier.padding(bottom = 9.dp))
        }
        if(!edit) {
            modes.forEachIndexed { index,name->
                if(index>0) Gap(10)
                val isOn = mode == name && !usePlan
                val option=Modifier.fillMaxWidth().testTag("leg-mode-" + name).heightIn(min = 64.dp)
                    .clip(RoundedCornerShape(20.dp)).background(if(isOn)chalk else paper)
                    .border(if(isOn)2.dp else 1.dp,if(isOn)coal else Tint,RoundedCornerShape(20.dp))
                    .selectable(selected=isOn,enabled=!querying,role=Role.RadioButton) {
                        selected=name;error="";expanded=name in setOf("公交","打车");disclosure=false
                        if(comparable!=null && comparable.view.link.allows(name) && choices.needsLookup(name))
                            query.request(vm,comparable,name,false)
                    }
                if(name=="公交" && isOn && receipt!=null && proof?.parts?.isNotEmpty()==true){
                    TransitChoice(option,receipt,wideText,query.running,timeline.travelBudget?.minus(receipt.line.durationMinutes)
                        .takeUnless{choices.expired(name)})
                    return@forEachIndexed
                }
                Row(option.padding(horizontal=if(wideText)12.dp else 20.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Icon(legIcon(name),null,Modifier.size(21.dp),coal)
                    Space(10)
                    val title=if(name=="公交")"公共交通" else name
                    val result=known[name]
                    val status=when {
                        isOn && query.running -> "查询中"
                        isOn && !loaded -> "正在核对两端位置"
                        isOn && expanded && chooseAccess == false && name == "步行" &&
                            chosenPassage?.destinationName != null -> "按门名查步行路线"
                        isOn && chooseAccess != null && requestRoute && repairable -> "点按自动选点查路"
                        isOn && chooseAccess != null -> if(chooseAccess)"起点只确定到区域" else "终点只确定到区域"
                        isOn && a != null && a == z -> "两地定位重合"
                        isOn && eligible!=null && failure!=null -> "请在地图核对"
                        isOn && eligible!=null -> "点按查询"
                        isOn -> legModeHint(name, loaded, chooseAccess != null, validPoint)
                        else -> ""
                    }
                    val outcome:@Composable ()->Unit = {
                        when {
                            result!=null -> {
                                val length = legDistanceText(result.distanceMeters)
                                val eta = shortMinutes(result.durationMinutes.toLong())
                                val street=choices.measured(name)?.frontage?.isNotEmpty()
                                    ?: (name=="步行" && !alternative && b.clockFor(to)?.streetOnly==true)
                                val room = timeline.travelBudget?.minus(result.durationMinutes)
                                    .takeUnless{choices.expired(name) || name=="打车" && (to.extraMinutes ?: 0)==0}
                                Column(Modifier.widthIn(max = if (wideText) 280.dp else 178.dp),
                                    horizontalAlignment = if (wideText) Alignment.Start else Alignment.End) {
                                    val fare=if(name=="打车")choices.price?.prices?.singleOrNull() else null
                                    Text(buildAnnotatedString{
                                        withStyle(SpanStyle(color=muted,fontWeight=FontWeight.Normal)){
                                            append(length.replace(" ",""));append("·")
                                        }
                                        append(fare?.replace(" ","") ?: eta)
                                    },color=coal,style=numberStyle,fontSize=15.sp,
                                        fontWeight=FontWeight.SemiBold,lineHeight=20.sp)
                                    val side = listOfNotNull(
                                        when {
                                            street && room!=null && room<0L -> "仅临街段就缺 "+shortMinutes(-room)
                                            street -> STREET_ONLY_NOTICE
                                            room == null -> null
                                            room < 0L -> "缺 " + shortMinutes(-room)
                                            room == 0L -> "没有余量"
                                            else -> "余 " + shortMinutes(room)
                                        }, if(name=="打车" && fare!=null)"约 "+eta else null,
                                        if(name=="打车") (if(choices.carTime)"按驾车估算" else "不含等车") else null,
                                        if (name == "驾车") "不含停车" else null,
                                        if(choices.expired(name))"已过期" else null
                                    ).joinToString(" · ")
                                    if (side.isNotEmpty()) Text(side, fontSize = 12.sp, lineHeight = 18.sp,
                                        color = if (room != null && room < 0L) C.error else muted)
                                }
                            }
                            name=="打车" && choices.price?.note!=null -> Caption(requireNotNull(choices.price.note),coal)
                            name==saved && estimate!=null && !alternative -> Caption("计划 "+shortMinutes(estimate.toLong()),coal)
                            else -> if (status.isNotEmpty()) Text(status, color = Sub, fontSize = 13.sp, lineHeight = 19.sp,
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
                }
            }
        }else{
            Strip{modes.forEach{ m->DayTab(m,mode==m && !usePlan){if(!querying){
                selected=m; error=""
                manual=known[m]?.durationMinutes?.toString().orEmpty()
            }}}}
            Field(manual,"预计路程（分钟）",numeric=true){manual=it}
            Gap()
        }
        if(expanded && !edit) {
            Gap(12)
            if(receipt!=null){
                LegInstructions(receipt)
                if(mode=="打车" && proof?.taxi?.note==null)choices.price?.let{TaxiCaption(it,proof?.zone ?: link?.zone)}
                Gap(8)
                LegMap(vm,a,z,mode,proof?.originLabel.orEmpty(),proof?.destinationLabel.orEmpty(),receipt)
            }else if(active!=null) {
                if(mode=="打车"){
                    Caption(active.source+if(byCar)" · 按驾车估算车上时间，不含等车。" else " · 出租车参考车程，不含叫车和等候。")
                    choices.price?.let{TaxiCaption(it,proof?.zone ?: link?.zone)}
                }else Caption(active.source+" · 两端地标间路网估算，不含等车、排队或进站")
                val hints=listOfNotNull(
                    "有台阶".takeIf{active.stairs},"有坡道".takeIf{active.slopes},
                    "起点距路网 ${active.startOffset} 米".takeIf{active.startOffset>30},
                    "终点距路网 ${active.endOffset} 米".takeIf{active.endOffset>30})
                if(hints.isNotEmpty())Caption(hints.joinToString(" · "))
                Gap(8)
                if(active.points.size>1)LegMap(vm,a,z,profile,startAccess?.name ?: startName ?: from.dropoff ?: from.title,
                    endAccess?.name ?: endName ?: to.boarding ?: to.title,receipt?.takeIf{it.key.mode==profile && it.line==active})
            }else if(mode=="打车" && choices.price!=null) {
                TaxiCaption(choices.price,link?.zone)
                Caption("车程还需在地图中核对。")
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
            RoadAccessControls(if(proof==null)points else points.copy(start=receipt.key.from,end=receipt.key.to,
                startName=proof.origin,endName=proof.destination,startPrecise=true,endPrecise=true),from.mapCity() ?: cityFrom,
                CityAtlas.city(to.boarding) ?: endCity,startAccess,endAccess,!querying,picker,
                retain=retainAccess && points.start!=null && points.end!=null) { leaving, choice ->
                if(retainAccess){
                    val origin=if(leaving)points.start else points.end
                    val other=if(leaving)points.end else points.start
                    val city=if(leaving)startCity else endCity
                    val stored=origin?.let { ChosenAccess.key(from,to,leaving,it,other,city) }
                    if(stored!=null){
                        ChosenAccess.save(vm.context,stored,choice)
                        if(choice==null && (if(leaving)startAccess else endAccess)?.automatic==false)reloadAccess++
                    }
                }
                if(leaving)startAccess=choice else endAccess=choice
                error="";disclosure=false;expanded=true
            }
        }
        if(disclosure) {
            Gap(12)
            Caption("查询会将两端地标坐标发送至 routing.openstreetmap.de。路程不含等车、排队与进站。")
        }
    }
}
