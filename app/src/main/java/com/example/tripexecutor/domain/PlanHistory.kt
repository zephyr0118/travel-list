package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.Base64
import java.util.zip.GZIPInputStream

/** A local schedule, never a backup of the user's personal log. Real-world
 * facts come exclusively from the current Book, including after a restart. */
@Serializable private data class ScheduleImage(
    val owner:String, val start:String?, val end:String?, val zone:String?,
    val days:List<DayEntity>, val stops:List<ItemEntity>, val recorded:Set<String>
)

private fun ItemEntity.recorded()=status==ItemStatus.ACTIVE || status==ItemStatus.COMPLETED ||
    actualCompletedAt!=null || arrivedAt!=null || actualCostMinor!=null || purchased==true

internal fun Book.versionBytes():ByteArray {
    val ordered=items.sortedBy{it.id}
    val clean=ordered.map { s->
        s.copy(status=if(s.status==ItemStatus.SKIPPED)ItemStatus.SKIPPED else ItemStatus.PLANNED,
            actualCompletedAt=null,arrivedAt=null,skippedAt=null,actualCostMinor=null,payer=null,
            purchased=null,notes=null,photoUri=null,notePhotos=null,sourceText=null,updatedAt=s.createdAt)
    }
    return Json.encodeToString(ScheduleImage(trip.id,trip.startDate,trip.endDate,trip.defaultTimezoneId,
        days.sortedBy{it.dayIndex}.map{it.copy(viewMode=DayViewMode.TIMELINE,title=null)},clean,
        ordered.filter{it.recorded()}.mapTo(linkedSetOf()){it.id})).toByteArray()
}

internal data class PlanRestore(val changes:List<Delta>,val message:String)
private val imageJson=Json { ignoreUnknownKeys=true }

internal fun Book.restorePlan(version:PlanVersion):PlanRestore {
    require(trip.id==version.tripId){"这份计划属于其他旅行"}
    val raw=try{
        GZIPInputStream(Base64.getDecoder().decode(version.payload).inputStream()).use{it.readBytes()}
    }catch(_:java.io.IOException){error("这份历史计划未能完整读取，已保留现有安排")}
    val fingerprint=Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
    require(fingerprint==version.fingerprint){"这份历史计划与保存时不一致，已保留现有安排"}
    val saved=imageJson.decodeFromString<ScheduleImage>(raw.decodeToString())
    require(saved.owner==trip.id && saved.days.all{it.tripId==trip.id} && saved.stops.all{it.tripId==trip.id})
    val layout=saved.stops.associateBy{it.id}
    val plannedDays=saved.days.associateBy{it.id}
    val actual=route.lastOrNull{it.status in setOf(ItemStatus.ACTIVE,ItemStatus.COMPLETED) ||
        it.actualCompletedAt!=null || it.arrivedAt!=null}
    val cutoff=actual?.let { day(it.dayId)?.dayIndex }
    fun past(s:ItemEntity,dayIndex:Int?)=actual!=null && cutoff!=null && dayIndex!=null &&
        (dayIndex<cutoff || dayIndex==cutoff && s.sortOrder<=actual.sortOrder)
    val pinned=items.filter{it.recorded() || (it.status!=ItemStatus.SKIPPED && it.protected()) ||
        it.fixedLevel==FixedLevel.HARD || it.priority==Priority.MUST_GO || it.bufferLocked ||
        it.reserved() || past(it,day(it.dayId)?.dayIndex)}.mapTo(hashSetOf()){it.id}
    val now=Instant.now().toString()
    val diff=mutableListOf<Delta>()
    val blockedDays=items.filter{it.id in pinned}.mapNotNullTo(hashSetOf()){it.dayId}
    val original=Book(trip.copy(startDate=saved.start,endDate=saved.end,defaultTimezoneId=saved.zone),saved.days,saved.stops)
    if(blockedDays.isEmpty() && original.trip!=trip)
        diff+=Delta("trip",trip.id,trip.row(),original.trip.copy(updatedAt=now).row())
    val unavailable=hashSetOf<String>()
    // Never cascade-delete a later day. If a slot was reused, leave its
    // occupants alone and skip that historical day instead of guessing.
    for(d in saved.days){
        val current=day(d.id)
        val desired=d.copy(title=current?.title,viewMode=current?.viewMode ?: d.viewMode)
        if(current==desired)continue
        if(d.id in blockedDays || days.any{it.id!=d.id && it.dayIndex==d.dayIndex &&
                    (it.id !in plannedDays || it.id in blockedDays)}) {
            unavailable+=d.id
        }else diff+=Delta("day",d.id,current?.row(),desired.row())
    }
    val held=mutableSetOf<String>()
    var pooled=0
    for(s in saved.stops){
        val current=stop(s.id)
        if(s.id in pinned || s.dayId in unavailable || current?.dayId in unavailable ||
            past(s,plannedDays[s.dayId]?.dayIndex) || current==null && s.id in saved.recorded) {
            held+=s.id
            continue
        }
        if(current!=null && s.routeTitle()!=current.routeTitle() && (current.photoUri!=null || current.notePhotos!=null ||
                !current.notes.isNullOrBlank() || current.bookingNote!=null)) {
            held+=s.id
            continue
        }
        val restored=if(current==null)s.copy(updatedAt=now) else s.copy(
            createdAt=current.createdAt,updatedAt=current.updatedAt,notes=current.notes,
            photoUri=current.photoUri,notePhotos=current.notePhotos,sourceText=current.sourceText,
            purchased=current.purchased,payer=current.payer,actualCostMinor=current.actualCostMinor,
            skippedAt=if(s.status==ItemStatus.SKIPPED)current.skippedAt ?: now else null,
            bookingNote=if(current.routeTitle()==s.routeTitle())current.bookingNote else s.bookingNote,
            currency=if(current.expectedCostMinor!=null)current.currency else s.currency,
            expectedCostMinor=if(current.routeTitle()==s.routeTitle())current.expectedCostMinor else s.expectedCostMinor)
        if(restored!=current)diff+=Delta("stop",s.id,current?.row(),restored.copy(updatedAt=now).row())
    }
    for(s in items){
        if(s.id in layout || s.id in pinned || s.dayId==null || s.dayId in unavailable)continue
        val pooledRow=s.copy(dayId=null,poolState=PoolState.TRIP_POOL,startLocalTime=null,endLocalTime=null,
            dateShift=null,travelWindow=null,reminderEnabled=false,approach=null,arrivalHint=null,arrivalContext=null,
            sourceType=s.sourceType?.substringBefore("｜抵达"),updatedAt=now,
            travelEvidence=s.stationSources()?.withoutLeg())
        diff+=Delta("stop",s.id,s.row(),pooledRow.row())
        pooled++
    }
    val combined=withChanges(diff)
    require(combined.days.distinctBy{it.dayIndex}.size==combined.days.size){"日期顺序与当前记录冲突，请先核对日期"}
    require(combined.items.all{it.dayId==null || combined.day(it.dayId)!=null}){"部分日期已变更，请先核对"}
    // Recheck historical legs against the actual retained endpoints, not
    // against the plan we are about to replace. Never promote a stale route.
    val savedToNow=buildList {
        if(original.trip!=combined.trip)add(Delta("trip",trip.id,original.trip.row(),combined.trip.row()))
        combined.days.forEach{d->if(d!=original.day(d.id))add(Delta("day",d.id,original.day(d.id)?.row(),d.row()))}
        combined.items.forEach{s->if(s!=original.stop(s.id))add(Delta("stop",s.id,original.stop(s.id)?.row(),s.row()))}
        saved.stops.filter{combined.stop(it.id)==null}.forEach{add(Delta("stop",it.id,it.row(),null))}
    }
    val final=original.withChanges(original.refreshConnections(savedToNow,emptySet(),false))
    // Two origins are possible when merging history. A restored leg came
    // from the snapshot, a retained ticket's leg came from the current trip.
    // Validate each against its own original neighbour. A change of platform
    // or predecessor never changes the retained booking itself.
    val restoredIds=diff.filter{it.kind=="stop" && it.id in layout}.mapTo(hashSetOf()){it.id}
    val changes=refreshConnections(diff,emptySet(),false).mapNotNull{d->
        if(d.kind!="stop")d
        else if(d.id in restoredIds)d.copy(after=requireNotNull(final.stop(d.id)).row())
        else if(d.id in pinned && stop(d.id)?.status!=ItemStatus.PLANNED)null
        else d
    }.filter{it.before!=it.after}
    val revised=withChanges(changes)
    require(revised.route.filter{it.status!=ItemStatus.SKIPPED}.distinctBy{it.dayId to it.sortOrder}.size==
        revised.route.count{it.status!=ItemStatus.SKIPPED}){"原位置已有保留项目，请先核对顺序"}
    val conflicts=revised.issues()-issues().toSet()
    require(conflicts.isEmpty()){conflicts.first()+"，保留了当前行程"}
    return PlanRestore(changes,buildList{
        add("只恢复后续安排，保留打卡、照片和账目")
        if(held.isNotEmpty())add("保留 ${held.size} 站")
        if(pooled>0)add("新增的 $pooled 站移到待安排")
        if(unavailable.isNotEmpty())add("${unavailable.size} 天日期已变，维持当前安排")
    }.joinToString(" · "))
}

/** Permit unrelated local edits while a preview is open. Changes to places,
 * facts, constraints or the same field always require a new calculation. */
internal fun Book.mergePreview(base:Book,changes:List<Delta>):List<Delta> {
    if(this==base)return changes
    val stale="预览后行程已改动，请重新计算"
    require(trip==base.trip && days==base.days && items.size==base.items.size){stale}
    val permitted=setOf("updatedAt","notes","photoUri","notePhotos")
    val edits=changes.associateBy{it.kind to it.id}
    val merged=edits.toMutableMap()
    for(before in base.items) {
        val latest=requireNotNull(stop(before.id)){stale}
        if(latest==before)continue
        val from=before.row()
        val row=latest.row()
        val fields=from.keys.filter{from[it]!=row[it]}
        require(fields.all{it in permitted}){stale}
        val key="stop" to before.id
        val change=edits[key] ?: continue
        val after=requireNotNull(change.after){stale}
        require(after.str("title")==before.title && fields.all{it=="updatedAt" || after[it]==from[it]}){stale}
        merged[key]=change.copy(before=row,after=JsonObject(after+row.filterKeys{it in fields && it!="updatedAt"}))
    }
    require(checks==base.checks || changes.none{it.kind=="check" || it.kind=="stop" && it.after==null}){stale}
    require(places==base.places || changes.none{it.kind=="place"}){stale}
    return merged.values.toList()
}
