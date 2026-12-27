package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*

internal enum class ConnectionCause { ENDPOINT, DEPARTURE, PROFILE, TIMING }

internal data class ChangedConnection(
    val from:ItemEntity, val to:ItemEntity, val cause:ConnectionCause,
    val planned:Int?, val gap:Long?, val net:Long?, val indoor:Boolean
){
    val needsCheck get()=(!indoor && (planned==null || cause==ConnectionCause.DEPARTURE)) ||
        to.layout() in setOf(StopLayout.RAIL,StopLayout.AIR,StopLayout.FERRY) && to.gate==null
    val reviewText:String get()=when{
        indoor->"楼内步行，按现场指引预留时间"
        cause==ConnectionCause.DEPARTURE->"出发时间有变，请核对班次或路况"
        planned==null->"新接驳待核实"
        needsCheck->"提前到站时间待核实"
        net==null->"计划路程 $planned 分钟，时刻待定"
        net<0->"缺 ${-net} 分钟"
        else->"扣除接驳和预留后，余 $net 分钟"
    }
}

/** Compare immutable revisions in route order. Never add the two old legs of
 * a removed stop or make a map request during a preview or recomposition. */
internal fun Book.connectionChanges(revised:Book):List<ChangedConnection>{
    val prior=predecessors()
    val later=revised.predecessors()
    return revised.route.mapNotNull{next->
        val from=later[next.id] ?: return@mapNotNull null
        if(from.dayId==null || from.dayId!=next.dayId || from.deliversTo(next) ||
            next.status!=ItemStatus.PLANNED)return@mapNotNull null
        val old=stop(next.id)
        val start=prior[next.id]
        val gap=revised.gapTo(from,next)
        val reason=when{
            start==null || old==null || !from.sameEndpoint(start) || !next.sameEndpoint(old)->ConnectionCause.ENDPOINT
            !sameDeparture(start,revised,from) && old.timeSensitiveLeg()->ConnectionCause.DEPARTURE
            old.preferredMode()!=next.preferredMode() || old.approach!=next.approach->ConnectionCause.PROFILE
            gap!=gapTo(start,old) || old.gate!=next.gate || old.extraMinutes!=next.extraMinutes->ConnectionCause.TIMING
            else->return@mapNotNull null
        }
        val minutes=revised.plannedApproach(next)
        val net=if(gap!=null && minutes!=null)gap-next.requiredTravel(minutes) else null
        ChangedConnection(from,next,reason,minutes,gap,net,from.sameBuildingAs(next))
    }
}
