package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private fun String?.verifiedDate():LocalDate? =
    this?.let{runCatching{LocalDate.parse(it)}.getOrNull()}?.takeIf{it.year in 1..9999}

private fun JsonObject.snapshotDay():String? {
    val value=cloudString("snapshotAt") ?: return null
    return (value.verifiedDate() ?: runCatching{Instant.parse(value).atZone(ZoneId.of("UTC")).toLocalDate()}.getOrNull())?.toString()
}

private fun JsonObject.label(key:String,size:Int=120)=
    cloudString(key)?.cloudMessage(size)?.replace('\n',' ')?.ifBlank{null}

internal fun String.cloudRoleLabel(kind:String?=null)=when(this){
    "AREA"->"景区范围"
    "BUILDING"->"楼宇接驳点"
    "STREET_POINT"->"街口参考点"
    "STREET"->"街区范围"
    "PEAK"->"山峰参考点"
    "SUBJECT"->"景点参考点"
    "ENTRANCE"->"入口"
    "GATE"->"门点"
    "EXIT"->"出口"
    "PARKING"->"停车场"
    "PICKUP"->"出租车上客点"
    "TICKET"->"售票处"
    "VISITOR"->"游客中心"
    "WHARF"->"码头"
    "STATION"->when(kind){
        "aerodrome","airport"->"机场"
        "metro","subway"->"地铁站"
        "ferry_terminal","pier"->"码头"
        "terminal"->"客运站"
        else->"车站"
    }
    "BRANCH"->when(kind){
        "hotel","hostel","guest_house","motel","resort"->"住宿地点"
        "marketplace"->"市场"
        "restaurant","cafe","fast_food","ice_cream","shop","bakery","bar"->"门店"
        else->"地图定位"
    }
    else->"地图定位"
}

internal fun JsonObject.anchorRole()=when(cloudString("precision")){
    "building"->"BUILDING"
    "street_corner"->"STREET_POINT"
    else->cloudString("role")?.takeIf{it=="BUILDING" || it=="STREET_POINT"}
}

internal fun String.anchorNote()=when(this){
    "BUILDING"->BUILDING_ARRIVAL_NOTE
    "STREET_POINT"->STREET_CORNER_NOTE
    else->null
}

/** Applies only to the marked feature. Absence, a step-free segment,
 * or a nearby accessible entrance do not certify the whole journey. */
internal fun JsonObject.wheelchairLabel()=when((get("wheelchair") as? JsonPrimitive)
    ?.takeIf{it.isString}?.content){
    "yes"->"此处轮椅可达"
    "limited"->"此处轮椅通行受限"
    "no"->"此处轮椅不可通行"
    else->null
}
internal const val POINT_ACCESS_NOTE="地图标注仅指该地点。沿途、换乘和设备运行情况请另行核对。"

private val metroRelation=Regex("https://www[.]openstreetmap[.]org/relation/[1-9][0-9]{0,18}")
private val metroLine=Regex("[A-Za-z0-9][A-Za-z0-9 .-]{0,18}")
private val stationSeparator=Regex("""\s*[-‐‑–—|]\s*""")
internal fun JsonObject.stationMeeting()=cloudString("precision")=="station_meeting"

private val airportTerminal=Regex("""^([\u3400-\u9fff]{2,19}?)(?:国际)?机场[\s‐‑–—-]*(?:[tT]([1-9][0-9]?)(?:航站楼)?|([1-9][0-9]?|[一二三四五六七八九])号?航站楼)$""")
private fun airportKey(text:String):Pair<String,Int>?{
    val m=airportTerminal.matchEntire(text.trim())?.groupValues ?: return null
    val n=m[2].ifBlank{m[3]}
    val number=n.toIntOrNull() ?: ("一二三四五六七八九".indexOf(n)+1).takeIf{it>0} ?: return null
    return m[1] to number
}

private val stationIdentity=Regex("n[1-9][0-9]{0,18}")

/** Keep both printed name parts in order. A node may present an extra
 * line suffix only when the ticket specifies the very same metro line. */
internal fun JsonObject.ticketNameMatches(printed:String,service:String?):Boolean {
    val name=cloudString("name")?.trim()?.ifBlank{null} ?: return false
    if(printed.trim()==name)return true
    if(cloudString("role")=="STATION" && cloudString("kind")=="terminal" &&
        pointGeo()!=null && !cloudString("source").isNullOrBlank() && !cloudString("id").isNullOrBlank()){
        val terminal=airportKey(printed) ?: return false
        return terminal==airportKey(name)
    }
    val id=cloudString("id")?.takeIf(stationIdentity::matches) ?: return false
    if(cloudString("role")!="STATION" || cloudString("url")!="https://www.openstreetmap.org/node/"+id.drop(1))return false
    val comparable=if(!containsKey("line"))name else {
        val line=cloudString("line")?.takeIf(metroLine::matches) ?: return false
        if(cloudString("kind") !in setOf("metro","subway") ||
            cloudString("lineSourceUrl")?.let(metroRelation::matches)!=true ||
            !Regex("(?<![A-Za-z0-9])"+Regex.escape(line)+"(?![A-Za-z0-9])").containsMatchIn(service.orEmpty()))return false
        name.removeSuffix(" · "+line)
    }
    return stationSeparator.replace(printed.trim(),"-")==stationSeparator.replace(comparable,"-")
}

/** Multiple platforms are a source to inspect, never an inferred boarding
 * point. Do not expose a candidate's coordinate to the map or routing. */
internal fun JsonObject.platformEvidence(boarding:String?,city:String?):List<TravelEvidence> {
    val location=get("location") as? JsonObject ?: return emptyList()
    if(boarding.isNullOrBlank() || city.isNullOrBlank() || get("point") is JsonObject ||
        location.cloudString("status")!="ambiguous" || location.cloudString("code")!="platform_direction")return emptyList()
    val choices=location.cloudList("candidates")
    if(choices.size !in 2..8)return emptyList()
    val facts=choices.map{raw->
        val stop=raw as? JsonObject ?: return emptyList()
        val id=stop.cloudString("id")?.takeIf(stationIdentity::matches) ?: return emptyList()
        val name=stop.label("name") ?: return emptyList()
        val date=stop.snapshotDay() ?: return emptyList()
        val url=stop.cloudString("url") ?: return emptyList()
        if(url!="https://www.openstreetmap.org/node/"+id.drop(1) || stop.cloudString("kind")!="bus_stop" ||
            stop.cloudString("role")!="STATION" || stop.cloudString("city")!=city ||
            !name.startsWith(boarding.trim()+" ") || stop.wgsPoint()==null)return emptyList()
        val label=stop.wheelchairLabel()
        val fact=listOfNotNull(name,label,"请核对线路、站号与方向").joinToString(" · ")
        TravelEvidence("候选上车站台",fact,url,date,pageTitle=name,basis=stop.label("source",160))
    }
    return facts.takeIf{it.all(TravelEvidence::valid) && it.distinctBy{fact->fact.url}.size==it.size &&
        it.distinctBy{fact->fact.pageTitle}.size==it.size}.orEmpty()
}

/** Multiple lines may share one station name. An entrance for another
 * platform must not become an option for the selected line. */
internal fun JsonObject.belongsToLine(owner:JsonObject):Boolean{
    if(!owner.containsKey("line") && !owner.containsKey("lineSourceUrl"))return true
    val line=owner.cloudString("line")?.takeIf(metroLine::matches) ?: return false
    val relation=owner.cloudString("lineSourceUrl")?.takeIf(metroRelation::matches) ?: return false
    return cloudString("anchorSourceUrl")==relation && cloudString("parentUrl")==owner.cloudString("url") &&
        (!containsKey("line") || cloudString("line")==line)
}

internal fun JsonObject.lineEvidence(position:String?=null):List<TravelEvidence> = buildList {
    if(cloudString("role")!="STATION" || cloudString("kind") !in setOf("metro","subway") ||
        pointGeo()==null || anchorRole()!=null)return@buildList
    val line=cloudString("line")?.takeIf(metroLine::matches) ?: return@buildList
    val relation=cloudString("lineSourceUrl")?.takeIf(metroRelation::matches) ?: return@buildList
    val date=snapshotDay() ?: return@buildList
    val name=label("name") ?: return@buildList
    val display=listOfNotNull(position,name).joinToString(" · ")
    val operator=label("operator",110)
    val guide=cloudString("guideUrl")?.takeIf{publicSourceHost(it)!=null}
    val reason=label("reason",280)
    val lineRecord=TravelEvidence("线路依据",display+"。请按 "+line+" 线核对方向和出入口。",relation,date,
        pageTitle=line+" · 线路依据",basis=label("source",150))
    if(lineRecord.valid())add(lineRecord)
    if(reason!=null){
        val transfer=TravelEvidence("站内换乘",listOfNotNull(position,reason).joinToString(" · "),guide ?: relation,date,
            pageTitle=if(guide!=null)line+" · 站内换乘说明" else line+" · 线路依据",
            basis=if(guide!=null)operator else label("source",150))
        if(transfer.valid())add(transfer)
    }
}

private fun JsonObject.placeEvidence():TravelEvidence? {
    val name=label("name") ?: return null
    val anchor=anchorRole()?.anchorNote()
    val url=cloudString(if(anchor!=null)"anchorSourceUrl" else "url") ?: return null
    val date=(if(anchor!=null)cloudString("anchorReviewed").verifiedDate()?.toString() else null)
        ?: snapshotDay() ?: return null
    val role=cloudString("role").orEmpty()
    val text=if(anchor!=null)name+"。"+anchor else role.cloudRoleLabel(cloudString("kind"))+" · "+name+
        if(role in atlasAreaRoles)"，仅用于地图总览。请另选实际抵达的入口。" else "，出发前请核对开放与通行方向。"
    val mobility=wheelchairLabel()?.takeIf{anchor==null}
    return TravelEvidence("地理位置",text+if(mobility!=null)" "+mobility+"。"+POINT_ACCESS_NOTE else "",
        url,date,pageTitle=name,basis=label("source",160))
        .takeIf{it.valid()}
}

/** A guide URL is a source to consult, not a live reservation check. The
 * operator review, map snapshot and dated notice retain separate timestamps. */
internal fun JsonObject.serverEvidence(day:String?):List<TravelEvidence> = buildList {
    val point=get("point") as? JsonObject
    point?.placeEvidence()?.let(::add)
    if(point?.anchorRole()!=null || point?.stationMeeting()==true)return@buildList
    point?.let{addAll(it.lineEvidence())}
    val facts=get("facts") as? JsonObject ?: return@buildList
    val visit=day.verifiedDate()
    val applies=facts.cloudString("applicableDate").verifiedDate()
    fun put(topic:String,text:String,link:String?,review:String?,title:String?,
            date:String?=null,basis:String?=null,until:Long?=null){
        if(link==null || review==null)return
        val record=TravelEvidence(topic,text,link,review,applicableDate=date,pageTitle=title,
            basis=basis,tentative=true,expiresAt=until)
        if(record.valid())add(record)
    }
    val operator=facts.label("operator")
    val guideDate=facts.cloudString("guideReviewed")
    if(operator!=null){
        put("参观须知","到访前可在"+operator+"核对开放时间、临时公告和入场要求。",
            facts.cloudString("guideUrl"),guideDate,operator+" · 参观须知",basis="核对过入口网址，未查询余票")
        put("预约入口","从"+operator+"查询可预约日期与票种，预约结果以实际订单为准。",
            facts.cloudString("bookingUrl"),guideDate,operator+" · 预约",basis="核对过入口网址，未查询余票")
    }
    val regular=facts["regular"] as? JsonObject
    val hours=regular?.label("openingHours",360)
    if(hours!=null)put("常规时段","地图记录为 "+hours+"。特别开放日和临时变更另查运营方公告。",
        facts.cloudString("sourceUrl"),facts.snapshotDay(),facts.label("source",200),basis="常规信息，未核实当天安排")
    if(visit==null || visit!=applies)return@buildList
    for(entry in facts.cloudList("notices").filterIsInstance<JsonObject>()){
        val first=entry.cloudString("validFrom").verifiedDate() ?: continue
        val last=entry.cloudString("validThrough").verifiedDate() ?: continue
        if(visit !in first..last)continue
        val scope=entry.label("scope") ?: continue
        val text=entry.label("fact",640) ?: continue
        val zone=runCatching{ZoneId.of(facts.cloudString("timezone"))}.getOrNull()
        val until=zone?.let{last.plusDays(1).atStartOfDay(it).toInstant().toEpochMilli()}
        put("到访日公告",scope+" · "+text,entry.cloudString("sourceUrl"),entry.cloudString("checked"),
            scope+" · 公告",visit.toString(),first.toString()+" 至 "+last.toString(),until)
    }
}

internal data class CloudPlaceChoice(
    val id:String,val name:String,val city:String,val district:String,val role:String,
    val geo:GeoPoint,val url:String,val source:String,val access:Boolean,val evidence:TravelEvidence?,
    val kind:String?=null,val mobility:String?=null
){
    val label get()=listOf(city,district,name).filter{it.isNotBlank()}.distinct().joinToString(" · ")
    fun marker(item:ParsedItem,town:String?):AtlasPoint {
        val city=if(access)item.city ?: town else this.city
        val address=if(access)item.address else listOf(district,name).filter{it.isNotBlank()}.joinToString(" ")
        return AtlasPoint(geo.latitude,geo.longitude,"WGS84",item.title,city,address,role,id)
    }
}

private val doorRoles=setOf("GATE","ENTRANCE","WHARF","VISITOR","TICKET","PARKING","PICKUP")

/** A guide can be a tourism article, and a notice may only be a
 * newspaper's report. Keep both separate from the road licence. */
internal fun JsonObject.tourReferences():List<CloudSource> =
    listOf("guideUrl" to "查看游览资料","noticeUrl" to "查看补充说明").mapNotNull{(key,name)->
        cloudString(key)?.takeIf{publicSourceHost(it)!=null}?.let{CloudSource(name,it)}
    }.distinctBy{it.identity}

/** Keep an operator's directions independent of navigation. A missing date
 * is never filled in with today's date, and an incomplete list is never
 * stitched across an unknown transfer. */
internal fun JsonObject.operatorGuide(item:ParsedItem,town:String?):SiteGuide? {
    if(item.alternative || item.type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY) ||
        cloudString("status") !in setOf("suggested","routed"))
        return null
    val url=cloudString("guideUrl")?.takeIf{publicSourceHost(it)!=null} ?: return null
    val values=cloudList("guideSteps")
    if(values.size !in 2..48)return null
    val steps=values.map{entry->
        val part=entry as? JsonObject ?: return null
        if((part["name"] as? JsonPrimitive)?.isString!=true)return null
        val name=part.label("name") ?: return null
        val mode=part.cloudString("mode")?.takeIf{it in setOf("shuttle","walk","optional")} ?: "visit"
        SiteGuideStep(name,mode,part.label("note",260).orEmpty())
    }
    val date=cloudString("guideReviewed")?.takeIf{it.length==10}.verifiedDate()?.toString()
    val publisher=label("guideSource",150) ?: label("source",150)?.takeUnless{it.contains("OpenStreetMap",true)}
    return SiteGuide(item.title,item.city ?: town,steps,url,publisher.orEmpty(),date,
        label("reason",300).orEmpty()).takeIf{it.valid()}
}
private val choiceRoles=atlasAreaRoles-setOf("BUILDING","STREET_POINT")+doorRoles+setOf("BRANCH","STATION")
private val placeId=Regex("[A-Za-z0-9_.:-]{1,100}")

/** Uncertain places are displayed as candidates only. A coordinate reaches
 * the draft through an explicit tap, bound to a specific server row. */
internal fun JsonObject.placeChoices(item:ParsedItem,town:String?,boardingAccess:Boolean=false):List<CloudPlaceChoice> {
    if((get("point") as? JsonObject)?.anchorRole()!=null)return emptyList()
    val ticket=boardingAccess && item.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)
    val stationBuffer=item.type==ItemType.BUFFER && (get("point") as? JsonObject)?.cloudString("role")=="STATION"
    if(!ticket && !stationBuffer &&
        item.type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.FOOD,ItemType.SHOPPING,ItemType.HOTEL))
        return emptyList()
    val confirmed=(get("point") as? JsonObject)?.takeIf{it.receiptPoint(item,town)!=null}
    if((ticket || stationBuffer) && confirmed==null)return emptyList()
    val location=get("location") as? JsonObject
    val access=confirmed!=null
    val values=when{
        access->cloudList("access")
        location?.cloudString("status") in setOf("ambiguous","suggested")->location?.cloudList("candidates").orEmpty()
        else->return emptyList()
    }
    val choices=values.filterIsInstance<JsonObject>().take(12).mapNotNull{candidate->
        val role=candidate.cloudString("role")?.takeIf{it in choiceRoles} ?: return@mapNotNull null
        val id=candidate.cloudString("id")?.takeIf(placeId::matches) ?: return@mapNotNull null
        val geo=candidate.wgsPoint() ?: return@mapNotNull null
        val name=candidate.label("name") ?: return@mapNotNull null
        val city=candidate.label("city",90) ?: return@mapNotNull null
        val source=candidate.label("source",160) ?: return@mapNotNull null
        val url=candidate.cloudString("url")?.takeIf{publicSourceHost(it)!=null} ?: return@mapNotNull null
        if(confirmed!=null){
            if(role !in doorRoles || candidate.cloudString("confidence")!="high" ||
                candidate.cloudString("parentId")!=confirmed.cloudString("id") ||
                !candidate.belongsToLine(confirmed) ||
                city.removeSuffix("市")!=confirmed.label("city",90)?.removeSuffix("市") ||
                geo.distanceTo(confirmed.pointGeo() ?: return@mapNotNull null)>50_000)return@mapNotNull null
        }
        CloudPlaceChoice(id,name,city,candidate.label("district",90).orEmpty(),role,
            geo,url,source,access,candidate.placeEvidence(),candidate.label("kind",50),candidate.wheelchairLabel())
    }
    return choices.distinct().groupBy{it.id}.values.mapNotNull{it.singleOrNull()}
}

internal fun StructuredItinerary.selectCloudPlace(day:Int,slot:Int,choice:CloudPlaceChoice):StructuredItinerary {
    val date=days[day]
    val items=date.items.toMutableList()
    val row=items[slot]
    val marker=choice.marker(row,date.city)
    val evidence=if(choice.access)row.evidence.filterNot{it.topic=="地理位置" || it.fromPlace!=null} else emptyList()
    items[slot]=row.copy(atlasPoint=marker,pendingPlace=false,address=marker.address,city=marker.city,
        arrivalHint=null,approach=null,entranceNote=if(choice.access)choice.name else null,
        guidance=if(choice.access)row.guidance else emptyList(),
        siteGuide=if(choice.access)row.siteGuide else null,
        onSite=null,
        evidence=(listOfNotNull(choice.evidence)+evidence).distinct())
    val next=(slot+1..items.lastIndex).firstOrNull{!items[it].alternative}
    if(next!=null && !row.alternative){
        val after=items[next]
        items[next]=after.copy(approach=null,arrivalHint=null,evidence=after.evidence.filter{it.fromPlace==null})
    }
    val dates=days.toMutableList()
    dates[day]=date.copy(items=items)
    return copy(days=dates)
}

@Serializable private data class SavedPlace(val day:Int,val slot:Int,val id:String)
@Serializable private data class EditedPlan(val draft:StructuredItinerary,val selections:List<SavedPlace>)

/** The encrypted edit file carries only an opaque ID, never a new location.
 * Rebind to the same authenticated server result on process restart. */
internal fun StructuredItinerary.editedPayload():String {
    val picks=days.flatMapIndexed{d,day->day.items.mapIndexedNotNull{i,row->
        row.atlasPoint?.takeIf{it.forRow(row,day.city)}?.selection?.let{SavedPlace(d,i,it)}
    }}
    return if(picks.isEmpty())cloudCodec.encodeToString(this)
        else cloudCodec.encodeToString(EditedPlan(this,picks))
}

internal fun CloudResult.restoreEdited(edits:String?):CloudResult {
    val original=draft ?: return this
    if(edits==null)return this
    val root=cloudCodec.parseToJsonElement(edits).jsonObject
    val edited=if("draft" in root)cloudCodec.decodeFromJsonElement<EditedPlan>(root)
        else EditedPlan(cloudCodec.decodeFromJsonElement<StructuredItinerary>(root),emptyList())
    val picks=edited.selections.groupBy{it.day to it.slot}
    // Local edit files, including those made in 7.0, carry no authenticated
    // transient fields. Restore them only from the corresponding source
    // visit, never by looking up a matching title elsewhere in the trip.
    fun ParsedItem.identity(town:String?)=listOf(title,type.name,city ?: town,address,subtype,
        service,boarding,dropoff,entranceNote,timezoneId,arrivalTimezoneId)
    val repeats=original.days.flatMap{date->date.items.map{it.identity(date.city)}}
        .groupingBy{it}.eachCount()
    val hydrated=edited.draft.copy(days=edited.draft.days.mapIndexed{d,day->
        val before=original.days.getOrNull(d)?.takeIf{
            it.dayIndex==day.dayIndex && it.date==day.date && it.city==day.city && it.timezoneId==day.timezoneId &&
                edited.draft.timezone==original.timezone && (day.date!=null || edited.draft.startDate==original.startDate)
        }
        val raw=(plan.cloudList("days").getOrNull(d) as? JsonObject)?.cloudList("items").orEmpty()
        var previousId:String?=null
        day.copy(items=day.items.mapIndexed{i,item->
            val prior=before?.items?.getOrNull(i)
            val source=raw.getOrNull(i) as? JsonObject
            val picked=picks[d to i]
            val sameClock=prior!=null && item.startTime==prior.startTime && item.endTime==prior.endTime &&
                item.dateShift==prior.dateShift && item.durationMinutes==prior.durationMinutes
            val identity=item.identity(day.city)
            val sameVisit=prior!=null && picked==null && !item.alternative && !prior.alternative &&
                prior.identity(day.city)==identity && (sameClock || repeats[identity]==1)
            val marker=when{
                prior==null || prior.title!=item.title || prior.type!=item.type->null
                picked==null->prior.atlasPoint
                else->(raw.getOrNull(i) as? JsonObject)?.placeChoices(prior,before.city)
                    ?.singleOrNull{it.id==picked.singleOrNull()?.id}?.marker(prior,before.city)
            }
            val attached=marker?.takeIf{it.forRow(item,day.city)}
            val departure=prior?.departurePoint?.takeIf{it.matches(item.type,item.title,item.city ?: day.city,
                item.boarding,item.dropoff,attached?.latitude,attached?.longitude)}
            val guide=prior?.siteGuide?.takeIf{item.type==prior.type && it.matches(item.title,item.city ?: day.city) &&
                (picked==null && prior.address==item.address || attached!=null && prior.atlasPoint!=null)}
            val visit=prior?.cloudVisit?.takeIf{sameVisit && (attached!=null || departure!=null) &&
                source?.visitStamp()==it}
            val sourceId=source?.cloudString("id")
            val route=source?.get("route") as? JsonObject
            val incoming=prior?.incomingReceipt?.takeIf{
                visit!=null && previousId!=null && route!=null &&
                    route.cloudString("previousId")==previousId && route.cloudString("nextId")==sourceId &&
                    route.planDigest()==it
            }
            if(!item.alternative)previousId=sourceId.takeIf{visit!=null}
            val notes=prior?.onSite?.takeIf{sameVisit && it.matches(item.title,item.city ?: day.city,item.address,item.type)}
            item.copy(atlasPoint=attached,departurePoint=departure,siteGuide=guide,onSite=notes,pendingPlace=attached==null &&
                prior?.pendingPlace==true && prior.title==item.title,cloudVisit=visit,incomingReceipt=incoming,
                connectionClock=prior?.connectionClock?.takeIf{incoming!=null},
                confirmedTicket=sameVisit && sameClock && item.locked && prior?.locked==true && prior.confirmedTicket)
        })
    })
    return copy(draft=hydrated)
}
