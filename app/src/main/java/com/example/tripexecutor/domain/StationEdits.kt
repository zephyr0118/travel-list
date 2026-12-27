package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val tripCalendar = setOf("startDate","endDate","defaultTimezoneId")
private val dayCalendar = setOf("date","dayIndex","timezoneId","primaryCity")

private fun Delta.changesAny(fields:Set<String>) =
    before!=null && after!=null && fields.any { before.str(it)!=after.str(it) }

/**
 * Resolve a whole batch against its proposed calendar. Multiple stops in
 * one gap must see one another. A rank adjustment and the resulting route
 * refresh are parts of the same history entry as the actual change.
 */
internal fun Book.completeStationEdits(
    changes:List<Delta>,pending:Set<String>,explicit:Set<String>,scope:Set<String>?,now:String
):List<Delta> {
    val tripChanged=changes.any { it.kind=="trip" && it.changesAny(tripCalendar) }
    val changedDays=changes.filter { it.kind=="day" && it.changesAny(dayCalendar) }.mapTo(hashSetOf()){it.id}
    if(pending.isEmpty() && !tripChanged && changedDays.isEmpty())return changes
    val projected=withChanges(changes)
    val edits=changes.associateByTo(linkedMapOf()){it.id}
    fun update(stop:ItemEntity,field:String,value:kotlinx.serialization.json.JsonElement){
        val change=edits[stop.id] ?: Delta("stop",stop.id,stop.row(),stop.row())
        val row=requireNotNull(change.after)
        edits[stop.id]=change.copy(after=JsonObject(row+mapOf(field to value,"updatedAt" to JsonPrimitive(now))))
    }
    if(tripChanged || changedDays.isNotEmpty()){
        for(stop in projected.items)if(stop.travelWindow!=null && (tripChanged || stop.dayId in changedDays)){
            update(stop,"travelWindow",JsonNull)
        }
    }
    val groups=pending.map { requireNotNull(projected.stop(it)) }.groupBy { it.dayId }
    for((dayId,rows) in groups){
        val date=projected.day(dayId)
        val group=rows.mapTo(hashSetOf()){it.id}
        val list=projected.on(dayId).filterTo(arrayListOf()){it.id !in group}
        for(row in rows){
            val slot=if(date==null || row.startLocalTime==null) -1 else list.indexOfFirst {
                // A ticket with no firm time can retain its intended place
                // in the day without manufacturing a confirmed departure.
                val hint=if(it.startLocalTime==null && edits[it.id]?.after?.get("travelWindow")!=JsonNull)
                    it.suggestedBoarding() else null
                val at=hint?.earliest ?: hint?.latest
                val other=if(at==null)it else it.copy(startLocalTime=at)
                row.beforeStop(other,date,projected.trip.defaultTimezoneId)
            }
            if(slot<0)list.add(row) else list.add(slot,row)
        }
        val ranks=stopOrders(list,group){ candidate->
            candidate.id !in explicit && (scope==null || candidate.id in scope)
        }
        for((id,order) in ranks){
            val row=requireNotNull(projected.stop(id))
            if(row.sortOrder!=order)update(row,"sortOrder",JsonPrimitive(order))
        }
    }
    return edits.values.toList()
}
