package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.*
import java.time.format.DateTimeFormatter

fun Book.at(s:ItemEntity):ZonedDateTime? {
    val d=day(s.dayId) ?: return null
    if(d.date==null || (s.timezoneId ?: d.timezoneId ?: trip.defaultTimezoneId)==null)return null
    return s.clockStart(d,trip.defaultTimezoneId)
}

fun Book.gapTo(a:ItemEntity,z:ItemEntity):Long? {
    val duration=(a.durationMinutes ?: return null)+departureOffset(a)
    val from=at(a)
    val to=at(z)
    if(from!=null && to!=null) return Duration.between(from,to).toMinutes()-duration
    if(a.dayId!=z.dayId)return null
    val d=day(a.dayId)
    if(d?.date!=null)return null
    val zone=d?.timezoneId ?: trip.defaultTimezoneId
    val left=a.timezoneId ?: zone
    val right=z.timezoneId ?: zone
    if((left==null)!=(right==null))return null
    if(left!=null && right!=null && left!=right &&
        runCatching{ZoneId.of(left).uncertainAcross(ZoneId.of(right))}.getOrDefault(true))return null
    val first=a.clockStart(d,zone) ?: return null
    val last=z.clockStart(d,zone) ?: return null
    return Duration.between(first,last).toMinutes()-duration
}

data class ClockGuide(val tripTime:ZonedDateTime,val live:Boolean,val margin:Connection?,val via:ItemEntity?) {
    fun clock(t:ZonedDateTime):String {
        val local=t.withZoneSameInstant(tripTime.zone)
        val pattern=if(local.toLocalDate()==tripTime.toLocalDate()) "HH:mm" else "MM/dd HH:mm"
        return DateTimeFormatter.ofPattern(pattern).format(local)
    }
}

// Browsing uses the last scheduled finish before boarding. Only today's active stop gets a countdown.
fun Book.guide(s:ItemEntity,ticket:ItemEntity,now:Instant):ClockGuide? {
    val here=at(s) ?: return null
    val train=at(ticket) ?: return null
    val live=current?.id==s.id && here.toLocalDate()==now.atZone(here.zone).toLocalDate() &&
        (s.status==ItemStatus.ACTIVE || route.any {it.actualCompletedAt!=null && it.dayId==s.dayId})
    val via=if(live || s.id==ticket.id) null else route.dropWhile {it.id!=s.id}
        .takeWhile {it.id!=ticket.id}.lastOrNull {it.status !in setOf(ItemStatus.SKIPPED,ItemStatus.COMPLETED)}
    val base=when {
        live->now
        via!=null && via.durationMinutes!=null ->at(via)?.plusMinutes(via.durationMinutes.toLong())?.toInstant()
        else->null
    }
    val margin=connection(train,base ?: train.toInstant(),approachTo(ticket,now.toEpochMilli())?.doorMinutes,ticket.gate,ticket.extraMinutes ?: 0)
    return ClockGuide(here,live,margin,via.takeIf {base!=null})
}
