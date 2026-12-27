package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.safeText
import com.example.tripexecutor.domain.uniqueTime
import com.example.tripexecutor.domain.forDate
import java.time.LocalDate
import java.time.ZoneId
import java.time.Duration
import java.time.LocalTime
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Plain adjacent stops only. A scheduled vehicle, a hotel night or a
 * missing start time is never treated as room for an implicit walk. */
internal data class WalkGap(val day:Int,val from:Int,val to:Int,val city:String,val available:Int)
internal data class WalkReview(
    val plan:StructuredItinerary,val details:List<String>,val filled:Int,val tight:Int,
    val estimates:Map<WalkGap,Int> = emptyMap()
)

/** The road layer supplies the route and mode. Only nearby, valid matched
 * endpoints may contribute minutes to the itinerary. No speed conversion
 * from a marker-to-marker straight line is ever used as a fallback. */
internal fun RouteResult.usableRoad():Boolean=
    source in setOf("OSRM","离线 OSM") && durationMinutes in 1..1440 && distanceMeters>0 &&
    startOffset in 0..60 && endOffset in 0..60 && points.size>=2 &&
    points.all{it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0} &&
    points.any{it!=points.first()}

internal fun StructuredItinerary.walkingGaps():List<WalkGap> = buildList {
    for((d,day) in this@walkingGaps.days.withIndex()){
        val indices=day.items.indices.filter{!day.items[it].alternative}
        for((a,b) in indices.zipWithNext()){
            val before=day.items[a]
            val after=day.items[b]
            val city=before.city ?: day.city ?: continue
            val target=after.city ?: day.city ?: continue
            if(!sameTown(city,target) || !before.needsRouteTo(after,city,target))continue
            if((after.approach ?: 0)>0 || before.startTime==null || after.startTime==null || before.durationMinutes==null)continue
            if(!publicName(city) || !publicName(before.title) || !publicName(after.title))continue
            val zone=before.timezoneId ?: day.timezoneId ?: timezone
            if(zone!=(after.timezoneId ?: day.timezoneId ?: timezone))continue
            val date=day.date?.let(LocalDate::parse) ?: startDate?.let{LocalDate.parse(it).plusDays(day.dayIndex-1L)}
            val start=LocalTime.parse(before.startTime)
            val end=LocalTime.parse(after.startTime)
            val tz=ZoneId.of(zone).forDate(date)
            val base=date ?: provisionalDate
            val from=base.plusDays(before.dateShift?.toLong() ?: 0).atTime(start).uniqueTime(tz) ?: continue
            val to=base.plusDays(after.dateShift?.toLong() ?: 0).atTime(end).uniqueTime(tz) ?: continue
            val interval=Duration.between(from,to).toMinutes().toInt()
            val free=interval-before.durationMinutes-(after.gate ?: 0)-(after.extraMinutes ?: 0)
            if(free>=0)add(WalkGap(d,a,b,city,free))
        }
    }
}

internal fun StructuredItinerary.withWalks(routes:Map<WalkGap,RouteResult>):WalkReview {
    if(routes.isEmpty())return WalkReview(this,emptyList(),0,0)
    val updated=days.toMutableList()
    val details=mutableListOf<String>()
    val tight=mutableListOf<String>()
    val accepted=linkedMapOf<WalkGap,Int>()
    var filled=0
    for((leg,estimate) in routes){
        if(!estimate.usableRoad())continue
        val day=updated[leg.day]
        val from=day.items[leg.from]
        val to=day.items[leg.to]
        val minutes=estimate.durationMinutes
        val note=buildString {
            append("${estimate.source} 步行估算 ${estimate.distanceMeters} 米，约 $minutes 分钟")
            if(estimate.stairs)append("，有台阶")
            if(estimate.slopes)append("，有坡度")
            if(estimate.startOffset+estimate.endOffset>0)
                append("，距道路约 ${estimate.startOffset} / ${estimate.endOffset} 米")
            append("，按地标计算，出入口另核")
        }
        val label="D${day.dayIndex} ${from.title.take(50)} → ${to.title.take(50)}"
        val detail="$label · $note"
        details.add(detail)
        accepted[leg]=minutes
        if(leg.available<minutes){
            tight.add("$detail，比转场余量多 ${minutes-leg.available} 分钟，请提前出发或换交通方式")
            continue
        }
        val notes=listOfNotNull(to.notes?.takeIf{it.isNotBlank()},note).joinToString("\n")
        if(!safeText(notes))continue
        val items=day.items.toMutableList()
        items[leg.to]=to.copy(approach=minutes,notes=notes)
        updated[leg.day]=day.copy(items=items)
        filled++
    }
    if(details.isEmpty())return WalkReview(this,emptyList(),0,0)
    val retained=warnings.filterNot{it.endsWith(missingTravelSuffix)}
    // Run the exact same time-window checks as a model-supplied approach.
    // A failed estimate cannot replace a previously valid itinerary.
    val revised=copy(days=updated,warnings=retained+tight).checkSchedule()
    return WalkReview(revised,details,filled,tight.size,accepted)
}

private fun ParsedItem.routeItem(city:String,d:Int,n:Int)=ItemEntity(
    id="draft-$d-$n",tripId="planning",dayId="D$d",poolState=PoolState.SCHEDULED,
    type=type,title=title,city=city,address=address,sortOrder=n,createdAt="",updatedAt="",
    boarding=boarding,dropoff=dropoff,subtype=subtype,service=service,
    placeHints=placeHints.takeIf{it.isNotEmpty()}?.let{Json.encodeToString(it)}
)

/** Always try the local footpath layer. An external request needs both
 * independent consents and two eligible public, unmodified map landmarks. */
internal suspend fun StructuredItinerary.reviewWalks(
    ctx:Context,legs:List<WalkGap>,remoteAllowed:Boolean
):WalkReview=withContext(Dispatchers.IO){
    val atlas=OpenAtlas(ctx)
    CityAtlas.index(ctx)
    val found=linkedMapOf<WalkGap,RouteResult>()
    val sites=mutableMapOf<Pair<Int,Int>,Pair<ItemEntity,GeoPoint>?>()
    val mayQuery=remoteAllowed && ctx.publicInfoEnabled() && ctx.autoRoutesEnabled()
    for(leg in legs){
        ensureActive()
        val city=CityAtlas.city(leg.city) ?: leg.city
        try{
            Districts.load(ctx,city)
            suspend fun site(i:Int):Pair<ItemEntity,GeoPoint>? {
                val key=leg.day to i
                if(key in sites)return sites[key]
                val row=days[leg.day].items[i].routeItem(city,leg.day,i)
                val result=if(row.isAreaMarker(ctx,city))null else row.confirmedPoint(ctx,city)?.let{row to it}
                sites[key]=result
                return result
            }
            val a=site(leg.from) ?: continue
            val b=site(leg.to) ?: continue
            val key=roadKey(a.first,b.first,a.second,b.second)?.takeIf{it.mode=="步行"} ?: continue
            val approved=a.first.eligibleForAutomaticRouting(city) && b.first.eligibleForAutomaticRouting(city)
            val fresh=mayQuery && ctx.publicInfoEnabled() && ctx.autoRoutesEnabled()
            val r=atlas.suggest(key,approved,fresh) ?: continue
            found[leg]=r
        }catch(e:CancellationException){throw e}
        catch(_:Exception){ /* The original warning remains visible. */ }
    }
    withWalks(found)
}
