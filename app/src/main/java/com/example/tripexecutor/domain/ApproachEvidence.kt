package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*

/** Planned allowances stay in the editable Book. Only a usable observation,
 * an explicit estimate or an already completed connection can drive a clock. */
internal data class ApproachEvidence(val minutes:Int,val proof:ConnectionClock?=null,val covered:Boolean=false) {
    // A partial walk can still show a shortfall in legTiming. A compact
    // surface without room for its caveat must not present it as a full leg.
    val doorMinutes get()=minutes.takeUnless{proof?.streetOnly==true}
    val displayMinutes get()=doorMinutes?.let{proof?.let{p->(p.seconds+59)/60} ?: it}
}

internal fun Book.approachEvidence(from:ItemEntity?,to:ItemEntity,
                                   nowMillis:Long=System.currentTimeMillis()):ApproachEvidence? {
    if(from!=null && (from.status==ItemStatus.SKIPPED || from.tripId!=to.tripId ||
            to.unboundOvernightFrom(from)))return null
    val planned=plannedApproach(to) ?: return null
    if(from?.deliversTo(to)==true)return ApproachEvidence(0,covered=true)
    if(planned<=0)return null
    val mode=to.preferredMode()
    val proof=clockFor(to)?.takeIf{mode==null || mode==it.mode}
    if(proof==null){
        if(mode==null && (to.isAiSuggestion() || to.stationSources()?.incomingReceipt!=null))return null
        return ApproachEvidence(planned)
    }
    if(from==null || !proof.valid() || !proof.fresh(nowMillis) ||
        proof.fromVisit!=from.stationSources()?.cloudVisit ||
        proof.variable && (proof.departure==null || proof.departure!=departureSeconds(from)))return null
    return ApproachEvidence(maxOf(planned,(proof.seconds+59)/60),proof)
}

internal fun Book.approachTo(to:ItemEntity,nowMillis:Long=System.currentTimeMillis()):ApproachEvidence? {
    val from=on(to.dayId).takeWhile{it.id!=to.id}.lastOrNull{it.status!=ItemStatus.SKIPPED}
    return approachEvidence(from,to,nowMillis)
}
