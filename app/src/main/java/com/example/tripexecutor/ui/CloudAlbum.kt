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
internal val albumActions=setOf("albumPause","albumResume","albumCancel","albumFill")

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
private val noArtwork=Regex("入口|出口|换乘|接驳|票|导航|机场|航站|车站|出站|进站|站口|停车|码头|无障碍|路线|站牌|通道|寄存|安检|登机|导览|[东西南北正侧大城]门|[駅站口門]$|entrance|exit|airport|terminal|parking|platform|station|ticket|gate\\b",RegexOption.IGNORE_CASE)
internal fun JsonObject.matchesArtwork(row:JsonObject):Boolean {
    val p=row["point"] as? JsonObject ?: return false
    if(p.pointGeo()==null || p.cloudString("role") !in setOf("SUBJECT","AREA","STREET") ||
        p.cloudString("parentId")?.isNotBlank()==true ||
        p.cloudString("precision") in setOf("building","street_corner","station_meeting","street_node","visitor_centre","forecourt") ||
        row.cloudString("type") !in setOf("SIGHTSEEING","ACTIVITY") ||
        listOf(p.cloudString("name"),row.cloudString("title"),p.cloudString("city")).any{
            it.isNullOrBlank() || noArtwork.containsMatchIn(it)
        })return false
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
internal data class AlbumContent(
    val pictures:Map<String,List<JsonObject>> = emptyMap(),val art:List<AlbumArt> = emptyList(),
    val generated:Int=0,val reused:Int=0,val unknown:Boolean=false,val limited:Boolean=false,
    val gaps:Int=0
)

internal fun CloudResult.albumContent(job:CloudJob,packet:JsonObject?,decode:(JsonObject)->Boolean={
    it.decodeArt(false)?.let{bitmap->bitmap.recycle();true}==true
}):AlbumContent {
    if(packet==null || !job.acceptsAlbum || job.brief?.digest!=brief.digest || draft==null)return AlbumContent()
    packet.validateAlbum(job,job.albumSaved)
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
    for(entry in packet.cloudList("entries").filterIsInstance<JsonObject>()){
        if(entry.cloudString("layout")!="landscape-3x2-1")continue
        val point=entry.cloudString("pointId")?.takeIf{it.isNotBlank()} ?: continue
        val ids=entry.cloudList("rows").mapNotNull{(it as? JsonPrimitive)?.contentOrNull}.distinct()
            .filter{id->rows[id]?.let{row->
                row.cloudBool("alternative")!=true && (row["point"] as? JsonObject)?.let{
                    it.cloudString("id")==point && it.pointGeo()!=null
                }==true
            }==true}
        if(ids.isEmpty())continue
        val supplemental=entry.cloudList("photos").filterIsInstance<JsonObject>().take(3)
        if(supplemental.isNotEmpty())ids.forEach{extra[it]=supplemental}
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
                "unknown","uncertain"->unknown=true
                "budget","disabled"->limited=true
            }
        }
    }
    val gaps=packet.cloudList("entries").filterIsInstance<JsonObject>().count{it.cloudString("kind")=="missing"}
    return AlbumContent(extra,art.distinctBy{it.digest},generated,reused,unknown,limited,gaps)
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
    private val frames=object:LinkedHashMap<String,Alignment>(96,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Alignment>?)=size>384
    }
    @Synchronized fun remember(uri:String,x:Float,y:Float){
        if(x in .1f.. .9f && y in .1f.. .9f)frames[uri]=BiasAlignment(2*x-1,2*y-1)
    }
    @Synchronized fun alignment(uri:String?):Alignment=uri?.let{frames[it]} ?: Alignment.Center
}

@Composable internal fun FillPictures(vm:MainViewModel,job:CloudJob) {
    if(!job.canFillSights)return
    var review by remember(job.resultKey){mutableStateOf(false)}
    val enabled=vm.cloud.canSync && vm.cloud.connected && job.command==null && !vm.cloud.working(job.key)
    Action("补齐缺图景点",enabled=enabled){review=true}
    if(review)AiSheet(onDismissRequest={review=false},title={Head("为这份行程补图")},text={
        Text("先找实景。仍缺图的景点会用公开地名和季节绘制 AI 示意，不限张数，可能按张计费。不会重排行程，也不发送个人照片。",color=coal,lineHeight=23.sp)
    },confirmButton={Action("开始补图",filled=true,enabled=enabled){
        review=false
        vm.cloud.command(job.key,"albumFill",replyTo=job)
    }},dismissButton={Action("取消"){review=false}})
}

@Composable internal fun AlbumStatus(vm:MainViewModel,job:CloudJob,content:AlbumContent?) {
    val cloud=vm.cloud
    if(!job.acceptsAlbum)return
    val fill=job.canFillSights && (job.albumState.isEmpty() || job.albumState in setOf("cancelled","failed") ||
        (content?.gaps ?: 0)>0)
    val text=when{
        job.albumFailures>=3->"补图暂未同步，攻略已保存"
        job.albumRunning->if(job.allowArt)"云端正在找实景、补绘缺图，离开后仍会继续" else "云端正在精选实景，离开后仍会继续"
        job.albumState=="paused"->"已暂停补图"
        job.albumState=="cancelled"->"已停止补图，已取回的图片保留"
        job.albumState=="failed"->"部分图片未能取回"
        content?.unknown==true->"绘图结果未确认，已停止自动重试"
        content?.limited==true->"这次未能补绘，可用实景已保留"
        (content?.gaps ?: 0)>0->"配图已结束，仍有 "+content?.gaps+" 处未取得合格图片"
        else->null
    }
    if(text!=null){Gap(8);Caption(text)}
    if(fill)FillPictures(vm,job)
    val working=cloud.working(job.key) || job.command!=null
    if(job.albumRunning || job.albumState=="paused" || job.albumFailures>=3){
        Strip{
            val enabled=cloud.canSync && !working
            if(job.albumFailures>=3)Action("重新同步",enabled=enabled){cloud.refresh(job.key)}
            if(job.albumRunning)Action("暂停补图",enabled=enabled){cloud.command(job.key,"albumPause")}
            if(job.albumState=="paused")Action("继续补图",enabled=enabled){cloud.command(job.key,"albumResume")}
            if(job.albumRunning || job.albumState=="paused")
                Action("停止补图",enabled=enabled){cloud.command(job.key,"albumCancel")}
        }
        if(job.allowArt)Caption("已经发出的绘图请求仍可能计费。")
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
