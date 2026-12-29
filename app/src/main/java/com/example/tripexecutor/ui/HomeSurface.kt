package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.*

internal fun MainViewModel.planWish(raw:String,solo:Boolean) {
    val wish=raw.trim()
    if(wish.isBlank()){newWish();return}
    val style=if(solo && !overridesSolo(wish))
        "\n默认偏好（以本次明确要求为先）一个人特种兵旅行，早出晚归，尽量详细，保留三餐和返程余量，按片区少走回头路。" else ""
    studio.open(null,text=wish+style,send=true,fresh=true)
}

/** The same 60 dp picture frame and text rhythm as a station in the drawer. */
@Composable internal fun ShelfFrame(picture: Photo?, description: String = "封面原图与来源", show: (Photo) -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    val open = if (picture == null) Modifier else Modifier.clickable(
        role = Role.Button, onClickLabel = description) { show(picture) }
    Box(Modifier.size(60.dp).shadow(4.dp, shape, ambientColor = Color.Black.copy(.32f),
        spotColor = Color.Black.copy(.16f)).background(paper, shape).padding(2.dp)
        .clip(shape).background(Tint).then(open), contentAlignment = Alignment.Center) {
        if (picture == null) Icon(Icons.Outlined.Place, null, Modifier.size(20.dp), tint = Sub)
        else RealImage(picture.uri, description, Modifier.matchParentSize())
    }
}

@Composable internal fun NextTripInput(vm:MainViewModel) {
    if(vm.studio.busy)return
    var query by rememberSaveable{mutableStateOf("")}
    val focus=LocalFocusManager.current
    val shape=CircleShape
    Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=7.dp)
        .shadow(5.dp,shape,ambientColor=Color(0xffa9d9fa).copy(.38f),spotColor=Color(0xffbfb3fc).copy(.28f))
        .background(paper,shape).border(1.dp,
            Brush.horizontalGradient(if(paper==Color.White)listOf(Color(0xffc8ecff),Color(0xffdbd7ff),Color(0xfff4e9ff))
                else listOf(hairline,Blue.copy(.45f))),shape)
        .padding(start=16.dp,end=4.dp,top=2.dp,bottom=2.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(JourneyIcons.assistant,null,Modifier.size(22.dp),coal)
        BasicTextField(query,{query=it},Modifier.weight(1f).heightIn(min=48.dp)
            .semantics{contentDescription="新旅行需求"}.padding(horizontal=10.dp,vertical=13.dp),
            maxLines=4,textStyle=TextStyle(color=Ink,fontSize=15.sp,lineHeight=22.sp),
            cursorBrush=SolidColor(Blue),decorationBox={inner->
                Box{if(query.isEmpty())Text("下一趟想去哪儿？",fontSize=15.sp,lineHeight=22.sp,color=Sub);inner()}
            })
        if(query.isBlank())VoiceButton{query=it}
        else RoundIcon(Icons.Outlined.ArrowUpward,"规划新旅行",Ink,C.surface,48){
            val preference=vm.context.getSharedPreferences("travel-style",0).getBoolean("solo",false)
            focus.clearFocus()
            vm.planWish(query,preference)
            query=""
        }
    }
}

@Composable internal fun CurrentTripRow(vm:MainViewModel,b:Book,today:LocalDate,live:Boolean,pinned:Boolean) {
    val t=b.trip
    val custom=t.cover()
    val ctx=LocalContext.current.applicationContext
    val revision by PublicData.revision.collectAsState()
    val hero by key(t.id,custom) {
        produceState<Photo?>(null,b,revision) {
            value=withContext(Dispatchers.IO){
                if(custom!=null){
                    val chosen=readablePhotos(ctx,listOf(Photo(custom,"旅行封面"))).firstOrNull()
                    if(chosen!=null)return@withContext chosen
                }
                // No remote work and no notes or private attachments on the shelf.
                val towns=b.days.associate{it.id to it.primaryCity}
                val seen=mutableSetOf<String>()
                for(s in b.route) {
                    ensureActive()
                    if(s.type!=ItemType.SIGHTSEEING && s.type!=ItemType.ACTIVITY)continue
                    val candidates=s.loadGallery(ctx,t,s.city ?: towns[s.dayId]).filter{
                        it.specific && it.source!=null && it.uri!=s.photoUri && it.uri !in s.attachments() && seen.add(it.uri)
                    }.take(3)
                    val match=if(candidates.isEmpty())null else readablePhotos(ctx,candidates).maxByOrNull{
                        it.width.toFloat()/it.height.coerceAtLeast(1)
                    }
                    if(match!=null)return@withContext match
                }
                null
            }
        }
    }
    val picture=hero
    var showPhoto by remember(t.id){mutableStateOf(false)}
    var options by remember(t.id){mutableStateOf(false)}
    val upcoming=t.startDate?.let{runCatching{LocalDate.parse(it)}.getOrNull()}
    val status=when{
        t.theme=="虚构演练"->"本地示例"
        live->"旅途中"
        upcoming==null->"日期待定"
        upcoming>today->"还有 "+ChronoUnit.DAYS.between(today,upcoming)+" 天"
        upcoming==today->"今天出发"
        else->"旅行手记"
    }
    val towns=remember(b){b.days.mapNotNull{it.primaryCity?.takeIf(String::isNotBlank)}.distinct()}
    val route=remember(b){b.route.filterNot{it.status==ItemStatus.SKIPPED}}
    val done=remember(route){route.count{it.status==ItemStatus.COMPLETED}}
    val shape=RoundedCornerShape(23.dp)
    val light=paper==Color.White
    val shade=if(light)Color(0xffe7f4ff) else Color(0xff1a3045)
    val base=if(light)Color(0xfffdf7df) else Color(0xff353021)
    val first=!live && route.isNotEmpty()
    Column(Modifier.fillMaxWidth().clip(shape).background(if(first)base else shade)){
        Column(Modifier.fillMaxWidth().clip(shape).background(shade)
            .clickable(role=Role.Button,onClickLabel="打开行程"){vm.go("日程")}){
          Box(Modifier.fillMaxWidth()){
            if(picture!=null){
                RealImage(picture.uri,"封面原图与来源",
                    Modifier.fillMaxWidth().height(134.dp).clickable(role=Role.Button,onClickLabel="查看原图与来源"){
                        showPhoto=true
                    })
            }else{
                TripMapCover(b,route)
            }
            Row(Modifier.align(Alignment.TopStart).padding(start=14.dp,top=13.dp)
                .clip(CircleShape).background(paper.copy(.95f)).padding(horizontal=10.dp,vertical=5.dp),
                verticalAlignment=Alignment.CenterVertically){
                if(pinned){Icon(Icons.Outlined.PushPin,"已置顶",Modifier.size(13.dp),coal);Space(3)}
                Text(status,fontSize=12.sp,lineHeight=17.sp,fontWeight=FontWeight.Medium,color=coal)
            }
            Box(Modifier.align(Alignment.TopEnd).padding(3.dp)){
                IconButton(onClick = { options = true },
                    modifier=Modifier.drawBehind{drawCircle(if(light)Color.White.copy(.94f) else shade,16.dp.toPx())}) {
                    Icon(Icons.Outlined.MoreHoriz, "管理旅行，" + t.name, Modifier.size(22.dp), coal)
                }
                DropdownMenu(options, { options = false }, shape = Curve, containerColor = paper) {
                    DropdownMenuItem(text = { Text(if (pinned) "取消置顶" else "置顶旅行") },
                        leadingIcon = { Icon(Icons.Outlined.PushPin, null) },
                        onClick = { options = false; vm.pinTrip(t.id.takeUnless { pinned }) })
                    DropdownMenuItem(text = { Text("旅行资料") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                        onClick = { options = false; vm.edit("trip", t.id) })
                    DropdownMenuItem(text = { Text("删除旅行", color = C.error) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = C.error) },
                        onClick = { options = false; vm.requestDeletion(t) })
                }
            }
          }
          Column(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=12.dp,bottom=5.dp)){
            Text(t.name,fontWeight=FontWeight.SemiBold,color=coal,fontSize=19.sp,lineHeight=25.sp,
                maxLines=3,overflow=TextOverflow.Ellipsis)
            val span=listOfNotNull(t.startDate?.let{t.span()},
                b.days.size.takeIf{it>0}?.let{"$it 天"},
                route.size.takeIf{it>0}?.let{if(done>0)"已走 $done / $it 站" else "$it 站"})
            if(span.isNotEmpty()){
                Gap(4)
                Text(span.joinToString("  ·  "),color=if(light)Color(0xff506378) else Sub,
                    fontSize=13.sp,lineHeight=19.sp,style=numberStyle)
            }
            if(!live && route.isEmpty() && towns.isNotEmpty()){
                Text(towns.joinToString("  →  "),Modifier.padding(top=4.dp),color=Sub,
                    fontSize=14.sp,lineHeight=20.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            Gap(3)
            BoxWithConstraints(Modifier.fillMaxWidth()){
              val compact=maxWidth<270.dp || LocalDensity.current.fontScale>1.12f
              Row(Modifier.fillMaxWidth().then(if(compact)Modifier.horizontalScroll(rememberScrollState()) else Modifier),
                  verticalAlignment=Alignment.CenterVertically){
                HomeShortcut(if(live)"查看当前站" else "继续行程",Icons.Outlined.NearMe,plain=true){
                    val current=b.current
                    if(live && current!=null)vm.locate(current,"跟走") else vm.go("日程")
                }
                if(compact)Space(14) else Spacer(Modifier.weight(1f))
                HomeShortcut("票宿",Icons.Outlined.ConfirmationNumber){vm.go("票宿")}
                Space(7)
                HomeShortcut("清单",Icons.Outlined.Checklist){vm.go("清单")}
              }
            }
          }
        }
        if(first){
            val start=b.current ?: route.first()
            FirstDeparture(b,start,towns,done==route.size){vm.locate(start)}
        }
    }
    ReviewWarning(vm,b)
    DepartureWeather(vm,b)
    if(showPhoto && picture!=null)PhotoViewer(listOf(picture),0){showPhoto=false}
}

@Composable private fun FirstDeparture(b:Book,start:ItemEntity,towns:List<String>,finished:Boolean,open:()->Unit) {
    val day=b.day(start.dayId)
    val connected=remember(b,start.id){
        b.on(start.dayId).dropWhile{it.id!=start.id}.drop(1).firstOrNull{
            it.status!=ItemStatus.SKIPPED && it.type !in setOf(ItemType.BUFFER,ItemType.NOTE)
        }
    }
    val label=when{
        finished->"重温起点"
        start.status==ItemStatus.ACTIVE->"正在这里"
        day!=null && day.dayIndex>1->"第 "+day.dayIndex+" 天"
        else->"第一站"
    }
    val places=listOfNotNull(start.boarding ?: start.title,start.dropoff ?: connected?.title)
        .distinct().joinToString("  →  ")
    val city=start.city?.takeIf(String::isNotBlank) ?: day?.primaryCity?.takeIf(String::isNotBlank)
        ?: towns.firstOrNull()
    Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="定位到"+start.title,onClick=open)
        .heightIn(min=56.dp).padding(start=16.dp,end=12.dp,top=10.dp,bottom=11.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(Icons.Outlined.Schedule,null,Modifier.size(18.dp),coal)
        Space(10)
        Column(Modifier.weight(1f)) {
            Text(listOfNotNull(label,city,start.startLocalTime).joinToString("   ·   "),color=if(paper==Color.White)Color(0xff706345) else Sub,
                fontSize=13.sp,lineHeight=18.sp,fontWeight=FontWeight.Medium)
            Gap(1)
            Text(places,fontSize=14.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium,
                color=Ink,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        Space(6)
        Icon(Icons.Outlined.ChevronRight,null,tint=Sub,modifier=Modifier.size(20.dp))
    }
}


@Composable private fun HomeShortcut(label:String,icon:androidx.compose.ui.graphics.vector.ImageVector,
    plain:Boolean=false,tap:()->Unit){
    Row(Modifier.heightIn(min=48.dp).clip(CircleShape).clickable(role=Role.Button,onClick=tap),
        verticalAlignment=Alignment.CenterVertically){
        Row(Modifier.background(if(plain)Color.Transparent else paper.copy(.82f),CircleShape)
            .padding(horizontal=if(plain)0.dp else 10.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
            Icon(icon,null,Modifier.size(if(plain)18.dp else 16.dp),coal)
            Space(5)
            Text(label,fontSize=13.sp,lineHeight=18.sp,fontWeight=FontWeight.Medium,color=coal)
        }
    }
}

/** Only the first stop with an identified position is used as the camera centre.
 * The same packaged tiles as the journey map are drawn without a synthetic track. */
@Composable private fun TripMapCover(b:Book,route:List<ItemEntity>){
    val pin=remember(b,route){
        route.firstNotNullOfOrNull{it.worldPoint(b.day(it.dayId)?.primaryCity)?.project()}
    }
    if(pin==null){Spacer(Modifier.height(42.dp));return}
    val dark=paper!=Color.White
    val scale=LocalDensity.current.density
    BoxWithConstraints(Modifier.fillMaxWidth().height(110.dp).clipToBounds()){
        val width=maxWidth.value
        val height=maxHeight.value
        val view=remember(pin,width,height){
            val camera=fitCamera(listOf(pin),null,width.toDouble(),height.toDouble(),0.0,12.0,maxZoom=13.8f)
            MapViewport(camera,width,height,height)
        }
        val stage=regionalStage(view,dark,listOf(pin),emptySet())
        if(stage==RegionalStage.EMPTY)EarthLayer(view,scale,dark)
        val center=view.projected(pin)
        Icon(Icons.Outlined.Place,null,Modifier.offset((center.x-11).dp,(center.y-20).dp).size(22.dp),
            if(dark)Color(0xffa1e3ff) else Color(0xff006da2))
        Text("© OpenStreetMap",modifier=Modifier.align(Alignment.BottomEnd).padding(5.dp)
            .background(paper.copy(.94f),RoundedCornerShape(5.dp)).padding(horizontal=4.dp),
            fontSize=10.sp,lineHeight=14.sp,color=Sub)
    }
}
