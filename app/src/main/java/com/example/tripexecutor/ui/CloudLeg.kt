package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.serialization.json.*
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max

/** Kept in the encrypted receipt, never in the global endpoint-only road cache.
 * A commute can have another set of stops twenty minutes later. */
internal data class LegPart(
    val mode:String, val metres:Int?, val seconds:Int?, val line:String?, val on:String?,
    val off:String?, val direction:String?, val stops:Int?, val shape:List<GeoPoint>,
    val entrance:String?=null, val exit:String?=null, val first:String?=null, val last:String?=null
)

internal val LegPart.vehicleName:String get()=line ?: when(mode){
    "bus"->"公交"
    "metro"->"地铁"
    else->"公共交通"
}

internal data class LegProof(
    val id:String, val stamp:String, val validUntil:Long, val seconds:Int,
    val origin:String, val destination:String, val parts:List<LegPart>,
    val walking:Int?, val departure:OffsetDateTime?, val arrival:OffsetDateTime?,
    val latest:OffsetDateTime?, val reserve:Int, val safety:Int, val night:Boolean,
    val deadline:Boolean, val reference:String?, val zone:String,
    val dated:Boolean=false, val carTime:Boolean=false, val taxi:TaxiReference?=null,
    val anchor:String=stamp, val originMeeting:Boolean=false, val destinationMeeting:Boolean=false,
    val stationMeal:Boolean=false, val transitFare:Int?=null
) {
    val rides get()=parts.filter{it.mode!="walk"}
    val transfer get()=rides.joinToString(" → "){it.vehicleName}
    val short get()=if(parts.isNotEmpty())listOfNotNull(transfer,walking?.let{"步行"+legDistanceText(it).replace(" ","")}).joinToString(" · ")
        else "$originLabel → $destinationLabel"
    val originLabel get()=if(originMeeting)"$origin（集合点）" else origin
    val destinationLabel get()=if(destinationMeeting)"$destination（集合点）" else destination
    val meetingNote get()=when{
        stationMeal -> "只定位到车站集合点，餐厅尚未选定，请另留站内步行和用餐时间。"
        originMeeting || destinationMeeting -> "接驳按集合点估算，实际出入口请另行确认，园内步行另留时间。"
        else -> null
    }
    val fareText get()=transitFare?.takeIf{parts.isNotEmpty()}?.let{
        java.math.BigDecimal.valueOf(it.toLong(),2).stripTrailingZeros().toPlainString()+" 元"
    }
    val transferText get()=when(rides.size){0->"换乘待核";1->"直达";else->"换乘 "+(rides.size-1)+" 次"}
    val partial get()=parts.any{it.shape.isEmpty()}
    fun expired(now:Long)=now>=validUntil
}

internal data class TaxiReference(
    val metres:Int?,val seconds:Int?,val prices:List<String>,
    val source:String,val checkedAt:Long,val validUntil:Long
){
    fun fresh(now:Long)=now in checkedAt until validUntil
    val duration get()=seconds?.let{(it+59)/60}
    val note get()=prices.takeIf{it.isNotEmpty()}?.joinToString(" · ")
}

private val clockTime=Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
private val ratePeriod=Regex("(?:白天|夜间|日间|夜晚)(?:[(（][0-2][0-9]:[0-5][0-9]-[0-2][0-9]:[0-5][0-9][)）])?")

internal fun JsonObject.taxiDetails(a:GeoPoint,b:GeoPoint):TaxiReference? {
    val info=this["taxiEstimate"] as? JsonObject ?: return null
    val supplier=cloudString("provider") ?: return null
    val provider=info.cloudString("provider") ?: supplier
    if(provider !in setOf("amap","baidu_map"))return null
    val source=company[provider] ?: return null
    val cross=provider!=supplier
    if(cross && (provider!="baidu_map" || cloudString("mode")!="taxi" ||
            cloudString("basedOn")!="drive" || cloudString("evidence")!="driving_estimate"))return null
    val checked=if(cross || "checkedAt" in info)info.stamp() else stamp()
    val until=if(cross || "validUntil" in info)info.stamp("validUntil")
        else minOf(stamp("validUntil"),checked+900_000L)
    if(checked<=0 || until-checked !in 1..900_000L)return null
    if(info.cloudString("currency")!="CNY")return null
    val prices=info.cloudList("fares").take(3).mapNotNull{
        val row=it as? JsonObject ?: return@mapNotNull null
        val fen=row.positive("minor",5_000_000) ?: return@mapNotNull null
        val label=row.label("period")?.takeIf(ratePeriod::matches) ?: ""
        label+"约 "+java.math.BigDecimal.valueOf(fen.toLong(),2).stripTrailingZeros().toPlainString()+" 元"
    }.distinct()
    val m=info.positive("distanceM",500_000)
    val seconds=info.positive("durationSeconds",86_400)
    val direct=a.distanceTo(b)
    if("distanceM" in info && (m==null || m+max(40.0,m*.15)<direct || m>max(4000.0,direct*12) ||
            seconds!=null && m>65L*seconds))return null
    if(provider=="baidu_map" && m!=null && seconds!=null){
        if(cross)return null
        return TaxiReference(m,seconds,prices,source,checked,until)
    }
    return if(prices.isNotEmpty())TaxiReference(null,null,prices,source,checked,until) else null
}

internal val legIdPattern=Regex("leg_[0-9a-f]{22}")
private val providerDatum=mapOf("amap" to "GCJ02","baidu_map" to "BD09","tencent_map" to "GCJ02",
    "geoapify" to "WGS84","heigit_ors" to "WGS84","atlas" to "WGS84")
private val company=mapOf("amap" to "高德地图","baidu_map" to "百度地图","tencent_map" to "腾讯位置服务",
    "geoapify" to "Geoapify · © OpenStreetMap contributors",
    "heigit_ors" to "openrouteservice · © OpenStreetMap contributors","atlas" to "云端 OSM")

internal fun JsonObject.visitStamp()=cloudString("id")?.takeIf{it.length in 1..120}
    ?.let{("along-visit/"+it).encodeToByteArray().fingerprint()}

private fun JsonObject.label(key:String)=cloudString(key)?.takeIf{
    it.length in 1..120 && it.isNotBlank() && it.none(Char::isISOControl) &&
        it.cloudMessage()==it && "://" !in it && '<' !in it && '>' !in it &&
        !forbiddenCredential.containsMatchIn(it)
}

private fun JsonObject.positive(key:String,cap:Int)=cloudLong(key)?.takeIf{it in 1..cap.toLong()}?.toInt()

private fun JsonObject.dateTime(key:String):OffsetDateTime?=cloudString(key)?.takeIf{it.length<=40}
    ?.let{runCatching{OffsetDateTime.parse(it)}.getOrNull()}

private val forecourtSuffix=Regex("(?:[东南西北]门?|站前|门前|入口|出口|前|中心)?广场")
private val visitorCentre=Regex("游客(服务|接待|咨询)?中心|游客服务站|访客中心|案内所|Visitor ?Cent(er|re)",RegexOption.IGNORE_CASE)
private val namedAccess=Regex("门|門|入口|出口|[A-Z][0-9]?口|Gate|Entrance|Exit",RegexOption.IGNORE_CASE)
private fun String.meetingName()=filterNot{it.isWhitespace() || it=='-' || it=='·'}

private val stationTitle=Regex(".{2,40}[站駅]")
private val stationKinds=setOf("station","railway_station","train_station","metro_station")
internal val CloudWaypoint.stationMeal:Boolean get(){
    val row=visit ?: return false
    if(!source.stationMeeting() || row.cloudString("type")!="FOOD")return false
    val name=source.cloudString("name")?.trim() ?: return false
    return stationTitle.matches(name) && name==row.cloudString("title")?.trim() &&
        source.cloudString("role")=="STATION" && source.cloudString("kind") in stationKinds &&
        source.cloudString("confidence")=="high" && !source.cloudString("city").isNullOrBlank() &&
        listOf("address","entryName","exitName").all{row.cloudString(it).isNullOrBlank()}
}

internal fun CloudWaypoint.meeting(leaving:Boolean):Boolean {
    if(stationMeal)return true
    val row=visit ?: return false
    if(leaving && row["arrivalPoint"]==source)return false
    val field=if(leaving)"exit" else "entry"
    val gate=row[field+"Point"] as? JsonObject ?: return false
    return row[field+"Reference"]==JsonPrimitive(true) && row.containsKey(field+"Name") &&
        gate.cloudString("role")=="VISITOR" && gate.cloudString("precision") in setOf("visitor_centre","forecourt")
}

/** Match the complete name before a forecourt suffix. Proximity alone
 * cannot distinguish a neighbouring plaza or another branch. */
private fun JsonObject.forecourt(place:CloudWaypoint,field:String,pin:GeoPoint,copy:JsonObject):Boolean {
    val core=place.source
    if(core.cloudString("role") !in setOf("AREA","SUBJECT","STATION") || core.cloudString("confidence")!="high")
        return false
    val title=core.label("name")?.meetingName() ?: return false
    val full=label("name")?.meetingName() ?: return false
    if(title.length<2 || !full.startsWith(title) || !forecourtSuffix.matches(full.drop(title.length)) ||
        place.visit?.label(field+"Name")?.meetingName()!=full || cloudString("kind")!="visitor" ||
        cloudString("city")?.removeSuffix("市")!=core.cloudString("city")?.removeSuffix("市") ||
        pin.distanceTo(place.point)>905.0)return false
    val district=cloudString("district")?.trim()
    val primary=core.cloudString("district")?.trim()
    if(!district.isNullOrEmpty() && !primary.isNullOrEmpty() && primary!=district)return false
    return listOf("precision","kind","provider","city","district","parentId").all{get(it)==copy[it]}
}

private val nativeStreetWay=Regex("w[1-9][0-9]{0,17}")
private val nativeStreetNode=Regex("n[1-9][0-9]{0,17}")
private const val nativeStreetSource="© OpenStreetMap contributors · ODbL 1.0"

internal fun CloudWaypoint.streetNode(leaving:Boolean):JsonObject? {
    val row=visit ?: return null
    if(leaving && row["arrivalPoint"]==source)return null
    return (row[if(leaving)"exitPoint" else "entryPoint"] as? JsonObject)
        ?.takeIf{it.cloudString("precision")=="street_node"}
}

/** A provider may use one verified OSM node of a disconnected street.
 * It proves neither a shop door nor a pickup location. Keep the host way
 * as the visit's own coordinate and accept only the signed walking edge. */
private fun JsonObject.walkingNode(
    place:CloudWaypoint,leaving:Boolean,field:String,pin:GeoPoint,copy:JsonObject
):Boolean {
    val row=place.visit ?: return false
    val node=place.streetNode(leaving) ?: return false
    val core=place.source
    val id=node.cloudString("id")?.takeIf(nativeStreetNode::matches) ?: return false
    val owner=core.cloudString("id")?.takeIf(nativeStreetWay::matches) ?: return false
    val street=core.label("name") ?: return false
    val other=get(if(leaving)"destination" else "origin") as? JsonObject ?: return false
    val opposite=other.pointGeo() ?: return false
    if(cloudString("mode")!="walk" || containsKey("fromPoint") || containsKey("toPoint") ||
        !core.cloudString("city").sameReceiptArea(other.cloudString("city")) ||
        other.cloudString("id")==id || pin.distanceTo(opposite)<24.0 ||
        pin.distanceTo(place.point) !in 3.5..3005.0 || row["point"]!=core ||
        row[field+"Reference"]!=JsonPrimitive(true) || row.label(field+"Name")!=node.label("name") ||
        core.cloudString("role")!="STREET" || core.cloudString("kind")!="street" ||
        core.cloudString("precision")!="street" || core.cloudString("confidence")!="high" ||
        core.cloudString("url")!="https://www.openstreetmap.org/way/"+owner.drop(1) ||
        core.cloudString("district").isNullOrBlank() || core.cloudString("source")!=nativeStreetSource ||
        core.cloudString("provider")?.let{it!="atlas"}==true)return false
    return node.cloudString("role")=="STREET_POINT" && node.cloudString("kind")=="street_point" &&
        node["pedestrianOnly"]==JsonPrimitive(true) && !node.containsKey("interior") &&
        node.cloudString("name")==street+" · 步行路段" && node.cloudString("parentId")==owner &&
        node.cloudString("url")=="https://www.openstreetmap.org/node/"+id.drop(1) &&
        node.cloudString("source")==nativeStreetSource && node.cloudString("provider")?.let{it!="atlas"}!=true &&
        node["city"]==core["city"] && node["district"]==core["district"] &&
        (!copy.containsKey("pedestrianOnly") || copy["pedestrianOnly"]==JsonPrimitive(true)) &&
        listOf("source","url","provider","kind","precision","parentId","city","district").all{copy[it]==node[it]}
}

/** Return only an explicitly bound entrance, exit or meeting point. Never snap a missing
 * gate to the venue centre, the nearest neighbour or another visit. */
internal fun JsonObject.boundary(place:CloudWaypoint,leaving:Boolean):Pair<String,GeoPoint>? {
    val row=place.visit ?: return null
    val field=if(leaving)"exit" else "entry"
    val ticketEnd=leaving && row["arrivalPoint"]==place.source
    val gate=if(!ticketEnd && row.containsKey(field+"Name"))row[field+"Point"] as? JsonObject ?: return null else null
    val endpoint=gate ?: place.source
    val pin=endpoint.pointGeo() ?: return null
    val name=endpoint.label("name") ?: return null
    val id=endpoint.cloudString("id")?.takeIf{it.isNotBlank()} ?: return null
    val fieldId=if(leaving)"fromPointId" else "toPointId"
    if((cloudString("status")=="routed" || containsKey(fieldId)) && id!=cloudString(fieldId))return null
    val copy=get(if(leaving)"origin" else "destination") as? JsonObject ?: return null
    if(copy.cloudString("id")!=id || copy.pointGeo()!=pin || copy.cloudString("name")!=name ||
        copy.cloudString("role")!=endpoint.cloudString("role") || copy.cloudString("source").isNullOrBlank())return null
    if(place.source.stationMeeting() || endpoint.stationMeeting() || copy.stationMeeting()){
        // The station is the only known meeting area. A gate, a shop or a
        // differently labelled copy cannot stand in for a confirmed stop.
        if(!place.stationMeal || gate!=null || listOf("precision","kind","provider","city","district","confidence")
                .any{copy[it]!=place.source[it]})return null
    }
    if(place.streetNode(leaving)!=null || endpoint.cloudString("precision")=="street_node" || copy.cloudString("precision")=="street_node" ||
        gate?.cloudString("role")=="STREET_POINT"){
        if(gate==null || !walkingNode(place,leaving,field,pin,copy))return null
        return name to pin
    }
    val forecourt=gate?.cloudString("precision")=="forecourt"
    if(copy.cloudString("precision")=="forecourt" && !forecourt)return null
    if(forecourt && (id==place.source.cloudString("id") || !place.meeting(leaving)))return null
    if(gate!=null && id!=place.source.cloudString("id")){
        val role=gate.cloudString("role")
        val owner=place.source.cloudString("id") ?: return null
        if(!leaving && role=="EXIT" || role in setOf("TICKET","BRANCH","PARKING","AREA","STREET"))return null
        if(role=="VISITOR"){
            if(!place.meeting(leaving))return null
            if(forecourt){
                if(!gate.forecourt(place,field,pin,copy))return null
            }else if(!visitorCentre.containsMatchIn(name))return null
        }else if(role !in setOf("ENTRANCE","EXIT","GATE") && !namedAccess.containsMatchIn(name))return null
        if(gate.cloudString("provider")==place.source.cloudString("provider") &&
            gate.cloudString("parentId")?.let{it!=owner}==true)return null
        if(!gate.cloudString("city").sameReceiptArea(place.source.cloudString("city")))return null
        val country=gate.cloudString("country")
        val ownerCountry=place.source.cloudString("country")
        if(!country.isNullOrBlank() && !ownerCountry.isNullOrBlank() && !country.equals(ownerCountry,true))return null
        if(pin.distanceTo(place.point)>(if(place.source.cloudString("role")=="STATION")1700 else 4800))return null
    }else if(pin!=place.point)return null
    return name to pin
}

/** Only a quoted full itinerary total in fen is admissible. An absent
 * or invalid optional fare never invalidates the verified directions. */
internal fun JsonObject.transitPrice():Int? {
    if(cloudString("status")!="routed" || cloudString("mode")!="transit" ||
        cloudString("evidence")!="transit_reference")return null
    val basis=when(cloudString("provider")){
        "baidu_map" -> "query_time"
        "amap" -> "departure_filter"
        else -> return null
    }
    if(cloudString("timeBasis")!=basis)return null
    val price=get("transitFare") as? JsonObject ?: return null
    if(price.cloudString("currency")!="CNY")return null
    val minor=price["minor"] as? JsonPrimitive ?: return null
    return minor.takeUnless{it.isString}?.intOrNull?.takeIf{it in 1..5_000_000}
}

private fun JsonObject.transferParts(a:GeoPoint,b:GeoPoint,distance:Int):List<LegPart>? {
    val raw=cloudList("segments")
    if(raw.isEmpty() && ("segments" !in this || this["segments"] is JsonArray) &&
        cloudString("provider") in setOf("amap","baidu_map") && cloudList("geometry").isEmpty())return emptyList()
    if(raw.size !in 1..32 || raw.sumOf{(it as? JsonObject)?.cloudList("geometry")?.size ?: 0}>18_000)return null
    val parts=raw.mapIndexed{i,p->
        val step=p as? JsonObject ?: return null
        val type=step.cloudString("mode")?.takeIf{it in setOf("walk","metro","bus")} ?: return null
        val metres=step.positive("distanceM",distance)
        val seconds=step.positive("durationSeconds",172800)
        val line=step.label("line")
        val on=step.label("boarding")
        val off=step.label("alighting")
        if(type=="walk" && metres==null || type!="walk" &&
            ("line" in step && line==null || "boarding" in step && on==null || "alighting" in step && off==null))return null
        val shape=step.coordinates()
        if(shape.isNotEmpty()){
            if(i==0 && shape.first().distanceTo(a)>280 || i==raw.lastIndex && shape.last().distanceTo(b)>280)return null
            val length=shape.zipWithNext().sumOf{(x,y)->x.distanceTo(y)}
            if(length<1 || length>distance*1.4+80 || metres!=null && abs(length-metres)>max(80.0,metres*.4))return null
            if(shape.any{it.distanceTo(a)>distance*1.35+500})return null
        }
        LegPart(type,metres,seconds,line,on,off,step.label("direction"),step.positive("stops",500),shape,
            step.label("entrance"),step.label("exit"),step.label("firstAtStop")?.takeIf(clockTime::matches),
            step.label("lastAtStop")?.takeIf(clockTime::matches))
    }
    val transfers=parts.count{it.mode!="walk"}-1
    if(transfers<0 || "transfers" in this && cloudLong("transfers")!=transfers.toLong())return null
    if(parts.all{it.metres!=null} && abs(parts.sumOf{it.metres!!}-distance)>max(60.0,distance*.12))return null
    return parts
}

internal fun JsonObject.verifiedLeg(prior:CloudWaypoint,next:CloudWaypoint,
    startReference:GeoPoint?=null,endReference:GeoPoint?=null):CloudApproach? {
    if(cloudString("status")!="routed" || cloudString("crs")!="WGS84")return null
    val provider=cloudString("provider") ?: return null
    val source=company[provider] ?: return null
    if(cloudString("sourceCrs")!=providerDatum[provider])return null
    val id=cloudString("legId")?.takeIf(legIdPattern::matches) ?: return null
    val previous=prior.visit ?: return null
    val current=next.visit ?: return null
    if(previous.visitStamp()==null || current.visitStamp()==null || previous.visitStamp()==current.visitStamp() ||
        previous.cloudString("id")!=cloudString("previousId") || current.cloudString("id")!=cloudString("nextId"))return null
    val (fromLabel,fromPin)=boundary(prior,true) ?: return null
    val (toLabel,toPin)=boundary(next,false) ?: return null
    val adjusted=startReference!=null || endReference!=null
    if(adjusted && (provider!="atlas" || startReference==null || endReference==null))return null
    val a=startReference ?: fromPin
    val b=endReference ?: toPin
    val origin=if(a!=fromPin)(get("fromPoint") as? JsonObject)?.label("name") ?: return null else fromLabel
    val destination=if(b!=toPin)(get("toPoint") as? JsonObject)?.label("name") ?: return null else toLabel
    val metres=positive("distanceM",8_000_000) ?: return null
    val seconds=positive("durationSeconds",864000) ?: return null
    val minutes=positive("durationMinutes",14400) ?: return null
    val checked=stamp()
    val until=stamp("validUntil")
    if((seconds+59)/60!=minutes || checked<=0 || until-checked !in 1..86_400_000L ||
        a==b || a.distanceTo(b)>metres+max(40.0,.15*metres))return null
    val stamp=planDigest()
    val transit=cloudString("mode")=="transit"
    val parts=if(transit)transferParts(a,b,metres) ?: return null else emptyList()
    val dated=cloudString("timeBasis")=="departure_filter"
    val taxi=cloudString("mode")=="taxi"
    val car=taxi && cloudString("basedOn")=="drive" && cloudString("evidence")=="driving_estimate"
    // 7.0 labels every accepted road shape as OSM. A provider's new wire
    // field is usable only after validating this signed-off adjacent pair.
    // Never merge two shapes or change the receipt hashed above.
    val providerShape=containsKey("roadGeometry")
    if(providerShape && (containsKey("geometry") || provider=="atlas" ||
            !car && cloudString("mode") !in setOf("walk","drive","bike")))return null
    val offer=taxiDetails(a,b)
    val (road,line)=if(transit){
        if((!dated && cloudString("timeBasis")!="query_time") || cloudString("evidence")!="transit_reference")return null
        if(dated && (provider!="amap" || dateTime("requestedDeparture")==null ||
                dateTime("requestedDeparture")!=dateTime("departureAt")))return null
        val points=ArrayList<GeoPoint>()
        val breaks=mutableSetOf<Int>()
        for(part in parts)if(part.shape.isNotEmpty()){
            if(points.isNotEmpty())breaks.add(points.size)
            points.addAll(part.shape)
        }
        RoadKey(a,b,"公交") to RouteResult(points,minutes,metres,true,source,checked,breaks=breaks)
    }else if(taxi && !car){
        if(cloudString("evidence")!="taxi_estimate" || provider!="baidu_map" ||
            offer?.metres!=metres || offer.seconds!=seconds || cloudList("geometry").isNotEmpty())return null
        RoadKey(a,b,"打车") to RouteResult(emptyList(),minutes,metres,true,source,checked)
    }else{
        if(!car && cloudString("evidence")!="network_estimate")return null
        val shapeData=if(providerShape)JsonObject(this-"roadGeometry"+("geometry" to getValue("roadGeometry"))) else this
        val pathData=if(car)JsonObject(shapeData+("mode" to JsonPrimitive("drive"))) else shapeData
        val (key,path)=pathData.routed(a,b) ?: return null
        key.copy(mode=if(car)"打车" else key.mode) to path.copy(source=source)
    }
    val zone=cloudString("timezoneId")?.takeIf{runCatching{ZoneId.of(it)}.isSuccess} ?: return null
    val departure=dateTime("departureAt")
    val arrival=dateTime("arrivalAt")
    if(departure!=null && (arrival==null || departure.toInstant().plusSeconds(seconds.toLong())!=arrival.toInstant() ||
        departure.atZoneSameInstant(ZoneId.of(zone)).offset!=departure.offset))return null
    // A query-time response may include a wait until tomorrow's first service.
    // Never project that overnight wait onto an unrelated afternoon journey.
    if(transit && !dated && parts.isNotEmpty() && parts.all{it.seconds!=null}){
        val sum=parts.sumOf{requireNotNull(it.seconds)}
        if(seconds-sum>=max(5400,sum)){
            val start=departure ?: return null
            val queried=java.time.Instant.ofEpochMilli(checked).atOffset(start.offset)
            val diff=abs((start.hour-queried.hour)*60+start.minute-queried.minute)
            if(minOf(diff,1440-diff)>30)return null
        }
    }
    val proof=LegProof(id,stamp,until,seconds,origin,destination,parts,positive("walkingDistanceM",metres),
        departure,arrival,dateTime("latestDepartureAt"),positive("reserveMinutes",2880) ?: 0,
        positive("safetyMinutes",1440) ?: 0,cloudBool("nightCheck")==true,cloudBool("deadline")==true,
        cloudString("hint")?.cloudMessage(200),zone,dated,car,offer,
        originMeeting=prior.meeting(true),destinationMeeting=next.meeting(false),
        stationMeal=prior.stationMeal || next.stationMeal,transitFare=transitPrice())
    val references=listOfNotNull(prior.streetNode(true),next.streetNode(false)).map{node->
        RoadReference(node.cloudString("id") ?: return null,node.label("name") ?: return null,
            node.pointGeo() ?: return null,"street_node",node.cloudString("url"))
    }
    if(references.size>1)return null
    return CloudApproach(prior,next,road.copy(receipt=stamp),line,references,cloudString("advice")?.cloudMessage(200),
        null,emptyList(),cloudBool("avoidSteps")==true && !line.stairs,proof)
}

internal fun CloudApproach.matchesPair(before:ItemEntity,row:ItemEntity):Boolean {
    if(!matchesVisits(before,row,prior,next,proof?.anchor))return false
    if(proof!=null){
        if(row.arrival().isNotEmpty() && row.arrival().substringBefore(" ")!=key.mode)return false
        if(key.mode in setOf("公交","驾车","打车") && (before.startLocalTime!=prior.visit?.cloudString("startTime") ||
            before.durationMinutes!=prior.visit?.cloudLong("durationMinutes")?.toInt() ||
            (before.dateShift ?: 0)!=(prior.visit?.cloudLong("dateShift")?.toInt() ?: 0)))return false
    }
    return true
}

internal fun CloudApproach.evidence()=LegEvidence(key.mode,line.distanceMeters,line.durationMinutes,true,
    line.checkedAt,line.source,line.startOffset,line.endOffset,line.stairs,line.slopes)

/** Capture only enough provenance to reject stale transfer budgets when the
 * encrypted receipt has not yet been loaded (including cold launch). */
internal fun JsonObject.planningClock(row:JsonObject):ConnectionClock? {
    if(cloudString("status")!="routed" || cloudString("nextId")!=row.cloudString("id") ||
        cloudString("legId")?.matches(legIdPattern)!=true)return null
    val prior=cloudString("previousId")?.takeIf{it.length in 1..120} ?: return null
    val mode=when(cloudString("mode")){
        "walk"->"步行";"transit"->"公交";"bike"->"骑行";"taxi"->"打车";"drive"->"驾车"
        else->return null
    }
    val seconds=positive("durationSeconds",864000) ?: return null
    if((seconds+59)/60!=positive("durationMinutes",14400))return null
    val checked=stamp()
    val until=stamp("validUntil")
    val stamped=checked>0 && until-checked in 1..86_400_000L
    val metres=positive("distanceM",20_000_000)
    val walking=cloudLong("walkingDistanceM")?.takeIf{mode=="公交" && it in 0L..(metres ?: 20_000_000).toLong()}
    return ConnectionClock(mode,("along-visit/"+prior).encodeToByteArray().fingerprint(),
        dateTime("departureAt")?.toEpochSecond(),seconds,checked.takeIf{stamped},until.takeIf{stamped},
        metres,walking?.toInt(),streetOnly=listOf("fromPoint","toPoint").any{
            (get(it) as? JsonObject)?.cloudString("precision")=="street_frontage"
        }).takeIf{it.valid()}
}
