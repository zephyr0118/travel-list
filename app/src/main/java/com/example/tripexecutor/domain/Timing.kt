package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.*

/** Only shift forward in days touched by the proposal. Never change a lock or use
 * an unknown travel time as a verified route. The result is always re-previewed. */
fun Book.repair(changes:List<Delta>):List<Delta> {
    val candidate=withChanges(changes)
    val affected=changes.flatMap { listOfNotNull(it.before?.str("dayId"),it.after?.str("dayId")) }.toSet()
    val moved=mutableMapOf<String,ItemEntity>()
    for (d in affected) {
        var previous:ItemEntity?=null
        for(s in candidate.on(d).filter{it.status!=ItemStatus.SKIPPED}) {
            if(s.startLocalTime==null) continue
            val gap=previous?.let{candidate.gapTo(it,s)}
            val needed=s.requiredTravel(candidate.plannedApproach(s))
            if(gap!=null && gap<needed){
                require(!s.protected() && s.actualCostMinor==null && s.fixedLevel==FixedLevel.FLEXIBLE){"${s.title} 已保留，先缩短前一站"}
                val departure=requireNotNull(s.clockStart(candidate.day(s.dayId),candidate.trip.defaultTimezoneId)){"开始时刻待确认"}
                val movedStart=departure.plusMinutes(needed-gap)
                require(movedStart.toLocalDate()==departure.toLocalDate()){"调整将跨日，请先选目标日期"}
                val start=requireNotNull(departure.clockAfter(needed-gap)){"当地时区切换，请确认时刻"}.toString()
                val shifted=s.copy(startLocalTime=start,endLocalTime=null)
                previous=shifted
                moved[s.id]=shifted
            }else previous=s
        }
    }
    // Moving the parent must move its timed steps as well. The shared
    // proposal path validates local-clock transitions and retains the
    // original order, without mutating the previously accepted revision.
    val moves=if(moved.isEmpty()) emptyList() else candidate.propose(moved.values.map { row ->
        Op("stop",row.id,mapOf(
            "startLocalTime" to requireNotNull(row.startLocalTime),
            "sortOrder" to row.sortOrder.toString()
        ))
    },assistant=false)
    val merged=changes.associateBy{it.id}.toMutableMap()
    for(move in moves) {
        val prior=merged[move.id]
        merged[move.id]=prior?.copy(after=move.after) ?: move
    }
    val revised=merged.values.toList()
    require((withChanges(revised).issues()-issues().toSet()).isEmpty()){"不能自动消除冲突，请手动核对"}
    return revised
}

data class VisitWindow(val lastEntry:LocalTime?,val close:LocalTime?) {
    fun check(arrival:ZonedDateTime,stay:Int):String? {
        fun time(clock:LocalTime)=arrival.toLocalDate().atTime(clock).uniqueTime(arrival.zone)
        if(lastEntry!=null){
            val gate=time(lastEntry) ?: return "当地时区切换，最晚入场待确认"
            if(arrival.isAfter(gate))return "超过最晚入场 ${Duration.between(gate,arrival).toMinutes()} 分钟"
        }
        if(close!=null){
            val end=time(close) ?: return "当地时区切换，闭馆时刻待确认"
            if(arrival.plusMinutes(stay.toLong()).isAfter(end))return "闭馆前停留时间不足"
        }
        return null
    }
    fun check(arrival:LocalTime,stay:Int):String? {
        if(lastEntry!=null && arrival>lastEntry)return "超过最晚入场 ${Duration.between(lastEntry,arrival).toMinutes()} 分钟"
        if(close!=null && Duration.between(arrival,close).toMinutes()<stay)return "闭馆前停留时间不足"
        return null
    }
}
fun Book.money()=items.filter{it.dayId!=null && it.status!=ItemStatus.SKIPPED && (it.currency ?: trip.baseCurrency)==trip.baseCurrency}
    .sumOf{it.actualCostMinor ?: it.expectedCostMinor ?: 0L}

fun ItemEntity.requiredTravel(minutes:Int?=approach)=(minutes ?: 0)+(gate ?: 0)+(extraMinutes ?: 0)
