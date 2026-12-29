package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.*
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable internal data class DepartureFact(
    val kind:String,val day:String,val zone:String,val message:String,val level:Int,
    val row:String?=null,val city:String?=null,val source:String?=null,val url:String?=null,
    val checkedAt:Long?=null,val validUntil:Long?=null,val attributions:List<String> = emptyList()
) {
    fun fingerprint()=listOf(kind,day,zone,row,city,message,level).joinToString("\u0000").encodeToByteArray().fingerprint()
    fun valid(now:Long):Boolean {
        if(checkedAt==null || validUntil==null || now/1000 !in checkedAt until validUntil)return false
        return runCatching{LocalDate.parse(day)>=Instant.ofEpochMilli(now).atZone(ZoneId.of(zone)).toLocalDate()}.getOrDefault(false)
    }
    fun isRisk(now:Long)=level==2 && valid(now)
    fun isSafe()=kind in setOf("rail","flight","notice","route","weather") && level in 0..2 &&
        message.length in 1..512 && safeText(message) && city?.let{it.length<=40 && safeText(it)}!=false &&
        (source==null || safeText(source) && source.length<=200) && attributions.size<=20 &&
        attributions.all{it.length<=2048 && (safeText(it) || publicSourceHost(it)!=null)} &&
        runCatching{LocalDate.parse(day);ZoneId.of(zone)}.isSuccess
}

/** One itinerary day may visit several cities and extend past local midnight. */
internal data class ReviewSlot(val dayId:String,val localDate:String,val city:String?,val zone:String?){
    val cityDay get()=city?.let{it+"|"+localDate}
    fun matches(fact:DepartureFact)=localDate==fact.day && zone==fact.zone &&
        (fact.city==null || city==fact.city)
}

internal fun Book.reviewSlot(item:ItemEntity):ReviewSlot?{
    val d=day(item.dayId) ?: return null
    val date=runCatching{LocalDate.parse(d.date).plusDays(item.dateShift?.toLong() ?: 0)}.getOrNull() ?: return null
    val city=(item.city?.takeIf{it.isNotBlank()} ?: d.primaryCity)?.trim()?.takeIf{it.isNotEmpty()}
    return ReviewSlot(d.id,date.toString(),city,item.timezoneId ?: d.timezoneId ?: trip.defaultTimezoneId)
}

internal fun Book.weatherSlots(dayId:String?=null)=route.asSequence().filter{
    (dayId==null || it.dayId==dayId) && (it.status==ItemStatus.PLANNED || it.status==ItemStatus.ACTIVE)
}.mapNotNull{reviewSlot(it)}.filter{it.city!=null}.distinct().toList()

/** Only server receipt identifiers cross the network. The trip, local binding,
 * day labels and the risk index live solely in this account's encrypted vault. */
@Serializable internal data class DepartureGrant(
    val remote:String,val key:String,val version:Int,val digest:String,val trip:String,val revision:String,
    val grant:String,val expires:Long,val state:String="sending",val action:String?=null,val nonce:String?=null,
    val next:Long=0,val facts:List<DepartureFact> = emptyList(),val pending:Int=0,
    val stops:Map<String,String> = emptyMap(),val cities:Set<String> = emptySet(),
    val retry:Long=0,val synced:Long=0,val notified:Set<String> = emptySet(),
    val alerts:Boolean=false,val failures:Int=0,val consent:String="0/0"
) {
    fun command(value:String):DepartureGrant{
        require(value in setOf("start","pause","resume","stop"))
        require(value=="stop" || action==null && when(value){
            "start"->state=="sending"
            "pause"->state=="active"
            "resume"->state=="paused"
            else->false
        })
        return if(action==value)this else copy(action=value,nonce=UUID.randomUUID().toString(),retry=0,failures=0)
    }
    fun request():CloudRequest{
        val path="/plans/"+remote+"/preflight"
        return if(action==null)CloudRequest("GET",path)
        else CloudRequest("POST",path,buildJsonObject{
            put("version",version);put("digest",digest);put("grant",grant);put("action",action)
        }.toString().encodeToByteArray(),requireNotNull(nonce))
    }
    fun matches(job:CloudJob?)=job!=null && key==job.key && remote==job.remote && trip==job.resourceTrip &&
        job.version==version && job.brief?.digest==digest && job.reviewable()
    fun decode(packet:JsonObject,now:Long):DepartureGrant?{
        val status=packet.cloudString("state")
        if(status=="off" || action=="stop" && packet.cloudString("grant")!=grant)return null
        require(action!="stop" && status in setOf("active","paused","done") && grant==packet.cloudString("grant") &&
            version.toLong()==packet.cloudLong("version") && digest==packet.cloudString("digest"))
        val until=requireNotNull(packet.cloudLong("expires"))
        require(until in 1..(now+CLOUD_TTL_MILLIS+300_000)/1000)
        val due=packet.cloudLong("next") ?: 0L
        val count=requireNotNull(packet.cloudLong("pending"))
        require(due in 0..until && count in 0..48 && packet.cloudList("facts").size<=48)
        val items=packet.cloudList("facts").mapNotNull{
            val item=runCatching{cloudCodec.decodeFromJsonElement<DepartureFact>(it)}.getOrNull()
                ?.takeIf{v->v.isSafe()} ?: return@mapNotNull null
            if(item.row!=null && item.row !in stops)return@mapNotNull null
            item.copy(url=item.url?.takeIf{url->publicSourceHost(url)!=null})
        }
        return copy(state=requireNotNull(status),expires=until*1000,action=null,nonce=null,
            next=due*1000,facts=items,pending=count.toInt(),synced=now,retry=0,failures=0)
    }
    fun available(book:Book,now:Long)=expires>now && trip==book.trip.id && revision==book.departureStamp() &&
        action !in setOf("pause","stop") && state!="paused"
    fun visibleFacts(book:Book,now:Long,dayId:String?=null):List<DepartureFact>{
        if(!available(book,now))return emptyList()
        val slots=book.weatherSlots(dayId)
        return facts.filter{fact->
            if(fact.kind=="weather"){
                fact.row==null && fact.city!=null && slots.any{it.matches(fact)}
            }else{
                val item=book.stop(stops[fact.row])
                item!=null && item.status==ItemStatus.PLANNED && (dayId==null || item.dayId==dayId) &&
                    book.reviewSlot(item)?.matches(fact)==true
            }
        }
    }
    fun coveredCities(book:Book,now:Long):Set<String>{
        if(!available(book,now) || failures>=4)return emptySet()
        val pendingCities=book.weatherSlots().mapNotNullTo(mutableSetOf()){it.cityDay}
        val weather=visibleFacts(book,now).filter{it.kind=="weather"}
        val covered=weather.filter{it.valid(now) && it.level>0}.mapTo(mutableSetOf()){it.city+"|"+it.day}
        if(action=="start" || state=="active" && pending>0){
            val returned=weather.mapTo(mutableSetOf()){it.city+"|"+it.day}
            covered+=pendingCities.intersect(cities)-returned
        }
        return covered
    }
    override fun toString()="DepartureGrant(redacted)"
}

internal fun CloudJob.reviewable()=confirmedFinal && resourceTrip!=null && accepted && search && routes &&
    !legacy && !sensitive && !localOnly && !userCopy && !imported && editedVersion==null &&
    (command==null || command.name in albumActions)
internal fun Book.reviewable()=!trip.archived && trip.theme!="虚构演练" && trip.guideInfo==null && trip.guideHash==null &&
    trip.status in setOf(TripStatus.DRAFT,TripStatus.UPCOMING,TripStatus.IN_PROGRESS) &&
    route.any{it.status==ItemStatus.PLANNED} && route.none{it.sourceVisit!=null || it.datum=="示意"}

internal fun Book.reviewBinding(reference:Book):Boolean {
    if(route.size!=reference.route.size || days.size!=reference.days.size)return false
    fun Book.bound(s:ItemEntity):List<Any?>{
        val d=day(s.dayId)
        return listOf(d?.dayIndex,d?.date,s.city ?: d?.primaryCity,s.timezoneId ?: d?.timezoneId ?: trip.defaultTimezoneId,
            s.routeTitle(),s.type,s.latitude,s.longitude,s.startLocalTime,s.durationMinutes,s.dateShift ?: 0,
            s.gate,s.extraMinutes,s.boarding,s.dropoff,s.service,s.lastEntry,s.closingTime,s.preferredMode(),
            s.stationSources()?.cloudVisit,s.visitNotes()?.enter,s.visitNotes()?.leave)
    }
    return route.zip(reference.route).all{(s,r)->s.status!=ItemStatus.SKIPPED && bound(s)==reference.bound(r)}
}

internal fun CloudJob.grant(book:Book,receipt:CloudResult,alerts:Boolean,now:Long):DepartureGrant{
    if(!reviewable() || !book.reviewable() || resourceTrip!=book.trip.id || receipt.brief.digest!=brief?.digest ||
        !book.reviewBinding(checkNotNull(receipt.draft).cloudMap("ALONG")))
        throw CloudFailure("日程或入口已改变，将保留本机复核。",true)
    val ids=receipt.plan.cloudRows().filter{it.cloudBool("alternative")!=true}.map{requireNotNull(it.cloudString("id"))}
    require(ids.size==book.route.size && ids.toSet().size==ids.size)
    val targets=book.weatherSlots().mapNotNull{it.cityDay}
    val expiry=(updated.takeIf{it>0}?.times(1000) ?: created)+CLOUD_TTL_MILLIS
    if(expiry<=now)throw CloudFailure("原稿已过云端保留期，可继续本机复核。",true)
    return DepartureGrant(requireNotNull(remote),key,version,receipt.brief.digest,book.trip.id,book.departureStamp(),
        UUID.randomUUID().toString().replace("-",""),expiry,stops=ids.zip(book.route.map{it.id}).toMap(),
        cities=targets.toSet(),alerts=alerts).command("start")
}
