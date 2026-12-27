package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.math.*

/** Numbers belong to visits. Places with no resolved coordinates count in the
 * journal but never get an arbitrary pin at the centre of their city. */
internal data class TravelPassport(
    val visits:List<FootprintRow>,val cities:Int,val regions:Int,val pins:List<MapXY>
)

internal fun travelPassport(visits:List<FootprintRow>):TravelPassport{
    val codes=mutableSetOf<String>()
    val cities=mutableSetOf<Pair<String?,String>>()
    val pins=linkedSetOf<MapXY>()
    val regions=mutableMapOf<String,Pair<String,String?>?>()
    for(row in visits) {
        val city=row.city?.trim()?.takeUnless{it.isEmpty() || it in setOf("未知","未填写","未指定","待定")}
        val code=row.countryCode?.uppercase()?.takeIf{it.length==2 && it.all{c->c in 'A'..'Z'} && it!="XX"}
            ?:city?.let{regions.getOrPut(it){CityAtlas.temporalRegion(it)}?.second}
        if(code!=null)codes.add(code)
        if(city!=null)cities.add(code to city.removeSuffix("市"))
        if(row.unresolved || pins.size>=500)continue
        val point=when{
            row.latitude!=null || row.longitude!=null->{
                if(row.datum=="WGS84" && row.latitude!=null && row.longitude!=null &&
                    row.latitude in -85.0..85.0 && row.longitude in -180.0..180.0)
                    GeoPoint(row.latitude,row.longitude) else null
            }
            city!=null && row.type in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY)->
                ItemEntity(row.id,row.tripId,row.dayId,PoolState.TRIP_POOL,row.type,row.title,city=city,
                    sortOrder=0,createdAt="",updatedAt="").worldPoint(city)
            else->null
        }
        if(point!=null)pins.add(point.project())
    }
    return TravelPassport(visits,cities.size,codes.size,pins.toList())
}

@Composable private fun PassportStamp(count:Int?,modifier:Modifier=Modifier){
    val ink=coal.copy(alpha=.81f)
    val label=count?.toString() ?: "–"
    Box(modifier.rotate(-15f).clearAndSetSemantics{contentDescription="打卡 "+label+" 站"},
        contentAlignment=Alignment.Center){
        Canvas(Modifier.matchParentSize()){
            val r=size.minDimension/2
            drawCircle(ink,r*.965f,style=Stroke(.85.dp.toPx()))
            drawCircle(ink.copy(alpha=.52f),r*.902f,style=Stroke(.45.dp.toPx()))
            val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
                color=ink.toArgb()
                textSize=r*.228f
                typeface=android.graphics.Typeface.create("monospace",android.graphics.Typeface.BOLD)
                textAlign=android.graphics.Paint.Align.CENTER
            }
            fun arc(s:String,first:Float,step:Float){
                s.forEachIndexed{i,c->
                    val a=first+step*i
                    rotate(a){
                        drawIntoCanvas{it.nativeCanvas.drawText(c.toString(),r,r*.325f,pen)}
                    }
                }
            }
            arc("ALONG  TRAVEL",-79f,13.2f)
            arc("· JOURNAL ·",120f,12f)
            drawCircle(ink,r*.032f,center=Offset(r*.22f,r))
            drawCircle(ink,r*.032f,center=Offset(r*1.78f,r))
        }
        Column(horizontalAlignment=Alignment.CenterHorizontally){
            val size=if(label.length>4)13 else 17
            Text(label,fontSize=(size/LocalDensity.current.fontScale).sp,
                lineHeight=((size+1)/LocalDensity.current.fontScale).sp,fontWeight=FontWeight.Bold,color=ink)
            Text("打 卡",fontSize=(10/LocalDensity.current.fontScale).sp,
                lineHeight=(13/LocalDensity.current.fontScale).sp,fontWeight=FontWeight.SemiBold,color=ink)
        }
    }
}

/** Original local avatar. An itinerary attachment is never picked for the user. */
@Composable private fun TravelPortrait(modifier:Modifier){
    Canvas(modifier.background(Color.White).padding(3.dp)){
        val w=size.width;val h=size.height
        drawRect(Brush.verticalGradient(listOf(Color(0xff86d7f7),Color(0xffdef3f7))))
        drawCircle(Color(0xffffea9d),w*.14f,Offset(w*.72f,h*.25f))
        fun wave(y:Float,control:Float,end:Float,ink:Color){
            val path=Path().apply{
                moveTo(0f,h*y)
                cubicTo(w*.36f,h*control,w*.53f,h*end,w,h*end)
                lineTo(w,h);lineTo(0f,h);close()
            }
            drawPath(path,ink)
        }
        wave(.68f,.64f,.49f,Color(0xff75bfc6))
        wave(.52f,.49f,.7f,Color(0xff4a9ca8))
        wave(.72f,.72f,.67f,Color(0xff2c8eca))
        wave(.84f,.8f,.75f,Color(0xff2178af))
        val sail=Path().apply{
            moveTo(w*.5f,h*.36f);lineTo(w*.5f,h*.73f);lineTo(w*.23f,h*.73f);close()
            moveTo(w*.54f,h*.5f);lineTo(w*.72f,h*.73f);lineTo(w*.54f,h*.73f);close()
        }
        drawPath(sail,Color.White)
        drawLine(Color.White,Offset(w*.26f,h*.77f),Offset(w*.71f,h*.77f),w*.05f,StrokeCap.Round)
        drawLine(Color.White.copy(.66f),Offset(w*.17f,h*.85f),Offset(w*.55f,h*.85f),w*.013f,StrokeCap.Round)
    }
}

@Composable private fun PassportMap(pins:List<MapXY>,focus:GeoPoint?,subtitle:String,
    action:String,click:()->Unit,details:()->Unit){
    val dark=paper!=Color.White
    val scale=LocalDensity.current.density
    val shape=RoundedCornerShape(bottomStart=29.dp,bottomEnd=29.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().height(164.dp).clip(shape)
        .background(if(dark)Color(0xff182d3b) else Color(0xffebf2ef))
        .clickable(role=Role.Button,onClickLabel="查看打卡记录",onClick=details)){
        val width=maxWidth.value
        val height=maxHeight.value
        val view=remember(width,height,pins,focus){
            val camera=when{
                pins.isNotEmpty()->fitCamera(pins,null,width.toDouble(),height.toDouble(),8.0,37.0,
                    maxZoom=13.45f,fraction=.7)
                focus!=null->fitCamera(listOf(focus.project()),null,width.toDouble(),height.toDouble(),
                    0.0,25.0,maxZoom=11.35f)
                else->MapCamera(.5,.46,log2(width/256f).coerceIn(-.5f,1.9f))
            }
            MapViewport(camera,width,height,height)
        }
        if(view.camera.zoom<10f)EarthLayer(view,scale,dark)
        val stage=regionalStage(view,dark,pins,emptySet())
        if(stage==RegionalStage.EMPTY && view.camera.zoom>=10f){
            // The world layer is coarser. Preserve pin positions in the identical projection.
            EarthLayer(view,scale,dark)
        }
        val visible=remember(view,pins){
            val drawn=mutableListOf<Offset>()
            pins.forEach{p->
                val at=view.projected(p)
                if(at.x in 12f..width-12 && at.y in 12f..height-12 &&
                    drawn.none{(it-at).getDistance()<21f})drawn.add(at)
            }
            drawn
        }
        Canvas(Modifier.matchParentSize()){
            val colors=listOf(Color(0xff65e8b9),Color(0xfffdb674),Color(0xffb89df8),Color(0xfff795c9))
            visible.forEachIndexed{idx,point->
                val c=point*density;val r=10.dp.toPx()
                drawCircle(Color.Black.copy(.1f),r*1.18f,c+Offset(0f,r*.15f))
                drawCircle(Color.White,r*1.12f,c)
                drawCircle(colors[idx%colors.size],r,c)
                val ink=Color(0xff313135)
                for(dx in listOf(-.29f,.29f))drawCircle(ink,r*.093f,c+Offset(r*dx,-r*.18f))
                drawArc(ink,20f,140f,false,topLeft=c-Offset(.42f*r,.4f*r),size=Size(.84f*r,.84f*r),
                    style=Stroke(r*.11f,cap=StrokeCap.Round))
            }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start=12.dp,bottom=10.dp,end=124.dp)){
            Text(subtitle,modifier=Modifier.background(paper.copy(.91f),RoundedCornerShape(8.dp))
                .padding(horizontal=7.dp,vertical=4.dp),fontSize=11.sp,lineHeight=15.sp,color=Ink,
                maxLines=2,overflow=TextOverflow.Ellipsis)
            Text("© OpenStreetMap",modifier=Modifier.padding(top=2.dp)
                .background(paper.copy(.88f),RoundedCornerShape(4.dp)).padding(horizontal=3.dp),
                fontSize=10.sp,lineHeight=13.sp,color=Sub)
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(end=15.dp,bottom=10.dp).heightIn(min=48.dp),
            contentAlignment=Alignment.Center){
            TripCapsule(action,null,black=true,height=38,perform=click)
        }
    }
}

@Composable private fun PassportInfo(vm:MainViewModel,data:TravelPassport?,b:Book?,openJournal:()->Unit){
    val dark=paper!=Color.White
    val preferences=remember(vm){vm.context.getSharedPreferences("traveller",0)}
    var nickname by remember{mutableStateOf(preferences.getString("name",null).orEmpty())}
    var editing by rememberSaveable{mutableStateOf(false)}
    val shape=RoundedCornerShape(29.dp)
    val backdrop=if(dark)listOf(Color(0xff192f44),Color(0xff213740))
        else listOf(Color(0xffecf9ff),Color(0xffecf3f7))
    val index by CityAtlas.indexed.collectAsState()
    val focus=remember(index,b?.trip?.id,b?.days){CityAtlas.center(b?.days?.firstOrNull()?.primaryCity)}
    Column(Modifier.fillMaxWidth().clip(shape).background(Brush.verticalGradient(backdrop))) {
        Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="编辑个人资料"){editing=true}
            .padding(start=16.dp,end=13.dp,top=24.dp,bottom=24.dp),
            verticalAlignment=Alignment.CenterVertically){
            TravelPortrait(Modifier.size(65.dp,84.dp).shadow(3.dp,RectangleShape,ambientColor=Color.Black.copy(.16f)))
            Space(13)
            Column(Modifier.weight(1f)){
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Caption("昵称");Space(5)
                    Icon(Icons.Outlined.Edit,null,Modifier.size(12.dp),Sub)
                }
                Text(nickname.ifBlank{"旅行者"},color=coal,fontWeight=FontWeight.SemiBold,
                    fontSize=17.sp,lineHeight=23.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                Gap(10)
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    for((label,n) in listOf("城市" to data?.cities,"国家/地区" to data?.regions)){
                        Column(Modifier.weight(if(label=="城市").8f else 1.3f,fill=false)){
                            Text(label,color=Sub,fontSize=11.sp,lineHeight=16.sp)
                            Text(n?.toString() ?: "–",fontWeight=FontWeight.SemiBold,color=coal,
                                fontSize=18.sp,lineHeight=21.sp)
                        }
                    }
                }
            }
            PassportStamp(data?.visits?.size,Modifier.size(77.dp))
        }
        val pins=data?.pins.orEmpty()
        val next=b?.current
        PassportMap(pins,focus,
            when{
                data==null->"正在读取足迹"
                pins.isNotEmpty()->"我的足迹"
                data.visits.isNotEmpty()->"打卡地点待定位"
                focus!=null->"行程所在城市"
                else->"还没有打卡"
            },if(next!=null)"去打卡" else if(pins.isNotEmpty())"看足迹" else "添加行程",
            click={
                if(next!=null)vm.locate(next,"跟走")
                else if(pins.isNotEmpty())openJournal()
                else vm.newWish()
            },details=openJournal)
    }
    if(editing) {
        var name by rememberSaveable {mutableStateOf(nickname)}
        Panel({editing=false},footer={
            Gap(16)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Action("取消"){editing=false}
                Spacer(Modifier.weight(1f))
                TripCapsule("保存",null,black=true){
                    nickname=name.trim()
                    preferences.edit().putString("name",nickname).apply()
                    editing=false
                }
            }
        }){
            Head("个人资料",21);Gap(20)
            Field(name,"昵称"){name=it.filterNot(Char::isISOControl).take(24)}
            Gap(9);Caption("只在这台设备上显示。留空会显示“旅行者”。")
        }
    }
}

private val pastels=listOf(0xfff9f2c5,0xffcdf4e7,0xffeae4ff,0xffffecd9,0xffd7ebff)
private val scraps=listOf(Icons.Outlined.LocalCafe,Icons.Outlined.Place,Icons.Outlined.CameraAlt,
    Icons.Outlined.Terrain,Icons.Outlined.Train)

@Composable private fun TravelStub(title:String,art:Int,modifier:Modifier,city:String?=null) {
    val bg=Color(pastels[art%pastels.size])
    val ink=Color(0xff181c23)
    Box(modifier.clip(RoundedCornerShape(6.dp)).drawBehind{
        val gap=7.dp.toPx()
        val inset=1.7.dp.toPx()
        drawRect(bg,topLeft=Offset(inset,inset),size=Size(size.width-2*inset,size.height))
        var x=gap/2
        while(x<size.width){
            drawCircle(bg,gap*.45f,Offset(x,gap*.5f));x+=gap
        }
        var y=gap/2
        while(y<size.height){
            for(edge in listOf(gap/2,size.width-gap/2))drawCircle(bg,gap*.45f,Offset(edge,y))
            y+=gap
        }
    }.padding(horizontal=9.dp,vertical=9.dp)){
        Column {
            Text(title,color=ink,fontSize=12.sp,lineHeight=16.sp,fontWeight=FontWeight.Medium,
                maxLines=2,overflow=TextOverflow.Ellipsis)
            city?.takeIf{it.isNotBlank()}?.let{
                Text(it,fontSize=10.sp,lineHeight=14.sp,color=ink.copy(.69f),maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).rotate(if(art%2==0)-8f else 9f)
            .size(39.dp).background(Color.White.copy(.78f),CircleShape),
            contentAlignment=Alignment.Center){
            Icon(scraps[art%scraps.size],null,tint=ink.copy(.78f),modifier=Modifier.size(23.dp))
        }
    }
}

@Composable private fun FavouritePocket(places:List<PlaceEntity>,click:()->Unit){
    val shape=RoundedCornerShape(25.dp)
    val dark=paper!=Color.White
    val bottom=if(dark)listOf(Tint,Color(0xff233848),Color(0xff23364f))
        else listOf(Color(0xfffafafa),Color(0xfff4f5f6),Color(0xffdceefb))
    Box(Modifier.fillMaxWidth().clip(shape).background(chalk).clickable(role=Role.Button,onClick=click)){
        val latest=remember(places){places.sortedByDescending{it.updatedAt}.take(2)}
        Row(Modifier.align(Alignment.BottomEnd).padding(end=17.dp)) {
            if(latest.isEmpty()){
                Box(Modifier.offset(y=10.dp).size(86.dp,93.dp).rotate(13f)
                    .background(Color(0xffdbeef4),RoundedCornerShape(12.dp)).padding(12.dp)){
                    Icon(Icons.Outlined.BookmarkBorder,null,tint=Color(0xff548698),modifier=Modifier.size(25.dp))
                }
            }else{
                latest.forEachIndexed{i,place->
                    TravelStub(place.name,i+2,Modifier.offset(x=if(i==0 && latest.size>1)15.dp else 0.dp,
                        y=9.dp).size(68.dp,94.dp).rotate(if(i==0)-11f else 11f))
                }
            }
        }
        Column(Modifier.fillMaxWidth()){
            Text("我收藏的地点",modifier=Modifier.padding(start=16.dp,end=154.dp,top=16.dp,bottom=10.dp),
                fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.SemiBold,color=coal)
            Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(bottom))
                .padding(horizontal=16.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                Text(places.size.toString(),color=coal,fontSize=22.sp,fontWeight=FontWeight.SemiBold)
                Spacer(Modifier.weight(1f));Icon(Icons.Outlined.ChevronRight,null,tint=Sub,modifier=Modifier.size(18.dp))
            }
        }
    }
}

@Composable internal fun TravellerProfile(vm:MainViewModel,trips:List<TripEntity>,b:Book?){
    val indexed by CityAtlas.indexed.collectAsState()
    val data by remember(vm,indexed){
        vm.repo.footprints().distinctUntilChanged().map{travelPassport(it)}.flowOn(Dispatchers.Default)
    }.collectAsState(initial=null)
    val places by remember(vm){vm.repo.places}.collectAsState(emptyList())
    val recent=remember(data){data?.visits.orEmpty().distinctBy{it.tripId}.take(3)}
    var history by rememberSaveable {mutableStateOf(false)}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(start=20.dp,end=20.dp,top=10.dp,bottom=28.dp),
        verticalArrangement=Arrangement.spacedBy(13.dp)){
        PassportInfo(vm,data,b){history=true}
        val shape=RoundedCornerShape(23.dp)
        Column(Modifier.fillMaxWidth().clip(shape).background(chalk)
            .clickable(role=Role.Button,onClickLabel="查看打卡记录"){history=true}
            .padding(start=15.dp,end=15.dp,top=14.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("我的打卡"+(data?.let{" · "+it.visits.size} ?: ""),modifier=Modifier.weight(1f),
                    color=coal,fontWeight=FontWeight.SemiBold,fontSize=16.sp,lineHeight=22.sp)
                Icon(Icons.Outlined.ChevronRight,null,Modifier.size(18.dp),muted)
            }
            if(recent.isEmpty()){
                Gap(5);Caption("在行程里打卡，就能在这里回顾走过的地方。")
                Gap(16)
            }else{
                Gap(11)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    for((i,row)in recent.withIndex())
                        TravelStub(row.title,i,Modifier.weight(1f).height(111.dp),row.city)
                    if(recent.size<3)Spacer(Modifier.weight((3-recent.size).toFloat()))
                }
            }
        }
        FavouritePocket(places){vm.go("收藏")}
        PaperGroup{
            PaperRow("规划记录",Icons.Outlined.History,end=if(vm.cloud.active)"进行中" else if(vm.cloud.unread)"有新进展" else null){vm.go("规划记录")}
            if(b!=null){
                Line()
                PaperRow("旅行回顾",Icons.Outlined.PhotoLibrary,b.trip.name){vm.go("回顾")}
                Line()
                PaperRow("旅行费用",Icons.Outlined.AccountBalanceWallet){vm.go("花费")}
            }
        }
        PaperGroup{
            PaperRow("导入行程",Icons.Outlined.PostAdd){vm.newWish(true)}
            Line()
            PaperRow("本地示例",Icons.Outlined.MenuBook){vm.go("看看示例")}
        }
        if(vm.updates.showHint || vm.updates.busy)UpdatePanel(vm.updates)
        else PaperGroup{
            PaperRow("检查更新",Icons.Outlined.SystemUpdate,end=com.example.tripexecutor.BuildConfig.VERSION_NAME){
                vm.go("版本更新")
            }
        }
    }
    if(history){
        val rows=data?.visits.orEmpty()
        val names=remember(trips){trips.associate{it.id to it.name}}
        var limit by remember {mutableIntStateOf(40)}
        Panel({history=false}){
            Row(verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Head("打卡记录",22)}
                IconButton(onClick={history=false}){Icon(Icons.Outlined.Close,"关闭打卡记录",tint=coal)}
            }
            Caption("仅统计已完成的地点与交通。地图显示有坐标的近期足迹，虚构演练不计入。")
            Gap(12)
            if(rows.isEmpty())PaperRow("去我的行程",Icons.Outlined.Explore){
                history=false
                if(b!=null)vm.go("日程") else vm.go("旅行",true)
            }
            rows.take(limit).forEach { visit->
                val detail=listOfNotNull(visit.city,visit.date,names[visit.tripId]).joinToString("  ·  ")
                PaperRow(visit.title,Icons.Outlined.Place,detail){
                    history=false
                    vm.choose(visit.tripId)
                    vm.select(visit.dayId,visit.id)
                    vm.go("日程")
                    vm.anchor++
                }
                Line()
            }
            if(rows.size>limit)Action("加载更多"){limit+=40}
        }
    }
}
