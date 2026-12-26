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

import kotlinx.serialization.encodeToString
import java.time.temporal.ChronoUnit

data class Photo(val uri:String,val label:String)
fun ItemEntity.gallery(ctx:android.content.Context,t:TripEntity,cityHint:String?):List<Photo> = buildList {
 val v=visit()
 val g=t.guide()
 val q=address.orEmpty()
 val text=listOfNotNull(v?.type?.takeIf{v.title==title},title,service).joinToString()
 photoUri?.let{add(Photo(it,if("ai-" in it)"AI 创作" else "个人照片"))}
 fun original(key:String?,region:Boolean=false){
  if(key?.matches(Regex("M[0-9]+"))==true)return
  g?.assets?.get(key)?.let{hash->add(Photo(ctx.photoLink(hash),if(region)"原攻略 · 片区参考" else "原攻略 · 随文图片"))}
 }
 fun pack(vararg list:String){
  list.forEach{key->
   val c=wayPhotos[key] ?: credits[key]
   val label=if(c==null)"AI 创作 · 氛围示意" else (if(key.startsWith("Q") || key in setOf("25","41","50","51","52","54","58","59"))c.name else "通用素材")+" · © "+c.author+" · "+c.license
   add(Photo("asset://"+(if(key.startsWith("Q"))"landmarks" else "ways")+"/$key.jpg",label))
  }
 }
 val evidence=PublicData.cached(ctx,lookupKey(cityHint))
 landmark(cityHint)?.source?.takeIf{it in credits}?.let{pack(it)}
 if(evidence?.image!=null && evidence.entity !in credits && ctx.guideAsset(evidence.image).isFile)
    add(Photo(ctx.photoLink(evidence.image),"共享资源 · © ${evidence.artist} · ${evidence.license}"))
 val transit=type==ItemType.TRANSIT || type==ItemType.TRANSPORT
 val stopPhoto=when{
  "琼海站" in q->"52";"海口东站" in q->"50";"海口站" in q || "海口火车站" in q->"51"
  "文昌站" in q->"58";"广州白云站" in q->"25";"神州站" in q->"59";else->null
 }
 fun generic(){
  fun has(vararg words:String)=words.any{it in text}
  when{
   type==ItemType.FOOD->pack("28","diner")
   has("寄存","行李")->pack("10","42")
   v!=null && v.type.startsWith("步行") && type==ItemType.TRANSPORT->pack("47","7")
   type==ItemType.HOTEL || has("入住","酒店")->pack("12","57")
   has("卧铺","硬卧","软卧")->pack("56","sleep")
   has("公交","巴士","专线")->pack("44","1")
   has("地铁","市郊")->pack("38","metro")
   has("高铁") || service?.startsWith("G")==true->pack("49","14")
   has("动车") || service?.firstOrNull() in listOf('C','D')->pack("45","49")
   has("机场","航站楼")->pack("23","2")
   has("飞机","航班","机票","飞往")->pack("27","21")
   has("轮渡","渡轮","游船","渡船")->pack("55","8")
   has("快车","打车","出租车","网约车","预约车")->if((v?.id ?: 0)%2==0)pack("taxi","43") else pack("43","taxi")
   has("餐厅","午饭","晚餐")->pack("28","diner")
   type==ItemType.TRANSIT || has("火车","铁路")->pack("5","16")
   has("步行","散步","徒步")->pack("47","7")
  }
 }
 if(v!=null && v.title==title){
  if(type==ItemType.TRANSIT || transit && stopPhoto==null && !("南海博物馆" in q || "淇水湾" in q || "灯塔" in q || "铜鼓岭" in q || "图书馆" in q || "石头公园" in q))generic()
  if(type==ItemType.FOOD && ("日月湾" in q || v.dest.startsWith("@")))pack("diner","28")
  when{
   "南海博物馆" in q->pack("41")
   "淇水湾" in q->pack("qishui")
   "玉带滩" in q->{original(v.img,true);pack("yudai")}
   "凤凰九里书屋" in q->{original("sm0");original("sh2",true)}
   stopPhoto!=null->{
    if("广州白云站" in q && type!=ItemType.TRANSIT)original(v.img)
    pack(stopPhoto)
    if((v.img!="east1" || "海口东" in q) && (v.img!="hk1" || "海口东" in q))original(v.img)
   }
   else->{
    if(!v.img.matches(Regex("M[0-9]+")))original(v.img,v.dest.startsWith("@"))
    when{
     "日月湾" in q->pack("54")
     "灯塔" in q->{original("wanimg0");original("wanimg2")}
     "石梅湾" in q->original("sh2",true)
     "骑楼" in q->{original("ql0");original("ql3")}
     "海的故事" in q->{original("bo4");original("bo1")}
     "铜鼓岭" in q->{original("tg0");original("tg4")}
    }
   }
  }
 }else if(stopPhoto!=null)pack(stopPhoto)
 if(isEmpty() || transit || type==ItemType.HOTEL || v==null)generic()
}.distinctBy{it.uri}.let{photos->
 if(photos.size<2 || photoUri!=null)photos else {
  val pinned=ctx.getSharedPreferences("gallery_lead",0).getString(id,null)
  if(pinned==null)photos else photos.sortedByDescending{it.uri==pinned}
 }
}
@Composable fun StopPicture(s:ItemEntity,t:TripEntity,city:String?,modifier:Modifier){
 val ctx=LocalContext.current
 val revision by PublicData.revision.collectAsState()
 val photo=remember(s,t,city,revision,ctx.getSharedPreferences("gallery_lead",0).getString(s.id,null)){s.gallery(ctx,t,city).firstOrNull()}
 if(photo==null)Box(modifier.background(Tint),contentAlignment=Alignment.Center){
    Icon(Icons.Rounded.Place,"暂无核实照片",tint=Sub)
 }else Box(modifier){
    Picture(s.art(t),Modifier.fillMaxSize(),photo.uri)
    val tag=when{
        photo.label.startsWith("AI")->"AI 示意"
        photo.label.startsWith("通用")->"通用"
        "片区参考" in photo.label->"周边"
        else->null
    }
    if(tag!=null)Text(tag,Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(.58f),CircleShape).padding(horizontal=5.dp,vertical=1.dp),fontSize=10.sp,lineHeight=14.sp,color=Color.White)
 }
}
@Composable fun Folio(vm:MainViewModel,b:Book,s:ItemEntity){
 val v=remember(s){s.visit()}
 val g=remember(b.trip){b.trip.guide()}
 val sourceGuide=s.visitSource(b.day(s.dayId)?.primaryCity)
 val suggested=sourceGuide?.steps(s.startLocalTime,s.durationMinutes ?: 0).orEmpty()
 val beats=remember(s,sourceGuide){s.beats(v).ifEmpty{suggested.ifEmpty{if(v==null)s.pacing() else emptyList()}}}
 val prefs=remember{vm.context.getSharedPreferences("gallery_lead",0)}
 var pinned by remember(s.id){mutableStateOf(prefs.getString(s.id,null))}
 val city=s.city ?: b.day(s.dayId)?.primaryCity
 val revision by PublicData.revision.collectAsState()
 val photos=remember(s,b.trip,city,pinned,revision){s.gallery(vm.context,b.trip,city)}
 var zoom by remember{mutableStateOf<Photo?>(null)}
 var editing by remember{mutableStateOf<Beat?>(null)}
 var source by remember{mutableStateOf(false)}
 var at by rememberSaveable(s.id){mutableIntStateOf(0)}
 zoom?.let{image->
  val canPin=photos.size>1 && s.photoUri==null && image in photos
  val label=if(!canPin)null else if(pinned==image.uri)"取消首图锁定" else "锁定为首图"
  ZoomPhoto(image.uri,image.label,label,{
   val value=if(pinned==image.uri)null else image.uri
   prefs.edit().putString(s.id,value).apply()
   pinned=value
   zoom=null
  }){zoom=null}
 }
 editing?.let{e->
  var time by remember{mutableStateOf(e.time)}
  var body by remember{mutableStateOf(e.action)}
  AlertDialog(onDismissRequest={editing=null},title={Head("调整分时步骤")},text={Column{
   Field(time,"开始 HH:mm"){time=it};Field(body,"做什么",3){body=it}
  }},confirmButton={Action("预览",enabled=body.isNotBlank()){
   val list=beats.map{if(it.id==e.id)it.copy(time=time,action=body,origin="手动编辑")else it}
   editing=null;vm.change(b,listOf(Op("stop",s.id,mapOf("editedSteps" to Json.encodeToString(list)))),true)
  }},dismissButton={Action("取消"){editing=null}})
 }
 Gap(2)
 IslandWalk(s)
 val task=s.departureTask()
 if(task!=null){Head(task.time+"   "+task.action,15,Blue);Gap(8)}
 if(photos.isEmpty() && s.type==ItemType.SIGHTSEEING){
  val key=s.lookupKey(city)
  val status=remember(key,revision){PublicData.status(vm.context,key)}
  Caption(when{
   key==null -> "暂无核实实景图"
   !vm.context.publicInfoEnabled() -> "暂无实景图 · 公开资料检索已关闭"
   else -> status ?: "暂无核实实景图"
  })
 }
 else LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
  items(photos,key={it.uri}){photo->
   Column(Modifier.width(if(photos.size==1)310.dp else 220.dp).clickable{zoom=photo}){
    Picture(s.art(b.trip),Modifier.fillMaxWidth().height(124.dp).clip(Curve),photo.uri,true)
    Text(photo.label,color=Sub,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
   }
  }
 }
 Gap(10)
 val evidence=remember(s,city,revision){PublicData.cached(vm.context,s.lookupKey(city))}
 evidence?.let{e->
  var expanded by remember(s.id){mutableStateOf(false)}
  Action("查看地点依据",Icons.Rounded.Info){expanded=!expanded}
  if(expanded){
   val url=e.reference.ifBlank{"https://www.wikidata.org/wiki/"+e.entity}
   Menu(if(e.reference.isBlank())"Wikidata · 地点中心" else "维基百科 · 地点坐标","核对于 "+Instant.ofEpochMilli(e.checked).atZone(ZoneId.systemDefault()).toLocalDate()){
    vm.context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
   }
   if(e.image!=null){
    Menu("Wikimedia Commons · 原图","© ${e.artist} · 界面按比例裁切"){vm.context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(e.page)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
    Menu(e.license){vm.context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(e.terms)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
   }
  }
 }
 s.address?.let{Caption(it)}
 if(s.sourceType=="ALONG" && v==null){
  s.displayNote()?.takeIf{it.isNotBlank() && it!="建议"}?.let{Caption(it)}
  if(s.editedSteps!=null)Caption("AI 分时建议 · 开放、交通和现场指引请临行核对",Blue)
 }
 Head(listOfNotNull(s.startLocalTime?.let{s.dayLabel()+it+(s.finishLabel()?.let{end->" – "+end} ?: "")},s.durationMinutes?.let{humanMinutes(it.toLong())}).joinToString("   "),17)
 val clock by produceState(vm.journeyClock.instant(),s.id){while(true){delay(30000);value=vm.journeyClock.instant()}}
 b.at(s)?.let{start->
  val remaining=Duration.between(clock,start.plusMinutes(s.durationMinutes?.toLong() ?:0).toInstant()).toMinutes()
  if(start.toInstant()<=clock && remaining>=0)Caption("距计划离开还有 $remaining 分钟",Blue)
 }
 if(v!=null){
  if(s.durationMinutes!=v.minutes || s.startLocalTime!=v.start.substringAfter('T').take(5)){
   Caption("原攻略  ·  "+v.type)
  }else Caption(v.type)
  g?.ticket(s)?.let{r->Gap();Text(r[4]);Caption("原计划参考 ¥${r[5]} · 班次、余票与价格待核")}
  Gap(12)
  v.paragraphs.firstOrNull()?.let{Text(it,fontSize=16.sp,lineHeight=25.sp)}
 }
 if(sourceGuide!=null){
  Gap(12)
  sourceGuide.entryReference()?.let{entry->
   Column(Modifier.fillMaxWidth().background(Tint,Curve).padding(14.dp)){
    Head("常规入馆时间",15)
    Gap(4)
    Text(entry.summary,lineHeight=22.sp)
    Caption(entry.checked)
    val arrival=s.startLocalTime?.let{runCatching{LocalTime.parse(it)}.getOrNull()}
    if(arrival!=null && arrival>=LocalTime.parse(entry.last))Caption("计划到达已到或晚于常规截止时间，请核对预约",C.error)
    Action("查看官网须知",Icons.Rounded.OpenInNew){
     runCatching{vm.context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(entry.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
    }
   }
   Gap(12)
  }
  Text(sourceGuide.why,fontSize=16.sp,lineHeight=24.sp)
  Menu(sourceGuide.name,"查看资料原文 · 分时顺序为游览建议"){
    vm.context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(sourceGuide.link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }
  var preview by remember(s){mutableIntStateOf(0)}
  Strip{listOf(40,45,90).forEach{n->Action("$n 分钟",filled=preview==n){preview=if(n==preview)0 else n}}}
  if(preview>0){
   val steps=sourceGuide.steps(s.startLocalTime ?: "00:00",preview)
   Column(Modifier.fillMaxWidth().background(C.primaryContainer,Curve).padding(14.dp)){
    Head("试走 $preview 分钟",16)
    steps.forEach{step->Gap(6);Text((if(s.startLocalTime==null)"第 ${LocalTime.parse(step.time).toSecondOfDay()/60} 分钟" else step.time)+"   "+step.action,lineHeight=22.sp)}
    if(preview<55)Caption("这次略过 · "+sourceGuide.extra.substringBefore("。"))
    val next=b.on(s.dayId).dropWhile{it.id!=s.id}.getOrNull(1)
    if(next!=null && s.durationMinutes!=null)b.gapTo(s,next)?.let{gap->
        val left=gap+s.durationMinutes-preview-next.requiredTravel()
        Caption("到${next.title} "+(if(left<0)"少 ${-left} 分钟" else "余 $left 分钟")+if(next.approach==null)"（未扣未知路程）" else "")
    }
    if(s.startLocalTime!=null)Action("预览替换本站步骤",Icons.Rounded.Schedule){
      vm.change(b,listOf(Op("stop",s.id,mapOf("durationMinutes" to preview.toString(),"editedSteps" to Json.encodeToString(steps)))),true)
    }
   }
  }
 }
 if(beats.isNotEmpty()){
  var editSteps by rememberSaveable(s.id){mutableStateOf(false)}
  Gap(15)
  Row(verticalAlignment=Alignment.CenterVertically){
    Head("这一站怎么走",18);Spacer(Modifier.weight(1f))
    Action(if(editSteps)"完成" else "编辑步骤"){editSteps=!editSteps}
  }
  Strip{
   Action("缩短"){vm.studio.open(b.trip.id,s.id,"这站少留 15 分钟，保留必要看点和离开时间，给我可核对的步骤调整。")}
   Action("延长"){vm.studio.open(b.trip.id,s.id,"延长 15 分钟，先检查对下一站的影响，可行再给我步骤调整。")}
   Action("设提醒"){vm.edit("stop",s.id)}
  }
  beats.forEachIndexed{i,beat->
   Row(Modifier.fillMaxWidth().padding(top=7.dp).background(if(at==i)C.primaryContainer else Tint,Curve).clickable{at=i}.padding(start=12.dp),verticalAlignment=Alignment.CenterVertically){
    Text(beat.time,Modifier.width(62.dp),fontSize=15.sp,color=Blue,fontWeight=FontWeight.Bold)
    Column(Modifier.weight(1f).padding(vertical=10.dp)){
     Text(beat.action,fontSize=15.sp,lineHeight=22.sp)
     val start=s.elapsedStep(beat.time)
     val end=if(i==beats.lastIndex)s.durationMinutes else beats.getOrNull(i+1)?.let{s.elapsedStep(it.time)}
     if(i==at)Caption(beat.origin+if(start!=null && end!=null && end>start)" · ${end-start} 分钟" else "")

    }
    if(editSteps)IconButton(onClick={editing=beat}){Icon(Icons.Rounded.Edit,"编辑步骤",Modifier.size(17.dp),Sub)}
   }
  }
  Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
   Action("上一步",enabled=at>0){at--};Caption("浏览 ${at+1} / ${beats.size}");Action("下一步",enabled=at<beats.lastIndex){at++}
  }
 }
 if(v!=null){
  v.paragraphs.drop(1).forEach{Gap();Text(it,lineHeight=25.sp)}
  if(v.note.isNotEmpty()){Gap(15);Head("来不及或有变化",17);Gap(5);Text(v.note,lineHeight=24.sp)}
  if(v.forward.isNotEmpty()){Gap(12);Caption("原计划衔接 · "+v.forward,Blue)}
  g?.groups?.getOrNull(v.day)?.getOrNull(v.group)?.getOrNull(1)?.let{i->
   if(g.maps.isNotEmpty())Menu("区域路线",g.maps.getOrNull(i.toInt())?.firstOrNull().orEmpty(),Icons.Rounded.Map){
    val hash=g.assets["M$i"]
    if(hash==null)vm.go("离线资料") else zoom=Photo(vm.context.photoLink(hash),"原攻略 · 区域示意")
   }
  }
  Action(if(source)"收起原文" else "对照原攻略"){source=!source}
  if(source){
   Caption("${v.start} → ${v.end} · ${v.duration}")
   (listOf(v.intro,v.detail,v.fallback)+v.paragraphs+listOf(v.note,v.forward)+v.steps.map{it.time+"  "+it.action}).distinct().filter{it.isNotBlank()}.forEach{Caption(it)}
  }
 }
}
