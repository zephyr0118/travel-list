package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.math.*

internal fun JsonObject.stamp(field:String="checkedAt"):Long{
    val raw=cloudLong(field) ?: return 0
    return when(raw){
        in 1..9_999_999_999L->raw*1000L
        in 10_000_000_000L..99_999_999_999_999L->raw
        else->0
    }
}

private fun JsonObject.roadGeometry():List<GeoPoint> {
    if(containsKey("roadGeometry") || cloudString("status")!="routed" || cloudString("crs")!="WGS84")return emptyList()
    return coordinates()
}

internal fun JsonObject.coordinates():List<GeoPoint>{
    val values=cloudList("geometry")
    if(values.size !in 2..18_000)return emptyList()
    return values.map{raw->
        val pair=raw as? JsonArray ?: return emptyList()
        if(pair.size!=2)return emptyList()
        val lat=(pair[0] as? JsonPrimitive)?.doubleOrNull ?: return emptyList()
        val lon=(pair[1] as? JsonPrimitive)?.doubleOrNull ?: return emptyList()
        GeoPoint(lat,lon).takeIf{it.canPlot() && (lat!=0.0 || lon!=0.0)} ?: return emptyList()
    }
}

/** Never project a guessed join as a street. Geometry in a server result
 * also has to agree with the adjacent verified stations and claimed length. */
internal fun JsonObject.routed(from:GeoPoint,to:GeoPoint):Pair<RoadKey,RouteResult>? {
    val mode=when(cloudString("mode")){"walk"->"步行";"drive"->"驾车";"bike"->"骑行";else->return null}
    if(!from.canPlot() || !to.canPlot() || from==to)return null
    val points=roadGeometry()
    if(points.size<2)return null
    val metres=cloudDouble("distanceM")?.takeIf{it in 1.0..8_000_000.0}?.roundToInt() ?: return null
    val minutes=cloudLong("durationMinutes")?.takeIf{it in 1..14_400}?.toInt() ?: return null
    val start=from.distanceTo(points.first()).roundToInt()
    val finish=to.distanceTo(points.last()).roundToInt()
    val tolerance=if(mode=="驾车")800 else 260
    if(start>tolerance || finish>tolerance)return null
    val measured=points.zipWithNext().sumOf{(a,b)->a.distanceTo(b)}
    if(measured<1.0 || abs(measured-metres)>max(80.0,metres*0.4))return null
    val checked=stamp()
    if(checked<=0)return null
    return RoadKey(from,to,mode) to RouteResult(points,minutes,metres,true,"云端 OSM",checked,
        start,finish,stairs=cloudBool("stairs")==true,slopes=cloudBool("slopes")==true)
}

private val proxyPhoto=Regex("https://140[.]83[.]39[.]23/along-travel/media/([0-9a-f]{64})[.]jpg")
internal fun JsonObject.publicPhoto(entity:String):OpenPhoto? {
    val url=cloudString("url") ?: return null
    val digest=proxyPhoto.matchEntire(url)?.groupValues?.get(1) ?: return null
    if(cloudString("sha256")!=digest || stamp()<=0)return null
    val page=cloudString("sourceUrl") ?: return null
    val filename=commonsFile(page)?.takeIf(::realSceneFile) ?: return null
    val label=cloudString("license") ?: return null
    val terms=usage(mapOf("Artist" to cloudString("author")?.cloudMessage(640).orEmpty(),
        "LicenseShortName" to label,"LicenseUrl" to cloudString("licenseUrl").orEmpty(),
        "Copyrighted" to if(label.equals("Public domain",true))"false" else "true")) ?: return null
    val width=cloudLong("width")?.takeIf{it in 1..120_000}?.toInt() ?: return null
    val height=cloudLong("height")?.takeIf{it in 1..120_000}?.toInt() ?: return null
    fun focus(index:Int)=(cloudList("focus").getOrNull(index) as? JsonPrimitive)?.floatOrNull
        ?.takeIf{it in .1f.. .9f} ?: .5f
    val hints=cloudList("cropHints").takeIf{it.size==6}?.mapNotNull{(it as? JsonPrimitive)?.floatOrNull}
        ?.takeIf{it.size==6 && it.all{v->v in .1f.. .9f}}.orEmpty()
    return OpenPhoto(digest,entity,filename,page,terms.by,terms.label,terms.terms,width,height,stamp(),
        preview=url,sourceId=page,sourceHash=digest,confidence=95,cropAllowed=true,redistribution=true,
        proof="公共地点与授权图像匹配",attribution=terms.attribution,focusX=focus(0),focusY=focus(1),cropHints=hints)
}

private suspend fun publicBytes(photo:OpenPhoto):ByteArray{
    val url=photo.preview
    require(proxyPhoto.matchEntire(url)?.groupValues?.get(1)==photo.image)
    val connection=URL(url).openConnection() as HttpsURLConnection
    try{
        connection.requestMethod="GET"
        connection.instanceFollowRedirects=false
        connection.useCaches=false
        connection.connectTimeout=9_000
        connection.readTimeout=15_000
        val maximum=3_500_000
        require(connection.responseCode==200 && connection.contentLengthLong<=maximum)
        require(connection.contentType?.substringBefore(';')?.lowercase() in setOf("image/jpeg","image/webp","image/png"))
        return connection.inputStream.use{input->
            val out=ByteArrayOutputStream()
            val buffer=ByteArray(16*1024)
            while(true){
                currentCoroutineContext().ensureActive()
                val count=input.read(buffer)
                if(count<0)break
                require(out.size()+count<=maximum)
                out.write(buffer,0,count)
            }
            out.toByteArray()
        }
    }finally{connection.disconnect()}
}

internal data class CloudPhoto(val photo:OpenPhoto,val publicKeys:List<String>,
                              val stationKeys:List<String>,val title:String,val previews:List<String> = emptyList())
internal data class SiteKey(val trip:String,val title:String,val lat:Double,val lon:Double,val visit:String?=null)
internal const val STEPS_HIGHLIGHT="避开已标出台阶，通行条件还需确认。"
internal data class CloudWalk(val names:List<String>,val nodes:List<GeoPoint>,
    val legs:List<RouteResult?>,val reason:String,val source:String,
    val references:List<CloudSource> = emptyList(),val mobility:List<String?> = emptyList(),
    val avoidsSteps:Boolean=false,val roles:List<String> = emptyList(),
    val access:List<VisitPin> = emptyList(),val amenities:List<VisitPin> = emptyList()){
    val measured get()=legs.isNotEmpty() && legs.size==nodes.size-1 && legs.all{it!=null}
    val circuit get()=measured && nodes.first()==nodes.last()
}
internal data class CloudStation(val name:String,val role:String,val link:String?,val source:String,
    val citations:List<CloudSource>,val route:CloudApproach?,val walk:CloudWalk?,
    val choices:List<CloudPlaceChoice>,val note:String,val kind:String?=null,val mobility:String?=null,
    val departureAccess:List<CloudPlaceChoice> = emptyList(),val visit:String?=null)
internal data class ResourceBundle(val photos:List<CloudPhoto>,val lines:List<Pair<RoadKey,RouteResult>>,
    val walks:Map<SiteKey,CloudWalk>,val stations:Map<Pair<Int,Int>,CloudStation>,
    val segments:Map<String,SegmentLink> = emptyMap())

internal fun JsonObject.insideWalk():CloudWalk? {
    val raw=cloudList("nodes")
    if(raw.size !in 1..48 || cloudString("status") !in setOf("routed","suggested"))return null
    val sourced=raw.map{it as? JsonObject ?: return null}
    val nodes=sourced.map{it.pointGeo() ?: return null}
    val names=sourced.map{it.cloudString("name")?.cloudMessage(65)?.ifBlank{null} ?: return null}
    val parts=cloudList("legs")
    val legs=nodes.zipWithNext().mapIndexed{i,(a,b)->
        (parts.getOrNull(i) as? JsonObject)?.takeIf{cloudString("status")=="routed" &&
            parts.size==nodes.size-1 && it.cloudString("mode")=="walk"}
            ?.routed(a,b)?.second
    }
    // A single missing link, schematic segment or contradictory step
    // marker invalidates an accessibility statement for the entire path.
    val avoids=cloudString("status")=="routed" && legs.isNotEmpty() && legs.size==parts.size && legs.all{it!=null && !it.stairs} &&
        parts.all{part-> ((part as? JsonObject)?.get("avoidSteps") ?: get("avoidSteps"))==JsonPrimitive(true)} &&
        (!containsKey("avoidSteps") || get("avoidSteps")==JsonPrimitive(true))
    return CloudWalk(names,nodes,legs,cloudString("reason")?.cloudMessage(300).orEmpty(),
        sourced.firstOrNull()?.cloudString("source")?.cloudMessage().orEmpty(),
        tourReferences(),sourced.map{it.wheelchairLabel()},avoids,
        roles=sourced.map{it.cloudString("role").orEmpty()})
}

internal fun CloudResult.bundle(job:CloudJob,album:AlbumContent=AlbumContent()):ResourceBundle {
    fun JsonObject.pictures()=cloudList("photos")+album.pictures[cloudString("id")].orEmpty()
    val files=mutableListOf<CloudPhoto>()
    val lines=mutableListOf<Pair<RoadKey,RouteResult>>()
    val walks=mutableMapOf<SiteKey,CloudWalk>()
    val stations=mutableMapOf<Pair<Int,Int>,CloudStation>()
    val segments=mutableMapOf<String,SegmentLink>()
    fun roadFor(row:JsonObject,prior:CloudWaypoint,next:CloudWaypoint):CloudApproach? {
        val raw=row["route"] as? JsonObject ?: return null
        val accepted=raw.approach(prior,next)
        if(!job.legacy)raw.segmentLink(prior,next,accepted)?.let{segments[it.stamp]=it}
        return accepted
    }
    plan.cloudList("days").forEachIndexed loop@{d,day->
        val checked=draft?.days?.getOrNull(d) ?: return@loop
        var last:CloudWaypoint?=null
        (day as? JsonObject)?.cloudList("items")?.forEachIndexed item@{i,raw->
            val row=raw as? JsonObject ?: return@item
            val prior=last
            val parsed=checked.items.getOrNull(i)
            if(parsed?.alternative==true)return@item
            last=null
            if(parsed==null || parsed.title!=row.cloudString("title"))return@item
            val choices=row.placeChoices(parsed,checked.city)
            val note=(row["location"] as? JsonObject)?.cloudString("reason")?.cloudMessage().orEmpty()
            val citations=row.cloudList("sources").mapNotNull{(it as? JsonObject)?.cloudSource()}.distinctBy{it.url}
            val initial=CloudStation(parsed.title,"",null,"",citations,null,null,choices,note)
            if(choices.isNotEmpty() || note.isNotBlank() || citations.isNotEmpty())
                stations[checked.dayIndex to i]=initial
            if(!job.legacy && parsed.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)){
                val pin=parsed.atlasPoint?.takeIf{it.forRow(parsed,checked.city) && it.destination!=null}
                val origin=parsed.departurePoint?.takeIf{it.matches(parsed.type,parsed.title,parsed.city ?: checked.city,
                    parsed.boarding,parsed.dropoff,pin?.latitude,pin?.longitude)}
                val end=pin?.let{GeoPoint(it.latitude,it.longitude)}
                val begin=origin?.let{GeoPoint(it.latitude,it.longitude)}
                // The route attached to this row ends at the platform where
                // the traveller boards. The next road starts at the drop-off.
                val arrival=(row["arrivalPoint"] as? JsonObject)?.takeIf{end!=null}
                val boarding=(row["point"] as? JsonObject)?.takeIf{begin!=null}
                if(boarding!=null && boarding.cloudString("role")=="STATION" && boarding.pointGeo()==begin){
                    val entity=boarding.cloudString("entity") ?: boarding.cloudString("id")
                    val subject=boarding.cloudString("name")?.cloudMessage(100)
                    if(!subject.isNullOrBlank() && entity!=null)
                        for(source in row.pictures()){
                            val photo=(source as? JsonObject)?.publicPhoto(entity) ?: continue
                            files.add(CloudPhoto(photo,emptyList(),emptyList(),subject+" · 上车站"))
                        }
                }
                if(end!=null && arrival!=null)last=CloudWaypoint(parsed.title,arrival,end,row)
                val road=if(prior!=null && begin!=null && boarding!=null)
                    roadFor(row,prior,CloudWaypoint(parsed.title,boarding,begin,row)) else null
                road?.takeUnless{it.approximate || it.proof!=null}?.let{lines.add(it.key to it.line)}
                val reference=arrival ?: boarding
                stations[checked.dayIndex to i]=initial.copy(role=reference?.cloudString("role").orEmpty(),
                    kind=reference?.cloudString("kind"),
                    mobility=reference?.wheelchairLabel()?.let{(if(arrival!=null)"下车点 · " else "上车点 · ")+it},
                    departureAccess=if(boarding==null)emptyList() else
                        row.placeChoices(parsed,checked.city,boardingAccess=true).filter{it.mobility!=null},
                    link=reference?.cloudString("url")?.takeIf{publicSourceHost(it)!=null},
                    source=reference?.cloudString("source")?.cloudMessage().orEmpty(),route=road,
                    note=listOf(if(begin==null)"上车点待核对" else "上车 · "+parsed.boarding,
                        if(end==null)"下车点待核对，下一段未连线" else "下车 · "+parsed.dropoff).joinToString("  /  "))
                return@item
            }
            val receipt=parsed.atlasPoint ?: return@item
            val point=row["point"] as? JsonObject ?: return@item
            val geo=point.pointGeo() ?: return@item
            val same=receipt.latitude==geo.latitude && receipt.longitude==geo.longitude
            if(!same && choices.none{it.id==receipt.selection && it.access})return@item
            val destination=CloudWaypoint(parsed.title,point,geo,row)
            if(same)last=destination
            val road=prior?.takeIf{same}?.let{roadFor(row,it,destination)}
            if(point.cloudString("precision")=="station_meeting"){
                // The verified station fixes the meeting point only. Do
                // not attach a shop's photos, access options or indoor path.
                stations[checked.dayIndex to i]=initial.copy(
                    role="STATION",kind=point.cloudString("kind"),route=road,choices=emptyList(),
                    source=point.cloudString("source")?.cloudMessage().orEmpty(),
                    note=row.cloudString("locationNote")?.cloudMessage().orEmpty().ifBlank{
                        "只定位到车站集合点，餐厅和站内走法请另行确认。"
                    })
                return@item
            }
            if(receipt.role.anchorNote()!=null){
                stations[checked.dayIndex to i]=initial.copy(role=receipt.role,route=road,
                    link=point.cloudString("anchorSourceUrl")?.takeIf{publicSourceHost(it)!=null},
                    source=point.cloudString("name")?.cloudMessage().orEmpty(),
                    note=row.cloudString("locationNote")?.cloudMessage().orEmpty().ifBlank{
                        point.cloudString("reason")?.cloudMessage().orEmpty()
                    })
                // A hotel or street corner cannot establish the target
                // merchant's hours, pictures or exact entrance.
                return@item
            }
            road?.takeUnless{it.approximate || it.proof!=null}?.let{lines.add(it.key to it.line)}
            val inside=row["inside"] as? JsonObject
            val route=if(parsed.type in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY) && same)
                destination.visitWalk(inside,parsed.siteGuide!=null) else null
            if(route!=null){
                job.resourceTrip?.let{trip->
                    walks[SiteKey(trip,parsed.title,receipt.latitude,receipt.longitude,parsed.cloudVisit)]=route
                }
            }
            stations[checked.dayIndex to i]=initial.copy(role=point.cloudString("role").orEmpty(),
                kind=point.cloudString("kind"),
                mobility=point.wheelchairLabel(),
                link=point.cloudString("url")?.takeIf{publicSourceHost(it)!=null},
                source=point.cloudString("source")?.cloudMessage().orEmpty(),route=road,
                walk=route,visit=parsed.cloudVisit)
            val city=(parsed.city ?: checked.city)?.trim()?.removeSuffix("市").orEmpty()
            val name=parsed.title.trim()
            val lookup=if(!job.sensitive && isPublicPlace(city,name) && parsed.type==ItemType.SIGHTSEEING)
                city+"|"+name else null
            // A private import or a restaurant has no shared lookup key.
            // Keep its credited image bound to the exact adopted station.
            val station=job.resourceTrip?.takeIf{!job.legacy &&
                job.pictureScope && same && !parsed.pendingPlace}
                ?.let{stationAlbumKey(it,name,parsed.type,city,geo.latitude,geo.longitude)}
            val entity=point.cloudString("entity") ?: point.cloudString("id") ?: return@item
            for(source in row.pictures()){
                val photo=(source as? JsonObject)?.publicPhoto(entity) ?: continue
                val preview=if(same && !parsed.pendingPlace && !job.legacy)
                    stationAlbumKey("draft/"+job.resultKey,name,parsed.type,city,geo.latitude,geo.longitude) else null
                files.add(CloudPhoto(photo,listOfNotNull(lookup),listOfNotNull(station),name,listOfNotNull(preview)))
            }
        }
    }
    val pictures=files.groupBy{it.photo.image}.values.mapNotNull{group->
        val first=group.first()
        if(group.any{it.photo.entity!=first.photo.entity})return@mapNotNull null
        first.copy(publicKeys=group.flatMap{it.publicKeys}.distinct(),
            stationKeys=group.flatMap{it.stationKeys}.distinct(),previews=group.flatMap{it.previews}.distinct())
    }
    return ResourceBundle(pictures,lines,walks,stations,segments)
}

/** Media fetches are optional, credential-free and isolated from delivery.
 * Clearing public media invalidates all outstanding writes atomically. */
internal class CloudResources(private val vm:MainViewModel,
    private val mediaContext:android.content.Context=vm.context,
    private val loadPhoto:suspend (OpenPhoto)->ByteArray=::publicBytes) {
    private val slots=Semaphore(3)
    private val binding=mutableStateMapOf<String,String>()
    private val interrupted=mutableMapOf<String,String>()
    private val albums=mutableMapOf<String,StationAlbum>()
    private val tasks=mutableMapOf<String,Job>()
    private val walks=mutableStateMapOf<String,Map<SiteKey,CloudWalk>>()
    private val stations=mutableStateMapOf<String,Map<Pair<Int,Int>,CloudStation>>()
    private val legs=mutableStateMapOf<String,Map<String,CloudApproach>>()
    private val segments=mutableStateMapOf<String,Map<String,SegmentLink>>()
    private val comparisons=mutableStateMapOf<String,Map<String,List<CloudApproach>>>()
    val photos=mutableStateMapOf<String,List<Photo>>()
    private val catalogue=mutableStateMapOf<String,List<CloudPhoto>>()
    private val previews=mutableStateMapOf<String,Map<String,Photo>>()
    internal fun sharingPhotos(job:CloudJob,keys:Set<String>):List<Photo>{
        if(binding[job.key]?.startsWith(job.resultKey+"-")!=true)return emptyList()
        val images=previews[job.key] ?: return emptyList()
        return keys.mapNotNull{images[it]}.filter{!it.shareCredit.isNullOrBlank()}.distinctBy{it.uri}
    }
    @Composable fun preview(job:CloudJob,row:ItemEntity,city:String?,lead:Boolean=false):Photo? {
        if(row.tripId!="preview" || row.datum!="WGS84" || row.photoUri!=null || row.personalGalleryOnly() ||
            binding[job.key]?.startsWith(job.resultKey+"-")!=true)return null
        val key=remember(job.resultKey,row,city){
            stationAlbumKey("draft/"+job.resultKey,row.title,row.type,row.city ?: city,row.latitude,row.longitude)
        } ?: return null
        val real=previews[job.key]?.get(key)
        if(real!=null && (!lead || real.width>=800 && real.height>=450))return real
        val version by JourneyArt.changes.collectAsState()
        val pictures=supplements[job.key]
        return remember(key,version,pictures,lead,real){
            pictures?.art?.firstOrNull{key in it.previews && JourneyArt.visible(it.photo.uri)}?.photo ?: real
        }
    }
    val supplements=mutableStateMapOf<String,AlbumContent>()
    val expected=mutableStateMapOf<String,Int>()
    private fun clearIllustrations(){
        supplements.keys.toList().forEach(JourneyArt::drop)
        supplements.clear();expected.clear();previews.clear()
    }
    val loading=mutableStateMapOf<String,Boolean>()
    fun reset(){
        clearIllustrations()
        tasks.values.toList().forEach{it.cancel()}
        albums.values.forEach(PublicData::closeStationAlbum)
        albums.clear()
        tasks.clear();binding.clear();interrupted.clear();photos.clear();walks.clear();stations.clear();legs.clear();loading.clear()
        segments.clear();comparisons.clear();catalogue.clear()
    }
    fun forgetPictures(){
        clearIllustrations()
        // Keep cached road receipts and published walks. File URLs and
        // late album notifications must disappear at the same time as bytes.
        tasks.values.toList().forEach{it.cancel()}
        albums.values.forEach(PublicData::closeStationAlbum)
        albums.clear();tasks.clear();photos.clear();loading.clear();interrupted.clear()
    }
    fun drop(key:String){
        JourneyArt.drop(key);supplements.remove(key);expected.remove(key);previews.remove(key)
        tasks.remove(key)?.cancel();binding.remove(key);walks.remove(key);stations.remove(key);legs.remove(key);photos.remove(key);loading.remove(key)
        segments.remove(key);comparisons.remove(key);interrupted.remove(key);catalogue.remove(key)
        albums.remove(key)?.let(PublicData::closeStationAlbum)
    }
    fun site(trip:String,s:ItemEntity):CloudWalk?{
        if(s.type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY) || s.datum!="WGS84")return null
        val key=SiteKey(trip,s.routeTitle(),s.latitude ?: return null,s.longitude ?: return null,
            s.stationSources()?.cloudVisit)
        return vm.cloud.history.asSequence().filter{it.resourceTrip==trip &&
            binding[it.key]?.startsWith(it.resultKey+"-")==true}.sortedByDescending{it.updated}
            .firstNotNullOfOrNull{walks[it.key]?.get(key)}
    }
    fun station(job:CloudJob,book:Book,row:ItemEntity):CloudStation?{
        if(binding[job.key]?.startsWith(job.resultKey+"-")!=true)return null
        val day=book.day(row.dayId)?.dayIndex ?: return null
        val index=row.id.substringAfterLast('-').toIntOrNull() ?: return null
        val station=stations[job.key]?.get(day to index)?.takeIf{it.name==row.title} ?: return null
        return if(station.walk!=null && station.visit!=row.stationSources()?.cloudVisit)
            station.copy(walk=null) else station
    }
    // Only an exact adjacent visit pair can consume a receipt. Map gestures,
    // opening details and returning to the app perform no network lookups.
    fun segment(book:Book,before:ItemEntity,row:ItemEntity):SegmentPlan? {
        if(row.travelEvidence?.contains("\"incomingReceipt\"")!=true)return null
        val stamp=row.stationSources()?.incomingReceipt ?: return null
        val preview=if(row.tripId=="preview")
            (if(vm.screen=="导入预览")vm.cloud.draftJob else vm.cloud.selectedJob) ?: return null
        else null
        for(job in vm.cloud.history){
            if(preview!=null && !job.sameReceipt(preview) || preview==null && job.resourceTrip!=row.tripId)continue
            if(binding[job.key]?.startsWith(job.resultKey+"-")!=true)continue
            val link=segments[job.key]?.get(stamp) ?: continue
            val view=link.display(before,row,book,comparisons[job.key]?.get(stamp).orEmpty()) ?: continue
            return SegmentPlan(job,view)
        }
        return null
    }
    fun canCompare(plan:SegmentPlan):Boolean {
        val cloud=vm.cloud
        val job=cloud.get(plan.job.key) ?: return false
        return cloud.canSync && !cloud.options.localOnly && cloud.connected && cloud.authorizedForSegment && job.permitsSegment() &&
            job.sameReceipt(plan.job) && job.remote==plan.job.remote && job.brief?.digest==plan.job.brief?.digest &&
            job.resourceTrip==plan.job.resourceTrip && segments[job.key]?.get(plan.view.link.stamp)===plan.view.link
    }
    suspend fun compare(plan:SegmentPlan,mode:String,refresh:Boolean) {
        retainSegment(plan,previewSegment(plan,mode,refresh))
    }
    /** A candidate must not replace a saved route when the preview is cancelled. */
    suspend fun previewSegment(plan:SegmentPlan,mode:String,refresh:Boolean=false):JsonObject {
        fun checkScope(){
            if(!plan.view.link.allows(mode) || !canCompare(plan))throw CloudFailure("交通查询暂时不可用，已保留原路线。",true)
        }
        checkScope()
        val cloud=vm.cloud
        val service=cloud.requireService()
        val (job,view)=plan
        checkScope()
        val packet=service.compareSegment(job,view,mode,refresh)
        checkScope()
        withContext(Dispatchers.Default){
            view.link.decode(job,packet,mode,view.window) ?: throw CloudFailure("这段交通的地点或时间不一致，请在地图中核对。",true)
        }
        return packet
    }
    suspend fun retainSegment(plan:SegmentPlan,packet:JsonObject){
        val cloud=vm.cloud
        val (job,view)=plan
        if(!canCompare(plan))return
        val service=cloud.requireService()
        withContext(Dispatchers.Default){
            requireNotNull(view.link.decode(job,packet,window=view.window))
        }
        // Never hold a job lock across a network wait. A supplement, undo,
        // removal or revocation during the request invalidates its response.
        cloud.lock(job.key).withLock {
            if(!canCompare(plan))return@withLock
            val links=segments[job.key] ?: return@withLock
            val saved=withContext(Dispatchers.IO){service.vault.keepSegment(job,packet)}
            val latest=withContext(Dispatchers.Default){decodeSegments(job,links.values,saved)}
            if(canCompare(plan))comparisons[job.key]=latest
        }
    }
    fun readingRoute(row:ItemEntity):Boolean {
        if(row.travelEvidence?.contains("\"incomingReceipt\"")!=true)return false
        return vm.cloud.history.any{job->
            (row.tripId=="preview" && job.key==vm.cloud.selectedJob?.key || job.resourceTrip==row.tripId) &&
                binding[job.key]?.startsWith(job.resultKey+"-")==true && segments[job.key]==null &&
                tasks[job.key]?.isActive==true
        }
    }
    suspend fun reloadSegments(job:CloudJob,service:CloudSync){
        vm.cloud.lock(job.key).withLock {
            val links=segments[job.key] ?: return@withLock
            val packets=withContext(Dispatchers.IO){service.vault.segments(job)}
            val rows=withContext(Dispatchers.Default){decodeSegments(job,links.values,packets)}
            if(links===segments[job.key] && vm.cloud.get(job.key)?.sameReceipt(job)==true)
                comparisons[job.key]=rows
        }
    }
    fun measured(before:ItemEntity,row:ItemEntity,book:Book?=null):CloudApproach? {
        if(book!=null)return segment(book,before,row)?.view?.current
        if(row.travelEvidence?.contains("\"incomingReceipt\"")!=true)return null
        val stamp=row.stationSources()?.incomingReceipt ?: return null
        val jobs=vm.cloud.history
        for(job in jobs){
            if(row.tripId!="preview" && job.resourceTrip!=row.tripId)continue
            if(binding[job.key]?.startsWith(job.resultKey+"-")!=true)continue
            val route=legs[job.key]?.get(stamp) ?: continue
            if(route.matchesPair(before,row))return route
        }
        return null
    }
    /** Project the exact receipt shown by the leg sheet into the read-only
     * travel clock. Never choose a faster, unselected comparison here. */
    fun timed(book:Book,dayId:String?=null):Book{
        val current=buildMap {
            for(day in book.days){
                if(dayId!=null && day.id!=dayId)continue
                val rows=book.on(day.id).filter{it.status!=ItemStatus.SKIPPED}
                for((a,z) in rows.zipWithNext()){
                    val item=measured(a,z,book) ?: continue
                    val proof=item.proof ?: continue
                    val visit=item.prior.visit?.visitStamp() ?: continue
                    val clock=ConnectionClock(item.key.mode,visit,proof.departure?.toEpochSecond(),proof.seconds,
                        item.line.checkedAt,proof.validUntil,item.line.distanceMeters,proof.walking.takeIf{item.key.mode=="公交"},
                        streetOnly=item.frontage.isNotEmpty())
                    if(clock.valid())put(z.id,RouteReading(a,z,clock))
                }
            }
        }
        return if(current==book.readings)book else book.copy(readings=current)
    }
    fun adoptedApproach(book:Book,row:ItemEntity):CloudApproach?{
        book.departureFor(row)?.let{measured(it,row,book)}?.let{return it}
        if(row.dayId==null || row.status==ItemStatus.SKIPPED)return null
        val cloud=vm.cloud
        return cloud.history.asSequence().filter{it.resourceTrip==book.trip.id}
            .sortedByDescending{it.updated}.firstNotNullOfOrNull{job->
                stations[job.key]?.values?.firstNotNullOfOrNull{station->
                    station.route?.takeIf{it.proof==null && it.references.isNotEmpty() && it.matches(book,row)}
                }
            }
    }
    fun resume(trip:String?){
        if(trip==null)return
        val cloud=vm.cloud
        cloud.history.filter{it.resourceTrip==trip && it.brief!=null && it.key !in binding}.forEach{job->
            cloud.launchWork(onError={}){
                val result=cloud.requireService().read(job)
                val latest=cloud.get(job.key) ?: return@launchWork
                if(latest.resourceTrip==trip && latest.sameReceipt(job))
                    accept(latest,result)
            }
        }
    }
    /** Reconnect only interrupted, visible imports. A media purge changes
     * generation, so a network callback cannot resurrect cleared pictures. */
    fun retryInterrupted(){
        val cloud=vm.cloud
        if(!cloud.canSync || cloud.privateMode || !mediaContext.publicInfoEnabled())return
        val generation=publicWrites.generation()
        for((key,owner) in interrupted.toMap()){
            val job=cloud.get(key) ?: continue
            if(!job.pictureScope || job.legacy || job.localOnly || job.brief==null ||
                key!=cloud.selected && (job.resourceTrip==null || job.resourceTrip!=vm.chosen.value))continue
            if(loading[key]==true || binding[key]!=owner || owner!=job.mediaOwner(generation))continue
            if(OfflinePins.picturesPaused(mediaContext,job.resourceTrip))continue
            interrupted.remove(key)
            cloud.launchWork(onError={}){
                val result=cloud.requireService().read(job)
                if(cloud.canSync && cloud.get(key)?.sameReceipt(job)==true && binding[key]==owner &&
                    generation==publicWrites.generation() && loading[key]!=true &&
                    mediaContext.publicInfoEnabled())accept(job,result,true)
            }
        }
    }
    /** Only current adopted station identities may claim a picture. */
    fun offlineCatalogue(trip:String)=vm.cloud.history.filter{
        it.resourceTrip==trip && it.pictureScope && binding[it.key]?.startsWith(it.resultKey+"-")==true
    }.associateWith{catalogue[it.key].orEmpty()}

    suspend fun resumePictures(job:CloudJob,missing:Set<String>,generation:Long){
        if(missing.isEmpty())return
        val cloud=vm.cloud
        fun permitted()=cloud.canSync && cloud.connected && job.pictureScope && !job.localOnly && !job.legacy &&
            !OfflinePins.picturesPaused(mediaContext,job.resourceTrip) &&
            mediaContext.publicInfoEnabled() && generation==publicWrites.generation() &&
            cloud.get(job.key)?.let{it.sameReceipt(job) && it.resourceTrip==job.resourceTrip &&
                it.pictureScope && it.albumSaved==job.albumSaved}==true
        if(!permitted())return
        tasks[job.key]?.join()
        if(!permitted())return
        val result=cloud.requireService().read(job)
        if(!permitted())return
        accept(job,result,true,missing)
        tasks[job.key]?.join()
    }

    fun accept(job:CloudJob,result:CloudResult,retry:Boolean=false,only:Set<String>?=null){
        if(result.draft==null)return
        val generation=publicWrites.generation()
        val owner=job.mediaOwner(generation)
        if(!retry && binding[job.key]==owner)return
        // A newer picture serial does not invalidate the itinerary, route
        // proofs or the currently visible pixels. Clear them immediately on
        // a true revision, permission change, undo or media generation change.
        val same=binding[job.key]?.substringBeforeLast(':')==owner.substringBeforeLast(':')
        val existing=if(same)photos[job.key].orEmpty() else emptyList()
        val previous=if(same)previews[job.key].orEmpty() else emptyMap()
        if(same){
            tasks.remove(job.key)?.cancel()
            interrupted.remove(job.key)
            loading.remove(job.key)
            expected.remove(job.key)
        }else drop(job.key)
        binding[job.key]=owner
        tasks[job.key]=vm.cloud.launchWork(onError={loading.remove(job.key)}){
            val vault=if(job.acceptsAlbum && job.albumSaved>0 &&
                (retry || job.created>PublicData.mediaClearedAt(mediaContext)))vm.cloud.requireService().vault else null
            val supplemental=if(job.acceptsAlbum)withContext(Dispatchers.IO){
                runCatching{result.albumContent(job,vault?.album(job)){entry->
                    entry.decodeArt(false,vault,job)?.let{it.recycle();true}==true
                }}.getOrDefault(AlbumContent())
            }else AlbumContent()
            if(binding[job.key]!=owner || generation!=publicWrites.generation())return@launchWork
            if(vault!=null)JourneyArt.register(mediaContext,job,supplemental,vault)
            if(job.acceptsAlbum)supplements[job.key]=supplemental
            val bundle=withContext(Dispatchers.Default){result.bundle(job,supplemental)}
            if(binding[job.key]!=owner)return@launchWork
            val restored=if(bundle.segments.isNotEmpty() && job.routes && job.search && !job.legacy && !job.localOnly){
                try{
                    val vault=vm.cloud.requireService().vault
                    val packets=withContext(Dispatchers.IO){vault.segments(job)}
                    withContext(Dispatchers.Default){decodeSegments(job,bundle.segments.values,packets)}
                }catch(e:CancellationException){throw e}
                catch(_:Exception){emptyMap()}
            }else emptyMap()
            if(binding[job.key]!=owner)return@launchWork
            segments[job.key]=bundle.segments
            catalogue[job.key]=bundle.photos
            comparisons[job.key]=restored
            walks[job.key]=bundle.walks
            stations[job.key]=bundle.stations
            legs[job.key]=bundle.stations.values.mapNotNull{station->
                station.route?.let{route->route.proof?.let{it.stamp to route}}
            }.toMap()
            bundle.lines.forEach{(key,route)->vm.openAtlas.acceptPublicRoad(key,route)}
            expected[job.key]=bundle.photos.size
            if(bundle.photos.isEmpty()){
                photos.remove(job.key)
                previews.remove(job.key)
                albums.remove(job.key)?.let(PublicData::closeStationAlbum)
                return@launchWork
            }
            val album=if(bundle.photos.any{it.stationKeys.isNotEmpty()})
                albums.getOrPut(job.key){PublicData.openStationAlbum()} else null
            loading[job.key]=true
            val received=mutableMapOf<Int,Photo>()
            try{
                supervisorScope{
                    for((index,item) in bundle.photos.withIndex())launch{
                        try{
                            val media=slots.withPermit{
                                withContext(Dispatchers.IO){
                                    val ctx=mediaContext
                                    val cached=item.photo.available(ctx,true)
                                    // Do not cancel the shared resource job or discard a partially
                                    // built album. Stop admitting downloads after each slot opens.
                                    val photo=offlinePicture(item.photo.takeIf{cached},
                                        {OfflinePins.picturesPaused(ctx,job.resourceTrip)}){
                                        if(only!=null && (item.photo.image !in only || !vm.cloud.connected ||
                                            !vm.cloud.canSync))return@withContext null
                                        if(offlineDownloads(listOf(item.photo.image),emptySet(),true,ctx.filesDir.usableSpace).isEmpty())
                                            return@withContext null
                                        if(vm.cloud.privateMode || !job.pictureScope || !ctx.publicInfoEnabled() ||
                                            !retry && job.created<=PublicData.mediaClearedAt(ctx))
                                            return@withContext null
                                        val bytes=loadPhoto(item.photo)
                                        currentCoroutineContext().ensureActive()
                                        PhotoCache.accept(ctx,item.photo,bytes,generation)
                                    } ?: return@withContext null
                                    item.publicKeys.forEach{PublicData.acceptPublicImage(ctx,it,photo,generation,fileRestored=!cached)}
                                    if(album!=null)item.stationKeys.forEach{
                                        PublicData.acceptStationImage(ctx,album,it,photo,generation,restored=!cached)
                                    }
                                    if(!photo.available(ctx,true))return@withContext null
                                    PhotoFraming.remember(photo.uri(ctx),item.photo.focusX,item.photo.focusY,item.photo.cropHints)
                                    Photo(photo.uri(ctx),item.title+" · © "+photo.artist+" · "+photo.license+
                                        " · 显示时按比例缩放或裁切",true,photo.page,photo.terms,
                                        photo.width,photo.height,shareCredit=photo.exportCredit())
                                }
                            } ?: return@launch
                            if(binding[job.key]==owner && generation==publicWrites.generation()){
                                received[index]=media
                                if(item.previews.isNotEmpty())previews[job.key]=buildMap{
                                    received.toSortedMap().forEach{(n,photo)->
                                        bundle.photos[n].previews.forEach{key->putIfAbsent(key,photo)}
                                    }
                                    previous.forEach{(key,photo)->putIfAbsent(key,photo)}
                                }
                                photos[job.key]=(received.toSortedMap().values+existing).distinctBy{it.uri}
                            }
                        }catch(e:CancellationException){throw e}
                        catch(_:java.io.IOException){
                            if(binding[job.key]==owner && generation==publicWrites.generation())
                                interrupted[job.key]=owner
                        }
                        catch(_:Exception){/* Invalid or unlicensed images are not retried automatically. */}
                    }
                }
            }finally{if(binding[job.key]==owner){
                if(generation==publicWrites.generation()){
                    val ready=received.toSortedMap()
                    photos[job.key]=ready.values.toList()
                    previews[job.key]=buildMap{
                        ready.forEach{(index,photo)->bundle.photos[index].previews.forEach{putIfAbsent(it,photo)}}
                    }
                }
                loading.remove(job.key)
            }}
        }
    }
}

private fun CloudJob.mediaOwner(generation:Long)=resultKey+"-"+resourceTrip+"-"+generation+"-"+editedVersion+
    "-"+pictureScope+"-"+acceptsAlbum+"-"+allowArt+"-"+sensitive+":"+albumSaved+"/"+albumPending

// Server discovery restores the original read scope, not permission to
// modify a trip. Neither legacy jobs nor anonymous local records gain it.
internal val CloudJob.pictureScope get()=search && !legacy && (approved || accepted && !localOnly)

@Composable internal fun CloudGallery(vm:MainViewModel,job:CloudJob,result:CloudResult){
    val resources=vm.cloud.resources
    val photos=resources.photos[job.key].orEmpty()
    val loading=resources.loading[job.key]==true
    var selected by remember(job.resultKey){mutableStateOf<String?>(null)}
    val extra=resources.supplements[job.key]
    AlbumStatus(vm,job,extra)
    if(extra!=null)ArtGallery(vm,job,extra)
    val expected=resources.expected[job.key] ?: result.brief.pictures
    if(expected<=0 && photos.isEmpty())return
    Gap(10)
    GalleryRail(photos){selected=it.uri}
    val missing=expected-photos.size
    if(loading)Caption("行程已可用，正在取回授权配图…",Blue)
    else if(missing>0){
        val reason=when{
            vm.cloud.privateMode->"本机模式仅显示已保存的图片"
            !job.pictureScope->"这份记录未授权重新取图"
            !vm.context.publicInfoEnabled()->"公开资料查询已关闭"
            !vm.cloud.canSync->"云端同步已关闭"
            !vm.cloud.connected->"手机未联网，联网后可重试"
            else->null
        }
        if(photos.isNotEmpty())Gap(9)
        if(reason!=null)Caption(missing.toString()+" 张配图未保存在本机。"+reason+"。")
        else{
            Caption(missing.toString()+" 张配图未能取回或通过核验。")
            Action("重试其余图片"){resources.accept(job,result,true)}
        }
    }
    val current=photos.indexOfFirst{it.uri==selected}
    if(current>=0)PhotoViewer(photos,current){selected=null}
}

@Composable internal fun CloudSiteWalk(vm:MainViewModel,b:Book,s:ItemEntity,previewing:Boolean=false,hasPanel:Boolean=false){
    val walk=vm.cloud.resources.site(b.trip.id,s)
    val guide=remember(s.travelEvidence,s.title,s.city,s.type){s.operatorGuide()}
    val leg=vm.cloud.resources.adoptedApproach(b,s)
    val from=remember(b,s){b.departureFor(s)}
    val segment=from?.let{vm.cloud.resources.segment(b,it,s)}
    var transport by rememberSaveable(b.trip.id,s.id,segment?.view?.link?.stamp){mutableStateOf(false)}
    if(leg!=null){
        var show by remember(leg){mutableStateOf(false)}
        val expired=leg.proof?.let{rememberReceiptExpired(it.validUntil)}==true
        val label=(leg.limit ?: leg.summary)+if(expired)" · 已过期" else ""
        Menu("从上一站抵达",label+when{
            show -> " · 收起"
            leg.proof!=null -> " · 查看路线"
            else -> " · 查看原路网"
        }){show=!show}
        if(show){
            ApproachDetail(leg,true)
            if(segment!=null)Action("查看站间交通"){transport=true}
        }
    }else if(segment!=null){
        Menu("从上一站抵达","查看站间交通"){transport=true}
    }
    if(transport && from!=null && segment!=null)LegPanel(vm,b,from,s){transport=false}
    if(walk!=null && (!hasPanel || previewing))CloudPathCard(walk,previewing,guide?.url)
    if(guide!=null && !hasPanel)OperatorSequence(vm,guide,walk)
}

@Composable private fun OperatorSequence(vm:MainViewModel,guide:SiteGuide,walk:CloudWalk?){
    var all by rememberSaveable(guide){mutableStateOf(false)}
    val shown=if(all)guide.steps else guide.steps.take(4)
    Column(Modifier.fillMaxWidth().testTag("cloud:published-guide")){
        Head("景区导览顺序",18)
        Gap(3)
        if(walk==null)Caption("按公开导览排列，步道和换乘请以现场指引为准。")
        Gap(9)
        shown.forEachIndexed{i,step->
            Row(Modifier.fillMaxWidth().padding(vertical=6.dp)){
                Box(Modifier.size(26.dp).clip(CircleShape).background(Tint),contentAlignment=Alignment.Center){
                    Text((i+1).toString(),fontSize=13.sp,color=Blue)
                }
                Space(10)
                Column(Modifier.weight(1f)){
                    Text(step.name,fontSize=16.sp,lineHeight=24.sp,color=Ink)
                    val mode=when(step.mode){
                        "shuttle"->"景区车"
                        "walk"->"步行换乘"
                        "optional"->"时间够再去"
                        else->"游览"
                    }
                    Caption(listOf(mode,step.note).filter{it.isNotBlank()}.joinToString(" · "))
                }
            }
        }
        if(guide.steps.size>4)Action(if(all)"收起" else "查看余下 "+(guide.steps.size-4)+" 站"){all=!all}
        if(guide.reason.isNotBlank() && guide.reason!=walk?.reason)Caption(guide.reason)
        val source=guide.source.takeUnless{it.isBlank() || it.contains("OpenStreetMap",true)}
            ?: publicSourceHost(guide.url).orEmpty()
        Menu("查看导览原文",source+(guide.reviewed?.let{" · "+it+" 核对"}.orEmpty())){
            vm.context.openSource(guide.url)
        }
        Gap(10)
    }
}

@Composable internal fun CloudStationDetails(vm:MainViewModel,job:CloudJob,book:Book,row:ItemEntity){
    currentVisit(vm,book,row,job)?.let { site ->
        VisitEntrance(row,site,book,compact=true,pictures=listOfNotNull(
            vm.cloud.resources.preview(job,row,row.city ?: book.day(row.dayId)?.primaryCity)))
    }
    val receipt=vm.cloud.resources.station(job,book,row)
    val evidence=remember(row.travelEvidence){row.stationSources()?.entries.orEmpty()}
    val guide=remember(row.travelEvidence,row.title,row.city,row.type){row.operatorGuide()}
    if(receipt==null && evidence.isEmpty() && guide==null)return
    var expanded by rememberSaveable(job.resultKey,row.title,row.id){mutableStateOf(false)}
    val choices=receipt?.choices.orEmpty()
    val picked=choices.singleOrNull{row.latitude==it.geo.latitude && row.longitude==it.geo.longitude}
    val region=picked?.role ?: receipt?.role.orEmpty()
    val mobility=if(picked!=null)picked.mobility else receipt?.mobility
    val access=receipt?.departureAccess.orEmpty()
    val platforms=evidence.filter{it.topic=="候选上车站台"}
    val transfers=evidence.filter{it.topic=="站内换乘"}
    val pending=row.unconfirmedCloudPlace()
    val d=(book.day(row.dayId)?.dayIndex ?: 0)-1
    val slot=row.id.substringAfterLast('-').toIntOrNull()
    val editable=vm.screen=="导入预览" && book.trip.id=="preview" &&
        vm.cloud.draftJob?.resultKey==job.resultKey
    val walk=receipt?.walk
    val from=remember(book,row){book.departureFor(row)}
    val segment=from?.let{vm.cloud.resources.segment(book,it,row)}?.takeIf{it.job.sameReceipt(job)}
    val routes=segment?.view?.current ?: receipt?.route?.takeIf{it.proof==null && it.matches(book,row)}
    val expired=routes?.proof?.let{rememberReceiptExpired(it.validUntil)}==true
    var transport by rememberSaveable(job.resultKey,row.id){mutableStateOf(false)}
    if(transport && from!=null && segment!=null)LegPanel(vm,book,from,row){transport=false}
    val mapLink=picked?.url ?: receipt?.link
    val links=(receipt?.citations.orEmpty()+evidence.map{CloudSource(it.pageTitle ?: it.topic,it.url)})
        .filter{it.url!=mapLink && it.url!=guide?.url && publicSourceHost(it.url)!=null &&
            platforms.none{platform->platform.url==it.url}}.distinctBy{it.url}
    val labels=listOfNotNull(
        when {
            pending && row.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)->"下车点待核对"
            pending->"地点待确认"
            row.cloudApproximateAnchor()->row.cloudAnchorNote()
            picked!=null->"已选"+region.cloudRoleLabel(picked.kind)
            region.isNotEmpty()->region.cloudRoleLabel(receipt?.kind)
            !receipt?.note.isNullOrBlank()->"定位说明"
            else->null
        },
        choices.size.takeIf{it>0}?.let{it.toString()+" 个可选位置"},
        platforms.size.takeIf{it>0}?.let{it.toString()+" 处上车站台待核对"},
        if(transfers.isNotEmpty())"站内换乘" else null,
        mobility ?: if(access.isNotEmpty())"上车点入口说明" else null,
        walk?.let{if(it.measured)"园内 "+it.names.size+" 站" else it.names.size.toString()+" 个位置"},
        guide?.let{"导览 "+it.steps.size+" 站"},
        if(links.isNotEmpty())links.size.toString()+" 条资料" else null,
        routes?.let{if(expanded)"站间接驳" else if(expired)"路程已过期" else null},
        routes?.limit?.takeUnless{expanded}
    )
    if(labels.isEmpty())return
    Column(Modifier.fillMaxWidth().clip(Curve).padding(horizontal=5.dp)){
        Row(Modifier.fillMaxWidth().testTag("cloud:station-"+row.id).clickable{expanded=!expanded}.heightIn(min=44.dp),
            verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){Caption(labels.joinToString(" · "),Blue)}
            Caption(if(expanded)"收起" else "展开")
        }
        if(expanded){
            transfers.forEach{Caption(it.fact,Blue)}
            if(platforms.isNotEmpty()){
                Head("候选上车站台",16)
                Caption("同名站可能分属不同方向，请按当天线路和站号确认。")
                platforms.forEach{choice->
                    val name=choice.pageTitle.orEmpty()
                    val mobilityHint=choice.fact.removePrefix(name+" · ").substringBefore(" · 请核对")
                    Menu(name,if("轮椅" in mobilityHint)mobilityHint else "查看站台来源"){vm.context.openSource(choice.url)}
                }
                if(platforms.any{"轮椅" in it.fact})Caption(POINT_ACCESS_NOTE)
            }
            if(mobility!=null)Caption(mobility+"。"+POINT_ACCESS_NOTE)
            if(access.isNotEmpty()){
                Head("上车站入口",16)
                if(mobility==null)Caption(POINT_ACCESS_NOTE)
                access.forEach{entry->Menu(entry.name,entry.mobility.orEmpty()){vm.context.openSource(entry.url)}}
            }
            if(routes!=null)ApproachDetail(routes,false)
            if(segment!=null)Action("查看站间交通"){transport=true}
            if(walk!=null)CloudPathCard(walk,sequenceUrl=guide?.url)
            if(guide!=null)OperatorSequence(vm,guide,walk)
            if(region in atlasAreaRoles && region.anchorNote()==null)Caption("这个位置用于地图总览。到达时请另核对实际入口。")
            if(picked!=null)Caption("已选 · "+picked.label)
            else if(!receipt?.note.isNullOrBlank())Caption(receipt?.note.orEmpty())
            if(choices.isNotEmpty() && slot!=null && d>=0){
                if(editable)CloudPlacePicker(vm,job,d,slot,row,choices,picked)
                else if(job.trip==null && !job.adoptedCurrent)Action("在草稿里选位置"){vm.cloud.preview(job,d)}
            }
            mapLink?.let{url->
                Menu("查看地图来源",picked?.source ?: receipt?.source.orEmpty()){vm.context.openSource(url)}
            }
            evidence.filter{it.topic in setOf("到访日公告","常规时段")}.forEach{
                Caption(it.topic+" · "+it.fact)
                Caption(it.checked+" 核对 · 出发前请再确认")
            }
            links.forEach{link->Menu(link.title,publicSourceHost(link.url).orEmpty()){vm.context.openSource(link.url)}}
        }
    }
}

@Composable private fun CloudPlacePicker(vm:MainViewModel,job:CloudJob,day:Int,slot:Int,row:ItemEntity,
                                         options:List<CloudPlaceChoice>,selected:CloudPlaceChoice?){
    var open by remember(job.resultKey,row.id){mutableStateOf(false)}
    var chosen by remember(job.resultKey,row.id,selected){mutableStateOf(selected)}
    val access=options.first().access
    Action(if(access)"选抵达位置" else "核对同名地点",enabled=!vm.saving){
        chosen=selected
        open=true
    }
    if(!open)return
    TravelChoice(onDismissRequest={open=false},title={Head(if(access)"抵达哪里" else "你想去的是哪一处",19)},
        text={
            Column(Modifier.fillMaxWidth()){
                Caption(row.title+" · 选择后请重新核对前后两段交通，日期和时区保持不变。")
                if(options.any{it.mobility!=null})Caption(POINT_ACCESS_NOTE)
                options.forEach{candidate->
                    val current=chosen==candidate
                    Row(Modifier.fillMaxWidth().clip(Curve).clickable{chosen=candidate}
                        .heightIn(min=60.dp).padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
                        RadioButton(current,null);Space(10)
                        Column(Modifier.weight(1f)){
                            Text(candidate.name,fontSize=16.sp,lineHeight=23.sp,color=if(current)Blue else Ink)
                            Caption(listOf(candidate.city,candidate.district,candidate.role.cloudRoleLabel(candidate.kind))
                                .filter{it.isNotBlank()}.distinct().joinToString(" · "))
                            candidate.mobility?.let{Caption(it,if(current)Blue else Sub)}
                        }
                    }
                    if(current){
                        if(candidate.role in atlasAreaRoles)Caption("这是范围参考点，导航时请另选具体入口。",Blue)
                        val city=row.city
                        if(!city.isNullOrBlank() && city.removeSuffix("市")!=candidate.city.removeSuffix("市"))
                            Caption("与日程城市不同，请核实跨城交通和时间。",C.error)
                        Menu("查看来源",candidate.source){vm.context.openSource(candidate.url)}
                    }
                }
            }
        },
        confirmButton={Action("确认位置",filled=true,enabled=chosen!=null && chosen!=selected && !vm.saving){
            val value=vm.draft
            val choice=chosen
            val item=value?.days?.getOrNull(day)?.items?.getOrNull(slot)
            if(choice!=null && value!=null && item?.title==row.title && vm.cloud.draftJob?.resultKey==job.resultKey)
                vm.studio.keepDraft(value.selectCloudPlace(day,slot,choice))
            open=false
        }},dismissButton={Action("取消"){open=false}})
}

@Composable internal fun CloudPathSketch(walk:CloudWalk,selected:Int){
    val points=remember(walk){walk.nodes+walk.legs.filterNotNull().flatMap{it.points}}
    val blue=Blue
    val surface=C.surface
    val muted=Sub
    val ink=Ink
    Canvas(Modifier.fillMaxWidth().height(174.dp).clip(RoundedCornerShape(18.dp)).background(Tint)){
        val minLat=points.minOf{it.latitude}
        val maxLat=points.maxOf{it.latitude}
        val minLon=points.minOf{it.longitude}
        val maxLon=points.maxOf{it.longitude}
        val slope=cos(Math.toRadians((minLat+maxLat)/2))
        val spanX=(maxLon-minLon)*slope
        val spanY=maxLat-minLat
        val scale=min((size.width-44.dp.toPx())/max(spanX,1e-7),(size.height-44.dp.toPx())/max(spanY,1e-7))
        fun pos(p:GeoPoint)=Offset(
            (size.width/2+(p.longitude-(maxLon+minLon)/2)*slope*scale).toFloat(),
            (size.height/2-(p.latitude-(maxLat+minLat)/2)*scale).toFloat())
        walk.legs.forEachIndexed{i,leg->
            if(leg==null)drawLine(muted.copy(.65f),pos(walk.nodes[i]),pos(walk.nodes[i+1]),
                2.dp.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(),5.dp.toPx())))
            else {
                val path=Path()
                leg.points.forEachIndexed{k,point->
                    val p=pos(point)
                    if(k==0)path.moveTo(p.x,p.y) else path.lineTo(p.x,p.y)
                }
                drawPath(path,if(i==selected || i+1==selected)blue else blue.copy(.6f),
                    style=androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
            }
        }
        // Loop walks may start and end at the same pier. The selected
        // marker must be drawn last or the return marker hides the start.
        for(i in walk.nodes.indices.sortedBy{it==selected}){
            val p=pos(walk.nodes[i])
            drawCircle(surface,if(i==selected)10.dp.toPx() else 7.dp.toPx(),p)
            drawCircle(if(i==selected)blue else ink,if(i==selected)7.dp.toPx() else 4.dp.toPx(),p)
        }
    }
}

@Composable private fun CloudPathCard(walk:CloudWalk,previewing:Boolean=false,sequenceUrl:String?=null){
    if(walk.nodes.isEmpty())return // Verified facilities may exist independently of a walking route.
    var selected by rememberSaveable(walk){mutableIntStateOf(0)}
    val context=LocalContext.current
    val onTrail=walk.names.any{"绿道" in it}
    val loop=walk.circuit
    val measured=walk.measured
    Column(Modifier.fillMaxWidth().testTag("cloud:inside")){
        Head(when{
            previewing->"园内全景参考 · 原计划"
            !measured->"景点位置"
            onTrail->"绿道步行路线"
            loop->"往返步行路线"
            else->"园内怎么走"
        },19)
        if(previewing)Caption("地图保留完整导览，试走顺序和取舍以上方短线为准。",Blue)
        if(walk.reason.isNotBlank())Caption(walk.reason,Blue)
        if(measured){
            val path=if(loop)"从"+walk.names.first()+"往返" else "从"+walk.names.first()+"出发"
            Caption(path+" · "+walk.legs.sumOf{it?.distanceMeters ?: 0}+" 米，步行约 "+
                walk.legs.sumOf{it?.durationMinutes ?: 0}+" 分钟")
            if(walk.avoidsSteps)Caption(STEPS_HIGHLIGHT,Blue)
        }else Caption("仅标出已核实的位置，实际走法请看现场指引。")
        Gap(10)
        val map=remember(walk){walk.routeMap()}
        var open by rememberSaveable(walk) { mutableStateOf(false) }
        VisitMapPreview(map,selected){open=true}
        if(open)FullVisitMap(if(measured)"园内怎么走" else "景点位置",map,selected,{selected=it}){open=false}
        Strip {
            walk.names.forEachIndexed{i,name->Action((i+1).toString()+" "+name,filled=selected==i){selected=i}}
        }
        val next=walk.legs.getOrNull(selected)
        walk.mobility.getOrNull(selected)?.let{Caption(walk.names[selected]+" · "+it+"。"+POINT_ACCESS_NOTE)}
        if(next!=null && walk.legs.size>1){
            Caption("下一段 · 约 "+next.distanceMeters+" 米，步行约 "+next.durationMinutes+" 分钟"+
                if(next.stairs)"，有台阶" else "")
        }else if(next==null && selected<walk.legs.size && walk.legs.any{it!=null})Caption("下一段未核实步道，请按景区指示通行。")
        else if(next?.stairs==true)Caption("这段步道有台阶。")
        if(walk.source.isNotBlank())Caption(walk.source)
        walk.references.filter{it.url!=sequenceUrl}.forEach{ref->
            Menu(ref.title,publicSourceHost(ref.url).orEmpty()){context.openSource(ref.url)}
        }
        Gap(10)
    }
}

