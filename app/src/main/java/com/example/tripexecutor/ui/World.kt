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


import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import kotlin.math.*

private fun GeoPoint.xy():Pair<Double,Double> = ((longitude+180)/360) to
    ((1-asinh(tan(Math.toRadians(latitude.coerceIn(-85.0,85.0))))/PI)/2)
private fun OpenPin(x:Double,y:Double)=GeoPoint(Math.toDegrees(atan(sinh(PI*(1-2*y)))),x*360-180)
private val regional=java.util.concurrent.ConcurrentHashMap<String,List<android.graphics.Path>>()
private fun province(ctx:android.content.Context,file:String):List<android.graphics.Path>{
    regional[file]?.let{return it}
    val paths=List(3){android.graphics.Path()}
    java.io.DataInputStream(ctx.assets.open(file).buffered()).use{source->
        while(true){
            val type=source.read()
            if(type<0)break
            val line=paths[type]
            repeat(source.readInt()){i->
                val x=(source.readFloat()-.805f)*100000f
                val y=(source.readFloat()-.445f)*100000f
                if(i==0)line.moveTo(x,y) else line.lineTo(x,y)
            }
        }
    }
    regional[file]=paths
    return paths
}
internal fun ItemEntity.mapCity():String? {
    if(type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT) || "→" in title){
        CityAtlas.city(dropoff ?: title.substringAfterLast("→").trim())?.let{return it}
    }
    CityAtlas.city(city)?.let{return it}
    val explicit=dropoff ?: address ?: title.substringAfterLast("→").trim()
    return CityAtlas.city(explicit) ?: CityAtlas.city(title.substringAfterLast("→").trim())
}

@Composable fun World(vm:MainViewModel,b:Book,list:List<ItemEntity>,height:Int,scope:String="map",select:(ItemEntity)->Unit){
    var regionPick by rememberSaveable{mutableStateOf<String?>(null)}
    val indexed by CityAtlas.indexed.collectAsState()
    val hints=remember(list,b.days,b.trip,vm.dayId,regionPick,indexed) {
        val seed=regionPick ?: CityAtlas.city(b.day(list.firstOrNull()?.dayId ?: vm.dayId)?.primaryCity)
            ?: CityAtlas.city(b.trip.cities) ?: CityAtlas.city(b.trip.name)
            ?: list.firstNotNullOfOrNull{CityAtlas.city(it.title)}
        list.map { it.mapCity() ?: CityAtlas.city(b.day(it.dayId)?.primaryCity) ?: seed } + seed
    }
    val keys=remember(hints){hints.filterNotNull().distinct().filter{it in CityAtlas.options}}
    var districtsReady by remember(hints){mutableStateOf(false)}
    LaunchedEffect(hints){
        hints.filterNotNull().distinct().take(8).forEach{Districts.load(vm.context,it)}
        districtsReady=true
    }
    val sheets by produceState(remember(keys){keys.mapNotNull(CityAtlas::sheet)},keys){
        value=keys.mapNotNull(CityAtlas::sheet)
        keys.forEach { name->
            val sheet=try{CityAtlas.load(vm.context,name)}catch(_:java.io.IOException){return@forEach}
            if(sheet !in value)value=value+sheet
        }
    }
    val pref=remember{vm.context.getSharedPreferences("layers04",0)}
    var allow by remember{mutableStateOf(pref.getBoolean("tiles",pref.getBoolean("online",false)))}
    var research by remember{mutableStateOf(vm.context.publicInfoEnabled())}
    DisposableEffect(pref){
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener{_,_->research=vm.context.publicInfoEnabled()}
        pref.registerOnSharedPreferenceChangeListener(listener)
        onDispose{pref.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    val revision by PublicData.revision.collectAsState()
    val points=remember(list,hints,sheets,revision,districtsReady){
        val exact=list.mapIndexed{i,s->
            s.confirmedPoint(vm.context,hints[i],sheets)
        }
        list.mapIndexed{i,s->
            val town=hints[i]
            val known=exact[i]
            if(known!=null || s.latitude!=null || s.longitude!=null || s.type!=ItemType.SIGHTSEEING || town==null)known?.project()
            else {
                val names=sheets.firstOrNull{it.center==CityAtlas.center(town)}?.names
                val parts=names?.get(s.title.removePrefix(town))
                if(parts==null)null else {
                    val neighbors=listOf(i-1,i+1).filter{list.getOrNull(it)?.dayId==s.dayId && it in list.indices && hints[it]==town}.mapNotNull{exact[it]}
                    streetRepresentative(parts,neighbors)?.point?.project()
                }
            }
        }
    }
    LaunchedEffect(list,research,hints,vm.focus,sheets){
        if(research){
            val work=list.indices.sortedBy{if(list[it].id==vm.focus)-1 else it}.mapNotNull{i->
                val s=list[i]
                val key=s.lookupKey(hints[i]) ?: return@mapNotNull null
                key to CityAtlas.point(s,hints[i],sheets)
            }.distinctBy{it.first}
            vm.researchQueue(work)
        }
    }
    val roads by produceState<Map<Int,List<Pair<Double,Double>>>>(emptyMap(),list,points){
        value=emptyMap()
        val lines=mutableMapOf<Int,List<Pair<Double,Double>>>()
        for(i in 1 until list.size){
            val end=list[i]
            if(end.dayId!=list[i-1].dayId || " OSRM · " !in end.arrival())continue
            val a=list[i-1].confirmedPoint(vm.context,hints[i-1],sheets) ?: continue
            val z=end.confirmedPoint(vm.context,hints[i],sheets) ?: continue
            val route=try{vm.openAtlas.routes(a,z,end.arrival().substringBefore(" "),true)}
                catch(e:CancellationException){throw e}catch(_:Exception){continue}
            if(end.arrival().contains("· ${route.distanceMeters} 米，") && route.durationMinutes==end.approach){
                lines[i-1]=route.points.map{it.project()}
            }
        }
        value=lines
    }
    val all=remember(points){points.filterNotNull()}
    val region=remember(list,keys){keys.any{it in setOf("海口","文昌","琼海","万宁","三亚")} || list.any{islandPoint(it.address)!=null}}
    val provinceFile=when{
        region->"hainan.bin"
        keys.any{it in setOf("福建","福州","厦门","泉州","漳州","平潭")}->"fujian.bin"
        else->null
    }
    val paths by produceState<List<android.graphics.Path>?>(null,provinceFile){
        value=provinceFile?.let{regional[it]}
        if(provinceFile!=null && value==null)value=withContext(Dispatchers.IO){province(vm.context,provinceFile)}
    }
    val center=CityAtlas.center(hints.firstOrNull() ?: hints.lastOrNull())?.project()
    var pick by remember {mutableStateOf<Pair<Double,Double>?>(null)}
    var choose by remember {mutableStateOf(false)}
    var insert by remember {mutableStateOf(false)}
    val canAdd=b.trip.id!="preview" && b.days.isNotEmpty() && list.all{it.tripId==b.trip.id}
    val active=if(scope=="all" || scope.startsWith("draft"))-1 else list.indexOfFirst{it.id==vm.focus}
    var whole by rememberSaveable(b.trip.id){mutableStateOf(false)}
    val district=remember(active,list,sheets){
        val s=list.getOrNull(active)
        val query=s?.address ?: s?.title
        if(query==null)null else sheets.flatMap{it.labels}.filter{it.kind in setOf("town","suburb","quarter","village") &&
            it.name.removeSuffix("镇").length>=2 && it.name.removeSuffix("镇") in query}.distinctBy{it.id}.singleOrNull()
    }
    val bounds=remember(points,active,region,center,keys,whole,scope,district){
        val local=if(!whole && region && scope=="all")points.filterNotNull().filter{OpenPin(it.first,it.second).latitude in 18.0..20.4} else all
        val selected=points.getOrNull(active)
        if(selected!=null)listOf(selected)
        else if(active>=0 && district!=null)listOf(district.point.project())
        else if(active>=0)listOfNotNull(points.getOrNull(active-1),points.getOrNull(active+1)).ifEmpty{local.ifEmpty{listOf(center ?: (.5 to .5))}}
        else local.ifEmpty{all}.ifEmpty{listOf(center ?: (.5 to .5))}
    }
    val start=bounds.minOf{it.first};val top=bounds.minOf{it.second}
    val dx=bounds.maxOf{it.first}-start;val dy=bounds.maxOf{it.second}-top
    var ask by remember {mutableStateOf(false)}
    var pan by rememberSaveable(scope) {mutableStateOf(false)}
    var x by rememberSaveable(scope) {mutableDoubleStateOf(start+dx/2)}
    var y by rememberSaveable(scope) {mutableDoubleStateOf(top+dy/2)}
    var level by rememberSaveable(scope) {mutableFloatStateOf(14f)}
    var group by remember(scope,list) {mutableStateOf(listOf<Int>())}
    LaunchedEffect(vm.focus,active,scope){
        points.getOrNull(active)?.let{p->
            if(pan){x=p.first;y=p.second;level=15f}
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().background(if(C.surface.luminance()>.5f)Color(0xffeaf1f5)else Tint)){
        val dayColors=listOf(Color(0xff005edb),Color(0xff2355a9),Color(0xff00a891),Color(0xff9866d6),Color(0xffd95080),Color(0xff008699),Color(0xffb27c1e))
        val dayIndex=remember(b.days){b.days.associate{it.id to it.dayIndex}}
        fun color(i:Int)=dayColors[((dayIndex[list[i].dayId] ?: 1)-1).mod(dayColors.size)]
        val density=LocalDensity.current.density
        val w=constraints.maxWidth.toFloat();val h=constraints.maxHeight.toFloat()
        val inset=if(height<145) 22*density else 0f
        val fit=if(all.isEmpty())if(center!=null)12.6f else 2f else log2(min(w*.69/(dx+1e-10),(h-64*density-inset).coerceAtLeast(1f)*.59/(dy+1e-10))/(density*256)).toFloat().coerceIn(2f,15f)
        val zoom=if(pan)level else if(active>=0 && points[active]==null)minOf(fit,13f) else fit
        val cx=if(pan)x else start+dx/2
        val cy=if(pan)y else top+dy/2
        val scale=2.0.pow(zoom.toDouble())*256*density
        fun pos(p:Pair<Double,Double>)=Offset(((p.first-cx)*scale+w/2).toFloat(),((p.second-cy)*scale+h/2).toFloat())
        val visibleSheets=sheets.filter{
            val pos=pos(it.center.project())
            val margin=scale*.0015
            pos.x.toDouble() in -margin..w+margin && pos.y.toDouble() in -margin..h+margin
        }
        if(zoom<11.5f)paths?.let{layer ->
            key(provinceFile){ProvinceLayer(layer,w,h,density,cx,cy,scale)}
        }
        if(provinceFile==null || zoom>=9.5f)visibleSheets.forEach{sheet->key(sheet.center){CityLayer(sheet,w,h,density,cx,cy,scale)}}
        val dark=C.surface.luminance()<.45f
        if(allow)key(dark){StreetLayer(OpenPin(cx,cy),zoom,dark)}
        fun at(p:Offset)=(cx+(p.x-w/2)/scale).coerceIn(0.0,1.0) to (cy+(p.y-h/2)/scale).coerceIn(0.0,1.0)
        Box(Modifier.fillMaxSize().pointerInput(cx,cy,scale,canAdd,pick!=null){
            detectTapGestures(onLongPress={if(canAdd)pick=at(it)},onTap={if(pick!=null)pick=at(it)})
        }.pointerInput(points,w,h,pick!=null){
            detectTransformGestures{anchor,delta,f,_->
                if(pick!=null && f==1f){
                    val pin=pick!!
                    val factor=2.0.pow((if(pan)level else fit).toDouble())*256*density
                    pick=(pin.first+delta.x/factor).coerceIn(0.0,1.0) to (pin.second+delta.y/factor).coerceIn(0.0,1.0)
                    return@detectTransformGestures
                }
                if(!pan){x=start+dx/2;y=top+dy/2;level=fit;pan=true}
                val factor=2.0.pow(level.toDouble())*256*density
                level=(level+log2(f)).coerceIn(2f,18f)
                val next=2.0.pow(level.toDouble())*256*density
                x=(x+(anchor.x-w/2)*(1/factor-1/next)-delta.x/next).coerceIn(0.0,1.0)
                y=(y+(anchor.y-h/2)*(1/factor-1/next)-delta.y/next).coerceIn(0.0,1.0)
            }
        }){
            val pins=points.map {it?.let(::pos)}
            Canvas(Modifier.fillMaxSize()){
                // A meal idea or a hotel search area should not split the entire
                // day into isolated pins. Never bridge a missing attraction or a new day.
                var prior=-1
                for(j in pins.indices){
                    val current=pins[j]
                    if(current==null){
                        if(list[j].type in listOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY))prior=-1
                        continue
                    }
                    if(prior>=0 && j>prior+1 && list[j].dayId==list[prior].dayId){
                        val first=pins[prior]!!
                        drawLine(color(j).copy(.72f),first,current,2.dp.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(7f*density,5f*density)))
                    }
                    prior=j
                }
                pins.zipWithNext().forEachIndexed{i,(a,z)->if(a!=null && z!=null && list[i].dayId==list[i+1].dayId && a!=z && (a-z).getDistance()>15*density){
                    val line=roads[i]
                    if(line!=null){
                        val path=Path()
                        line.forEachIndexed{j,xy->val p=pos(xy);if(j==0)path.moveTo(p.x,p.y) else path.lineTo(p.x,p.y)}
                        drawPath(path,Color.White,style=androidx.compose.ui.graphics.drawscope.Stroke(6.dp.toPx(),join=StrokeJoin.Round))
                        drawPath(path,color(i),style=androidx.compose.ui.graphics.drawscope.Stroke(3.4.dp.toPx(),join=StrokeJoin.Round))
                        return@forEachIndexed
                    }
                    drawLine(Color.White.copy(.7f),a,z,4.dp.toPx())
                    drawLine(color(i).copy(.85f),a,z,2.2.dp.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(16f,9f)))
                }}
            }
            val numbers=remember(list){val counts=mutableMapOf<String?,Int>(); list.map{ s-> ((counts[s.dayId]?:0)+1).also{counts[s.dayId]=it} }}
            val cities=remember(list){list.map{it.mapCity()}}
            val placed=mutableListOf<Int>()
            val labels=mutableListOf<Offset>()
            val claimed=mutableSetOf<Int>()
            pins.indices.sortedBy{if(it==active)-1 else it}.forEach{i->
                val p=pins[i] ?:return@forEach
                if(i in claimed || p.x !in 0f..w || p.y !in 0f..(h-16*density))return@forEach
                placed+=i
                val nearby=pins.indices.filter{j->j !in claimed && pins[j]?.let{it.x in 0f..w && it.y in 0f..(h-16*density) && (it-p).getDistance()<36*density}==true}
                claimed.addAll(nearby)
                val towns=nearby.mapNotNull{cities[it]}.distinct()
                val sameDay=nearby.map{list[it].dayId}.distinct().singleOrNull()
                val tag=dayIndex[sameDay]?.takeIf{scope=="all"}?.let{"D$it "}.orEmpty()
                val groupName=tag+when{
                    towns.size>1 -> "跨城 · ${nearby.size} 段"
                    towns.size==1 && nearby.all{cities[it]==towns.first()} -> towns.first()
                    else -> list[i].title.substringAfterLast("→").trim()
                }
                fun choosePoint(){if(nearby.size>1)group=nearby else select(list[i])}
                val selected=active==i && nearby.size==1
                val fg=if(selected)Color(0xffbf480c) else color(i)
                Box(Modifier.offset{IntOffset((p.x-18*density).roundToInt(),(p.y-18*density).roundToInt())}
                    .size(36.dp).background(fg,CircleShape).border(2.dp,Color.White,CircleShape)
                    .clip(CircleShape).clickable(onClickLabel=if(nearby.size>1)"查看$groupName 的 ${nearby.size} 段" else list[i].title){choosePoint()},contentAlignment=Alignment.Center){
                    Head(if(selected)"${numbers[i]}" else if(nearby.size>1)"${nearby.size}处" else "${numbers[i]}",13,Color.White)
                }
                val cx=p.x.coerceIn(53*density,maxOf(53*density,w-53*density))
                val label=Offset(cx,p.y+29*density)
                val room=labels.none{k-> kotlin.math.abs(k.x-cx)<108*density && kotlin.math.abs(k.y-label.y)<24*density} &&
                    pins.none{k->k!=null && kotlin.math.abs(k.x-cx)<71*density && kotlin.math.abs(k.y-label.y)<28*density && (k-p).getDistance()>=30*density}
                if(height>135 && (selected || room && (all.size<4 || placed.size<=6 && h>200*density)) && p.y<h-49*density){
                 labels+=label
                 Box(Modifier.offset{IntOffset((cx-53*density).roundToInt(),(p.y+19*density).roundToInt())}.width(106.dp),contentAlignment=Alignment.Center){
                    Text(if(selected)list[i].title else if(nearby.size>1)groupName else list[i].address ?: list[i].title,Modifier.background(C.surface.copy(.92f),Curve).clickable{choosePoint()}.padding(horizontal=5.dp),fontSize=12.sp,lineHeight=17.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                 }
                }
            }
        }
        pick?.let{p->
            val pos=pos(p)
            Icon(Icons.Rounded.Place,"落点",Modifier.offset{IntOffset((pos.x-20*density).toInt(),(pos.y-39*density).toInt())}.size(40.dp),Color(0xffd93953))
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom=39.dp).background(C.surface,CircleShape)){
                Action("取消"){pick=null}
                Action("插入行程",filled=true){insert=true}
            }
        }
        if(height>185 && h>110*density){
            Row(Modifier.align(Alignment.TopStart).padding(start=66.dp,top=8.dp)){
                if(pan)RoundIcon(Icons.Rounded.MyLocation,"回中",C.surface,Ink,48){pan=false}
                else if(scope=="all" && region)Box(Modifier.background(C.surface,CircleShape)){Action(if(whole)"岛内行程" else "含往返"){whole=!whole}}
                if(canAdd && pan)RoundIcon(Icons.Rounded.AddLocationAlt,"地图选点",C.surface,Ink,44){pick=cx to cy}
            }
            Box(Modifier.align(Alignment.BottomEnd).padding(end=10.dp,bottom=36.dp)){
                RoundIcon(Icons.Rounded.Layers,"地图图层",C.surface,Ink,48){ask=true}
            }
            if(visibleSheets.isEmpty() && provinceFile==null && all.isEmpty() && !allow && h>130*density)Box(Modifier.align(Alignment.Center).background(C.surface,Curve).padding(8.dp)){
                if(center==null)Action("选择地图区域",Icons.Rounded.Public){choose=true}
                else Action("${hints.firstOrNull()} · 查看在线街道",Icons.Rounded.Public){ask=true}
            }
        }
        val wanted=remember(list){list.indices.filter{list[it].needsPin()}}
        val missing=remember(wanted,points){wanted.filter{points[it]==null}}
        if(active<0 && missing.isNotEmpty() && height>145){
            val first=missing.first()
            Box(Modifier.align(Alignment.BottomStart).padding(start=12.dp,bottom=38.dp,end=70.dp).background(C.surface,Curve)
                .clickable{select(list[first])}.heightIn(min=48.dp).padding(horizontal=12.dp),contentAlignment=Alignment.Center){
                Text(list[first].title+" 待定位"+(if(missing.size>1)" 等 "+missing.size+" 处" else "")+"  ›",fontSize=13.sp,color=Blue,maxLines=2)
            }
        }
        if(active in missing && height>145)Box(Modifier.align(Alignment.BottomCenter).padding(bottom=58.dp).background(C.surface,Curve).padding(10.dp)){
            Caption((district?.let{it.name+"片区 · "} ?: "")+list[active].title+" · 位置待确认")
        }
        Box(Modifier.align(Alignment.BottomStart).padding(bottom=16.dp).background(C.surface.copy(.92f)).padding(horizontal=8.dp)){
            Text((if(allow)"OpenFreeMap · OpenMapTiles · © OSM " else if(paths!=null && zoom<11.5f || visibleSheets.isNotEmpty())"© OpenStreetMap " else "暂无街道图 ")+(if(wanted.isEmpty())"· 无需定位" else "· 已定位 ${wanted.size-missing.size} 处 · ")+(if(roads.isEmpty())"虚线仅站序" else "实线路网 · 虚线站序"),fontSize=10.sp,lineHeight=16.sp,color=Sub)
        }
    }
    if(choose)AlertDialog(onDismissRequest={choose=false},title={Head("离线城市地图")},text={
        LazyColumn{items(CityAtlas.options){c->Menu(c){regionPick=c;pan=false;choose=false}}}
    },confirmButton={Action("关闭"){choose=false}})
    if(insert && pick!=null) {
        val geo=OpenPin(pick!!.first,pick!!.second)
        var d by remember{mutableStateOf(b.day(vm.dayId) ?: b.days.first())}
        var before by remember(d){mutableStateOf<ItemEntity?>(null)}
        var title by remember{mutableStateOf("")}
        val nearby=remember(geo,sheets){sheets.flatMap{it.labels}.map{it to it.point.metres(geo)}.filter{it.second<450}.sortedBy{it.second}.take(3)}
        AlertDialog(onDismissRequest={insert=false},title={Head("把落点加入行程")},text={Column(Modifier.verticalScroll(rememberScrollState())){
            Caption("拖动地图上的红针可纠偏。附近地点仅供参考。")
            Field(title,"地点名称"){title=it}
            nearby.forEach{(site,m)->Menu(site.name,"约 ${m.roundToInt()} 米"){title=site.name}}
            Strip{b.days.forEach{day->DayTab("D${day.dayIndex}",day==d){d=day}}}
            Menu(if(before==null)"✓  放在最后" else "放在最后"){before=null}
            b.on(d.id).forEach{next->Menu((if(next==before)"✓  " else "")+"在「${next.title}」之前"){before=next}}
        }},confirmButton={Action("预览",filled=true){
            val rows=b.on(d.id)
            val end=before?.sortOrder ?: ((rows.lastOrNull()?.sortOrder ?: 0)+2000)
            val start=rows.lastOrNull{it.sortOrder<end}?.sortOrder ?: (end-2000)
            vm.change(b,listOf(Op("stop","",mapOf("title" to title.ifBlank{"地图落点"},"dayId" to d.id,
                "sortOrder" to (start+(end-start)/2).toString(),"latitude" to geo.latitude.toString(),"longitude" to geo.longitude.toString(),"datum" to "WGS84","sourceType" to "手动落点"))),true)
            insert=false;pick=null
        }},dismissButton={Action("继续纠偏"){insert=false}})
    }
    if(group.isNotEmpty())AlertDialog(onDismissRequest={group=emptyList()},title={Head("选择地点")},text={Column(Modifier.verticalScroll(rememberScrollState())){
        group.filter{it in list.indices}.forEach {i->
            val stop=list[i]
            val day=b.day(stop.dayId)
            val ordinal=list.take(i+1).count{it.dayId==stop.dayId}
            val detail=listOfNotNull(day?.let{"D${it.dayIndex}"},stop.startLocalTime,stop.mapCity()).joinToString("  ·  ")
            Menu("$ordinal  "+stop.title,detail){select(stop);group=emptyList()}
        }
    }},confirmButton={Action("返回"){group=emptyList()}})
    if(ask){
        var tiles by remember{mutableStateOf(allow)}
        var sites by remember{mutableStateOf(research)}
        AlertDialog(onDismissRequest={ask=false},title={Head("地图与资料")},text={Column(Modifier.verticalScroll(rememberScrollState())){
            Row(verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Head("在线街道",16)};Switch(tiles,{tiles=it})
            }
            Caption("OpenFreeMap 仅接收当前视窗瓦片编号。")
            Gap()
            Row(verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Head("公开旅行资料",16)};Switch(sites,{sites=it})
            }
            Caption("向维基百科、维基数据与共享资源查询公开景点名称和城市。Open-Meteo 接收城市中心坐标。关闭后保留已下载内容。")
            Gap()
            Caption("© OpenStreetMap contributors · OpenMapTiles · OpenFreeMap · GeoNames CC BY 4.0")
            if(canAdd)Action("地图选点",Icons.Rounded.AddLocationAlt){ask=false;pick=if(pan)x to y else start+dx/2 to top+dy/2}
            Action("地图署名与许可"){vm.context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://www.openstreetmap.org/copyright")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
        }},confirmButton={Action("保存",filled=true){
            pref.edit().putBoolean("tiles",tiles).putBoolean("research",sites).apply()
            allow=tiles;research=sites;if(!sites)vm.researchQueue(emptyList());ask=false
        }},dismissButton={Action("取消"){ask=false}})
    }
}
