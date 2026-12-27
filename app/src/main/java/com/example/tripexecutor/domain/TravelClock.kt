package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.*

/** Only for relative arithmetic. Never expose this day as a travel date.
 * Freeze a regional clock's present offset on an undated day, so historical
 * changes to the date line cannot distort a present-day comparison. */
internal val relativeClockDate:LocalDate=LocalDate.of(2000,1,1)

internal fun ZoneId.forDate(date:LocalDate?):ZoneId=if(date==null)rules.getOffset(Instant.now()) else this

internal fun ZoneId.uncertainAcross(other:ZoneId):Boolean{
    if(this==other || rules==other.rules)return false
    val now=Instant.now()
    return rules.nextTransition(now)!=null || other.rules.nextTransition(now)!=null
}

internal fun LocalDateTime.uniqueTime(zone:ZoneId):ZonedDateTime?{
    val offset=zone.rules.getValidOffsets(this).singleOrNull() ?: return null
    return ZonedDateTime.ofStrict(this,offset,zone)
}

internal fun ItemEntity.clockStart(day:DayEntity?,defaultZoneId:String?=null):ZonedDateTime?=runCatching{
    val date=day?.date?.let(LocalDate::parse)
    val local=(date ?: relativeClockDate).plusDays(dateShift?.toLong() ?: 0).atTime(LocalTime.parse(startLocalTime))
    val zone=ZoneId.of(timezoneId ?: day?.timezoneId ?: defaultZoneId ?: "UTC")
    local.uniqueTime(zone.forDate(date))
}.getOrNull()

/** Beat.time is a clock label, so a repeated or skipped local minute cannot
 * be represented unambiguously. Never write a silently shifted minute. */
internal fun ZonedDateTime.clockAfter(minutes:Long):LocalTime?{
    val next=plusMinutes(minutes)
    return next.toLocalDateTime().uniqueTime(zone)?.toLocalTime()
}

internal fun ZonedDateTime.elapsedTo(clock:LocalTime):Long?{
    val date=if(clock<toLocalTime())toLocalDate().plusDays(1) else toLocalDate()
    val finish=date.atTime(clock).uniqueTime(zone) ?: return null
    return Duration.between(this,finish).toMinutes()
}

internal fun Book.elapsedStep(item:ItemEntity,time:String):Int?{
    val from=item.clockStart(day(item.dayId),trip.defaultTimezoneId) ?: return null
    val clock=runCatching{LocalTime.parse(time)}.getOrNull() ?: return null
    return from.elapsedTo(clock)?.toInt()
}
internal fun Book.stepAt(item:ItemEntity,offset:Long):String?=
    item.clockStart(day(item.dayId),trip.defaultTimezoneId)?.clockAfter(offset)?.toString()

/** Optional arrival zone must be explicitly identified. A later stop does
 * not by itself prove the arrival city of a train or flight. */
fun Book.ticketArrive(item:ItemEntity,arrivalZoneId:String?=item.arrivalTimezoneId):String?=
    item.finishLabel(day(item.dayId),trip.defaultTimezoneId,arrivalZoneId)

/** Explicit elapsed minutes are authoritative across zones. Two local
 * times alone cannot tell us which date is printed on the arrival ticket. */
internal fun ZonedDateTime.legMinutes(
    endLocalTime:String?,departureId:String?,arrivalId:String?
):Long? {
    if (endLocalTime==null) return null
    if (arrivalId!=null && departureId!=arrivalId) return null
    val end=runCatching { LocalTime.parse(endLocalTime) }.getOrNull() ?: return null
    return elapsedTo(end)
}

internal fun ItemEntity.clockZones(day:DayEntity?,defaultZoneId:String?):String? {
    val origin=timezoneId ?: day?.timezoneId ?: defaultZoneId
    return arrivalTimezoneId?.takeUnless { it==origin }?.let { arrival->
        (origin ?: "出发时区待核")+" → "+arrival
    }
}

internal fun ItemEntity.beforeStop(other:ItemEntity,day:DayEntity,defaultZoneId:String?):Boolean {
    if(startLocalTime==null)return false
    if(other.startLocalTime==null)return true
    val a=clockStart(day,defaultZoneId)
    val b=other.clockStart(day,defaultZoneId)
    if(a!=null && b!=null) {
        if(day.date==null) {
            val from=ZoneId.of(timezoneId ?: day.timezoneId ?: defaultZoneId ?: "UTC")
            val to=ZoneId.of(other.timezoneId ?: day.timezoneId ?: defaultZoneId ?: "UTC")
            if(from.uncertainAcross(to))return false
        }
        return a.isBefore(b)
    }
    return compareValuesBy(this,other,{ it.dateShift ?: 0 },{ it.startLocalTime })<0
}

/** Same-zone notes use two local clocks. Tickets whose clocks differ, and
 * intervals too long for a single day, use actual elapsed hours and minutes. */
internal fun Book.durationWheel(item:ItemEntity):Boolean {
    if(item.clockZones(day(item.dayId),trip.defaultTimezoneId)!=null)return true
    val span=item.durationMinutes?.toLong() ?: return false
    if(span>=1440L)return true
    val begin=item.clockStart(day(item.dayId),trip.defaultTimezoneId) ?: return false
    val finish=begin.plusMinutes(span)
    return begin.elapsedTo(finish.toLocalTime())!=span
}

internal fun Book.wheelMinutes(item:ItemEntity,until:Int,elapsed:Boolean):Int? {
    val start=item.clockStart(day(item.dayId),trip.defaultTimezoneId) ?: return null
    if(elapsed)return until.takeIf { it in 1..10080 }
    if(until !in 0..1439)return null
    return start.elapsedTo(LocalTime.ofSecondOfDay(until*60L))?.toInt()?.takeIf{it>0}
}
