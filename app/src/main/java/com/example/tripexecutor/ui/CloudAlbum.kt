package com.example.tripexecutor.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.edit
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.stationAlbumKey
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.*

internal val albumStates=setOf("queued","working","paused","cancelled","failed","done")
internal val albumActions=setOf("albumPause","albumResume","albumCancel","albumFill","albumCached")

internal fun JsonObject.validateAlbum(job:CloudJob,minimum:Long):Long {
    require(job.acceptsAlbum && job.accepted && job.remote==cloudString("id") &&
        job.brief?.digest==cloudString("digest") && job.version.toLong()==cloudLong("version"))
    val serial=requireNotNull(cloudLong("serial"))
    require(serial in maxOf(minimum,1L)..1_000_000L && cloudString("state") in albumStates)
    val entries=requireNotNull(get("entries") as? JsonArray)
    require(entries.all{it is JsonObject})
    return serial
}

// Use the immutable row and point receipts, never a display title or a visual
// resemblance, to decide whether a sidecar belongs to this plan.
private val noArtwork=Regex("""入口|出口|进出|通道|票|安检|出站|进站|出入|寄存|取件|取回?行李|停车|接驳|候车|换乘|航站|车站|站牌|机场|码头|无障碍|地图|导览|路线|导航|站口|公交|登机|集合点|[东西南北正侧大城]门|[駅站口門]$|entrance|exit|terminal|parking|platform|airport|station|ticket|gate\b""",RegexOption.IGNORE_CASE)
private val privateArtLabel=Regex("""私人|小区|我家|住所|公寓|住宅|房间|订单|电话|\d{6}""")

// The city is a locality, not a navigation instruction. A suffix like the 口
// in 海口 must not turn every landmark there into a station entrance.
internal fun JsonObject.artSubject():JsonObject? {
    val p=get("point") as? JsonObject ?: return null
    val name=p.cloudString("name") ?: return null
    val title=cloudString("title") ?: return null
    val city=p.cloudString("city") ?: return null
    val parent=p.cloudString("parentId")
    val id=p.cloudString("id")?.takeIf{it.isNotBlank()} ?: return null
    if(cloudBool("alternative")==true || p.pointGeo()==null ||
        p.cloudString("role") !in setOf("SUBJECT","AREA","STREET") ||
        p.cloudString("precision") in setOf("building","street_corner","station_meeting","street_node","visitor_centre","forecourt") ||
        cloudString("type") !in setOf("SIGHTSEEING","ACTIVITY") ||
        !com.example.tripexecutor.provider.publicName(city) || privateArtLabel.containsMatchIn(city) ||
        listOf(name,title).any{it.isBlank() || noArtwork.containsMatchIn(it) || privateArtLabel.containsMatchIn(it)})
        return null
    if(!parent.isNullOrBlank() && (p.cloudString("role")!="SUBJECT" || p.cloudString("kind")!="attraction" ||
            id==parent || name.trim()!=title.trim()))return null
    return p
}

internal fun JsonObject.matchesArtwork(row:JsonObject):Boolean {
    val p=row.artSubject() ?: return false
    return cloudString("pointId")==p.cloudString("id") && cloudString("label")=="AI 示意" &&
        cloudString("purpose") in setOf("cover","stop") && cloudString("mime")=="image/jpeg" &&
        cloudLong("width") in 840L..1440L && cloudLong("height") in 560L..960L &&
        cloudLong("quality") in 45L..100L && cloudString("sha256")?.matches(Regex("[a-f0-9]{64}"))==true
}

internal fun JsonObject.artBytes():ByteArray?=runCatching {
    val data=requireNotNull(cloudString("content"))
    require(data.length in 256..733_336)
    val bytes=Base64.getDecoder().decode(data)
    require(bytes.size<=550_000 && bytes.fingerprint()==cloudString("sha256"))
    bytes
}.getOrNull()

internal fun JsonObject.decodeArt(large:Boolean,vault:CloudVault?=null,job:CloudJob?=null):Bitmap? {
    val bytes=if(cloudBool("separate")==true && job!=null)
        vault?.imageBytes(job,cloudString("sha256") ?: return null) ?: return null
        else artBytes() ?: return null
    val opt=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt)
    if(opt.outMimeType!="image/jpeg" || opt.outWidth.toLong()!=cloudLong("width") ||
        opt.outHeight.toLong()!=cloudLong("height") || opt.outWidth !in 840..1440 ||
        opt.outHeight !in 560..960 || opt.outWidth.toDouble()/opt.outHeight !in 1.19..1.96)return null
    opt.inJustDecodeBounds=false
    opt.inSampleSize=if(large)1 else if(opt.outWidth>=1280)4 else 2
    return BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt)
}

internal data class AlbumArt(val photo:Photo,val keys:Set<String>,val cover:Boolean,val digest:String,
    val previews:Set<String> = emptySet())
internal data class MissingSight(val title:String,val stations:Set<String>)
internal data class MissingPhotoReason(val title:String,val reason:String,val sight:Boolean)
internal data class AlbumContent(
    val pictures:Map<String,List<JsonObject>> = emptyMap(),val art:List<AlbumArt> = emptyList(),
    val generated:Int=0,val reused:Int=0,val unknown:Boolean=false,val limited:Boolean=false,
    val missing:List<MissingSight> = emptyList(),val stations:Set<String> = emptySet(),
    val blocked:Set<String> = emptySet(),val dispatched:Int=0,val estimate:Int?=null,
    val cap:Int?=null,val unconfirmed:Int=0,val gaps:Map<String,String> = emptyMap(),
    val missingPhotos:List<MissingPhotoReason> = emptyList(),val cacheEligible:Boolean=false
){
    val remaining get()=cap?.let{(it-dispatched).coerceAtLeast(0)}
    fun maxNew(places:Int)=minOf(places,remaining ?: places)
}

private fun JsonObject.hasUsablePhoto()=cloudList("photos").filterIsInstance<JsonObject>().any{
    (it.cloudLong("width") ?: 0)>=800 && (it.cloudLong("height") ?: 0)>=450 &&
        (it.cloudDouble("quality") ?: 65.0)>=60
}

internal fun CloudResult.albumContent(job:CloudJob,packet:JsonObject?,decode:(JsonObject)->Boolean={
    it.decodeArt(false)?.let{bitmap->bitmap.recycle();true}==true
}):AlbumContent {
    if(!job.acceptsAlbum || job.brief?.digest!=brief.digest || draft==null ||
        packet==null && job.albumSaved>0)return AlbumContent()
    packet?.validateAlbum(job,job.albumSaved)
    val rows=plan.cloudRows().groupBy{it.cloudString("id")}.mapValues{it.value.singleOrNull()}
    val stations=mutableMapOf<String,String>()
    val previews=mutableMapOf<String,String>()
    draft.days.forEachIndexed{d,day->
        val original=(plan.cloudList("days").getOrNull(d) as? JsonObject)?.cloudList("items").orEmpty()
        day.items.forEachIndexed item@{i,s->
            val raw=original.getOrNull(i) as? JsonObject ?: return@item
            val id=raw.cloudString("id") ?: return@item
            val p=raw["point"] as? JsonObject ?: return@item
            val location=p.pointGeo() ?: return@item
            if(raw.cloudString("title")!=s.title || raw.cloudString("type")!=s.type.name ||
                s.pendingPlace || s.alternative || s.atlasPoint?.latitude!=location.latitude ||
                s.atlasPoint.longitude!=location.longitude)return@item
            stationAlbumKey("draft/"+job.resultKey,s.title,s.type,s.city ?: day.city,location.latitude,location.longitude)
                ?.let{previews[id]=it}
            val trip=job.resourceTrip ?: return@item
            stationAlbumKey(trip,s.title,s.type,s.city ?: day.city,location.latitude,location.longitude)
                ?.let{stations[id]=it}
        }
    }
    val extra=mutableMapOf<String,List<JsonObject>>()
    val art=mutableListOf<AlbumArt>()
    var generated=0
    var reused=0
    var unknown=false
    var limited=false
    val handled=mutableSetOf<String>()
    val blocked=mutableSetOf<String>()
    val gaps=mutableMapOf<String,String>()
    val reasons=linkedMapOf<String,Pair<String,String>>()
    var olderPhoto=false
    for(entry in packet?.cloudList("entries").orEmpty().filterIsInstance<JsonObject>()){
        if(entry.cloudString("layout")!="landscape-3x2-1")continue
        val point=entry.cloudString("pointId")?.takeIf{it.isNotBlank()} ?: continue
        val ids=entry.cloudList("rows").mapNotNull{(it as? JsonPrimitive)?.contentOrNull}.distinct()
            .filter{id->rows[id]?.let{row->
                row.cloudBool("alternative")!=true && (row["point"] as? JsonObject)?.let{
                    it.cloudString("id")==point && it.pointGeo()!=null
                }==true
            }==true}
        if(ids.isEmpty())continue
        val supplemental=entry.cloudList("photos").filterIsInstance<JsonObject>().take(5)
        if(supplemental.isNotEmpty())ids.forEach{extra[it]=supplemental}
        val drawing=entry.cloudString("purpose") in setOf("cover","stop")
        if(!drawing && entry.cloudString("kind")=="missing" && supplemental.isEmpty()){
            val why=when(entry.cloudString("code")){
                "unverified"->"缺少同一地点或分店的图片凭据"
                "no_evidence","missing","coverage"->"暂无可核实且可使用的实景"
                "network"->"图片来源暂时无法访问"
                "weak"->"未找到足够清晰的实景"
                else->null
            }
            val title=ids.firstNotNullOfOrNull{id->rows[id]?.cloudString("title")?.cloudMessage(60)}
            if(why!=null && title!=null){
                reasons[point]=title to why
                ids.mapNotNull{stations[it]}.forEach{gaps[it]=why}
                if(!entry.containsKey("checkedPack"))olderPhoto=true
            }
        }
        if(entry.hasUsablePhoto() || entry.cloudString("kind")=="illustration")handled.addAll(ids)
        if(drawing && entry.cloudString("code") in setOf("unknown","uncertain","rejected","removed")){
            handled.addAll(ids)
            ids.mapNotNullTo(blocked){stations[it]}
        }
        when(entry.cloudString("kind")){
            "illustration"->{
                if(!job.allowArt || job.sensitive || ids.any{!entry.matchesArtwork(rows[it]!!)} || !decode(entry))continue
                val hash=entry.cloudString("sha256")!!
                val uri="illustration://"+(job.resultKey+"/"+hash).encodeToByteArray().fingerprint()
                val title=rows[ids.first()]?.cloudString("title")?.cloudMessage(80).orEmpty()
                fun focus(i:Int)=(entry.cloudList("focus").getOrNull(i) as? JsonPrimitive)?.floatOrNull ?: .5f
                PhotoFraming.remember(uri,focus(0),focus(1))
                val photo=Photo(uri,"AI 示意 · "+title+" · 旅行插画，仅供欣赏",false,
                    width=entry.cloudLong("width")!!.toInt(),height=entry.cloudLong("height")!!.toInt())
                art.add(AlbumArt(photo,ids.mapNotNull{stations[it]}.toSet(),entry.cloudString("purpose")=="cover",hash,
                    ids.mapNotNull{previews[it]}.toSet()))
                if(entry.cloudBool("cached")==true)reused++ else generated++
            }
            "missing"->when(entry.cloudString("code")){
                "unknown","uncertain"->if(drawing)unknown=true
                "budget","disabled"->limited=true
            }
        }
    }
    // Older plans can have a weak photo or no album at all. Count eligible
    // places, not every absent image, repeated visit or operational stop.
    val missingPoints=hashSetOf<String>()
    val missing=if(job.sensitive)emptyList() else rows.mapNotNull{(id,row)->
        if(row==null || id==null || id !in previews || id in handled || row.hasUsablePhoto())return@mapNotNull null
        val p=row.artSubject() ?: return@mapNotNull null
        listOf("id","city","parentId","role").map{p.cloudString(it)} to id
    }.groupBy({it.first},{it.second}).values.mapNotNull{ids->
        val title=rows[ids.first()]?.cloudString("title")?.cloudMessage(60) ?: return@mapNotNull null
        // Classify by the candidate's validated point ID, never by a display name.
        ids.forEach{id->(rows[id]?.get("point") as? JsonObject)?.cloudString("id")?.let{missingPoints.add(it)}}
        MissingSight(title,ids.mapNotNull{stations[it]}.toSet())
    }
    fun count(key:String)=packet?.cloudLong(key)?.takeIf{it in 0..100000L}?.toInt()
    val cap=listOfNotNull(job.artLimit,count("artLimit")?.takeIf{it in 1..999}).minOrNull()
    val used=maxOf(count("dispatched") ?: 0,generated)
    return AlbumContent(extra,art.distinctBy{it.digest},generated,reused,unknown,limited,
        missing,stations.values.toSet(),blocked,used,count("estimatedNew")?.let{
            minOf(it,cap?.let{c->(c-used).coerceAtLeast(0)} ?: it)
        },cap,count("unconfirmed") ?: 0,gaps,
        reasons.map{(point,pair)->MissingPhotoReason(pair.first,pair.second,point in missingPoints)},
        !job.sensitive && job.albumState=="done" && reasons.isNotEmpty() &&
            (packet?.cloudBool("cacheEligible") ?: olderPhoto))
}

private val generatedAttachment=Regex("ai-[a-f0-9-]{36}[.]png")
internal fun String.isIllustration()=startsWith("illustration://") ||
    startsWith("content://") && contains("/attachments/") && generatedAttachment.matches(substringAfterLast('/'))

// The registry retains only identifiers and an encrypted-file reader. The
// decoded pixels share the existing bounded bitmap pool. No art is ever
// exported to the public POI cache, the camera roll or map evidence.
internal object JourneyArt {
    private class Record(val owner:String,val art:AlbumArt,val load:(Boolean)->Bitmap?,var hidden:Boolean)
    private val records=linkedMapOf<String,Record>()
    val changes=MutableStateFlow(0L)
    private fun settings(ctx:Context)=ctx.getSharedPreferences("illustration_visibility",0)
    private fun visibility(owner:String)="album-"+owner.encodeToByteArray().fingerprint()
    @Synchronized fun register(ctx:Context,job:CloudJob,content:AlbumContent,vault:CloudVault) {
        val incoming=content.art.mapTo(hashSetOf()){it.photo.uri}
        val removed=records.filter{(uri,record)->record.owner==job.key && uri !in incoming}.keys
        removed.forEach{records.remove(it);Album.evict(it)}
        if(content.art.isEmpty()){
            if(removed.isNotEmpty())changes.update{it+1}
            return
        }
        // The choice belongs to the itinerary. It must hold for pictures
        // arriving after the switch, after reopening, and after undo.
        val hidden=settings(ctx).getBoolean(visibility(job.key),false)
        for(art in content.art){
            val uri=art.photo.uri
            records[uri]=Record(job.key,art,{large->
                vault.album(job)?.cloudList("entries")?.filterIsInstance<JsonObject>()?.firstOrNull{
                    it.cloudString("kind")=="illustration" && it.cloudString("sha256")==art.digest
                }?.decodeArt(large,vault,job)
            },hidden)
        }
        changes.update{it+1}
    }
    @Synchronized fun drop(owner:String) {
        val keys=records.filterValues{it.owner==owner}.keys
        if(keys.isEmpty())return
        keys.forEach{records.remove(it);Album.evict(it)}
        changes.update{it+1}
    }
    @Synchronized fun hide(ctx:Context,owner:String,hide:Boolean){
        settings(ctx).edit {
            if(hide)putBoolean(visibility(owner),true) else remove(visibility(owner))
        }
        records.forEach{(uri,r)->if(r.owner==owner){
            r.hidden=hide
            if(hide)Album.evict(uri)
        }}
        changes.update{it+1}
    }
    @Synchronized fun visible(uri:String)=records[uri]?.hidden==false
    @Synchronized fun hiddenAt(key:String)=records.values.any{it.hidden && key in it.art.keys}
    @Synchronized fun at(key:String,cover:Boolean=false):Photo?=records.values.lastOrNull{
        !it.hidden && key in it.art.keys && (!cover || it.art.cover)
    }?.art?.photo
    fun read(uri:String,large:Boolean):Bitmap? {
        val record=synchronized(this){records[uri]?.takeUnless{it.hidden}} ?: return null
        val bitmap=record.load(large)
        return bitmap?.takeIf{synchronized(this){records[uri]===record && !record.hidden}}
    }
}

@Composable internal fun ItemEntity.illustration(trip:TripEntity,cityHint:String?):Photo? {
    if(photoUri!=null || type !in setOf(ItemType.ACTIVITY,ItemType.SIGHTSEEING) ||
        personalGalleryOnly() || LocalContext.current.getSharedPreferences("gallery_lead",0).contains(id))return null
    val key=remember(this,trip.id,cityHint){stationAlbumKey(trip,cityHint)} ?: return null
    val revision by JourneyArt.changes.collectAsState()
    return remember(key,revision){JourneyArt.at(key)}
}

@Composable internal fun BoxScope.IllustrationMark(large:Boolean=false){
    Text("AI 示意",Modifier.align(if(large)Alignment.TopStart else Alignment.BottomCenter)
        .padding(if(large)9.dp else 2.dp).background(Color(0xCE182528),RoundedCornerShape(5.dp))
        .padding(horizontal=if(large)6.dp else 3.dp,vertical=2.dp),
        fontSize=if(large)12.sp else 10.sp,lineHeight=if(large)16.sp else 12.sp,
        maxLines=1,softWrap=false,color=Color.White)
}

internal object PhotoFraming {
    private data class Crop(val hints:List<Float>):Alignment{
        override fun align(size:IntSize,space:IntSize,layoutDirection:LayoutDirection):IntOffset{
            val ratio=space.width.toFloat()/space.height.coerceAtLeast(1)
            val i=when{ratio<1.23f->0;ratio<1.92f->2;else->4}
            // Crop anchors refer to physical pixels. They must not mirror in
            // RTL locales. Source offsets still apply after a layout resize.
            return BiasAlignment(2*hints[i]-1,2*hints[i+1]-1).align(size,space,LayoutDirection.Ltr)
        }
    }
    private val frames=object:LinkedHashMap<String,Alignment>(96,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Alignment>?)=size>384
    }
    @Synchronized fun remember(uri:String,x:Float,y:Float,hints:List<Float> = emptyList()){
        if(hints.size==6 && hints.all{it in .1f.. .9f})frames[uri]=Crop(hints.toList())
        else if(x in .1f.. .9f && y in .1f.. .9f)frames[uri]=BiasAlignment(2*x-1,2*y-1)
    }
    @Synchronized fun alignment(uri:String?):Alignment=uri?.let{frames[it]} ?: Alignment.Center
}

@Composable internal fun FillPictures(vm:MainViewModel,job:CloudJob,content:AlbumContent) {
    val candidates=content.missing
    if(!job.canFillSights || candidates.isEmpty())return
    if(content.remaining==0){
        StatusCaption("已达到本次新绘上限，不会继续发起绘图。")
        return
    }
    var review by remember(job.resultKey,job.albumSerial,candidates){mutableStateOf(false)}
    val enabled=vm.cloud.canSync && vm.cloud.connected && job.command==null && !vm.cloud.working(job.key)
    Action("补齐缺图景点",enabled=enabled){review=true}
    if(!review)return
    var amount by remember(job.resultKey){mutableStateOf((content.cap ?: vm.cloud.options.artLimit)?.toString().orEmpty())}
    val option=ArtChoice(ArtMode.ALL,amount)
    val maximum=option.cap?.let{minOf(content.maxNew(candidates.size),(it-content.dispatched).coerceAtLeast(0))}
        ?: content.maxNew(candidates.size)
    AiSheet(onDismissRequest={review=false},title={Head("为这份行程补图")},scrollBody=true,text={
        Column {
            Text("待查找 "+candidates.size+" 处",color=coal,fontSize=16.sp)
            Gap(6)
            Text(candidates.take(5).joinToString("、"){it.title}+
                if(candidates.size>5)"等" else "",color=muted,fontSize=14.sp,lineHeight=21.sp)
            Gap(13)
            if(content.cap==null)Field(amount,"整份规划新绘上限（留空不限）",numeric=true){amount=it}
            else StatusCaption("上限 "+content.cap+" 张 · 已发出 "+content.dispatched+" 张")
            if(!option.valid || maximum==0)StatusCaption("上限需为 1 至 999 的整数，且多于已发出的 "+content.dispatched+" 张。",C.error)
            else Text("先找实景，复用已有图片。这次最多新绘 "+maximum+" 张 AI 示意，可能按张计费。",
                color=coal,lineHeight=23.sp)
            Gap(8)
            StatusCaption("只使用公开地名和季节，不发送个人照片，也不会改变行程。")
        }
    },confirmButton={Action("开始补图",filled=true,enabled=enabled && option.valid && maximum>0){
        review=false
        vm.cloud.command(job.key,"albumFill",replyTo=job,artLimit=option.cap)
    }},dismissButton={Action("取消"){review=false}})
}

@Composable internal fun SightPhotoStatus(vm:MainViewModel,trip:TripEntity,stop:ItemEntity,city:String?) {
    val key=stop.stationAlbumKey(trip,city) ?: return
    val cloud=vm.cloud
    val (job,content)=cloud.history.firstNotNullOfOrNull { job ->
        if(job.resourceTrip==trip.id && job.acceptsAlbum)
            cloud.resources.supplements[job.key]?.takeIf {key in it.stations}?.let {job to it}
        else null
    } ?: return
    val revision by JourneyArt.changes.collectAsState()
    val hidden=remember(key,revision){JourneyArt.hiddenAt(key)}
    val missing=content.missing.any {key in it.stations}
    val text=when{
        hidden -> "当前只看实景，已绘制的示意图仍可恢复"
        key in content.blocked -> "本站未取得可用示意图，已停止重复绘制"
        job.albumFailures>=3 -> "配图尚未同步，重试只取回已有图片"
        job.albumPending>0 && !missing -> "正在同步已生成的图片"
        job.albumRunning && job.allowArt && missing -> "正在查找实景，缺图时按授权补绘"
        job.albumRunning -> "正在云端查找实景"
        job.albumState=="paused" -> "这份行程已暂停补图"
        job.albumState=="cancelled" -> "这份行程已停止补图"
        job.albumReady -> "正在取回配图"
        missing && !cloud.connected -> "联网后可为这份行程补图"
        key in content.gaps -> content.gaps.getValue(key)
        missing -> "本站还没有合适的图片"
        job.sensitive -> "此行程仅使用可核实的实景"
        else -> "本站暂无可用实景"
    }
    Gap(9)
    StatusCaption(text)
    when {
        hidden -> Action("恢复 AI 示意"){JourneyArt.hide(vm.context,job.key,false)}
        job.albumFailures>=3 -> Action("重新同步",enabled=cloud.canSync && !cloud.working(job.key)){cloud.refresh(job.key)}
        job.albumState=="paused" -> Action("继续补图",enabled=cloud.canSync && !cloud.working(job.key)){
            cloud.command(job.key,"albumResume")
        }
        missing -> FillPictures(vm,job,content)
    }
}

@Composable internal fun AlbumStatus(vm:MainViewModel,job:CloudJob,content:AlbumContent?) {
    val cloud=vm.cloud
    if(!job.acceptsAlbum)return
    val missing=content?.missing?.size ?: 0
    val text=when{
        job.albumFailures>=3->"部分配图尚未同步，重试只取回已有图片"
        job.albumPending>0->"还有 "+job.albumPending+" 张配图待同步，已取回的可以先看"
        job.albumRunning->if(job.allowArt)"云端正在找实景、补绘缺图，离开后仍会继续" else "云端正在精选实景，离开后仍会继续"
        job.albumState=="paused"->"已暂停补图"
        job.albumState=="cancelled"->"已停止补图，已取回的图片保留"
        job.albumState=="failed"->"部分图片未能取回"
        content?.unknown==true->"绘图结果未确认，已停止自动重试"
        content?.limited==true->"这次未能补绘，可用实景已保留"
        job.albumReady->"正在取回配图"
        missing>0->"还有 "+missing+" 处景点没有合适的图片"
        else->null
    }
    if(text!=null){Gap(8);StatusCaption(text)}
    if(content!=null && job.allowArt && (job.albumRunning || job.albumState=="paused" || content.dispatched>0)){
        val stats=listOfNotNull(
            if(missing>0 && job.albumRunning)"缺图 "+missing+" 处" else null,
            if(job.albumRunning || job.albumState=="paused")content.estimate?.let{"最多再绘 "+it+" 张"} else null,
            "已发出 "+content.dispatched+(content.cap?.let{" / "+it} ?: "")+" 张",
            content.unconfirmed.takeIf{it>0}?.let{"待确认 "+it+" 张"})
        StatusCaption(stats.joinToString(" · "))
    }
    if(content!=null && job.albumFailures<3)FillPictures(vm,job,content)
    val working=cloud.working(job.key) || job.command!=null
    if(content!=null && content.missingPhotos.isNotEmpty() && job.albumState=="done" && !job.albumReady){
        var detail by remember(job.resultKey,job.albumSerial){mutableStateOf(false)}
        Action(if(detail)"收起缺图说明" else "查看缺图原因"){detail=!detail}
        if(detail){
            val (sights,others)=content.missingPhotos.partition{it.sight}
            if(sights.isNotEmpty() && others.isNotEmpty())StatusCaption("景点 · "+sights.size+" 处")
            for(item in sights)StatusCaption(item.title+" · "+item.reason)
            if(others.isNotEmpty()){
                Gap(6)
                StatusCaption("其他地点 · 仅查实景")
                for(item in others)StatusCaption(item.title+" · "+item.reason)
            }
            if(content.cacheEligible && job.canFillSights && job.albumFailures<3){
                Gap(6)
                StatusCaption("只从服务器已有的授权图片中补齐，不发起绘图或外部搜索。")
                Action("只补缓存实景",enabled=cloud.canSync && cloud.connected && !working){
                    cloud.command(job.key,"albumCached",replyTo=job)
                }
            }
        }
    }
    if(job.albumRunning || job.albumState=="paused" || job.albumFailures>=3){
        StatusActions{
            val enabled=cloud.canSync && !working
            if(job.albumFailures>=3)Action("重新同步",enabled=enabled){cloud.refresh(job.key)}
            if(job.albumRunning)Action("暂停补图",enabled=enabled){cloud.command(job.key,"albumPause")}
            if(job.albumState=="paused")Action("继续补图",enabled=enabled){cloud.command(job.key,"albumResume")}
            if(job.albumRunning || job.albumState=="paused")
                Action("停止补图",enabled=enabled){cloud.command(job.key,"albumCancel")}
        }
        if(job.allowArt)StatusCaption("已经发出的绘图请求仍可能计费。")
    }
}

@Composable internal fun ArtGallery(vm:MainViewModel,job:CloudJob,content:AlbumContent) {
    if(content.art.isEmpty())return
    val epoch by JourneyArt.changes.collectAsState()
    val photos=remember(content,epoch){content.art.map{it.photo}.filter{JourneyArt.visible(it.uri)}}
    var selected by remember(job.resultKey){mutableStateOf<String?>(null)}
    val hidden=photos.isEmpty()
    Gap(8)
    Strip{
        Action(if(hidden)"恢复 AI 示意" else "只看实景"){JourneyArt.hide(vm.context,job.key,!hidden)}
    }
    if(!hidden){
        GalleryRail(photos){selected=it.uri}
        val usage=listOfNotNull(content.generated.takeIf{it>0}?.let{"新绘 "+it+" 张"},
            content.reused.takeIf{it>0}?.let{"复用 "+it+" 张"}).joinToString(" · ")
        Caption("AI 示意 · "+usage+"，仅作旅行氛围参考")
        val index=photos.indexOfFirst{it.uri==selected}
        if(index>=0)PhotoViewer(photos,index){selected=null}
    }
}
