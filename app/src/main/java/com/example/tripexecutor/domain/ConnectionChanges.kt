package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*

internal const val STREET_ONLY_NOTICE="仅到临街侧，进出另计"

internal enum class ConnectionCause { ENDPOINT, DEPARTURE, PROFILE, TIMING }

internal data class ChangedConnection(
    val from:ItemEntity, val to:ItemEntity, val cause:ConnectionCause,
    val planned:Int?, val gap:Long?, val net:Long?, val indoor:Boolean,
    val renewed:Boolean=false,val streetOnly:Boolean=false
){
    val needsCheck get()=(!indoor && (planned==null || cause==ConnectionCause.DEPARTURE && !renewed)) ||
        to.layout() in setOf(StopLayout.RAIL,StopLayout.AIR,StopLayout.FERRY) && to.gate==null
    val reviewText:String get()=when{
        indoor->"楼内步行，按现场指引预留时间"
        cause==ConnectionCause.DEPARTURE && !renewed->"出发时间有变，请核对班次或路况"
        planned==null->"新接驳待核实"
        needsCheck->"提前到站时间待核实"
        streetOnly && net!=null && net<0->"仅临街段就缺 ${-net} 分钟，进出另计"
        streetOnly->"路段约 $planned 分钟，$STREET_ONLY_NOTICE"
        net==null->"计划路程 $planned 分钟，时刻待定"
        net<0->"缺 ${-net} 分钟"
        else->"扣除接驳和预留后，余 $net 分钟"
    }
}

/** Stable ordering within a risk tier. Never turn the timetable gap into
 * an estimated trip duration or spend a request to calculate the order. */
internal fun ChangedConnection.routePriority():Int=when{
    to.departureAnchor() || to.purchased==true || to.fixedLevel==FixedLevel.HARD ||
        Regex("末班|末趟|最后一班|轮渡|机场|航站楼|高铁|检票|安检").containsMatchIn(to.title+" "+to.bookingNote.orEmpty())->0
    to.lastEntry!=null || to.closingTime!=null || to.reserved() ||
        (net ?: gap ?: Long.MAX_VALUE)<=15L->1
    to.timeSensitiveLeg() || from.city!=null && to.city!=null && from.city!=to.city->2
    else->3
}

internal fun ChangedConnection.needsRoute()=needsCheck && !indoor && to.status==ItemStatus.PLANNED &&
    (planned==null || cause==ConnectionCause.DEPARTURE && !renewed)

internal fun List<ChangedConnection>.routeQueue()=filter{it.needsRoute()}
    .distinctBy{it.from.id to it.to.id}.sortedBy{it.routePriority()}

/** Compare immutable revisions in route order. Never add the two old legs of
 * a removed stop or initiate map requests when reading or recomposing. */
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
        val evidence=revised.approachEvidence(from,next)
        val proof=evidence?.proof
        val minutes=evidence?.minutes
        val net=if(gap!=null && minutes!=null)gap-next.requiredTravel(minutes) else null
        val renewed=proof!=null && proof.mode==next.preferredMode() && minutes==(proof.seconds+59)/60
        ChangedConnection(from,next,reason,minutes,gap,net,from.sameBuildingAs(next),renewed,
            streetOnly=proof?.streetOnly==true)
    }
}
