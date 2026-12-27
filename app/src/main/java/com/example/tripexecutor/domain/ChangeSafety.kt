package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Enforce at the write boundary as well as during proposal checks. A preview
 * may describe a fact, but the planner cannot record an arrival, payment or
 * purchase, reverse one, or delete an item. */
internal fun Book.requirePlannerSafe(changes:List<Delta>) {
    val locked=items.filter{it.protected() || it.actualCostMinor!=null}
    requireLockedConnections(locked, changes)
    checkPlannedFacts(changes,locked)
}

private fun Book.requireLockedConnections(locked:List<ItemEntity>, changes:List<Delta>) {
    // Proposal generation can show an alternative without touching its locked
    // neighbour. Applying it still requires a new, explicitly reviewed connection.
    if(locked.any{it.approach!=null || "｜抵达" in it.sourceType.orEmpty()}) {
        val before=predecessors()
        val revised=withChanges(changes)
        val after=revised.predecessors()
        for(next in locked){
            if(next.approach==null && "｜抵达" !in next.sourceType.orEmpty())continue
            val a=before[next.id]
            val b=after[next.id]
            if(a!=null && b!=null && next.timeSensitiveLeg() && !sameDeparture(a,revised,b)){
                require(next.status!=ItemStatus.PLANNED){
                    "抵达"+next.title+"的班次或路况可能已变，请先在站间交通中核对。票务和原计划已保留。"
                }
            }
            require(a==null && b==null || a?.sameEndpoint(b)==true) {
                "这会改变抵达${next.title}的接驳，原行程已保留。请先核对路程。"
            }
        }
    }
}

private fun Book.checkPlannedFacts(changes:List<Delta>,locked:List<ItemEntity>) {
    for(change in changes) {
        val after=requireNotNull(change.after){"请在行程里手动删除"}
        val before=change.before
        fun differs(vararg keys:String)=keys.any{before?.str(it)!=after.str(it)}
        when(change.kind){
            "stop"->{
                val old=stop(change.id)
                val updated=after.entity<ItemEntity>()
                if(old!=null && (old.photoUri!=null || old.notePhotos!=null) &&
                    (updated.photoUri!=old.photoUri || updated.notePhotos!=old.notePhotos)) {
                    require(changes.any{c->c.preservesOriginal() && c.after?.str("title")==old.title &&
                        c.after.str("photoUri")==old.photoUri && c.after.str("notePhotos")==old.notePhotos}){
                        "请保留原站及其照片，一起移到待安排"
                    }
                }
                require(updated.id==change.id && updated.tripId==trip.id)
                require(updated.status==(old?.status ?: ItemStatus.PLANNED) &&
                    !differs("actualCompletedAt","arrivedAt","skippedAt","purchased","actualCostMinor","payer")) {
                    "打卡、购票和实付请在行程中亲自确认"
                }
                if(old!=null && (old.protected() || old.actualCostMinor!=null)) {
                    val allowed=setOf("notes","reminderMinutesBefore","reminderEnabled","updatedAt")
                    require(before!=null && (before.keys+after.keys).all{it in allowed || before[it]==after[it]}) {
                        "${old.title} 已锁定或有实际记录，仅可补充备注和提醒"
                    }
                }
            }
            "day"->if(locked.any{it.dayId==change.id})require(!differs("date","timezoneId","dayIndex","primaryCity")){
                "当天有保护项，请先核对日期和地点"
            }
            "trip"->{
                if(locked.isNotEmpty())require(!differs("startDate","endDate","defaultTimezoneId")){
                    "先核对已锁定的日期与时区"
                }
                if(trip.budgetMinor!=null || items.any{it.currency==null && (it.expectedCostMinor!=null || it.actualCostMinor!=null)})
                    require(!differs("baseCurrency")){"切换本位币时需要保留原币金额，请在旅行资料中核对"}
            }
        }
    }
}

/** An assistant undo can skip past manual edits. A payment, ticket or check-in
 * recorded since the proposal must survive even when the undo would only
 * touch different columns (e.g. the departure time). */
internal fun Book.requireSafeUndo(inverse:List<Delta>, originals:List<Delta>) {
    val locked=items.filter { it.protected() || it.actualCostMinor!=null }
    if(locked.isEmpty())return
    val byId=originals.associateBy{it.id}
    val personal=setOf("updatedAt","notes","reminderMinutesBefore","reminderEnabled")
    val protectedFields=setOf("purchased","fixedLevel","priority","status","actualCostMinor","bufferLocked")
    val newlyProtected=locked.filter { row->
        val original=byId[row.id]?.after ?: return@filter true
        val current=row.row()
        protectedFields.any { original.str(it)!=current.str(it) }
    }
    if(newlyProtected.isEmpty())return
    requireLockedConnections(newlyProtected,inverse)
    val lockedIds=newlyProtected.mapTo(hashSetOf()){it.id}
    for(change in inverse) {
        fun differs(vararg keys:String)=keys.any{change.before?.str(it)!=change.after?.str(it)}
        when(change.kind) {
            "day" -> if(newlyProtected.any{it.dayId==change.id}) {
                require(!differs("date","timezoneId","dayIndex","primaryCity")){"当天已有新锁定或实际记录，无法撤销日期"}
            }
            "trip" -> if(newlyProtected.isNotEmpty()) {
                require(!differs("startDate","endDate","defaultTimezoneId")){"行程已有新锁定或实际记录，无法撤销日期"}
            }
            "stop" -> if(change.id in lockedIds) {
                val before=change.before
                val after=change.after
                require(before!=null && after!=null && (before.keys+after.keys).all { it in personal || before[it]==after[it] }) {
                    "这站后来已锁定或有实际记录，撤销会影响行程，请先核对"
                }
            }
        }
    }
}

internal fun ItemEntity.sameEndpoint(other:ItemEntity?)=other!=null && id==other.id &&
    dayId==other.dayId && city==other.city && routeTitle()==other.routeTitle() && address==other.address &&
    boarding==other.boarding && dropoff==other.dropoff && longitude==other.longitude &&
    latitude==other.latitude && datum==other.datum && type==other.type &&
    entranceNote==other.entranceNote && service==other.service && localName==other.localName

internal fun Book.predecessors():Map<String,ItemEntity?> = buildMap {
    for(day in items.groupBy{it.dayId}.values) {
        var prior:ItemEntity?=null
        for(stop in day.sortedBy{it.sortOrder}){
            // An older ticket may only have a label and an allowance, not
            // a station name. Its budget still belongs to the preceding
            // stop. Treat it as an endpoint without inventing a map pin.
            val timedTicket=stop.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT) &&
                (stop.approach!=null || stop.gate!=null || stop.purchased==true || stop.preferredMode()!=null)
            if(stop.status==ItemStatus.SKIPPED || !stop.needsPin() && !timedTicket &&
                stop.travelEvidence?.contains("\"cloudVisit\"")!=true)continue
            put(stop.id,prior)
            prior=stop
        }
    }
}

/** Travel time belongs to a pair of endpoints, not to the destination in
 * isolation. Invalidate a stale adjacent leg in the same undoable transaction. */
internal fun Book.refreshConnections(changes:List<Delta>,explicit:Set<String>,assistant:Boolean):List<Delta>{
    if(changes.none{it.kind in setOf("trip","day","stop")})return changes
    val revised=withChanges(changes)
    val before=predecessors()
    val after=revised.predecessors()
    val edits=changes.associateBy{it.id}.toMutableMap()
    val current=items.associateBy{it.id}
    for(next in revised.items) {
        val old=current[next.id] ?: continue
        var confirmed=false
        // Old plans with a skipped origin keep their stale budget suppressed.
        // Only an explicit, newly reviewed pair may restore the transfer clock.
        if(!assistant && next.id in explicit && next.approach!=null && next.status==ItemStatus.PLANNED &&
            revised.skippedOrigin(next)){
            val from=after[next.id]
            val day=revised.day(next.dayId)
            val edit=edits[next.id]
            val record=edit?.after
            if(from!=null && day!=null && edit!=null && record!=null){
                val source=next.stationSources() ?: StationSources(emptyList())
                confirmed=true
                val updated=source.copy(reviewedOrigin=next.reviewedOriginKey(from,day),incomingReceipt=null,connectionClock=null)
                edits[next.id]=edit.copy(after=JsonObject(record+("travelEvidence" to JsonPrimitive(updated.stored()))))
            }
        }
        if(next.status==ItemStatus.SKIPPED || old.approach==null && "｜抵达" !in old.sourceType.orEmpty() &&
            old.arrivalHint==null && old.travelEvidence?.contains("\"incomingReceipt\"")!=true &&
            old.travelEvidence?.contains("\"reviewedOrigin\"")!=true &&
            old.travelEvidence?.contains("\"departureShift\"")!=true)continue
        val a=before[next.id]
        val b=after[next.id]
        val same=next.sameEndpoint(old) && (a==null && b==null || a?.sameEndpoint(b)==true)
        val moved=same && a!=null && b!=null && !sameDeparture(a,revised,b) && old.timeSensitiveLeg()
        if(same && !moved)continue
        if(assistant && (old.protected() || old.actualCostMinor!=null))continue
        val supplied=next.id in explicit
        val original=edits[next.id]?.after ?: next.row()
        val r=original.toMutableMap()
        if(!supplied){
            r["approach"]=JsonNull
            val source=next.sourceType?.substringBefore("｜抵达").orEmpty()
            val retain=if(moved)next.preferredMode()?.let{"｜抵达"+it}.orEmpty() else ""
            r["sourceType"]=JsonPrimitive((source+retain).ifEmpty{null})
        }
        r["arrivalHint"]=JsonNull
        r["arrivalContext"]=JsonNull
        // A clock edit keeps the opaque link for a *new* time window. A
        // spatial edit cannot inherit either the previous leg or its alert.
        if(!same && !confirmed)next.stationSources()?.takeIf{it.incomingReceipt!=null || it.reviewedOrigin!=null || it.departureShift!=null}?.let{source->
            r["travelEvidence"]=JsonPrimitive(source.withoutLeg())
        }
        if(r!=original)edits[next.id]=Delta("stop",next.id,old.row(),JsonObject(r))
    }
    return edits.values.toList()
}

internal fun Book.departureSeconds(stop:ItemEntity):Long? {
    val duration=stop.durationMinutes ?: return null
    return at(stop)?.plusMinutes(duration.toLong()+departureOffset(stop))?.toEpochSecond()
}

internal fun Book.sameDeparture(a:ItemEntity,revised:Book,b:ItemEntity):Boolean {
    val was=departureSeconds(a)
    val now=revised.departureSeconds(b)
    val dayA=day(a.dayId)
    val dayB=revised.day(b.dayId)
    val zone=a.arrivalTimezoneId ?: a.timezoneId ?: dayA?.timezoneId ?: trip.defaultTimezoneId
    val changed=b.arrivalTimezoneId ?: b.timezoneId ?: dayB?.timezoneId ?: revised.trip.defaultTimezoneId
    if(zone!=changed || dayA?.date!=dayB?.date)return false
    if(was!=null || now!=null)return was==now
    return a.startLocalTime==b.startLocalTime && a.durationMinutes==b.durationMinutes &&
        a.endLocalTime==b.endLocalTime && a.dateShift==b.dateShift
}

internal fun Delta.clearsLeg()=kind=="stop" && before!=null && after!=null &&
    (before.str("approach")!=null && after.str("approach")==null ||
     "｜抵达" in before.str("sourceType").orEmpty() && "｜抵达" !in after.str("sourceType").orEmpty() ||
     before.str("travelEvidence")?.contains("\"incomingReceipt\"")==true &&
         after.str("travelEvidence")?.contains("\"incomingReceipt\"")!=true)

internal fun Delta.preservesOriginal()=kind=="stop" && before==null && after?.str("dayId")==null &&
    (after?.str("photoUri")!=null || after?.str("notePhotos")!=null)
