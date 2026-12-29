package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.serialization.json.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

internal data class CloudSource(val title:String,val url:String){
    val identity:String get(){
        val page=url.substringBefore('#')
        val filtered=page.substringAfter('?',"").split('&').filterNot{
            it.isBlank() || it.substringBefore('=').startsWith("utm_",true)
        }.joinToString("&")
        return page.substringBefore('?').trimEnd('/')+if(filtered.isEmpty())"" else "?"+filtered
    }
}
internal data class CloudResult(
    val brief:CloudBrief,val draft:StructuredItinerary?,val guide:String,
    val sources:List<CloudSource>,val changes:List<String>,val notices:List<String>,
    val plan:JsonObject,val usage:JsonObject?,val checkedSources:List<CloudSource> = emptyList(),
    val stationLinks:List<CloudSource> = emptyList(),
    val blocks:List<GuideBlock> = guide.cloudGuide(sources),
    val movedToPool:Set<String>?=null,
    val weather:List<WeatherSnapshot> = emptyList(),
    val reading:List<ReadingSubject> = emptyList()
)

internal fun JsonObject.cloudRows():List<JsonObject> =
    cloudList("days").flatMap{day->(day as? JsonObject)?.cloudList("items").orEmpty().filterIsInstance<JsonObject>()}

private fun JsonElement.canonical():JsonElement=when(this){
    is JsonObject->JsonObject(toSortedMap().mapValues{it.value.canonical()})
    is JsonArray->JsonArray(map{it.canonical()})
    else->this
}
internal fun JsonObject.planDigest()=canonical().toString().encodeToByteArray().fingerprint()

internal fun JsonObject.cloudDouble(name:String)=(this[name] as? JsonPrimitive)?.doubleOrNull?.takeIf{it.isFinite()}
internal fun JsonObject.cloudSource():CloudSource? {
    val url=cloudString("url") ?: return null
    val domain=publicSourceHost(url) ?: return null
    val title=cloudString("title")?.cloudMessage(230)?.takeIf{it.isNotBlank()} ?: domain
    return CloudSource(title,url)
}

private fun JsonObject.citation():TravelEvidence? {
    val source=cloudSource() ?: return null
    val fact=cloudString("fact")?.cloudMessage(960)?.takeIf{it.isNotBlank()} ?: return null
    val checked=cloudString("checked") ?: return null
    return TravelEvidence(topic=cloudString("topic")?.cloudMessage(46)?.ifBlank{null} ?: "公开资料",
        fact=fact,url=source.url,checked=checked,applicableDate=cloudString("applicableDate"),
        pageTitle=source.title,basis=cloudString("basis")?.cloudMessage(150),
        tentative=cloudBool("tentative") ?: true,
        expiresAt=cloudLong("expiresAt")?.let{if(it in 1..9_999_999_999L)it*1000 else it})
        .takeIf{it.valid()}
}

internal fun JsonObject.pointGeo():GeoPoint?=if(cloudString("confidence")=="high")wgsPoint() else null

internal fun JsonObject.wgsPoint():GeoPoint? {
    if(cloudString("crs")!="WGS84")return null
    val lat=cloudDouble("lat")?.takeIf{it in -85.0..85.0} ?: return null
    val lon=cloudDouble("lon")?.takeIf{it in -180.0..180.0} ?: return null
    if(lat==0.0 && lon==0.0)return null
    return GeoPoint(lat,lon)
}

/** Match complete Han localities in the two source scripts. Reuse the
 * offline gazetteer's character table only, never its punctuation, numeric
 * or partial-name search. No catalogue initialisation or network is needed. */
internal fun String?.sameReceiptArea(other:String?):Boolean {
    val a=this?.trim()?.removeSuffix("市")?.takeIf{it.isNotBlank()} ?: return false
    val b=other?.trim()?.removeSuffix("市")?.takeIf{it.isNotBlank()} ?: return false
    if(a==b)return true
    return a.length in 2..40 && a.length==b.length &&
        a.all{it in '一'..'\u9fff'} && b.all{it in '一'..'\u9fff'} && a.placeKey()==b.placeKey()
}

internal fun JsonObject.receiptPoint(row:ParsedItem,town:String?,owner:JsonObject?=null):AtlasPoint?{
    val point=pointGeo() ?: return null
    if(stationMeeting() && (row.type!=ItemType.FOOD || cloudString("role")!="STATION" ||
            cloudString("kind") !in setOf("station","railway_station","train_station","metro_station") ||
            cloudString("name")?.trim()!=row.title.trim() || !Regex(".{2,40}[站駅]").matches(row.title.trim()) ||
            (row.city ?: town).isNullOrBlank() || cloudString("city").isNullOrBlank()))return null
    val anchor=anchorRole()
    if(anchor!=null){
        val title=row.title.trim()
        val target=cloudString("anchorFor")?.trim()
        // Early 7.0 receipts used an explicit meal suffix only when the
        // restaurant had no separate name. This remains a building marker.
        val hotelMeal=anchor=="BUILDING" && row.type==ItemType.FOOD &&
            cloudString("role")=="BRANCH" && cloudString("kind")=="hotel" &&
            cloudString("name")?.trim()==title && target==title+" · 酒店内用餐" &&
            !cloudString("city").isNullOrBlank() && !(row.city ?: town).isNullOrBlank()
        if(target!=title && !hotelMeal || cloudString("anchorSourceUrl")?.let(::publicSourceHost)==null)return null
    }
    if(cloudString("id").isNullOrBlank() || (cloudString("name")?.cloudMessage()).isNullOrBlank() ||
        (cloudString("source")?.cloudMessage()).isNullOrBlank())return null
    val city=row.city ?: town
    val declared=cloudString("city")
    val nation=cloudString("country")?.trim()?.takeIf{it.length==2}
    val planned=(owner?.cloudString("countryCode") ?: owner?.cloudString("country"))?.trim()?.takeIf{it.length==2}
    if(nation!=null && planned!=null && !nation.equals(planned,true))return null
    if(!city.isNullOrBlank() && !declared.isNullOrBlank() && !city.sameReceiptArea(declared)){
        // Counties are frequently used as the itinerary's city. Accept an
        // exact district in this receipt only when the day agrees as well.
        val district=cloudString("district")?.trim()
        val sameDistrict=city.trim()==district || (!town.isNullOrBlank() && town.sameReceiptArea(declared) &&
            city.sameReceiptArea(district))
        if(!sameDistrict || !town.isNullOrBlank() && town.trim()!=district &&
            !town.sameReceiptArea(declared))return null
    }
    return AtlasPoint(point.latitude,point.longitude,"WGS84",row.title,city,row.address,
        anchor ?: cloudString("role").orEmpty())
}

/** Preserve actual suggested times when the service supplied a valid timed
 * walk. Untimed places remain an ordered list. No durations are fabricated. */
private fun JsonObject.beats(row:ParsedItem):List<Beat> {
    val start=row.startTime?.let{runCatching{LocalTime.parse(it)}.getOrNull()} ?: return emptyList()
    val minutes=row.durationMinutes ?: return emptyList()
    val nodes=cloudList("nodes")
    if(nodes.size !in 2..48 || row.alternative)return emptyList()
    var last=-1L
    return nodes.mapIndexed{index,value->
        val point=value as? JsonObject ?: return emptyList()
        val name=point.cloudString("name")?.cloudMessage(120)?.takeIf{it.isNotBlank()} ?: return emptyList()
        val offset=point.cloudLong("offsetMinutes") ?: point.cloudString("time")?.let{
            runCatching{ChronoUnit.MINUTES.between(start,LocalTime.parse(it))}.getOrNull()
        } ?: return emptyList()
        if(index==0 && offset!=0L || offset<=last || offset>=minutes)return emptyList()
        last=offset
        val action=listOfNotNull(name,point.cloudString("action")?.cloudMessage(200)?.ifBlank{null}).joinToString(" · ")
        Beat("cloud-"+index,start.plusMinutes(offset).format(DateTimeFormatter.ofPattern("HH:mm")),action,"云端建议")
    }
}

/** Suggestions are read independently of map receipts. Neither a coordinate
 * in model output nor a name in this list can create a navigation target. */
internal fun JsonObject.onSiteNotes(row:ParsedItem,town:String?):VisitNotes? {
    if(row.alternative || row.type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY))return null
    fun plain(value:JsonElement?,limit:Int)=(value as? JsonPrimitive)?.takeIf{it.isString}
        ?.content?.takeIf{it.isVisitText(limit)}
    fun steps():List<VisitTip>{
        val raw=this["visitSteps"] as? JsonArray ?: return emptyList()
        if(raw.size !in 2..8)return emptyList()
        return raw.map{part->
            val pair=(part as? JsonArray)?.takeIf{it.size==2} ?: return emptyList()
            VisitTip(plain(pair[0],48) ?: return emptyList(),plain(pair[1],120) ?: return emptyList())
                .takeIf{it.valid()} ?: return emptyList()
        }.takeUnless{it.zipWithNext().any{(a,b)->a.name==b.name}}.orEmpty()
    }
    return VisitNotes(row.title,row.city ?: town,row.address,plain(get("entryName"),120),
        plain(get("exitName"),120),steps(),get("entryReference")==JsonPrimitive(true),
        get("exitReference")==JsonPrimitive(true)).takeIf{it.valid()}
}

/** Ticket rows name the origin city. A train's displayed pin and outgoing
 * leg need its arrival receipt, never a fallback to the departure city. */
private fun JsonObject.ticketPoints(row:ParsedItem,town:String?):Pair<AtlasPoint?,DeparturePoint?>{
    fun JsonObject?.station(name:String?,city:String?):AtlasPoint?{
        if(this==null || name.isNullOrBlank() || city.isNullOrBlank() || !ticketNameMatches(name,row.service) ||
            cloudString("city").isNullOrBlank() || cloudString("role") in atlasAreaRoles || anchorRole()!=null)return null
        val stationRow=row.copy(city=city)
        val parent=cloudString("city")
        val district=cloudString("district")?.trim()
        // A county-level city can be the printed locality of either end.
        // Do not substitute it for the itinerary day's parent municipality.
        // Keep a homonym unresolved without the complete two-level match.
        if(!city.sameReceiptArea(parent) && district?.endsWith("市")==true && city.sameReceiptArea(district)){
            if(!town.sameReceiptArea(parent) || district.length<3 ||
                cloudString("role")!="STATION" || cloudString("kind") !in setOf("station","railway_station","train_station") ||
                cloudString("name")?.trim()!=name.trim() || cloudString("id").isNullOrBlank() ||
                cloudString("source").isNullOrBlank())return null
            return receiptPoint(stationRow,town,this@ticketPoints)
        }
        return receiptPoint(stationRow,city)
    }
    val city=row.city ?: town
    val arrival=(get("arrivalPoint") as? JsonObject).station(row.dropoff,cloudString("arrivalCity"))
        ?.copy(city=city,destination=row.dropoff)
    val origin=(get("point") as? JsonObject).station(row.boarding,city)
    val departure=origin?.let{
        DeparturePoint(it.latitude,it.longitude,requireNotNull(row.boarding),row.title,city,row.dropoff,
            arrival?.latitude,arrival?.longitude,cloudString("arrivalCity")?.takeIf{arrival!=null})
    }
    return arrival to departure
}

private fun JsonObject.checkedDraft(travelV1:Boolean):StructuredItinerary{
    val region=normalizePlan(this).jsonObject.regionalDraft(imported=true)
    val sanitized=JsonObject(region.data - "warnings" + ("days" to JsonArray(
        region.data.cloudList("days").map{entry->
            val day=entry.jsonObject
            JsonObject(day + ("items" to JsonArray(day.cloudList("items").map{
                val row=it.jsonObject - setOf("evidence","guidance","atlasPoint")
                val type=it.jsonObject.cloudString("type")
                // A named station with time to exit/repack and no ride
                // is a single public waypoint. No fictional boarding pair.
                val transferStop=travelV1 && type=="TRANSIT" &&
                    listOf("boarding","dropoff","service").all{key->it.jsonObject.cloudString(key).isNullOrBlank()} &&
                    (row["point"] as? JsonObject)?.cloudString("role")=="STATION" &&
                    (row["route"] as? JsonObject)?.cloudString("legId")!=null
                if(transferStop)JsonObject(row+("type" to JsonPrimitive(ItemType.ACTIVITY.name)))
                else if(travelV1 && type in setOf("TRANSIT","TRANSPORT"))
                    JsonObject(row+("type" to JsonPrimitive(ItemType.valueOf(requireNotNull(type)).travelV1Type().name)))
                else JsonObject(row)
            })))
        }
    )))
    val value=cloudCodec.decodeFromJsonElement<StructuredItinerary>(sanitized)
    require(value.days.withIndex().all{(i,d)->d.dayIndex==i+1 && d.items.isNotEmpty()})
    require(value.preferences.orEmpty().lineSequence().all(::safeText))
    val checked=AiImportBoundary().stage(value)
    val days=checked.days.mapIndexed{d,day->
        val rawItems=cloudList("days")[d].jsonObject.cloudList("items")
        var previous:CloudWaypoint?=null
        val items=day.items.mapIndexed{i,item->
            val source=rawItems[i].jsonObject
            val route=(source["route"] as? JsonObject)?.takeIf{travelV1 && it.containsKey("legId")}
            val vehicle=travelV1 && item.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)
            val (point,departure)=if(vehicle)source.ticketPoints(item,day.city)
                else (source["point"] as? JsonObject)?.receiptPoint(item,day.city,source) to null
            // Only the same verified, adjacent pair that backs the map may
            // supply a persisted travel budget. Ticket rows have two pins.
            fun waypoint(key:String,lat:Double?,lon:Double?):CloudWaypoint?{
                val pin=source[key] as? JsonObject ?: return null
                val geo=pin.pointGeo()?.takeIf{it.latitude==lat && it.longitude==lon} ?: return null
                return CloudWaypoint(item.title,pin,geo,source)
            }
            val outgoing=waypoint(if(vehicle)"arrivalPoint" else "point",point?.latitude,point?.longitude)
            val incoming=if(vehicle)waypoint("point",departure?.latitude,departure?.longitude) else outgoing
            val from=previous
            val routed=route?.cloudString("status")=="routed"
            val clock=if(!item.alternative && from!=null && incoming!=null && routed &&
                route?.approach(from,incoming)?.proof!=null)route.planningClock(source) else null
            if(!item.alternative)previous=outgoing
            val verified=when{
                !vehicle && point!=null->source.serverEvidence(day.date)
                vehicle->buildList{
                    if(departure!=null)(source["point"] as? JsonObject)?.let{addAll(it.lineEvidence("上车站"))}
                    else addAll(source.platformEvidence(item.boarding,item.city ?: day.city))
                    if(point!=null)(source["arrivalPoint"] as? JsonObject)?.let{addAll(it.lineEvidence("下车站"))}
                }
                else->emptyList()
            }
            val evidence=(verified+source.cloudList("sources").mapNotNull{(it as? JsonObject)?.citation()})
                .distinctBy{it.url to it.fact}.take(24)
            val hint=(source["route"] as? JsonObject)?.cloudString("hint").asArrivalHint()
            val unresolved=(source["location"] as? JsonObject)?.cloudString("status") in setOf("ambiguous","suggested")
            val anchor=(source["point"] as? JsonObject)?.anchorRole()
            val stationMeeting=(source["point"] as? JsonObject)?.stationMeeting()==true
            val note=listOfNotNull(
                if(stationMeeting && point!=null)"只定位到车站集合点，尚未选定餐厅，请另留站内步行和用餐时间。" else null,
                if(anchor==null)null else if(point==null)"参考位置待核对" else anchor.anchorNote(),
                source.cloudString("locationNote")?.cloudMessage(180)?.ifBlank{null}, item.entranceNote)
                .distinct().joinToString("。").take(360).ifBlank{null}
            val canVisit=anchor==null && !stationMeeting && (!unresolved || point!=null)
            val inside=(source["inside"] as? JsonObject)?.takeIf{canVisit}
            val guide=if(travelV1)inside?.operatorGuide(item,day.city) else null
            item.copy(atlasPoint=point,departurePoint=departure,pendingPlace=point==null && (unresolved || vehicle || anchor!=null),
                entranceNote=note,siteGuide=guide,onSite=if(travelV1 && canVisit)source.onSiteNotes(item,day.city) else null,
                cloudVisit=if(travelV1)source.visitStamp() else null,
                incomingReceipt=route?.planDigest(),
                connectionClock=clock,
                approach=if(routed && clock==null)null else item.approach,
                confirmedTicket=travelV1 && source.cloudBool("purchased")==true && source.cloudBool("fixedDeparture")==true &&
                    item.type in setOf(ItemType.BUFFER,ItemType.TRANSPORT,ItemType.TRANSIT),
                guidance=if(guide!=null && inside?.cloudString("status")!="routed")emptyList() else inside?.beats(item).orEmpty(),
                evidence=evidence,arrivalHint=item.arrivalHint ?: hint)
        }
        day.copy(items=items)
    }
    val warnings=region.notices+cloudList("warnings").mapNotNull{
        (it as? JsonPrimitive)?.contentOrNull?.cloudMessage(360)?.ifBlank{null}
    }
    return checked.copy(days=days,warnings=warnings.distinct()).reconcileArrivals()
}

private fun JsonObject.texts(field:String)=cloudList(field).mapNotNull{
    (it as? JsonPrimitive)?.contentOrNull?.cloudMessage(1600)?.ifBlank{null}
}.distinct()

/** Verify the server receipt against the original bytes of every numeric
 * literal before any normalization, schema migration or display conversion. */
internal fun CloudJob.decodeResult(packet:JsonObject,stored:Boolean=false):CloudResult {
    val raw=packet["plan"] as? JsonObject ?: throw CloudFailure("成稿未附日程，请稍后刷新",true)
    val digest=raw.planDigest()
    if(!legacy){
        val expected=if(stored)resultVersion else version
        if(packet.cloudLong("version")!=expected?.toLong())throw CloudFailure("版本已变化，正在核对最新成稿",code=409)
        if(!stored && (status=="completed" && packet.cloudBool("complete")==false ||
                partialStamp.isNotBlank() && digest.take(16)!=partialStamp))
            throw CloudFailure("同一版本正在更新，正在核对最新成稿",code=409)
        if(packet.cloudString("digest")!=digest || stored && brief?.digest!=digest)
            throw CloudFailure("成稿校验未通过，已保留原版本。请重新取回",true)
    }
    val rows=raw.cloudRows()
    val interrupted=!legacy && packet.cloudBool("complete")==false && raw.cloudList("days").isEmpty() &&
        (if(stored)resultStatus else status) in setOf("unknown","partial","cancelled","failed","paused")
    val checked=runCatching{if(interrupted)null else raw.checkedDraft(travelV1=!legacy)}
    val draft=checked.getOrNull()
    val title=(draft?.tripName ?: raw.cloudString("tripName"))?.cloudMessage(180)?.ifBlank{null} ?: "云端规划"
    val evidence=draft?.days?.flatMap{it.items}.orEmpty().flatMap{it.evidence}
    val sources=(packet.cloudList("sources")+rows.flatMap{it.cloudList("sources")})
        .mapNotNull{(it as? JsonObject)?.cloudSource()}.distinctBy{it.identity}
    val used=sources.mapTo(hashSetOf()){it.identity}
    val guides=draft?.days?.flatMap{it.items}.orEmpty().mapNotNull{row->
        row.siteGuide?.let{CloudSource(row.title+" · 景区导览",it.url)}
    }
    val walkLinks=rows.flatMap{row->
        val inside=row["inside"] as? JsonObject ?: return@flatMap emptyList()
        if(inside.cloudString("status") !in setOf("routed","suggested"))return@flatMap emptyList()
        val title=row.cloudString("title")?.cloudMessage(120)?.ifBlank{null} ?: return@flatMap emptyList()
        inside.tourReferences().map{ref->ref.copy(title=title+" · "+ref.title.removePrefix("查看"))}
    }
    val stationLinks=(evidence.map{CloudSource(it.pageTitle ?: it.topic,it.url)}+guides+walkLinks)
        .filter{used.add(it.identity)}
    val checkedSources=packet.cloudList("checkedSources")
        .mapNotNull{(it as? JsonObject)?.cloudSource()}.filter{used.add(it.identity)}
    val article=packet.cloudString("guide").orEmpty().safeCloudGuide(sources).ifBlank{
        if(interrupted)packet.texts("notes").joinToString("\n\n") else ""
    }
    // In 8.0 the route repair summary was prepended to the article. Keep
    // it in the same expandable change list as new receipts.
    val prefix="## 路程核对后的调整\n\n"
    val oldChange=article.takeIf{it.startsWith(prefix)}?.removePrefix(prefix)
        ?.takeIf{"\n\n" in it}?.substringBefore("\n\n")?.trim()?.takeIf{it.isNotBlank()}
    val guide=if(oldChange!=null)article.removePrefix(prefix).substringAfter("\n\n").ifBlank{article} else article
    val heading=(guide.lineSequence().firstOrNull{it.isNotBlank()} ?: draft?.preferences.orEmpty())
        .trimStart('#',' ','*').replace("**","").cloudMessage(100)
    val cities=draft?.days?.mapNotNull{it.city}?.distinct().orEmpty()
    val points=draft?.days?.sumOf{day->day.items.count{it.atlasPoint!=null}} ?: 0
    val brief=CloudBrief(title,cities,rows.size,points,sources.size,
        rows.filterNot{(it["point"] as? JsonObject)?.let{p->p.anchorRole()!=null || p.stationMeeting()}==true}
            .flatMap{it.cloudList("photos")}.mapNotNull{(it as? JsonObject)?.cloudString("sourceUrl")}.distinct().size,
        heading,raw.cloudList("days").size,digest,draft?.currency.orEmpty(),draft==null,
        (packet["usage"] as? JsonObject)?.cloudMeter())
    val warnings=packet.texts("notes").toMutableList()
    if(interrupted){
        if(packet.cloudString("guide").isNullOrBlank())warnings.clear()
        warnings.add(0,"规划中断，已保留下方内容。尚未生成可编辑的日程。")
    }else if(draft==null){
        warnings.add(0,(checked.exceptionOrNull() as? DraftConflict)?.feedback?.cloudMessage(680)
            ?.ifBlank{null} ?: "部分时间、字段或地点未通过日程校验。已保留可读攻略，暂不写入旅行。")
    }
    val fallback=if(draft==null && guide.isBlank())raw.cloudList("days").mapIndexedNotNull{index,value->
        val day=value as? JsonObject ?: return@mapIndexedNotNull null
        val summary=day.cloudList("items").filterIsInstance<JsonObject>().mapNotNull{row->
            val name=row.cloudString("title")?.cloudMessage(150)?.ifBlank{null} ?: return@mapNotNull null
            listOfNotNull(row.cloudString("startTime")?.cloudMessage(8),name,row.cloudString("notes")?.cloudMessage(300))
                .joinToString("  ")
        }.joinToString("\n")
        if(summary.isBlank())null else "第"+(index+1)+"天\n"+summary
    }.joinToString("\n\n") else ""
    if(draft==null && guide.isBlank() && fallback.isBlank())
        throw CloudFailure("未收到可阅读的日程，已保留原版本。请重新取回",true)
    return CloudResult(brief,draft,guide.ifBlank{fallback},sources,(listOfNotNull(oldChange)+packet.texts("changes")).distinct(),warnings,
        raw,packet["usage"] as? JsonObject,checkedSources,stationLinks,
        weather=packet.travelWeather(),reading=if(legacy)emptyList() else packet.readingIndex(rows),
        movedToPool=if("movedToPool" in packet)packet.cloudList("movedToPool").mapNotNull{
            (it as? JsonPrimitive)?.takeIf{value->value.isString}?.content?.takeIf(clientId::matches)
        }.toSet() else null)
}

