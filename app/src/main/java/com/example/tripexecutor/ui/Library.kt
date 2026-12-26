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

@Composable fun Brand() {
    Canvas(Modifier.padding(start=10.dp,end=6.dp).size(28.dp)) {
        val w=size.width
        fun sail(c:Long,vararg pts:Pair<Float,Float>) {
            val p=Path()
            pts.forEachIndexed { i,(x,y) -> if(i==0)p.moveTo(x*w,y*w) else p.lineTo(x*w,y*w) }
            p.close();drawPath(p,Color(c))
        }
        sail(0xff1173ed,.05f to .69f,.83f to .05f,.52f to .78f)
        sail(0xff18bba9,.60f to .8f,.89f to .20f,.95f to .82f,.81f to .94f)
    }
}
@Composable fun RowScope.Dock(name:String,icon:ImageVector,main:Boolean,onClick:()->Unit) {
    Row(Modifier.weight(1f).padding(horizontal=4.dp).clip(Curve).clickable(onClick=onClick).heightIn(min=46.dp),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
        Icon(icon,null,tint=if(main) Blue else Sub,modifier=Modifier.size(20.dp));Space(7)
        Head(name,15,if(main) Blue else Sub)
    }
}
@Composable fun Space(n:Int=8)=Spacer(Modifier.width(n.dp))
@Composable fun RoundIcon(icon:ImageVector,label:String,bg:Color=Tint,fg:Color=Ink,size:Int=48,click:()->Unit) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(bg).clickable(onClick=click),contentAlignment=Alignment.Center) {Icon(icon,label,tint=fg,modifier=Modifier.size((size*.49).dp))}
}
@Composable fun Badge(name:String,fg:Color=Blue,bg:Color=C.primaryContainer) {
    Text(name,color=fg,fontSize=12.sp,lineHeight=16.sp,fontWeight=FontWeight.Medium,modifier=Modifier.background(bg,RoundedCornerShape(7.dp)).padding(horizontal=8.dp,vertical=4.dp))
}
@Composable fun DarkFoot()=Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent,.31f to Color.Transparent,.63f to Color(0x77081524),1f to Color(0xd1081524))))
fun TripEntity.span():String {
    val a=startDate?.replace("-",".") ?: return "日期待定"
    val z=endDate?.replace("-",".") ?: return a
    return if(z==a) a else a+"  –  "+if(a.take(4)==z.take(4))z.takeLast(5) else z
}
@Composable private fun DeleteTripButton(vm:MainViewModel,trip:TripEntity) {
    IconButton(onClick={vm.requestDeletion(trip)},modifier=Modifier.size(48.dp)) {
        Icon(Icons.Rounded.DeleteOutline,"删除旅行，"+trip.name,tint=Sub)
    }
}

@Composable fun Library(vm:MainViewModel,trips:List<TripEntity>,b:Book?) {
    var archive by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf(false) }
    var q by rememberSaveable { mutableStateOf("") }
    val pinned=vm.pinnedTrip
    val todayKey=vm.journeyClock.instant().atZone(ZoneId.systemDefault()).toLocalDate().toString()
    val primary=remember(trips,pinned,todayKey){
        val active=trips.filterNot{it.archived}
        active.find{it.id==pinned} ?: active.filter{it.startDate!=null && (it.endDate ?: it.startDate)>=todayKey}
            .minByOrNull{it.startDate.orEmpty()} ?: active.firstOrNull()
    }
    val main=b?.trip?.takeIf { row -> !row.archived && trips.any{it.id==row.id} }
    val places=remember(trips,archive,main,q,search){trips.filter { it.archived==archive && (if(search) ("${it.name} ${it.cities} ${it.startDate.orEmpty()}").contains(q.trim(),true) else it.id!=main?.id) }}
    LaunchedEffect(primary?.id,archive,search){
        if(!archive && !search && primary!=null && primary.id!=vm.chosen.value)vm.choose(primary.id)
    }
    if(!vm.libraryReady || primary!=null && b==null){
        Column(Modifier.fillMaxWidth().padding(20.dp)){
            Head("我的计划",23)
            Gap(18)
            Box(Modifier.fillMaxWidth().height(178.dp).background(Tint,Curve),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    primary?.let{Head(it.name,18);Gap(8)}
                    Caption("正在读取本机行程…")
                }
            }
        }
        return
    }
    if(trips.isEmpty()) { Create(vm);return }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=28.dp)) {
        if(!archive && !search && main!=null) item("cover") {
            val now by produceState(vm.journeyClock.instant(),main.id) {while(true){delay(30000);value=vm.journeyClock.instant()}}
            val current=b.current
            val day=b.day(current?.dayId)
            val today=now.atZone(runCatching { ZoneId.of(day?.timezoneId ?: main.defaultTimezoneId) }.getOrDefault(ZoneId.systemDefault())).toLocalDate()
            val live=current!=null && (current.status==ItemStatus.ACTIVE || (b.at(current)?.toLocalDate() ?: day?.date?.let{runCatching{LocalDate.parse(it)}.getOrNull()})==today)
            Column(Modifier.padding(horizontal=20.dp)) {
                Gap(6)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Head(if(live)"今天出发" else "下一趟旅行",23); Spacer(Modifier.weight(1f))
                    Action("全部",Icons.Rounded.Sort){search=true}
                }
                Gap(5)
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Tint).clickable { vm.go("日程") }){
                    Box(Modifier.fillMaxWidth().height(if(live)108.dp else 204.dp)){
                        Picture(main.art(),Modifier.matchParentSize(),main.cover(),true,true)
                        Box(Modifier.padding(12.dp).background(C.surface,CircleShape).padding(horizontal=11.dp,vertical=5.dp)){
                            Caption(when{live->"旅途中";main.archived->"已归档";main.startDate==null->"待出发";main.startDate>today.toString()->"还有 "+java.time.temporal.ChronoUnit.DAYS.between(today,LocalDate.parse(main.startDate))+" 天";else->"旅行计划"},Ink)
                        }
                    }
                    Column(Modifier.padding(17.dp)){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Box(Modifier.weight(1f)){Head(main.name,21)}
                            IconButton(onClick={vm.pinTrip(main.id.takeUnless{it==pinned})}){
                                Icon(Icons.Rounded.PushPin,if(pinned==main.id)"取消置顶" else "置顶",tint=if(pinned==main.id)Blue else Sub)
                            }
                            DeleteTripButton(vm,main)
                        }
                        Caption(main.span()+"   ·   "+b.days.size+" 天",Ink)
                        val towns=b.days.mapNotNull{it.primaryCity}.distinct()
                        if(towns.isNotEmpty()){Gap(6);Head(towns.joinToString(" → "),15,Blue)}
                        Gap(12)
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Action(if(live)"查看当前站" else "继续行程",Icons.Rounded.East,true){
                                if(live && current!=null)vm.locate(current,"跟走") else vm.go("日程")
                            }
                            Spacer(Modifier.weight(1f))
                            Action("票宿"){vm.go("票宿")}
                            Action("清单"){vm.go("清单")}
                        }
                    }
                }
                TravelHint(vm,b)
                if(live && current!=null) {
                    val ticket=b.route.dropWhile{it.id!=current.id}.firstOrNull { it.type==ItemType.TRANSIT && it.status in setOf(ItemStatus.ACTIVE,ItemStatus.PLANNED) }
                    val guide=ticket?.let { b.guide(current,it,now) }
                    Row(Modifier.fillMaxWidth().clickable { vm.locate(current,"跟走") }.padding(vertical=15.dp),verticalAlignment=Alignment.CenterVertically) {
                        Picture(current.art(main),Modifier.size(66.dp).clip(Curve),current.photoUri)
                        Space(14)
                        Column(Modifier.weight(1f)){
                            Caption(if(current.status==ItemStatus.ACTIVE)"正在这里" else "今天的下一站    "+current.startLocalTime.orEmpty(),Blue)
                            Head(current.title,18)
                        }
                        Icon(Icons.Rounded.ChevronRight,null,tint=Blue)
                    }
                    if(ticket!=null) Row(Modifier.fillMaxWidth().background(C.primaryContainer,Curve).clickable {vm.locate(ticket,"票宿")}.padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Head(guide?.margin?.let {"最晚 "+guide.clock(it.leave)+" 出发"} ?: "确认出发时间",18,Blue)
                            Caption(listOfNotNull(ticket.startLocalTime,ticket.boarding ?: ticket.title).joinToString("   "),Ink)
                            guide?.margin?.takeIf {guide.live}?.let { Caption(if(it.slack>=0)"可用 "+humanMinutes(it.slack) else "缓冲不足，请核对检票时间",if(it.slack<0)C.error else Ink) }
                        }
                        Caption("看票",Blue)
                    }
                }
                Gap(16)
            }
        }
        item("update"){if(vm.updates.showHint)UpdatePanel(vm.updates)}
        item("shelf") {
            Column(Modifier.padding(horizontal=18.dp)){
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)){Head(if(archive)"已归档" else if(search)"我的旅行" else if(places.isEmpty())"" else "其他旅行",19)}
                    if(trips.size>5 || search) IconButton(onClick={search=!search;q=""}) {Icon(if(search)Icons.Rounded.Close else Icons.Rounded.Search,"搜索旅行")}
                    if(archive || trips.any{it.archived}) Action(if(archive)"返回" else "已归档"){archive=!archive}
                }
                if(search)Field(q,"旅行名、城市或出发日"){q=it}
            }
        }
        items(places,key={it.id}) { t->
            Row(Modifier.fillMaxWidth().clickable {vm.choose(t.id);vm.go("日程")}.padding(horizontal=18.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Picture(t.art(),Modifier.size(80.dp,72.dp).clip(Curve),t.cover());Space(12)
                Column(Modifier.weight(1f)){Head(t.name,17);Gap(4);Caption((if(t.theme=="虚构演练")"示例  ·  " else "")+t.span())}
                if(!archive)IconButton(onClick={vm.pinTrip(t.id);vm.choose(t.id);search=false}){
                    Icon(Icons.Rounded.PushPin,"置顶"+t.name,tint=if(t.id==pinned)Blue else Sub)
                }
                DeleteTripButton(vm,t)
            }
        }
        item {
            Column(Modifier.padding(horizontal=18.dp)){
                if(places.isEmpty() && (archive || search)) Menu("没有找到旅行","返回全部行程"){archive=false;search=false;q=""}
                if(!archive && !search) {
                    Action("本地示例",Icons.Rounded.Book){vm.go("看看示例")}
                }
            }
        }
    }
}

@Composable fun Track(names:List<String>,color:Color=Ink) {
    Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
        names.forEachIndexed { i,name->
            if(i>0) {Space();Box(Modifier.size(19.dp,1.dp).background(color));Box(Modifier.size(6.dp).background(color,CircleShape));Space()}
            Text(name,color=color,fontWeight=FontWeight.Medium,fontSize=15.sp)
        }
    }
}
