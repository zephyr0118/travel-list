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

@Composable private fun rememberedDirection(vm:MainViewModel,from:ItemEntity,to:ItemEntity,day:DayEntity?):String? {
    if(to.arrivalHint==null)return null
    val changed by PublicData.choiceRevisionTick.collectAsState()
    return remember(from,to,day,changed){
        val directions=to.arrivalGuideFrom(from,day)
        if(directions==null || PublicData.choice(vm.context,from,from.city ?: day?.primaryCity)!=null ||
            PublicData.choice(vm.context,to,to.city ?: day?.primaryCity)!=null)null else directions
    }
}

@Composable internal fun LegRow(vm:MainViewModel,b:Book,d:DayEntity,from:ItemEntity,to:ItemEntity,
    edit:Boolean,open:()->Unit){
    val route=rememberLeg(vm,from,to,from.city ?: d.primaryCity,to.city ?: d.primaryCity)?.takeIf{it.isNetworkRoute}
    val view=remember(from,to,d,route,b.trip.defaultTimezoneId) {
        b.connectionView(from,to,route?.mode,route?.distanceMeters,route?.durationMinutes)
    }
    val directions=if(edit)null else rememberedDirection(vm,from,to,d)
    val tint=if(view.conflict)C.error else if(paper==Color.White)Color(0xffb6b6b6) else Sub
    Row(Modifier.fillMaxWidth().testTag("leg:${to.id}").heightIn(min=if(edit)48.dp else 52.dp)
        .clickable(onClickLabel="${from.title}到${to.title}的交通信息",onClick=open)
        .padding(start=if(edit)44.dp else 74.dp,end=6.dp,top=5.dp,bottom=6.dp),
        verticalAlignment=Alignment.CenterVertically){
        Icon(legIcon(view.mode),view.mode,Modifier.size(14.dp),tint);Space(5)
        if(directions==null){
            Text(view.caption,Modifier.weight(1f,fill=false),color=tint,fontSize=12.sp,lineHeight=16.sp)
        } else Column(Modifier.weight(1f,fill=false)){
            Text(listOfNotNull(view.mode,view.caption).joinToString(" · "),
                color=if(view.conflict)tint else Sub,fontSize=12.sp,lineHeight=16.sp)
            Text("建议 · "+directions,color=Sub,fontSize=12.sp,lineHeight=17.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        Icon(Icons.Outlined.ChevronRight,null,Modifier.size(13.dp),tint)
    }
}

private val legModes = listOf("步行","骑行","打车","驾车","公交")

internal fun initialLegSelection(initialMode:String?,saved:String?):String? =
    initialMode?.takeIf { it in legModes } ?: saved?.takeIf { it in legModes }

@Composable internal fun LegPanel(vm:MainViewModel,b:Book,from:ItemEntity,to:ItemEntity,
    initialMode:String?=null,close:()->Unit){
    val cityFrom=from.city ?: b.day(from.dayId)?.primaryCity
    val cityTo=to.city ?: b.day(to.dayId)?.primaryCity
    val route=rememberLeg(vm,from,to,cityFrom,cityTo)?.takeIf{it.isNetworkRoute}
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
    val wideText=LocalDensity.current.fontScale>1.3f || LocalConfiguration.current.screenWidthDp<312
    val modes=legModes
    val saved=to.arrival().substringBefore(" ").takeIf{it in modes}
    var selected by rememberSaveable(from.id,to.id,initialMode){mutableStateOf(initialLegSelection(initialMode,saved))}
    val mode=selected ?: route?.mode ?: "步行"
    val profile=if(mode=="打车")"驾车" else mode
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
    val known=remember(roads,a,z,validPoint){
        if(!validPoint)emptyMap() else profiles.mapNotNull{p->
            roads[RoadKey(a!!,z!!,p)]?.takeIf{it.source!="OSRM" ||
                System.currentTimeMillis()-it.checkedAt in 0L until 86_400_000L}?.let{p to it}
        }.toMap()
    }
    val active=known[profile]
    val gap=b.gapTo(from,to)
    val travel=active?.durationMinutes ?: to.approach?.takeIf{saved==mode && !alternative}
    val spare=if(gap!=null && travel!=null)gap-travel-(to.gate ?: 0)-(to.extraMinutes ?: 0) else null
    val conflict=(spare ?: gap ?: 0)<0
    val canQuery=validPoint && profile in profiles
    val previous:(()->Unit)?=when {
        disclosure -> { {disclosure=false} }
        edit -> { {edit=false} }
        expanded -> { {expanded=false} }
        else -> null
    }
    Panel(close,leg=true,previous=previous){
        Row(Modifier.heightIn(min=40.dp),verticalAlignment=Alignment.CenterVertically){
            Text("交通信息",Modifier.weight(1f,fill=false).offset(y=(-1).dp),color=coal,fontWeight=FontWeight.Bold,fontSize=24.sp,lineHeight=28.sp)
            Space(12)
            TripCapsule(if(edit)"返回" else "偏好",Icons.Outlined.Tune,height=34){
                if(!querying){
                    if(!edit)manual=active?.durationMinutes?.toString() ?: to.approach?.takeIf{!alternative && (saved==null || mode==saved)}?.toString().orEmpty()
                    edit=!edit
                    disclosure=false
                }
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(32.dp).background(if(paper==Color.White)Color(0xffeeeeee) else Tint,CircleShape)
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
                        }.padding(horizontal=4.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Text(action,color=Blue,fontSize=13.sp,lineHeight=19.sp)
                        Icon(Icons.Outlined.ChevronRight,null,Modifier.size(14.dp),tint=Blue)
                    }
                }
            }
        }
        if(!edit && !alternative)rememberedDirection(vm,from,to,b.day(to.dayId))?.let { hint->
            Gap(8)
            Column(Modifier.fillMaxWidth().background(chalk,RoundedCornerShape(14.dp)).padding(12.dp)){
                Caption("建议走法 · 实际用时以路线为准",Blue)
                Gap(4)
                Text(hint,fontSize=14.sp,lineHeight=21.sp,color=Ink)
            }
        }
        if(edit || expanded || conflict) {
        Gap(10)
        Caption(listOfNotNull(gap?.let{if(it>=0)"可用间隔 "+shortMinutes(it) else "时间重叠 "+shortMinutes(-it)},
            if(spare!=null)if(spare<0)"缺 "+shortMinutes(-spare) else "余 "+shortMinutes(spare)
            else if(active!=null) "路网估算 "+legDistanceText(active.distanceMeters)+" · "+shortMinutes(active.durationMinutes.toLong())
            else if(to.approach==null || alternative)"路程尚未确定" else "计划用时 "+shortMinutes(to.approach.toLong())).joinToString(" · "),
            if((spare ?: gap ?: 0)<0)C.error else Sub)
        }
        Gap(17)
        if(!edit) {
            modes.forEachIndexed { index,name->
                if(index>0)Gap(10)
                val isOn=mode==name
                Row(Modifier.fillMaxWidth().heightIn(min=64.dp).clip(RoundedCornerShape(20.dp))
                    .background(if(isOn)chalk else paper).border(if(isOn)2.dp else 1.dp,if(isOn)coal else Tint,RoundedCornerShape(20.dp))
                    .selectable(selected=isOn,enabled=!querying,role=Role.RadioButton) {
                        selected=name;error="";expanded=false;disclosure=false
                    }.padding(horizontal=20.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Icon(legIcon(name),null,Modifier.size(21.dp),coal)
                    Space(10)
                    val title=if(name=="公交")"公共交通" else name
                    val result=known[if(name=="打车")"驾车" else name]
                    val status=when {
                        points.startName==null && points.endName==null -> if(isOn)"正在读取地图" else null
                        chooseAccess!=null -> if(!isOn)null else if(chooseAccess)"起点只确定到区域" else "终点只确定到区域"
                        !validPoint -> if(!isOn)null else if(a!=null && a==z)"两地定位重合" else "请核对两端位置"
                        name=="公交" -> "查线路与班次"
                        name=="打车" -> "可查驾车路程"
                        else -> "可查路网"
                    }
                    val outcome:@Composable ()->Unit = {
                        when {
                            result!=null -> {
                                val length=legDistanceText(result.distanceMeters)
                                Text(buildAnnotatedString{
                                    withStyle(SpanStyle(color=muted)){append(length+"·")}
                                    withStyle(SpanStyle(fontWeight=FontWeight.Bold)){append(shortMinutes(result.durationMinutes.toLong()))}
                                },Modifier.widthIn(max=166.dp),color=coal,fontSize=16.sp,lineHeight=20.sp)
                            }
                            name==saved && to.approach!=null && !alternative -> Caption("计划 "+shortMinutes(to.approach.toLong()),coal)
                            status!=null -> Caption(status)
                            else -> Unit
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
            Strip{modes.forEach{ m->DayTab(m,mode==m){if(!querying){
                selected=m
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
            }else if(chooseAccess!=null)Caption(if(chooseAccess)"起点只确定到区域。请选出发位置，再查询路网。"
                else "终点只确定到区域。请选抵达位置，再查询路网。")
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
                    Text(b.ticketArrive(from) ?: if(gap==null)"路线" else "余量",color=muted,fontSize=12.sp,lineHeight=15.sp)
                }
                Space(12)
            }
            TripCapsule(when{
                querying->"正在查询"
                edit->"预览调整"
                !expanded && chooseAccess!=null->"选出入口"
                !validPoint->"按名称查看路线"
                canQuery && active==null->if(disclosure)"同意并查询" else "查询${profile}路网"
                else->"在地图中查看"
            },JourneyIcons.navigation,black=true,modifier=Modifier.weight(1f)){
                if(!querying)when {
                    edit->{
                        if(manual.isNotEmpty() && manual.toIntOrNull() !in 0..10080)error="请输入有效分钟数"
                        else {
                            val verified=known[profile]?.takeIf{it.durationMinutes==manual.toIntOrNull()}
                            val proof=verified?.let{" ${it.source} · ${it.distanceMeters} 米，约 ${it.durationMinutes} 分钟"}.orEmpty()
                            val access=if(verified!=null && alternative)
                                "（"+(startAccess?.name ?: "原起点")+" → "+(endAccess?.name ?: "原终点")+"）" else ""
                            val source=to.sourceType.orEmpty().substringBefore("｜抵达")+"｜抵达"+mode+proof+access
                            close();vm.change(b,listOf(Op("stop",to.id,mapOf("approach" to manual,"sourceType" to source))),true)
                        }
                    }
                    !expanded && chooseAccess!=null->{
                        expanded=true
                        picker.value=chooseAccess
                    }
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
