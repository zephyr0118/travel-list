package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.forDate
import com.example.tripexecutor.domain.uniqueTime
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** An offset is not permission to skip a day. A shifted stop must follow a
 * real change of local calendar day, or continue a previously established
 * local date. The ordinary instant checks still apply to every connection.
 * With a one-day elapsed interval and a west-to-east date-line crossing the
 * arrival can legitimately be two calendar dates after departure. */
internal fun StructuredItinerary.shiftConflicts():List<String> {
    if(days.none{day->day.items.any{(it.dateShift ?: 0)!=0}})return emptyList()
    val problems=mutableListOf<String>()
    val first=startDate?.let(LocalDate::parse)
    var confirmed:LocalDate?=null
    var trustedZone:ZoneId?=null
    var previous=false
    var previousEnd:java.time.ZonedDateTime?=null
    for(day in days){
        val date=day.date?.let(LocalDate::parse) ?: first?.plusDays(day.dayIndex-1L)
        val base=date ?: provisionalDate.plusDays(day.dayIndex-1L)
        for(stop in day.items){
            val shift=stop.dateShift ?: 0
            val label="D${day.dayIndex} ${stop.title.take(60)}"
            if(shift !in -2..2 || shift!=0 && (stop.alternative || stop.startTime==null)){
                problems.add("$label · 跨日站点应按实际日期安排，备选或没有开始时刻不能推移日期")
                continue
            }
            if(stop.alternative)continue
            val begin=base.plusDays(shift.toLong())
            val zone=ZoneId.of(stop.timezoneId ?: day.timezoneId ?: timezone)
            val arrival=stop.arrivalTimezoneId?.let(ZoneId::of) ?: zone
            val local=stop.startTime?.let{begin.atTime(LocalTime.parse(it)).uniqueTime(zone.forDate(date))}
            val minutes=stop.durationMinutes?.takeIf{it in 1..1440}
            val finish=if(local!=null && minutes!=null && (date!=null || !changingOffset(zone,arrival)))
                local.plusMinutes(minutes.toLong()).withZoneSameInstant(arrival.forDate(date)).toLocalDate() else null
            // An explicit approach can itself cross midnight, for example
            // the 23:40–00:10 walk from a late train to a hotel. Require
            // positive travel time across the boundary, in the same zone.
            val approach=stop.approach?.takeIf{it in 1..1440}
            val crosses=if(shift==1 && local!=null && approach!=null && date!=null &&
                trustedZone?.rules==zone.rules && previousEnd!=null){
                val end=local.minusMinutes((stop.gate ?: 0).toLong()+(stop.extraMinutes ?: 0))
                val start=end.minusMinutes(approach.toLong())
                start.toLocalDate()==base && end.toLocalDate()==begin &&
                    previousEnd.toLocalDate()==base && !start.isBefore(previousEnd)
            }else false
            val continued=crosses || confirmed==begin && trustedZone?.rules==zone.rules
            val incoming=shift==-1 && !previous && day.dayIndex==1 && finish==base &&
                stop.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)
            if(shift!=0 && !continued && !incoming)
                problems.add("$label · 没有能证实当地日期改变的跨夜或跨区行程，请按真实日期安排并核对出发与抵达时区")
            confirmed=when{
                finish!=null && finish!=begin->finish
                continued && shift!=0->begin
                else->null
            }
            previousEnd=if(local!=null && date!=null)
                local.plusMinutes((minutes ?: 0).toLong()).withZoneSameInstant(arrival) else null
            trustedZone=arrival
            previous=true
        }
    }
    return problems
}

internal fun localDayPrefix(shift:Long,base:LocalDate?):String=when(shift){
    0L->""
    1L->"次日 "
    -1L->"前一日 "
    else->if(base!=null)"${base.plusDays(shift)} " else "${kotlin.math.abs(shift)} 天"+(if(shift>0)"后 " else "前 ")
}
