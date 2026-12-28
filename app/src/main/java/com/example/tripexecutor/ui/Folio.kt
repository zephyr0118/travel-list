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
    val source:String?=null,val licenseUrl:String?=null,val width:Int=0,val height:Int=0,
    val shareCredit:String?=null)
/** A locally verified gallery copy and its original cloud preview must carry
 * the same export terms, also after a later supplement or an offline reopen. */
internal fun OpenPhoto.exportCredit():String?{
    if(!cropAllowed || !redistribution || page.isBlank() || terms.isBlank() || license.isBlank() ||
        artist.isBlank() || !page.startsWith("https://commons.wikimedia.org/wiki/File:") ||
        !terms.startsWith("https://creativecommons.org/licenses/"))return null
    return listOf(attribution.ifBlank{"© "+artist},license,"Wikimedia Commons · 按比例缩放或裁切，沿用原许可",
        page,terms).joinToString(" · ").takeIf{it.length<=4096}
}
// A shared building or intersection pin does not identify a business.
// Never attach a picture of a neighbouring or namesake shop to the stop.
internal fun ItemEntity.personalGalleryOnly(): Boolean = unconfirmedCloudPlace() || cloudApproximateAnchor()

fun ItemEntity.gallery(ctx:android.content.Context,t:TripEntity,cityHint:String?):List<Photo> = buildList {
 val subject=routeTitle()
 if(subject!=title){
    addAll(copy(title=subject).gallery(ctx,t,cityHint))
    return@buildList
 }
 val personalOnly = personalGalleryOnly()
 photoUri?.takeUnless { personalOnly && it.isIllustration() }?.let{add(Photo(it,if(it.isIllustration())"AI 创作" else "个人照片",!it.isIllustration()))}
 attachments().forEach { add(Photo(it,"个人备注照片")) }
 if (personalOnly) return@buildList
 val v=visit()
 val g=t.guide()
 fun credited(id:String,folder:String,c:Credit){
  add(Photo("asset://$folder/$id.jpg","${c.name} · © ${c.author} · ${c.license}",true,c.source,c.terms))
 }
 landmark(cityHint)?.source?.let{ id -> credits[id]?.let{credited(id,"landmarks",it)} }
 waySubject(title,city ?: cityHint)?.let{ id -> wayPhotos[id]?.let{credited(id,"ways",it)} }
 val localHandbook = handbookPhotos(cityHint)
 for (photo in localHandbook) {
    if (none { photo.source != null && it.source?.samePublicSource(photo.source) == true }) add(photo)
 }
 val cover=if (localHandbook.isEmpty()) publicCover(cityHint) else null
 cover?.let{photo->
    if(none{it.source?.samePublicSource(photo.source)==true})add(photo.creditedPhoto())
 }
 PublicData.stationMedia(ctx,this@gallery,t,cityHint).forEach { media ->
    if(cover?.samePicture(media)!=true && none { it.source?.samePublicSource(media.page)==true })
        add(Photo(media.uri(ctx),"© ${media.artist} · ${media.license}",true,
            media.page,media.terms,media.width,media.height,media.exportCredit()))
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
    // publicCover never uses a specific coordinate or a manually placed pin.
    // Let their own cached, approved photographs render without waiting behind
    // a city index that cannot supply any picture for this stop.
    if ((type == ItemType.SIGHTSEEING || type == ItemType.ACTIVITY) &&
        latitude == null && longitude == null && sourceType?.substringBefore("｜")?.trim() != "手动落点" &&
        !personalGalleryOnly() && handbookPhotos(cityHint).isEmpty()) {
        ensureCoverReady(ctx, city?.ifBlank { null } ?: cityHint)
    }
    return gallery(ctx,t,cityHint)
}
// Keep a valid cover visible while its own gallery is enriched. Reusing a
// station ID after a rename, move or a source change must drop the old media
// synchronously, before the replacement gallery can finish decoding.
@Composable
internal fun ItemEntity.detailPhotos(
    ctx: android.content.Context, trip: TripEntity, cityHint: String?,
    pinned: String?, pending: Boolean, revision: Long,
): List<Photo>? = key(trip.id, id, title, type, cityHint, latitude, longitude, datum,
    sourceType, sourceVisit, photoUri, notePhotos, address, travelEvidence, pending) {
    val result by produceState<List<Photo>?>(null, this, trip, cityHint, pinned, revision) {
        value = withContext(Dispatchers.IO) {
            val selected = loadGallery(ctx, trip, cityHint).filter { it.specific || it.uri == photoUri }
            readablePhotos(ctx, selected)
        }
    }
    result
}

// The station and the guide observe the same remote/public binding. A
// private note or an approximate landmark must not subscribe to a sibling
// venue, even if it happens to have the same name.
@Composable
internal fun ItemEntity.galleryRevision(trip: TripEntity, cityHint: String?, pending: Boolean): Long {
    if (pending) return 0L
    return remember(this, trip, cityHint) {
        PublicData.stationChanges(this, trip, cityHint)
    }.collectAsState(initial = 0L).value
}

@Composable fun StopPicture(s:ItemEntity,t:TripEntity,city:String?,modifier:Modifier){
 val ctx=LocalContext.current
 val personalOnly=remember(s){s.personalGalleryOnly()}
 val lookup=remember(s,city){if(personalOnly)null else s.lookupKey(city)}
 val revision = s.galleryRevision(t, city, personalOnly)
 val pinned=ctx.getSharedPreferences("gallery_lead",0).getString(s.id,null)
 val photo by key(t.id,s.id,s.title,s.type,city,lookup,s.latitude,s.longitude,s.photoUri,s.sourceVisit,
    s.sourceType,s.travelEvidence,personalOnly){
    produceState<Photo?>(null,s,t,city,revision,pinned) {
    value=withContext(Dispatchers.IO){s.loadGallery(ctx,t,city).firstOrNull{it.specific}}
 }}
 if(photo==null)Box(modifier.background(Tint),contentAlignment=Alignment.Center){
    Icon(Icons.Rounded.Place,"暂无核实照片",tint=Sub)
 }else photo?.let{RealImage(it.uri,it.label,modifier)}
}
@Composable fun Folio(vm:MainViewModel,b:Book,s:ItemEntity, showMap: () -> Unit,
    preview: Int, onPreview: (Int) -> Unit){
 val v=remember(s){s.visit()}
 val g=remember(b.trip){b.trip.guide()}
 val city = s.city ?: b.day(s.dayId)?.primaryCity
 val approximate = remember(s) { s.cloudApproximateAnchor() }
 val pending = approximate || remember(s) { s.unconfirmedCloudPlace() }
 val local = remember(city, s.title, s.type, pending) {
    if (pending || s.type != ItemType.SIGHTSEEING && s.type != ItemType.ACTIVITY) null
    else atlas.find { it.name == s.title && it.city == city?.removeSuffix("市") }
 }
 val sourceGuide = remember(s, city, local) { if (pending) null else s.readingSource(city) ?: local?.walkSuggestion() }
 val recorded = remember(s, v) { s.beats(v) }
 val site = currentVisit(vm,b,s)
 // Keep the traveller's recorded steps. A published sequence takes precedence
 // over a second automatically inferred itinerary for the same stop.
 val published = remember(s) { s.operatorGuide() != null }
 val timedGuide = sourceGuide.takeUnless { published }
 val beats = remember(s, recorded, timedGuide, b.day(s.dayId), b.trip.defaultTimezoneId) {
    recorded.ifEmpty {
        if (timedGuide == null || s.durationMinutes == null) emptyList()
        else b.readingPlan(s, timedGuide, s.durationMinutes).takeUnless { it.relative }?.rows.orEmpty()
    }
 }
 val prefs=remember{vm.context.getSharedPreferences("gallery_lead",0)}
 var pinned by remember(s.id){mutableStateOf(prefs.getString(s.id,null))}
 val key=remember(s,city,pending){if(pending)null else s.lookupKey(city)}
 val revision = s.galleryRevision(b.trip, city, pending)
 val resolved=s.detailPhotos(vm.context,b.trip,city,pinned,pending,revision)
 val photos=resolved.orEmpty()
 val illustration=if(resolved!=null && photos.isEmpty())s.illustration(b.trip,city) else null
 val enabled=vm.context.publicInfoEnabled()
 var checking by remember(key){mutableStateOf(false)}
 var query by remember(key){mutableIntStateOf(0)}
 LaunchedEffect(key,enabled,query){
  if(key!=null && enabled) {
   // Accepted cloud plans already have a photo task. Merely reading the
   // guide must not start a second public search, even before its delivery.
   if(query==0 && (s.travelEvidence?.contains("\"cloudVisit\"")==true ||
           s.routeTitle()!=s.title || s.photoUri!=null || pinned!=null))return@LaunchedEffect
   checking=true
   try {
    val known=withContext(Dispatchers.Default){s.confirmedPoint(vm.context,city)}
    PublicData.find(vm.context,key,known,wanted=4)
   } catch (e:CancellationException){throw e}
   catch (_:Exception) { if(query>0)vm.report("暂时无法获取公开资料，已保留本地内容") }
   finally {checking=false}
  }
 }
 var zoomUri by rememberSaveable(s.id) { mutableStateOf<String?>(null) }
 var regionUri by rememberSaveable(s.id) { mutableStateOf<String?>(null) }
 var focusPhoto by rememberSaveable(s.id) { mutableStateOf<String?>(null) }
 var editing by remember{mutableStateOf<Beat?>(null)}
 var source by rememberSaveable(s.id){mutableStateOf(false)}
 zoomUri?.let { uri ->
    val regional = uri == regionUri
    val series = if (regional) listOf(Photo(uri, "原攻略 · 区域示意")) else if(uri.isIllustration() && uri==illustration?.uri)listOf(illustration) else photos
    val index = series.indexOfFirst { it.uri == uri }
    if (index >= 0) {
        PhotoViewer(series, index, pinned, if (!regional && !uri.isIllustration() && s.photoUri == null) { { value: String? ->
            prefs.edit().putString(s.id, value).apply()
            pinned = value
        } } else null, onPage = {
            zoomUri = it.uri
            if (!regional) focusPhoto = it.uri
        }) {
            zoomUri = null
            regionUri = null
        }
    } else if (resolved != null) LaunchedEffect(uri) { zoomUri = null }
 }
 editing?.let{e->
  var time by remember{mutableStateOf(e.time)}
  var body by remember{mutableStateOf(e.action)}
  TravelChoice(onDismissRequest={editing=null},title={Head("调整分时步骤")},text={Column{
   Field(time,"开始 HH:mm"){time=it};Field(body,"做什么",3){body=it}
  }},confirmButton={Action("预览",enabled=body.isNotBlank()){
   val list=beats.map{if(it.id==e.id)it.copy(time=time,action=body,origin="手动编辑")else it}
   editing=null;vm.change(b,listOf(Op("stop",s.id,mapOf("editedSteps" to Json.encodeToString(list)))),true)
  }},dismissButton={Action("取消"){editing=null}})
 }
 val dayNotes = remember(s) { s.displayNote()?.removePrefix("规划建议 · ") }
 val trail = remember(s, dayNotes, sourceGuide, beats) {
    if (published || sourceGuide != null || beats.isNotEmpty() || s.face() != StopFace.PLACE || v != null) emptyList()
    else dayNotes?.lineSequence()?.firstOrNull()?.shortNodes().orEmpty()
 }
 val lead = v?.paragraphs?.firstOrNull()?.takeIf(String::isNotBlank) ?: v?.intro?.takeIf(String::isNotBlank)
    ?: (if (trail.isEmpty()) dayNotes else dayNotes?.substringAfter('\n', ""))?.trim()
        ?.takeUnless { it.isBlank() || it=="建议" || it==s.entranceNote || it==s.bookingNote }
    ?: sourceGuide?.why ?: local?.why
 val why = sourceGuide?.why ?: local?.why
 val gate = s.entranceNote?.takeIf { it.isNotBlank() } ?: sourceGuide?.entranceByName()
 val warning = sourceGuide?.bookingWindow(s, b.day(s.dayId))?.monday == true
 val summary=site?.reference?.summary?.takeIf { site.parentName==null && site.intro==it &&
     s.isAiSuggestion() && v==null && s.editedSteps==null }
 val introduction = remember(lead, why, gate, summary) {
    val first = summary ?: lead?.takeIf { it.length > 13 } ?: why ?: lead
    val entry = gate?.takeUnless {
        val short = it.removePrefix(city.orEmpty()).removePrefix(s.title)
        first.orEmpty().contains(it) || short.length >= 2 && first.orEmpty().contains(short)
    }
    listOfNotNull(first, lead?.takeIf { it != first && it.length <= 13 },
        entry?.let { "入口 · $it" }).distinct().joinToString("  ")
 }
 if (warning) PalaceBooking(vm, sourceGuide, s, b.day(s.dayId))
 GuideLead(vm, b, s, city, introduction, showMap)
 if (photos.isNotEmpty()) {
    Gap(10)
    if(LocalSightDrawer.current) SightGallery(photos,focusPhoto,"guide") { zoomUri=it.uri }
    else GalleryRail(photos, focusPhoto) { zoomUri = it.uri }
    GuidePhotoCaption(photos)
 }else if(illustration!=null){
    Gap(10)
    if(LocalSightDrawer.current) SightGallery(listOf(illustration),null,"guide"){zoomUri=it.uri}
    else GalleryRail(listOf(illustration)){zoomUri=it.uri}
 }
 if (!warning) PalaceBooking(vm, sourceGuide, s, b.day(s.dayId))
 if (site!=null) VisitEntrance(s,site,pictures=photos.ifEmpty { listOfNotNull(illustration) })
 if (resolved!=null && photos.isEmpty() && illustration==null && s.visitable()) {
    val linked=vm.cloud.history.firstOrNull { it.resourceTrip==b.trip.id && it.acceptsAlbum }
    if(linked!=null){
        Gap(9)
        Caption(when {
            linked.albumRunning -> "这份行程正在云端补图"
            linked.albumState=="paused" -> "这份行程已暂停补图"
            linked.albumFailures>0 -> "配图尚未同步"
            linked.albumState=="cancelled" -> "这份行程已停止补图"
            linked.sensitive -> "此行程只使用可核实的实景"
            else -> "本站暂无可用图片"
        })
        if(linked.canFillSights)FillPictures(vm,linked)
    }
 }
 if (why != null && !introduction.contains(why)) GuideAside(why, s.id)
 if (local != null && sourceGuide == null) {
    Gap(8)
    ArticleParagraph(local.slow, "local-" + s.id)
 }
 if (trail.isNotEmpty()) GuideTrail(s, trail)
 GuideRoute(vm, b, s, timedGuide, beats, recorded.isEmpty(), preview, onPreview) { editing = it }
 CloudSiteWalk(vm, b, s, previewing = preview != 0, hasPanel = site!=null)
 GuideReminders(vm, b, s, sourceGuide, showMap)
 // The local street and walk indexes resolve asynchronously. Inserting a
 // late map above the entrance would push it out of view on dialog return.
 if (!pending) {
    LocalWalk(s, city)
    SiteWalk(vm, b, s)
 }
 if (v != null) {
    Gap(13)
    Caption(if (s.durationMinutes != v.minutes || s.startLocalTime != v.start.substringAfter('T').take(5)) "原攻略 · " + v.type else v.type)
    g?.ticket(s)?.takeIf { it.size >= 6 }?.let { r ->
        Gap()
        Text(r[4])
        Caption("原计划参考 ¥" + r[5] + " · 班次、余票与价格待核")
    }
 }
 if (!approximate && s.face() != StopFace.NOTE) PlaceEvidence(vm, b, s, city, key, checking, photos.size, revision) { query++ }
 if(v!=null){
  v.paragraphs.drop(1).forEachIndexed { i, paragraph -> Gap(); ArticleParagraph(paragraph, "article-" + s.id + "-" + i) }
  if(v.note.isNotEmpty()){Gap(15);Head("来不及或有变化",17);Gap(5);Text(v.note,lineHeight=24.sp)}
  if(v.forward.isNotEmpty()){Gap(12);Caption("原计划衔接 · "+v.forward,Blue)}
  g?.groups?.getOrNull(v.day)?.getOrNull(v.group)?.getOrNull(1)?.let{i->
   if(g.maps.isNotEmpty())Menu("区域路线",g.maps.getOrNull(i.toInt())?.firstOrNull().orEmpty(),Icons.Rounded.Map){
    val hash=g.assets["M$i"]
    if(hash==null)vm.go("离线资料") else { regionUri = vm.context.photoLink(hash); zoomUri = regionUri }
   }
  }
  Action(if(source)"收起原文" else "对照原攻略"){source=!source}
  if(source){
   Caption("${v.start} → ${v.end} · ${v.duration}")
   (listOf(v.intro,v.detail,v.fallback)+v.paragraphs+listOf(v.note,v.forward)+v.steps.map{it.time+"  "+it.action}).distinct().filter{it.isNotBlank()}.forEach{Caption(it)}
  }
 }
}
