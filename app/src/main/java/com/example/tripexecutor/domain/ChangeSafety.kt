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
        val after=withChanges(changes).predecessors()
        for(next in locked){
            if(next.approach==null && "｜抵达" !in next.sourceType.orEmpty())continue
            val a=before[next.id]
            val b=after[next.id]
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

private fun ItemEntity.sameEndpoint(other:ItemEntity?)=other!=null && id==other.id &&
    dayId==other.dayId && city==other.city && title==other.title && address==other.address &&
    boarding==other.boarding && dropoff==other.dropoff && longitude==other.longitude &&
    latitude==other.latitude && datum==other.datum

private fun Book.predecessors():Map<String,ItemEntity?> = buildMap {
    for(day in items.groupBy{it.dayId}.values) {
        var prior:ItemEntity?=null
        for(stop in day.sortedBy{it.sortOrder}){
            if(stop.status==ItemStatus.SKIPPED || !stop.needsPin())continue
            put(stop.id,prior)
            prior=stop
        }
    }
}

/** Travel time belongs to a pair of endpoints, not to the destination in
 * isolation. Invalidate a stale adjacent leg in the same undoable transaction. */
internal fun Book.refreshConnections(changes:List<Delta>,explicit:Set<String>,assistant:Boolean):List<Delta>{
    if(changes.none{it.kind=="stop"} || items.none{it.approach!=null || "｜抵达" in it.sourceType.orEmpty()})return changes
    val revised=withChanges(changes)
    val before=predecessors()
    val after=revised.predecessors()
    val edits=changes.associateBy{it.id}.toMutableMap()
    val current=items.associateBy{it.id}
    for(next in revised.items) {
        val old=current[next.id] ?: continue
        if(old.approach==null && "｜抵达" !in old.sourceType.orEmpty() || next.id in explicit)continue
        val a=before[next.id]
        val b=after[next.id]
        if(next.sameEndpoint(old) && (a==null && b==null || a?.sameEndpoint(b)==true))continue
        if(next.approach==null && "｜抵达" !in next.sourceType.orEmpty())continue
        if(assistant && (old.protected() || old.actualCostMinor!=null))continue
        val r=edits[next.id]?.after ?: next.row()
        val source=next.sourceType?.substringBefore("｜抵达")?.ifEmpty{null}
        edits[next.id]=Delta("stop",next.id,old.row(),JsonObject(r+mapOf(
            "approach" to JsonNull, "sourceType" to JsonPrimitive(source))))
    }
    return edits.values.toList()
}

internal fun Delta.clearsLeg()=kind=="stop" && before!=null && after!=null &&
    (before.str("approach")!=null && after.str("approach")==null ||
     "｜抵达" in before.str("sourceType").orEmpty() && "｜抵达" !in after.str("sourceType").orEmpty())
