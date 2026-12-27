package com.example.tripexecutor.data

import androidx.room.withTransaction
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.ReminderScheduler
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.map
import javax.inject.Inject

class PlanStore @Inject constructor(private val db: AppDatabase, private val dao: AppDao, private val alarms: ReminderScheduler) {
    fun watch(id: String) = db.invalidationTracker.createFlow("trips","days","items","checklists","places").map {
        db.withTransaction { if(dao.getTrip(id)!=null) read(id) else null }
    }
    suspend fun read(id: String) = db.withTransaction {
        Book(requireNotNull(dao.getTrip(id)),dao.getDays(id),dao.getTripItems(id),dao.getChecklist(id),dao.getPlaces())
    }
    suspend fun departure(id:String)=db.withTransaction{dao.captureDeparture(id)}

    internal suspend fun previewVersion(book:Book,seq:Long):PlanRestore {
        val version=requireNotNull(dao.versions(book.trip.id,seq).singleOrNull()){"这个版本已经移出历史"}
        return book.restorePlan(version)
    }

    private suspend fun persist(changes: List<Delta>) {
        changes.filter { it.kind=="day" && it.before!=null && it.before["dayIndex"]!=it.after?.get("dayIndex") }.forEach {
            val d=it.before!!.entity<DayEntity>()
            dao.upsertDay(d.copy(dayIndex=-d.dayIndex))
        }
        changes.sortedBy { if(it.after==null) 1 else 0 }.forEach { delta ->
            val r=delta.after ?: delta.before!!
            when(delta.kind) {
                "trip" -> dao.updateTrip(r.entity())
                "day" -> if(delta.after==null) dao.deleteDay(r.entity()) else dao.upsertDay(r.entity())
                "stop" -> if(delta.after==null) {
                    require(dao.getTransitDetails(r.str("tripId")!!).none { it.itemId==delta.id }) { "关联了旧版票据，可移入待排" }
                    dao.deleteItem(r.entity())
                } else dao.upsertItem(r.entity())
                "place" -> if(delta.after==null) dao.deletePlace(r.entity()) else dao.upsertPlace(r.entity())
                "check" -> if(delta.after==null) dao.deleteChecklist(r.entity()) else dao.upsertChecklist(r.entity())
            }
        }
        changes.filter{it.altersPlan()}.flatMap { listOfNotNull(it.before?.str("dayId"),it.after?.str("dayId"),it.id.takeIf { _ -> it.kind=="day" }) }.distinct().forEach { dao.invalidateRoute(it) }
    }
    private suspend fun refresh(changes: List<Delta>) {
        changes.filter { it.kind=="stop" }.forEach { alarms.cancel(it.id) }
        alarms.restore(dao)
    }
    suspend fun commit(book: Book, changes: List<Delta>, ai: Boolean,
                       record: (suspend (Long) -> Unit)? = null) {
        require(changes.isNotEmpty())
        val applied=db.withTransaction {
            val current=read(book.trip.id)
            val effective=current.mergePreview(book,changes)
            if(ai)current.requirePlannerSafe(effective)
            val revised=current.withChanges(effective)
            require(revised.items.all { it.dayId==null || revised.day(it.dayId)!=null } && revised.checks.all { it.itemId==null || revised.stop(it.itemId)!=null })
            if(ai) require((revised.issues()-current.issues().toSet()).isEmpty()) { "新方案产生冲突，请修改后再试" }
            val schedule=effective.any{it.altersPlan()}
            if(current.trip.status==TripStatus.IN_PROGRESS || effective.any{it.kind=="stop" &&
                it.after?.str("status") in setOf("ACTIVE","COMPLETED","SKIPPED") &&
                it.before?.str("status")!=it.after?.str("status")})dao.captureDeparture(current.trip.id)
            if(schedule)dao.capture(current,"调整前的计划")
            persist(effective)
            if(schedule)dao.capture(revised,effective.versionLabel(ai))
            dao.saveRevision(Revision(tripId=book.trip.id,assistant=ai,changes=Json.encodeToString(effective)))
            // The receipt belongs to this revision, even if a second edit
            // commits immediately after this transaction returns.
            if(record!=null)record(requireNotNull(dao.revisionHead(book.trip.id,ai)).seq)
            dao.trimHistory(book.trip.id)
            effective
        }
        refresh(applied)
    }
    suspend fun undo(id: String, ai: Boolean=false, target: String?=null, expectedSeq: Long?=null) {
        val reversed=db.withTransaction {
            val rev=dao.lastRevision(id,ai) ?: error("暂无可撤销的改动")
            require(expectedSeq==null || expectedSeq==rev.seq){"后续已有新改动，请先核对撤销范围"}
            val current=read(id)
            val all=Json.decodeFromString<List<Delta>>(rev.changes)
            val (chosen,keep)=all.partition { target==null || it.id==target }
            require(keep.isEmpty() || all.none(Delta::clearsLeg)) { "站间接驳与这次改动需要一起撤销" }
            require(keep.isEmpty() || !rev.assistant || all.none{it.movesToPool() || it.preservesOriginal()}) { "移入待安排与关联时段需要一起撤销" }
            require(keep.isEmpty() || all.none{it.kind=="trip" && it.before?.str("baseCurrency")!=it.after?.str("baseCurrency")}) {
                "本位币和原币金额需要一起撤销"
            }
            require(chosen.isNotEmpty()) { "上次修改不包含此项" }
            val indexed=chosen.map{it.kind}.distinct().associateWith{kind->
                current.rows(kind).associateBy{it.str("id")}
            }
            val inverse=chosen.map { d ->
                val row=indexed.getValue(d.kind)[d.id]
                val before=if(d.kind=="stop")d.before?.entity<ItemEntity>()?.row() else d.before
                val after=if(d.kind=="stop")d.after?.entity<ItemEntity>()?.row() else d.after
                val conflict="${d.label} 后来被修改过，请手动核对"
                if(before==null || after==null) {
                    // Undoing an intervening edit restores the fields, not its write timestamp.
                    // Reject every substantive change before removing a newly created row.
                    require(row==after || (row!=null && after!=null &&
                        row.filterKeys {it!="updatedAt"}==after.filterKeys {it!="updatedAt"})) { conflict }
                    require(current.items.none { it.dayId==d.id } && current.checks.none { it.itemId==d.id }) { conflict }
                    Delta(d.kind,d.id,row,before)
                } else {
                    require(row!=null) { conflict }
                    val merged=row.toMutableMap()
                    before.keys.filter { it!="updatedAt" && before[it]!=after[it] }.forEach { k ->
                        require(row[k]==after[k]) { conflict }
                        merged[k]=before.getValue(k)
                    }
                    Delta(d.kind,d.id,row,JsonObject(merged))
                }
            }
            val newer=ai && dao.revisionHead(id,false)?.seq?.let { it>rev.seq }==true
            if(rev.assistant)current.requireSafeUndo(inverse,chosen)
            val restored=current.withChanges(inverse)
            if(keep.isNotEmpty() || newer){
                if(inverse.any{it.altersPlan()}){
                    val later=if(newer)dao.historyForTrip(id,rev.seq).flatMap {
                        Json.decodeFromString<List<Delta>>(it.changes)
                    } else emptyList()
                    current.requireCompatibleConnections(restored,all,later)
                }
                for(delta in inverse)if(delta.kind=="stop" && delta.after!=null){
                    val row=requireNotNull(restored.stop(delta.id))
                    val old=current.stop(delta.id)
                    if(old==null || old.dayId!=row.dayId || old.sortOrder!=row.sortOrder) {
                        require(restored.on(row.dayId).none{it.id!=row.id && it.sortOrder==row.sortOrder}){
                            if(newer)"原位置已安排其他行程，请先核对顺序" else "这次调整的顺序相互关联，请整次撤销"
                        }
                    }
                }
            }
            if(keep.isNotEmpty()){
                require(all.none{it.kind in setOf("trip","day")} || all.none{it.kind=="stop" && it.before?.str("travelWindow")!=it.after?.str("travelWindow")}) {
                    "乘车建议与日期需要一起撤销"
                }
            }
            require(restored.items.count { it.status==ItemStatus.ACTIVE }<=1 && restored.items.all { it.dayId==null || restored.day(it.dayId)!=null }) { "当前进度已改变" }
            val schedule=inverse.any{it.altersPlan()}
            if(schedule)dao.capture(current,"撤销前的计划")
            persist(inverse)
            if(schedule)dao.capture(restored,"已撤销 · "+chosen.first().label.take(60))
            if(keep.isEmpty()) dao.removeRevision(rev) else dao.saveRevision(rev.copy(changes=Json.encodeToString(keep)))
            inverse
        }
        refresh(reversed)
    }
}
