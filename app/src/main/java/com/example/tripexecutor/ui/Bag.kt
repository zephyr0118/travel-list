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

import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.gestures.*

@Composable fun TripEntity.cover():String? {
 val ctx=LocalContext.current
 return remember(coverValue,guideInfo){mine() ?: guide()?.let{g->g.headers.firstOrNull()?.getOrNull(3)?.let{g.assets[it]}?.let{ctx.photoLink(it)}}}
}
fun android.content.Context.photoLink(hash:String)=FileProvider.getUriForFile(this,packageName+".files",guideAsset(hash)).toString()
fun Book.daysLabel():String {
 val shifted=route.any{(it.dateShift ?: 0)!=0 || (it.localFinish(day(it.dayId),trip.defaultTimezoneId)?.dayOffset ?: 0L)!=0L}
 return "${days.size} 个游览日"+if(shifted)" · 含跨日安排" else " · ${route.size} 站"
}

@Composable fun NewMenu(vm:MainViewModel){
 var show by remember{mutableStateOf(false)}
 val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let(vm::readGuide)}
 Box(Modifier.heightIn(min=46.dp).clickable{show=true},contentAlignment=Alignment.Center){
  Row(Modifier.border(1.dp,C.outlineVariant,CircleShape).padding(horizontal=14.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
   Icon(Icons.Rounded.Add,null,Modifier.size(18.dp));Space(3);Head("新建",15)
  }
 }
 if(show) Dialog({show=false},DialogProperties(usePlatformDefaultWidth=false)){
  Box(Modifier.fillMaxSize().clickable(interactionSource=null,indication=null){show=false}.padding(18.dp),contentAlignment=Alignment.TopEnd){
   Column(verticalArrangement=Arrangement.spacedBy(10.dp),horizontalAlignment=Alignment.End){
    RoundIcon(Icons.Rounded.Close,"收起",C.surface,Ink,44){show=false}
    listOf("创建计划" to Icons.Rounded.Add,"识别攻略" to Icons.Rounded.DocumentScanner,"导入文件" to Icons.Rounded.FileOpen).forEachIndexed{i,(name,icon)->
     val fg=if(i==0)C.surface else Ink
     Row(Modifier.width(244.dp).clip(CircleShape).background(if(i==0)Ink else C.surface).clickable{
      show=false
      when(i){0->vm.newWish();1->vm.newWish(true);else->pick.launch(arrayOf("text/html","application/xhtml+xml","application/octet-stream"))}
     }.heightIn(min=64.dp).padding(horizontal=24.dp),verticalAlignment=Alignment.CenterVertically){
      Icon(icon,null,tint=fg);Space(16);Head(name,18,fg);Spacer(Modifier.weight(1f));Icon(Icons.Rounded.NorthEast,null,tint=fg)
     }
    }
   }
  }
 }
}
@Composable fun FileEntry(vm:MainViewModel){
 val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let(vm::readGuide)}
 Menu("导入文件","HTML 攻略 · 在本机解析",Icons.Rounded.FileOpen){pick.launch(arrayOf("text/html","application/xhtml+xml","application/octet-stream"))}
}

data class Transfer(val first:ItemEntity,val next:ItemEntity,val gap:Long)
fun Book.transfers()=route.filter{it.status!=ItemStatus.SKIPPED}.zipWithNext().mapNotNull{(a,z)->
 if(a.type==ItemType.TRANSIT && z.type==ItemType.TRANSIT && a.dropoff!=null && a.dropoff==z.boarding)
 gapTo(a,z)?.let{Transfer(a,z,it)} else null
}
fun FieldGuide.ticket(s:ItemEntity)=rail.find{it[2]==s.service && it[1]==s.visit()?.title}
@Composable fun TravelHint(vm:MainViewModel,b:Book){
 val risk=remember(b){b.transfers().filter{it.gap<=45 && it.next.status==ItemStatus.PLANNED}.minByOrNull{it.gap}}
 val label=risk?.let{dayLabel(b.day(it.next.dayId))+"  ${it.first.dropoff}换乘${if(it.gap<0)"冲突" else "只有"} ${kotlin.math.abs(it.gap)} 分，看备选"} ?: remember(b){b.issues().firstOrNull()} ?: return
 var open by remember {mutableStateOf(false)}
 Row(Modifier.padding(horizontal=7.dp).fillMaxWidth().clip(RoundedCornerShape(bottomStart=23.dp,bottomEnd=23.dp)).background(Tint).clickable{if(risk!=null)open=true else vm.go("冲突")}.padding(15.dp),verticalAlignment=Alignment.CenterVertically){
  Icon(Icons.Rounded.Schedule,null,Modifier.size(19.dp),Blue);Space(9);Text(label,Modifier.weight(1f),fontSize=14.sp,lineHeight=20.sp);Icon(Icons.Rounded.ChevronRight,null,tint=Sub)
 }
 if(open && risk!=null)AlertDialog(onDismissRequest={open=false},title={Head("${risk.first.dropoff} · 换乘时间")},text={Column{
  Head("${risk.first.service}  ${b.ticketArrive(risk.first) ?: "待核"} 到达",16);Head("${risk.next.service}  ${risk.next.startLocalTime} 发车",16)
  Gap();Text(b.trip.guide()?.ticket(risk.next)?.get(4).orEmpty());Gap();Caption("站内走行与停止检票会继续压缩余量。改签前核对当日班次和后续停留。")
 }},confirmButton={Action("看车次"){open=false;vm.locate(risk.next,"详情")}},dismissButton={Action("问 AI"){open=false;vm.openAssistant(risk.next.id,"此项")}})
}
@Composable fun ImportCheck(vm:MainViewModel){
 val d=vm.pendingGuide
 if(d==null){
  Column(Modifier.padding(20.dp)){
   if(vm.guideError.isEmpty()){LinearProgressIndicator(Modifier.fillMaxWidth());Gap();Caption("核对正文、日期与离线图片…")}
   else {Head("未写入旅行");Text(vm.guideError);FileEntry(vm)}
   Action("取消"){vm.back()}
  };return
 }
 val g=d.guide
 val b=remember(d){val (t,days,items)=d.rows("draft","");Book(t,days,items)}
 val duplicate=vm.existingGuide!=null
 Column{
  LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(horizontal=20.dp,vertical=10.dp)){
   item{
    Head(b.trip.name,24);Gap();Caption(b.trip.span()+"  ·  "+g.zone)
    if(duplicate){
     Gap();Head("已导入相同原件",19,Blue)
     Caption("打开已保存的旅行，保留所有后续编辑。")
     val diff by produceState<List<String>>(emptyList(),vm.existingGuide){
      val old=withContext(Dispatchers.IO){vm.store.read(vm.existingGuide!!)}
      value=b.items.mapNotNull{s->
       val saved=old.route.firstOrNull{it.visit()?.id==s.visit()?.id}
       if(saved==null)"已移除 · "+s.title else if(s.title!=saved.title || s.startLocalTime!=saved.startLocalTime || s.durationMinutes!=saved.durationMinutes || saved.editedSteps!=null)
        s.title+" → "+saved.title+"  "+saved.startLocalTime.orEmpty()+" · "+saved.durationMinutes+" 分" else null
      }
     }
     diff.forEach{Caption(it,Blue)}
    }
    Gap(16)
    Column(Modifier.fillMaxWidth().background(C.primaryContainer,Curve).padding(15.dp)){
     Head("${g.dates.size} 组   ${g.groups.sumOf{it.size}} 章   ${d.visits.size} 段   ${d.visits.sumOf{it.steps.size}} 步",17)
     Gap();Caption("${g.rail.size} 段铁路  ·  ${g.hot.size} 个住宿片区  ·  ${g.night.size} 条过夜安排",Ink)
     Caption("${g.assets.size} 张原图，含 ${g.maps.indices.count{"M$it" in g.assets}} 张区域图",Ink)
    }
    Gap();Caption("本地 HTML  ·  ${g.hash.take(12)}…  ·  无需联网")
    if(d.plain)Caption("已提取静态正文，未推测日期和地点。保存后可逐条修改。")
    if(g.maps.indices.any{"M$it" !in g.assets})Caption("部分路线缺原图，将按原文绘制区间示意。",C.error)
    b.transfers().forEach{Caption("${it.first.dropoff}换乘 ${it.gap} 分钟，需核实检票时间",if(it.gap<=30)C.error else Sub)}
    b.issues().distinct().forEach{Caption(it,C.error)}
    val missing=b.items.filter{it.worldPoint()==null}.map{it.address?:it.title}.distinct()
    if(missing.isNotEmpty()){
     var more by remember{mutableStateOf(false)}
     Action("待定位 ${missing.size} 处 · "+if(more)"收起" else "查看"){more=!more}
     if(more)Caption(missing.joinToString("、"))
    }
   }
   itemsIndexed(g.dates){i,date->
    Gap(18);Head(date,18);Caption(g.blocks[i]);Gap()
    val visits=d.visits.filter{it.day==i}
    val photos=visits.mapNotNull{d.pictures[it.img]}.distinct()
    if(photos.isNotEmpty())LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
     items(photos){bytes->
      val bmp by produceState<ImageBitmap?>(null,bytes){value=withContext(Dispatchers.IO){android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,android.graphics.BitmapFactory.Options().apply{inSampleSize=4})?.asImageBitmap()}}
      Box(Modifier.size(88.dp,64.dp).clip(Curve).background(Tint)){bmp?.let{Image(it,"原图",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)}}
     }
    }
    g.groups[i].forEachIndexed{j,section->
     var open by rememberSaveable{mutableStateOf(d.plain)}
     val list=visits.filter{it.group==j}
     Menu(section[2],"${list.size} 段 · ${list.sumOf{it.steps.size}} 步"){open=!open}
     if(open)list.forEach{Caption(it.time+"  "+it.title)}
    }
   }
  }
  Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.SpaceAround){
   Action("取消",enabled=!vm.saving){vm.back()}
   Action(if(vm.saving)"保存中…" else if(duplicate)"打开已有旅行" else "新增一趟旅行",filled=true,enabled=!vm.saving){vm.saveGuide()}
  }
 }
}
@Composable fun Bag(vm:MainViewModel,b:Book?,trips:List<TripEntity>){
 var switch by remember{mutableStateOf(false)}
 if(b==null){Column(Modifier.padding(20.dp)){Head("带上第一趟旅行");Menu("创建计划"){vm.newWish()};FileEntry(vm)};return}
 val t=b.trip
 val tickets=remember(b){b.route.filter{it.type==ItemType.TRANSIT && it.status !in listOf(ItemStatus.COMPLETED,ItemStatus.SKIPPED)}}
 val g=remember(t){t.guide()}
 LazyColumn(contentPadding=PaddingValues(horizontal=20.dp,vertical=8.dp)){
  item{
   Row(Modifier.fillMaxWidth().clickable{switch=true}.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
    Text(t.name,Modifier.weight(1f),fontSize=21.sp,fontWeight=FontWeight.Bold);Icon(Icons.Rounded.UnfoldMore,"切换旅行")
   }
   Caption(t.span());Gap(16)
   tickets.firstOrNull()?.let{s->
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(C.primaryContainer).clickable{vm.locate(s,"详情")}.padding(18.dp)){
     Caption(listOfNotNull("下一程",b.at(s)?.toLocalDate()?.toString(),s.service,if(s.purchased==true)"已购" else "待核票").joinToString("   ·   "),Blue)
     Gap(12);Head(s.title,19);Gap(3);Head(s.dayLabel()+(s.startLocalTime ?: "待定")+"   →   "+(b.ticketArrive(s) ?: "到达待核"),18)
     s.boardingLabel(b.day(s.dayId))?.let{Gap(8);Caption(it,Ink)}
     g?.ticket(s)?.let{Gap(8);Caption(it[4],Ink)}
    }
   }
   Menu("车票、机票与住宿","${tickets.size} 段待出行  ·  ${g?.hot?.size ?: b.route.filter{it.type==ItemType.HOTEL && it.stayWindow().action !in setOf(StayAction.PICKUP,StayAction.DROP,StayAction.CHECK_OUT)}.distinctBy{it.city to it.title}.size} 处住宿",Icons.Rounded.ConfirmationNumber){vm.select(null);vm.go("票宿")}
   g?.night?.forEachIndexed{i,label->Menu("第 ${i+1} 晚",label){b.days.getOrNull(i)?.let{d->b.on(d.id).lastOrNull()?.let{vm.locate(it)}}}}
   Line();Gap(15);Head("出发前",18)
   Menu("行李与证件","${b.checks.count{!it.checked}} 项待办",Icons.Rounded.Luggage){vm.go("清单")}
   Strip {
    listOf("证件","确认预约","私人便笺").forEach{l->Action(l,Icons.Rounded.Add){vm.edit("check",seed=mapOf("text" to l))}}
   }
  }
  items(b.checks.filterNot{it.checked},key={it.id}){c->
   Row(verticalAlignment=Alignment.CenterVertically){
    Checkbox(c.checked,{vm.change(b,listOf(Op("check",c.id,mapOf("checked" to it.toString()))))})
    Menu(c.text,c.notes.orEmpty()){vm.edit("check",c.id)}
   }
  }
  items(b.route.filter{it.lastEntry!=null || it.fixedLevel==FixedLevel.HARD && it.type!=ItemType.TRANSIT}){s->Menu(s.title,"时间已锁定 · 核对预约"){vm.locate(s,"详情")}}
  item{
   Line()
   Menu("旅行费用","预算、实付与汇率",Icons.Rounded.AccountBalanceWallet){vm.go("花费")}
   if(g!=null)Menu("离线资料","${g.assets.size} 张原图 · ${g.maps.size} 条路线 · 参考出处",Icons.Rounded.FolderOpen){vm.go("离线资料")}
   Menu("在路上","从当前进度继续",Icons.Rounded.DirectionsWalk){vm.go("跟走")}
   Menu("旅行回顾",icon=Icons.Rounded.History){vm.go("回顾")}
  }
 }
 if(switch)AlertDialog(onDismissRequest={switch=false},title={Head("切换旅行")},text={Column(Modifier.verticalScroll(rememberScrollState())){trips.forEach{trip->Menu(trip.name,trip.span()){vm.choose(trip.id);switch=false}}}},confirmButton={Action("关闭"){switch=false}})
}

@Composable fun ZoomPhoto(uri:String,label:String,pin:String?=null,lock:()->Unit={},close:()->Unit){
 val ctx=LocalContext.current
 var refresh by remember{mutableIntStateOf(0)}
 val bmp by produceState<ImageBitmap?>(null,uri,refresh){value=Album.load(ctx,Scene.BAY,true,uri)?.asImageBitmap()}
 var scale by remember(uri){mutableFloatStateOf(1f)}
 var offset by remember(uri){mutableStateOf(Offset.Zero)}
 Dialog(close,DialogProperties(usePlatformDefaultWidth=false)){
  Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(uri){
   detectTransformGestures{_,pan,zoom,_->scale=(scale*zoom).coerceIn(1f,6f);offset=if(scale==1f)Offset.Zero else offset+pan}
  },contentAlignment=Alignment.Center){
   bmp?.let{Image(it,label,Modifier.fillMaxSize().graphicsLayer{scaleX=scale;scaleY=scale;translationX=offset.x;translationY=offset.y})}
    ?: Action("重试",filled=true){refresh++}
   Box(Modifier.align(Alignment.TopEnd).padding(12.dp)){RoundIcon(Icons.Rounded.Close,"关闭图片"){close()}}
   if(pin!=null)Box(Modifier.align(Alignment.TopStart).padding(12.dp)){Action(pin,filled=true){lock()}}
   Text(label,Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(.65f)).padding(20.dp),color=Color.White,fontSize=13.sp)
  }
 }
}
@Composable private fun RailDiagram(g:FieldGuide){
 var wide by rememberSaveable{mutableStateOf(false)}
 @Composable fun Route(){
  Caption("沿途绘制 · 原件缺图 · 铁路区间示意，非地理比例")
  g.rail.forEachIndexed{i,r->
   val color=listOf(Blue,Color(0xff07866d),Color(0xffcf6818))[g.rail.map{it[0]}.distinct().indexOf(r[0])%3]
   Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),verticalAlignment=Alignment.CenterVertically){
    Canvas(Modifier.width(26.dp).fillMaxHeight()){
     drawLine(color,Offset(center.x,if(i==0)center.y else 0f),Offset(center.x,if(i==g.rail.lastIndex)center.y else size.height),3.dp.toPx())
     drawCircle(color,6.dp.toPx());drawCircle(Color.White,3.dp.toPx())
    }
    Column(Modifier.weight(1f).padding(8.dp)){
     Head(r[1],if(wide)19 else 15)
     Caption(r[0]+"   "+r[2]+"   "+r[3])
     if(wide)Caption(r[4])
    }
   }
  }
 }
 Column(Modifier.fillMaxWidth().background(Tint,Curve).clickable{wide=true}.padding(14.dp)){Route();Caption("轻触放大，查看车次说明",Blue)}
 if(wide)Dialog({wide=false},DialogProperties(usePlatformDefaultWidth=false)){
  Column(Modifier.fillMaxSize().background(C.surface).systemBarsPadding().padding(horizontal=18.dp)){
   Row(verticalAlignment=Alignment.CenterVertically){
    Head("铁路衔接",19);Spacer(Modifier.weight(1f));RoundIcon(Icons.Rounded.Close,"关闭"){wide=false}
   }
   Column(Modifier.verticalScroll(rememberScrollState())){Route();Gap(25)}
  }
 }
}
@Composable fun ArchiveGuide(vm:MainViewModel,b:Book?){
 val g=remember(b?.trip){b?.trip?.guide()} ?:return
 var selected by remember{mutableStateOf<String?>(null)}
 selected?.let{key->ZoomPhoto(vm.context.photoLink(g.assets.getValue(key)),if(key.startsWith("M"))"原攻略 · 区域地图" else "原攻略 · 随文图片"){selected=null}}
 LazyColumn(contentPadding=PaddingValues(18.dp)){
  item{Head(g.title);Gap();Caption("导入原文 · 离线可读");g.tips.forEach{Gap(6);Text(it)}}
  itemsIndexed(g.maps){i,m->
   Gap(20);Head(m.first(),18);Gap(4);Caption(m[1]);Gap()
   val key="M$i"
   val hash=g.assets[key]
   if(hash!=null)Picture(Scene.BAY,Modifier.fillMaxWidth().height(185.dp).clip(Curve).clickable{selected=key},vm.context.photoLink(hash),true)
   else if(g.groups.flatten().any{it[1]==i.toString()} && g.rail.isNotEmpty()){
    RailDiagram(g)
   }
  }
  item{Gap(14);Head("全部原图",18);Gap()
   LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){items(g.assets.keys.toList()){k->
    Column{Picture(Scene.BAY,Modifier.size(112.dp,82.dp).clip(Curve).clickable{selected=k},vm.context.photoLink(g.assets.getValue(k)));Caption(if(k.startsWith("M"))"区域地图" else "随文图片")}
   }}
   Gap(16);Head("原文参考",18)
  }
  items(g.refs){row->Gap();Caption(row.first());androidx.compose.foundation.text.selection.SelectionContainer{Text(row.drop(1).joinToString("\n"),fontSize=14.sp)}}
 }
}
