package com.example.tripexecutor.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.example.tripexecutor.domain.safeText
import java.time.LocalDate

internal val atlasAreaRoles=setOf("AREA","STREET","PEAK","SUBJECT","BUILDING","STREET_POINT")
internal const val BUILDING_ARRIVAL_NOTE="楼宇接驳点，楼内位置请现场核对"
internal const val STREET_CORNER_NOTE="街口参考点，请沿人行道前往，商户入口需现场核对"

/** An operator's published sequence need not have any licensed map points.
 * It can survive a backup but cannot create navigation coordinates or times. */
@Serializable
data class SiteGuideStep(val name:String,val mode:String,val note:String){
    internal fun valid()=name.isNotBlank() && name.length<=120 && note.length<=260 &&
        mode in setOf("shuttle","walk","visit","optional") && safeText(name) && safeText(note)
}

@Serializable
data class SiteGuide(val station:String,val city:String?,val steps:List<SiteGuideStep>,val url:String,
                     val source:String,val reviewed:String?,val reason:String){
    internal fun valid()=station.isNotBlank() && safeText(station) && (city==null || safeText(city)) &&
        steps.size in 2..48 && steps.all{it.valid()} && publicSourceHost(url)!=null &&
        source.length<=150 && safeText(source) && reason.length<=300 && safeText(reason) &&
        (reviewed==null || runCatching{LocalDate.parse(reviewed).year in 1..9999}.getOrDefault(false))
    internal fun matches(title:String,town:String?)=title==station && city==town && valid()
}

/** The main map pin of a ticket is the drop-off. Bind its independent
 * boarding point to both printed endpoints and the unedited ticket. */
@Serializable
data class DeparturePoint(
    val latitude:Double,val longitude:Double,val name:String,val station:String,
    val city:String?,val dropoff:String?,val arrivalLat:Double?,val arrivalLon:Double?,
    val arrivalCity:String?=null
){
    internal fun valid()=latitude in -85.0..85.0 && longitude in -180.0..180.0 &&
        (latitude!=0.0 || longitude!=0.0) && name.isNotBlank() && station.isNotBlank() &&
        (arrivalLat==null && arrivalLon==null || arrivalLat!=null && arrivalLon!=null &&
            arrivalLat in -85.0..85.0 && arrivalLon in -180.0..180.0)
    internal fun matches(type:ItemType,title:String,town:String?,boarding:String?,arrival:String?,
                         lat:Double?,lon:Double?)=type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT) &&
        name==boarding && station==title && city==town && dropoff==arrival &&
        arrivalLat==lat && arrivalLon==lon && valid()
}

/** This is a restriction on an existing map pin. It cannot supply a pin or
 * grant access to navigation when an old trip or a backup is opened. */
@Serializable
internal data class AreaPoint(val latitude:Double,val longitude:Double,val role:String){
    fun valid()=latitude in -85.0..85.0 && longitude in -180.0..180.0 &&
        (latitude!=0.0 || longitude!=0.0) && role in atlasAreaRoles
}

/**
 * A citation stays attached to the adopted stop, even if the draft, cache or
 * conversation is deleted. Dates and lifetimes are never rebased on import.
 * A previous stop's identity is useful only for a direct walk. Its ID would
 * not survive a trip copy. Nothing here is a lookup key or a booking state.
 */
@Serializable
internal data class StationSources(
    val entries:List<TravelEvidence>,
    val previousName:String?=null,
    val previousCity:String?=null,
    val restored:Boolean=false,
    val edited:Boolean=false,
    val version:Int=1,
    val areaPoint:AreaPoint?=null,
    val pendingName:String?=null,
    val pendingCity:String?=null,
    val departure:DeparturePoint?=null,
    val guide:SiteGuide?=null,
    val cloudVisit:String?=null,
    val incomingReceipt:String?=null,
    val connectionClock:ConnectionClock?=null,
    val reviewedOrigin:String?=null,
    val displayName:StationLabel?=null,
    val departureShift:DepartureShift?=null,
    val onSite:VisitNotes?=null
) {
    fun stored():String=Json.encodeToString(this)

    fun withoutLeg():String?=if(entries.isEmpty() && areaPoint==null && pendingName.isNullOrBlank() &&
        departure==null && guide==null && cloudVisit==null && displayName==null && onSite==null)null
        else copy(incomingReceipt=null,connectionClock=null,reviewedOrigin=null,departureShift=null).stored()

    companion object {
        fun decode(value:String):StationSources {
            // Keep a single Room row well inside Android's cursor window,
            // including when a backup supplies the JSON rather than the app.
            require(value.length<=MAX_BYTES && value.encodeToByteArray().size<=MAX_BYTES)
            val result=Json.decodeFromString<StationSources>(value)
            require(result.version==1 && result.entries.all{it.valid()} &&
                (result.entries.isNotEmpty() || result.areaPoint!=null || !result.pendingName.isNullOrBlank() ||
                    result.departure!=null || result.guide!=null || result.cloudVisit!=null || result.reviewedOrigin!=null || result.displayName!=null || result.departureShift!=null || result.onSite!=null) &&
                result.onSite?.valid()!=false &&
                result.departureShift?.let{hash.matches(it.origin) && it.minutes in 1..1440}!=false &&
                result.displayName?.valid()!=false &&
                result.reviewedOrigin?.matches(hash)!=false && result.guide?.valid()!=false &&
                result.departure?.valid()!=false && result.cloudVisit?.matches(hash)!=false &&
                (result.incomingReceipt==null || result.cloudVisit!=null && result.incomingReceipt.matches(hash)) &&
                (result.connectionClock==null || result.incomingReceipt!=null && result.connectionClock.valid()) &&
                result.areaPoint?.valid()!=false && (result.pendingName==null || result.areaPoint==null))
            return result
        }

        // A single citation is at most a few KiB. This bound is on the
        // serialized item, never the number of topics, tools or searches.
        private val hash=Regex("[0-9a-f]{64}")
        private const val MAX_BYTES=768*1024

        fun forStop(item:ParsedItem,source:String?,previous:ParsedItem?,city:String?):String? {
            val entries=item.evidence.filter{it.valid()}.distinct()
            val area=item.atlasPoint?.takeIf{it.datum=="WGS84" && it.role in atlasAreaRoles && it.forRow(item,city)}
                ?.let{AreaPoint(it.latitude,it.longitude,it.role)}
            val name=item.title.trim().takeIf{item.pendingPlace && item.atlasPoint==null && it.isNotEmpty()}
            val arrival=item.atlasPoint?.takeIf{it.forRow(item,city)}
            val departure=item.departurePoint?.takeIf{it.matches(item.type,item.title,item.city ?: city,
                item.boarding,item.dropoff,arrival?.latitude,arrival?.longitude)}
            val guide=item.siteGuide?.takeIf{name==null && it.matches(item.title,item.city ?: city)}
            val visitNotes=item.onSite?.takeIf{name==null && !item.alternative && !item.pendingPlace &&
                it.matches(item.title,item.city ?: city,item.address,item.type)}
            val visit=item.cloudVisit?.takeIf{it.matches(hash) && (arrival!=null || departure!=null)}
            val leg=item.incomingReceipt?.takeIf{visit!=null && it.matches(hash)}
            if(entries.isEmpty() && area==null && name==null && departure==null && guide==null && visit==null &&
                visitNotes==null)return null
            val linked=item.type!=ItemType.TRANSIT && item.type!=ItemType.TRANSPORT && entries.any{it.fromPlace!=null}
            val origin=previous?.takeIf{linked}
            val encoded=StationSources(entries,origin?.title?.trim(),origin?.let{it.city ?: city},
                restored=source!=ParserType.ALONG.name,areaPoint=area,pendingName=name,
                pendingCity=(item.city ?: city).takeIf{name!=null},departure=departure,guide=guide,
                cloudVisit=visit,incomingReceipt=leg,onSite=visitNotes,
                connectionClock=item.connectionClock?.takeIf{leg!=null && it.valid()}).stored()
            require(encoded.encodeToByteArray().size<=MAX_BYTES){"此站资料过大，请分开保存"}
            return encoded
        }
    }
}

/** A local name for the same pinned visit. Never use it to match an
 * unrelated request for a new place, even after an import or undo. */
@Serializable
internal data class StationLabel(val place:String,val shown:String){
    fun valid()=place!=shown && listOf(place,shown).all{it.isNotBlank() && it.length<=240 && safeText(it)}
}

internal fun routeTitle(title:String,evidence:String?):String{
    if(evidence?.contains("\"displayName\"")!=true)return title
    val alias=runCatching{StationSources.decode(evidence).displayName}.getOrNull()
    return alias?.place?.takeIf{alias.shown==title} ?: title
}
internal fun ItemEntity.routeTitle()=routeTitle(title,travelEvidence)

internal fun ItemEntity.stationSources()=travelEvidence?.let{value->
    runCatching{StationSources.decode(value)}.getOrNull()
}

internal fun ItemEntity.operatorGuide():SiteGuide? {
    if(travelEvidence?.contains("\"guide\"")!=true || type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY))return null
    return stationSources()?.guide?.takeIf{it.matches(routeTitle(),city)}
}

internal fun ItemEntity.cloudAreaMarker():Boolean {
    if(latitude==null || longitude==null || datum!="WGS84" ||
        sourceType?.substringBefore("｜")?.trim()=="手动落点")return false
    val area=stationSources()?.areaPoint ?: return false
    return area.latitude==latitude && area.longitude==longitude
}

internal fun ItemEntity.cloudAnchorNote():String? {
    if(latitude==null || longitude==null || datum!="WGS84" ||
        sourceType?.substringBefore("｜")?.trim()=="手动落点" ||
        travelEvidence?.contains("\"BUILDING\"")!=true && travelEvidence?.contains("\"STREET_POINT\"")!=true)return null
    val area=stationSources()?.areaPoint ?: return null
    if(area.latitude!=latitude || area.longitude!=longitude)return null
    return when(area.role){
        "BUILDING"->BUILDING_ARRIVAL_NOTE
        "STREET_POINT"->STREET_CORNER_NOTE
        else->null
    }
}
internal fun ItemEntity.cloudBuildingAnchor()=cloudAnchorNote()==BUILDING_ARRIVAL_NOTE
internal fun ItemEntity.cloudStreetCorner()=cloudAnchorNote()==STREET_CORNER_NOTE
internal fun ItemEntity.cloudApproximateAnchor()=cloudAnchorNote()!=null

internal fun ItemEntity.unconfirmedCloudPlace():Boolean {
    if(latitude!=null || longitude!=null || travelEvidence?.contains("\"pendingName\"")!=true)return false
    val pending=stationSources() ?: return false
    return pending.pendingName==routeTitle() && pending.pendingCity==city
}

internal fun ItemEntity.cloudBoardingPoint():DeparturePoint? {
    if(boarding==null || sourceType?.substringBefore("｜")?.trim()!=ParserType.ALONG.name ||
        travelEvidence?.contains("\"departure\"")!=true)return null
    val receipt=stationSources()?.takeUnless{it.restored} ?: return null
    return receipt.departure?.takeIf{it.matches(type,routeTitle(),city,boarding,dropoff,latitude,longitude)}
}

internal fun ItemEntity.importedSources():String?=travelEvidence?.let{value->
    StationSources.decode(value).copy(restored=true).stored()
}
