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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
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

/** Drawn in app units. A decoration for planning, never a photograph of a place. */
@Composable internal fun TravelRibbon(modifier:Modifier=Modifier) {
    val blue=Blue
    val night=C.surface.luminance()<.45f
    Canvas(modifier){
        val w=size.width
        val h=size.height
        val cloud=if(night)Color(0xff2c4b66) else Color(0xffe6f6ff)
        val sea=if(night)Color(0xff275967) else Color(0xffb0e8ed)
        val sun=if(night)Color(0xfffece8c) else Color(0xffffbf70)
        drawCircle(cloud,w*.32f,Offset(w*.63f,h*.53f))
        drawCircle(sun,w*.115f,Offset(w*.72f,h*.38f))
        val hills=Path().apply{
            moveTo(w*.21f,h*.77f);lineTo(w*.48f,h*.42f);lineTo(w*.64f,h*.62f)
            lineTo(w*.76f,h*.51f);lineTo(w,h*.77f);close()
        }
        drawPath(hills,sea)
        val path=Path().apply{
            moveTo(w*.04f,h*.67f)
            cubicTo(w*.12f,h*.25f,w*.42f,h*.17f,w*.45f,h*.42f)
            cubicTo(w*.50f,h*.78f,w*.08f,h*.39f,w*.87f,h*.13f)
        }
        drawPath(path,blue,style=Stroke(1.45.dp.toPx(),cap=StrokeCap.Round,
            pathEffect=PathEffect.dashPathEffect(floatArrayOf(2.5.dp.toPx(),4.dp.toPx()))))
        drawCircle(blue,4.dp.toPx(),Offset(w*.04f,h*.67f))
        drawCircle(Color.White,1.7.dp.toPx(),Offset(w*.04f,h*.67f))
        val plane=Path().apply{
            moveTo(w*.75f,h*.12f);lineTo(w*.96f,h*.04f);lineTo(w*.89f,h*.28f)
            lineTo(w*.84f,h*.18f);close()
        }
        drawPath(plane,blue)
    }
}

@Composable internal fun NextTripInput(vm:MainViewModel) {
    if(vm.studio.busy)return
    var query by rememberSaveable{mutableStateOf("")}
    val focus=LocalFocusManager.current
    val shape=RoundedCornerShape(18.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=7.dp)
        .background(C.primaryContainer.copy(alpha=.7f),shape)
        .padding(start=16.dp,end=4.dp,top=2.dp,bottom=2.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(Icons.Outlined.AutoAwesome,null,Modifier.size(19.dp),Blue)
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

@Composable internal fun TripHero(vm:MainViewModel,b:Book,today:LocalDate,live:Boolean,pinned:Boolean) {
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
    val shape=RoundedCornerShape(20.dp)
    val towns=remember(b){b.days.mapNotNull{it.primaryCity?.takeIf(String::isNotBlank)}.distinct()}
    val route=remember(b){b.route.filterNot{it.status==ItemStatus.SKIPPED}}
    val done=remember(route){route.count{it.status==ItemStatus.COMPLETED}}
    Column(Modifier.fillMaxWidth()){
        Box(Modifier.fillMaxWidth().clip(shape).background(Tint)
            .clickable(role=Role.Button,onClickLabel="打开行程"){vm.go("日程")}
            .heightIn(min=if(live)132.dp else 162.dp)){
            if(picture!=null){
                RealImage(picture.uri,picture.label,Modifier.matchParentSize(),true)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(.03f),.30f to Color.Black.copy(.12f),
                    .70f to Color(0xa0061d2b),1f to Color(0xdf061d2b))))
            }else{
                Box(Modifier.matchParentSize().background(C.primaryContainer))
                TravelRibbon(Modifier.align(Alignment.TopEnd)
                    .padding(top=11.dp,end=56.dp).width(118.dp).height(68.dp))
            }
            Column(Modifier.fillMaxWidth().padding(start=18.dp,end=12.dp,top=8.dp,bottom=17.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(status,Modifier.background(C.surface.copy(.95f),CircleShape).padding(horizontal=11.dp,vertical=6.dp),
                        color=Ink,fontSize=12.sp,lineHeight=16.sp,fontWeight=FontWeight.Medium)
                    Spacer(Modifier.weight(1f))
                    if(picture!=null)IconButton(onClick={showPhoto=true}){
                        Icon(Icons.Outlined.Photo,"封面原图与来源",Modifier.size(35.dp)
                            .background(Color.Black.copy(.58f),CircleShape).padding(8.dp),Color.White)
                    }
                    Box {
                        IconButton(onClick={options=true}){
                            Icon(Icons.Outlined.MoreHoriz,"管理旅行，"+t.name,Modifier.size(35.dp)
                                .background(C.surface.copy(.92f),CircleShape).padding(6.dp),Ink)
                        }
                        DropdownMenu(options,{options=false}){
                            DropdownMenuItem(text={Text(if(pinned)"取消置顶" else "置顶旅行")},leadingIcon={Icon(Icons.Outlined.PushPin,null)},
                                onClick={options=false;vm.pinTrip(t.id.takeUnless{pinned})})
                            DropdownMenuItem(text={Text("旅行资料")},leadingIcon={Icon(Icons.Outlined.Edit,null)},
                                onClick={options=false;vm.edit("trip",t.id)})
                            DropdownMenuItem(text={Text("删除旅行",color=C.error)},leadingIcon={Icon(Icons.Outlined.DeleteOutline,null,tint=C.error)},
                                onClick={options=false;vm.requestDeletion(t)})
                        }
                    }
                }
                Gap(if(live && picture!=null)6 else 27)
                val color=if(picture==null)Ink else Color.White
                Text(t.name,Modifier.padding(end=6.dp),fontWeight=FontWeight.Bold,color=color,
                    fontSize=23.sp,lineHeight=29.sp,maxLines=3,overflow=TextOverflow.Ellipsis)
                Gap(6)
                Text(listOfNotNull(t.startDate?.let{t.span()},b.days.size.takeIf{it>0}?.let{"$it 天"},
                    route.size.takeIf{it>0}?.let{if(done>0)"已走 $done / $it 站" else "$it 站"}).joinToString("  ·  "),
                    color=color,fontSize=13.sp,lineHeight=19.sp,fontWeight=FontWeight.Medium)
            }
        }
        Column(Modifier.fillMaxWidth().padding(top=9.dp)) {
            DepartureWeather(vm,b)
            if(!live && route.isNotEmpty()){
                val start=b.current ?: route.first()
                FirstDeparture(b,start,towns,done==route.size){vm.locate(start)}
            }else if(!live && towns.isNotEmpty()){
                Text(towns.joinToString("  →  "),Modifier.padding(vertical=7.dp),color=Sub,
                    fontSize=14.sp,lineHeight=20.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            Strip {
                Action(if(live)"查看当前站" else "继续行程",Icons.Outlined.East,filled=true){
                    val current=b.current
                    if(live && current!=null)vm.locate(current,"跟走") else vm.go("日程")
                }
                Space(4)
                Action("票宿",Icons.Outlined.ConfirmationNumber){vm.go("票宿")}
                Action("清单",Icons.Outlined.Checklist){vm.go("清单")}
            }
        }
    }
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
    val city=day?.primaryCity ?: towns.firstOrNull()
    Row(Modifier.fillMaxWidth().clip(Curve).clickable(role=Role.Button,onClickLabel="定位到"+start.title,onClick=open)
        .heightIn(min=62.dp).padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)) {
            Text(listOfNotNull(label,city,start.startLocalTime).joinToString("   ·   "),color=Blue,
                fontSize=13.sp,lineHeight=18.sp,fontWeight=FontWeight.Medium)
            Gap(3)
            Text(places,fontSize=16.sp,lineHeight=23.sp,fontWeight=FontWeight.Medium,
                color=Ink,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        Space(6)
        Icon(Icons.Outlined.ChevronRight,null,tint=Sub,modifier=Modifier.size(20.dp))
    }
}
