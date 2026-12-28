package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.distanceTo
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.json.*

/** The receipt is a capability for one directed, adjacent visit pair. Only
 * its opaque key and an optional public travel time may leave the device.
 * The two actual street endpoints stay independent of the itinerary pins. */
internal data class SegmentLink(
    val id:String, val stamp:String, val mode:String, val zone:String,
    val prior:CloudWaypoint, val next:CloudWaypoint, val start:Pair<String,GeoPoint>,
    val end:Pair<String,GeoPoint>, val original:CloudApproach?
) {
    val streetStart=prior.streetNode(true)!=null
    val streetEnd=next.streetNode(false)!=null
    val repairableAccess=original==null && (prior.mayResolveAccess(true) || next.mayResolveAccess(false))
    private val walkOnly = listOf(prior.visit?.get("exitPoint"),next.visit?.get("entryPoint"))
        .any{(it as? JsonObject)?.get("pedestrianOnly")==JsonPrimitive(true)}
    fun allows(mode:String)=mode=="步行" || !streetStart && !streetEnd && !walkOnly

    fun accepts(from:ItemEntity,to:ItemEntity):Boolean =
        matchesVisits(from,to,prior,next,stamp)

    fun window(book:Book,from:ItemEntity):SegmentWindow? {
        val day=book.day(from.dayId) ?: return null
        val selected=from.arrivalTimezoneId ?: from.timezoneId ?: day.timezoneId ?: book.trip.defaultTimezoneId
        if(selected!=null && selected!=zone)return null
        val time=book.at(from)
        val at=time?.plusMinutes((from.durationMinutes ?: 0).toLong()+book.departureOffset(from))?.withZoneSameInstant(ZoneId.of(zone))?.toOffsetDateTime()
        return SegmentWindow(at)
    }

    /** A comparison is never an edit. Show it only for the saved mode once
     * the traveller explicitly changes their preference in the trip. */
    fun display(from:ItemEntity,to:ItemEntity,book:Book,extra:List<CloudApproach>):SegmentView? {
        if(!accepts(from,to) || book.trip.id!=to.tripId || book.departureFor(to)?.id!=from.id)return null
        val window=window(book,from) ?: return null
        val selected=to.arrival().substringBefore(" ").ifBlank{mode}
        val known=linkedMapOf<String,CloudApproach>()
        val now=System.currentTimeMillis()
        fun CloudApproach.live()=proof?.expired(now)==false && line.checkedAt<=now
        var estimate:CloudApproach?=null
        for(leg in listOfNotNull(original)+extra){
            val proof=leg.proof ?: continue
            if(proof.anchor!=stamp || proof.id!=id || proof.zone!=zone || !allows(leg.key.mode))continue
            val sameTime=proof.departure==window.at
            if(leg.key.mode in timeSensitive && !sameTime)continue
            val fallback=leg.key.mode=="打车" && proof.carTime
            val current=if(fallback)estimate else known[leg.key.mode]
            if(current!=null && (if(current.live()!=leg.live())current.live()
                    else current.line.checkedAt>leg.line.checkedAt))continue
            // An edit to the next ticket may affect its deadline without
            // changing the outgoing route. The live timing preview uses Book.
            val unchanged=sameTime && to.startLocalTime==next.visit?.cloudString("startTime") &&
                (to.dateShift ?: 0)==(next.visit?.cloudLong("dateShift")?.toInt() ?: 0) &&
                (to.gate ?: 0)==(next.visit?.cloudLong("gate")?.toInt() ?: 0) &&
                (to.extraMinutes ?: 0)==(next.visit?.cloudLong("extraMinutes")?.toInt() ?: 0) &&
                to.approach==next.visit?.cloudLong("approach")?.toInt()
            val visible=if(unchanged)leg else leg.copy(advice=null,
                proof=proof.copy(latest=null,deadline=false,reserve=0,safety=0,
                    departure=proof.departure.takeIf{sameTime},arrival=proof.arrival.takeIf{sameTime}))
            if(fallback)estimate=visible else known[leg.key.mode]=visible
        }
        estimate?.let{base->
            // A dedicated quote supersedes the comparison for taxi only.
            // Retain a verified driving path for this same departure slot.
            val taxi=known["打车"]
            if(taxi==null || !taxi.live() && base.live())known["打车"]=base
            val drive=known["驾车"]
            if(drive==null || !drive.live() && base.live()){
                base.drivingOption()?.let{known["驾车"]=it}
            }
        }
        val selectedLeg=if(selected=="打车" || selected=="驾车")
            SegmentChoices(known,now).measured(selected) else known[selected]
        val current=selectedLeg?.takeUnless{to.arrival().isNotEmpty() &&
            to.approach!=null && to.approach!=it.line.durationMinutes && !to.arrival().contains(" · ")}
        return SegmentView(this,window,known,current)
    }

    fun decode(job:CloudJob,packet:JsonObject,expectedMode:String?=null,
               window:SegmentWindow?=null):CloudApproach? {
        if(job.remote==null || job.remote!=packet.cloudString("id") ||
            job.resultVersion?.toLong()!=packet.cloudLong("version") ||
            job.brief?.digest!=packet.cloudString("digest"))return null
        val raw=packet["route"] as? JsonObject ?: return null
        if(raw.cloudString("legId")!=id || raw.planDigest()!=packet.cloudString("routeDigest"))return null
        if(expectedMode!=null && raw.cloudString("mode")!=wireModes[expectedMode])return null
        val access=raw["resolvedAccess"]
        val route=if(access==null)raw.approach(prior,next) else {
            if(!repairableAccess || access !is JsonObject || access.isEmpty() ||
                access.keys.any{it!="origin" && it!="destination"})return null
            val from=prior.resolveAccess(raw,access,true) ?: return null
            val to=next.resolveAccess(raw,access,false) ?: return null
            raw.approach(from,to)
        } ?: return null
        val proof=route.proof ?: return null
        if(proof.id!=id || proof.zone!=zone || window!=null && proof.departure!=window.at)return null
        return route.copy(proof=proof.copy(anchor=stamp))
    }
}

private val gateSuffix=Regex("""(?:旅游区|风景区|景区)?(?:正大?门|主门|[东南西北]{1,2}大?门|[主东南西北]?(?:出入口|入口|出口))""")

private fun CloudWaypoint.mayResolveAccess(leaving:Boolean):Boolean {
    val record=visit ?: return false
    val side=if(leaving)"exit" else "entry"
    return record["point"]==source && record["arrivalPoint"]!=source && record[side+"Name"]==null &&
        record[side+"Point"]==null && source.cloudString("role") in setOf("AREA","PEAK","STREET","SUBJECT") &&
        source.anchorRole()==null && !source.stationMeeting() && source.cloudString("precision")!="street_node"
}

/** Bind only this comparison to a named public access point. The original
 * stop, adjacency, digest, user pins and saved itinerary remain immutable.
 * boundary() and verifiedLeg() still check the provider and the geometry. */
private fun CloudWaypoint.resolveAccess(route:JsonObject,access:JsonObject,leaving:Boolean):CloudWaypoint? {
    val field=if(leaving)"origin" else "destination"
    if(field !in access)return this
    val owner=source.cloudString("id") ?: return null
    if(!mayResolveAccess(leaving) || access.cloudString(field)!=owner)return null
    val pin=route[field] as? JsonObject ?: return null
    val name=pin.cloudString("name")?.takeIf{it.isNotBlank()} ?: return null
    val geo=pin.pointGeo() ?: return null
    val role=pin.cloudString("role")
    val site=source.cloudString("name")?.filterNot{it.isWhitespace()} ?: return null
    val city=source.cloudString("city")?.removeSuffix("市") ?: return null
    val clean=name.filterNot{it.isWhitespace() || it=='-' || it=='·'}
    val suffix=listOf(site,city+site,city+"市"+site).firstNotNullOfOrNull{prefix->
        clean.takeIf{it.startsWith(prefix)}?.drop(prefix.length)
    }
    val door=suffix!=null && gateSuffix.matches(suffix)
    if((role !in setOf("GATE","VISITOR",if(leaving)"EXIT" else "ENTRANCE") &&
        !(role=="SUBJECT" && pin.cloudString("kind")=="attraction" && door)) ||
        pin.cloudString("id")==owner || geo==point || geo.distanceTo(point)>=4800 ||
        pin.cloudString("city").isNullOrBlank() || pin.cloudString("source").isNullOrBlank() ||
        pin.cloudString("kind") in setOf("hotel","parking","shop","restaurant","bus_stop","ticket") ||
        role=="VISITOR" && pin.cloudString("precision") !in setOf("forecourt","visitor_centre") ||
        pin.cloudBool("pedestrianOnly")==true && route.cloudString("mode")!="walk")return null
    val row=visit ?: return null
    val district=source.cloudString("district")?.removeSuffix("区")
    val other=pin.cloudString("district")?.removeSuffix("区")
    if(!district.isNullOrBlank() && !other.isNullOrBlank() && district!=other)return null
    val listed=(row.cloudList("access")+listOfNotNull(row[if(leaving)"entryPoint" else "exitPoint"])).any{candidate->
        candidate is JsonObject && candidate.cloudString("id")==pin.cloudString("id") &&
            candidate.pointGeo()==geo && candidate.cloudString("provider")==pin.cloudString("provider") &&
            candidate.cloudString("name")==name
    }
    if(!listed && pin.cloudString("parentId")!=owner && (site.length<2 ||
        !door && !(role=="VISITOR" && suffix!=null && (pin.cloudString("precision")=="forecourt" ||
            Regex("游客(服务|接待|咨询)?中心|游客服务站|访客中心|案内所|VisitorCent(er|re)",RegexOption.IGNORE_CASE).matches(suffix)))))return null
    val side=if(leaving)"exit" else "entry"
    return copy(visit=JsonObject(row+mapOf(side+"Point" to pin,side+"Name" to JsonPrimitive(name),
        side+"Reference" to JsonPrimitive(true))))
}

private val wireModes=mapOf("步行" to "walk","骑行" to "bike","驾车" to "drive","打车" to "taxi","公交" to "transit")
private val timeSensitive=setOf("公交","驾车","打车")
private val minuteClock=DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mmXXX",Locale.ROOT)

internal data class SegmentWindow(val at:OffsetDateTime?)
internal data class SegmentView(
    val link:SegmentLink,val window:SegmentWindow,val known:Map<String,CloudApproach>,val current:CloudApproach?
)
internal data class SegmentPlan(val job:CloudJob,val view:SegmentView)

internal fun CloudJob.permitsSegment(now:Long=System.currentTimeMillis()):Boolean =
    confirmedFinal && !legacy && !localOnly && !userCopy && !requiresAction && accepted && version>0 &&
        search && routes && command==null && !replacingDraft && decision!="已撤销" &&
        now-maxOf(if(updated in 1..9_999_999_999L)updated*1000L else updated,created)<CLOUD_TTL_MILLIS

internal fun CloudJob.segmentRequest(view:SegmentView,mode:String,refresh:Boolean):CloudRequest {
    require(permitsSegment() && view.link.allows(mode))
    val bytes=buildJsonObject{
        put("version",version)
        put("digest",requireNotNull(brief).digest)
        put("legId",view.link.id)
        if(view.link.repairableAccess)put("resolveAccess",true)
        put("mode",wireModes.getValue(mode))
        put("refresh",refresh)
        put("departureAt",view.window.at?.format(minuteClock))
    }.toString().encodeToByteArray()
    return CloudRequest("POST",remotePath()+"/segment",bytes,UUID.randomUUID().toString())
}

/** Keep queries available for a schematic result if both actual gates and
 * their containing visits were independently verified. Never infer an entry
 * from a private pin, a duplicate name or an arbitrary pair of coordinates. */
internal fun JsonObject.segmentLink(
    prior:CloudWaypoint, next:CloudWaypoint, original:CloudApproach?
):SegmentLink? {
    val id=cloudString("legId")?.takeIf(legIdPattern::matches) ?: return null
    val mode=wireModes.entries.singleOrNull{it.value==cloudString("mode")}?.key ?: return null
    val zone=cloudString("timezoneId")?.takeIf{runCatching{ZoneId.of(it)}.isSuccess} ?: return null
    val a=prior.visit ?: return null
    val b=next.visit ?: return null
    if(a.visitStamp()==null || b.visitStamp()==null || a.visitStamp()==b.visitStamp() ||
        a.cloudString("id")!=cloudString("previousId") || b.cloudString("id")!=cloudString("nextId"))return null
    val start=boundary(prior,true) ?: return null
    val end=boundary(next,false) ?: return null
    if(start.second==end.second || cloudString("code")=="interchange")return null
    if(original==null && cloudString("status")=="routed")return null
    val stamp=original?.proof?.stamp ?: planDigest()
    return SegmentLink(id,stamp,mode,zone,prior,next,start,end,original)
}

internal fun matchesVisits(
    before:ItemEntity,row:ItemEntity,prior:CloudWaypoint,next:CloudWaypoint,stamp:String?
):Boolean {
    if(before.status==ItemStatus.SKIPPED || row.status==ItemStatus.SKIPPED ||
        before.dayId==null || before.dayId!=row.dayId || before.tripId!=row.tripId || before.id==row.id ||
        before.routeTitle()!=prior.title || before.latitude!=prior.point.latitude || before.longitude!=prior.point.longitude ||
        row.routeTitle()!=next.title || before.unconfirmedCloudPlace())return false
    if(stamp!=null){
        val sources=row.stationSources() ?: return false
        val start=before.stationSources() ?: return false
        if(sources.edited || start.edited || before.datum!="WGS84" ||
            stamp!=sources.incomingReceipt || sources.cloudVisit!=next.visit?.visitStamp() ||
            start.cloudVisit!=prior.visit?.visitStamp())return false
    }
    if(row.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)){
        val p=row.cloudBoardingPoint() ?: return false
        return p.latitude==next.point.latitude && p.longitude==next.point.longitude
    }
    return (stamp==null || row.datum=="WGS84") && !row.unconfirmedCloudPlace() &&
        row.latitude==next.point.latitude && row.longitude==next.point.longitude
}

/** A bounded secondary cache per encrypted result. The signed-off plan bytes
 * and the undoable local trip are deliberately never replaced by comparisons. */
internal fun segmentPackets(cached:List<JsonObject>,next:JsonObject):List<JsonObject>{
    val seen=mutableSetOf<Triple<String,String,String?>>()
    var bytes=2
    return (listOf(next)+cached).asSequence().filter{record->
        val route=record["route"] as? JsonObject ?: return@filter false
        val id=route.cloudString("legId") ?: return@filter false
        val mode=route.cloudString("mode") ?: return@filter false
        val start=route.cloudString("departureAt").takeIf{mode in setOf("transit","drive","taxi")}
        // Keep the signed responses intact. A taxi reply based on driving
        // and an actual taxi offer carry different, reusable evidence.
        val family=if(mode=="taxi" && route.cloudString("basedOn")=="drive")"taxi-drive" else mode
        if(!seen.add(Triple(id,family,start)))return@filter false
        val size=record.toString().encodeToByteArray().size+1
        if(bytes+size>6*1024*1024)return@filter false
        bytes+=size
        true
    }.take(48).toList()
}

internal fun decodeSegments(job:CloudJob,links:Collection<SegmentLink>,packets:List<JsonObject>):Map<String,List<CloudApproach>>{
    if(packets.isEmpty())return emptyMap()
    val byId=links.associateBy{it.id}
    return packets.asReversed().mapNotNull{packet->
        val id=(packet["route"] as? JsonObject)?.cloudString("legId") ?: return@mapNotNull null
        val link=byId[id] ?: return@mapNotNull null
        runCatching{link.decode(job,packet)}.getOrNull()
    }.groupBy{requireNotNull(it.proof).anchor}
}
