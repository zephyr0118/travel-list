package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import kotlinx.serialization.json.*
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
            val needed=s.requiredTravel()
            if(gap!=null && gap<needed){
                require(!s.protected() && s.fixedLevel==FixedLevel.FLEXIBLE){"${s.title} 已保留，先缩短前一站"}
                val start=s.startLocalTime.plusMinutesSafe((needed-gap).toInt())
                val shifted=s.copy(startLocalTime=start,endLocalTime=null,updatedAt=Instant.now().toString())
                previous=shifted
                moved[s.id]=shifted
            }else previous=s
        }
    }
    val revised=changes.map{delta->
        moved.remove(delta.id)?.let {delta.copy(after=it.row())} ?: delta
    } + moved.values.map{Delta("stop",it.id,stop(it.id)!!.row(),it.row())}
    require((withChanges(revised).issues()-issues().toSet()).isEmpty()){"不能自动消除冲突，请手动核对"}
    return revised
}

data class VisitWindow(val lastEntry:LocalTime?,val close:LocalTime?) {
    fun check(arrival:LocalTime,stay:Int):String? {
        if(lastEntry!=null && arrival>lastEntry)return "超过最晚入场 ${Duration.between(lastEntry,arrival).toMinutes()} 分钟"
        if(close!=null && Duration.between(arrival,close).toMinutes()<stay)return "闭馆前停留时间不足"
        return null
    }
}
fun Book.money()=items.filter{it.dayId!=null && it.status!=ItemStatus.SKIPPED && (it.currency ?: trip.baseCurrency)==trip.baseCurrency}
    .sumOf{it.actualCostMinor ?: it.expectedCostMinor ?: 0L}

fun ItemEntity.requiredTravel()=(approach ?: 0)+(gate ?: 0)+(extraMinutes ?: 0)
