package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*

/** An assistant undo can cross later manual edits. A cleared approach has
 * no fields left for a field-by-field conflict check to compare. Validate
 * restored travel against its original pair, and newer travel against the
 * current pair. Walk times are independent of the departure clock. */
internal fun Book.requireCompatibleConnections(
    restored:Book, original:List<Delta>, later:List<Delta>
) {
    // Reverse the journal only in memory. The earliest before-image for
    // each changed id wins, including a subsequently removed origin.
    val before=withChanges((original+later).asReversed()
        .filter{it.kind=="trip" || it.kind=="day" || it.kind=="stop"}
        .map{it.copy(before=it.after,after=it.before)})
    val earlier=before.predecessors()
    val current=predecessors()
    val after=restored.predecessors()
    fun Book.matches(next:ItemEntity,source:ItemEntity?):Boolean {
        val s=stop(next.id) ?: return false
        if(!next.sameEndpoint(s) || next.approach!=s.approach || next.preferredMode()!=s.preferredMode() ||
            next.arrivalHint!=s.arrivalHint || next.arrivalContext!=s.arrivalContext ||
            s.status==ItemStatus.SKIPPED || day(s.dayId)?.primaryCity!=restored.day(next.dayId)?.primaryCity)return false
        if(s.travelEvidence!=next.travelEvidence){
            val a=s.stationSources()
            val b=next.stationSources()
            if(a?.incomingReceipt!=b?.incomingReceipt || a?.reviewedOrigin!=b?.reviewedOrigin ||
                a?.connectionClock!=b?.connectionClock)return false
        }
        val target=after[next.id]
        if(source==null || target==null)return source==null && target==null
        return source.sameEndpoint(target) && (!s.timeSensitiveLeg() || sameDeparture(source,restored,target))
    }
    for(next in restored.route){
        if(next.status!=ItemStatus.PLANNED || next.approach==null && next.preferredMode()==null &&
            next.arrivalHint==null && next.travelEvidence?.contains("\"incomingReceipt\"")!=true)continue
        require(matches(next,current[next.id]) || before.matches(next,earlier[next.id])){
            "抵达"+next.title+"的地点或出发时间后来有变，请先核对接驳，原行程已保留"
        }
    }
    val newProblems=restored.issues()-(issues()+before.issues()).toSet()
    require(newProblems.isEmpty()){newProblems.first()+"，请先核对后续修改"}
}
