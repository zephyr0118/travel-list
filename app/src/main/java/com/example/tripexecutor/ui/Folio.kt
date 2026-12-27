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

data class Photo(val uri:String,val label:String,val specific:Boolean=true,
    val source:String?=null,val licenseUrl:String?=null,val width:Int=0,val height:Int=0)
fun ItemEntity.gallery(ctx:android.content.Context,t:TripEntity,cityHint:String?):List<Photo> = buildList {
 val v=visit()
 val g=t.guide()
 photoUri?.let{add(Photo(it,if("ai-" in it)"AI 创作" else "个人照片","ai-" !in it))}
 attachments().forEach { add(Photo(it,"个人备注照片")) }
 val key=lookupKey(cityHint)
 fun credited(id:String,folder:String,c:Credit){
  add(Photo("asset://$folder/$id.jpg","${c.name} · © ${c.author} · ${c.license}",true,c.source,c.terms))
 }
 landmark(cityHint)?.source?.let{ id -> credits[id]?.let{credited(id,"landmarks",it)} }
 waySubject(title,city ?: cityHint)?.let{ id -> wayPhotos[id]?.let{credited(id,"ways",it)} }
 val cover=publicCover(cityHint)
 cover?.let{photo->
    if(none{it.source?.samePublicSource(photo.source)==true})add(photo.creditedPhoto())
 }
 if(key!=null)PublicData.media(ctx,key).forEach { media ->
    if(cover?.samePicture(media)!=true && none { it.source?.samePublicSource(media.page)==true })
        add(Photo(media.uri(ctx),"© ${media.artist} · ${media.license}",true,
            media.page,media.terms,media.width,media.height))
 }
 if(v!=null && v.title==title && g!=null) {
    // A shared region or map is part of the original guide, never a POI photograph.
    val attached=g.assets[v.img]?.takeIf{v.img.isNotBlank()}
    if(attached!=null) {
        val region=v.dest.startsWith("@") || v.img.matches(Regex("M[0-9]+"))
        add(Photo(ctx.photoLink(attached),if(region)"原攻略 · 片区参考" else "原攻略 · 随文图片",!region))
    }
    if(isEmpty()){
        // Legacy offline guide illustrations are preserved for its archive, separate from site pictures.
        val art=when(type){
            ItemType.HOTEL->"12"
            ItemType.FOOD->"28"
            ItemType.TRANSIT,ItemType.TRANSPORT->"5"
            else->"47"
        }
        wayPhotos[art]?.let { c->
            add(Photo("asset://ways/$art.jpg","通用素材 · © ${c.author} · ${c.license}",false,c.source,c.terms))
        }
    }
 }
}.distinctBy{it.uri}.let{photos->
 if(photos.size<2 || photoUri!=null)photos else {
  val pinned=ctx.getSharedPreferences("gallery_lead",0).getString(id,null)
  if(pinned==null)photos else photos.sortedByDescending{it.uri==pinned}
 }
}
internal suspend fun ItemEntity.loadGallery(ctx:android.content.Context,t:TripEntity,cityHint:String?):List<Photo> {
    if(type==ItemType.SIGHTSEEING || type==ItemType.ACTIVITY) ensureCoverReady(ctx,city ?: cityHint)
    return gallery(ctx,t,cityHint)
}
@Composable fun StopPicture(s:ItemEntity,t:TripEntity,city:String?,modifier:Modifier){
 val ctx=LocalContext.current
 val lookup=remember(s,city){s.lookupKey(city)}
 val revision by remember(lookup){PublicData.revisionFor(lookup)}.collectAsState(initial=0L)
 val pinned=ctx.getSharedPreferences("gallery_lead",0).getString(s.id,null)
 val photo by key(s.id){produceState<Photo?>(null,s,t,city,revision,pinned) {
    value=withContext(Dispatchers.IO){s.loadGallery(ctx,t,city).firstOrNull{it.specific}}
 }}
 if(photo==null)Box(modifier.background(Tint),contentAlignment=Alignment.Center){
    Icon(Icons.Rounded.Place,"暂无核实照片",tint=Sub)
 }else photo?.let{RealImage(it.uri,it.label,modifier)}
}
@Composable fun Folio(vm:MainViewModel,b:Book,s:ItemEntity){
 val v=remember(s){s.visit()}
 val g=remember(b.trip){b.trip.guide()}
 val sourceGuide=s.visitSource(b.day(s.dayId)?.primaryCity)
 val suggested=sourceGuide?.steps(s.startLocalTime,s.durationMinutes ?: 0).orEmpty()
 val beats=remember(s,sourceGuide){s.beats(v).ifEmpty{suggested}}
 val prefs=remember{vm.context.getSharedPreferences("gallery_lead",0)}
 var pinned by remember(s.id){mutableStateOf(prefs.getString(s.id,null))}
 val city=s.city ?: b.day(s.dayId)?.primaryCity
 val key=remember(s,city){s.lookupKey(city)}
 val revision by remember(key){PublicData.revisionFor(key)}.collectAsState(initial=0L)
 val resolved by key(s.id) { produceState<List<Photo>?>(null,s,b.trip,city,pinned,revision) {
  value=withContext(Dispatchers.IO) {
   s.loadGallery(vm.context,b.trip,city).filter { it.specific || it.uri==s.photoUri }
  }
 } }
 val photos=resolved.orEmpty()
 val enabled=vm.context.publicInfoEnabled()
 var checking by remember(key){mutableStateOf(false)}
 var query by remember(key){mutableIntStateOf(0)}
 LaunchedEffect(key,enabled,query){
  if(key!=null && enabled) {
   checking=true
   try {
    val known=withContext(Dispatchers.Default){s.confirmedPoint(vm.context,city)}
    PublicData.find(vm.context,key,known,wanted=4)
   } catch (e:CancellationException){throw e}
   catch (_:Exception) { if(query>0)vm.report("暂时无法获取公开资料，已保留本地内容") }
   finally {checking=false}
  }
 }
 var zoom by remember{mutableStateOf<Photo?>(null)}
 var editing by remember{mutableStateOf<Beat?>(null)}
 var source by remember{mutableStateOf(false)}
 var at by rememberSaveable(s.id){mutableIntStateOf(0)}
 zoom?.let{image->
  val series=remember(image){if(image in photos)photos else listOf(image)}
  PhotoViewer(series,series.indexOf(image),pinned,if(s.photoUri==null) { {value:String? ->
   prefs.edit().putString(s.id,value).apply()
   pinned=value
  } } else null){zoom=null}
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
 val local=remember(city,s.title){atlas.find{it.name==s.title && it.city==city?.removeSuffix("市")}}
 val lead=v?.paragraphs?.firstOrNull()?.takeIf(String::isNotBlank) ?: v?.intro?.takeIf(String::isNotBlank)
     ?: s.displayNote()?.removePrefix("规划建议 · ")?.takeUnless{it=="建议"} ?: sourceGuide?.why ?: local?.why
 GuideLead(s,city,lead)
 if(photos.isNotEmpty()) {
  Gap(10)
  GalleryRail(photos){zoom=it}
 }else if(resolved==null && (s.photoUri!=null || !s.notePhotos.isNullOrBlank() ||
        s.landmark(city)?.source!=null || waySubject(s.title,city)!=null || s.sourceVisit!=null)) {
  Gap(10)
  Spacer(Modifier.fillMaxWidth().height(144.dp).background(Tint,RoundedCornerShape(18.dp)))
 }
 Gap(22)
 Practical(vm,b,s)
 if(v!=null){
  Caption(if(s.durationMinutes!=v.minutes || s.startLocalTime!=v.start.substringAfter('T').take(5))"原攻略 · "+v.type else v.type)
  g?.ticket(s)?.takeIf{it.size>=6}?.let{r->Gap();Text(r[4]);Caption("原计划参考 ¥${r[5]} · 班次、余票与价格待核")}
 }
 LocalWalk(s,city)
 SiteWalk(vm,b,s)
 if(s.face()!=StopFace.NOTE) PlaceEvidence(vm,b,s,city,key,checking,photos.size,revision){query++}
 if(local!=null && sourceGuide==null) {
  Gap(12)
  if(lead!=local.why)Text(local.why,fontSize=14.sp,lineHeight=23.sp)
  Text(local.slow,fontSize=14.sp,lineHeight=23.sp)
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
     vm.context.openSource(entry.url)
    }
   }
   Gap(12)
  }
  if(lead!=sourceGuide.why)Text(sourceGuide.why,fontSize=14.sp,lineHeight=24.sp)
  Menu(sourceGuide.name,"查看资料原文 · 分时顺序为游览建议"){
    vm.context.openSource(sourceGuide.link)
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
     val start=b.elapsedStep(s,beat.time)
     val end=if(i==beats.lastIndex)s.durationMinutes else beats.getOrNull(i+1)?.let{b.elapsedStep(s,it.time)}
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
