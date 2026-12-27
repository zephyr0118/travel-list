package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.safeText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.security.MessageDigest

/** A pointer to the complete original version. Neither variant is applied
 * to a saved trip. Only the user can choose which one to adopt. */
@Serializable data class DraftCut(val sourceAt:Long,val before:Int,val after:Int,val request:String)

internal fun ParsedItem.editorKey(day:Int):String{
    val identity="$day\n$title\n$startTime\n$type\n$alternative"
    return MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
        .take(16).joinToString(""){"%02x".format(it)}
}

internal fun Exchange.withUserChanges(next:StructuredItinerary):Exchange{
    val previous=plan ?: return this
    val clean=next.reconcileArrivals(previous)
    val task=task ?: return copy(plan=clean,imageProof=null)
    val anchors=mutableSetOf<String>()
    var notes=task.privateNotes
    for(day in clean.days){
        val old=previous.days.singleOrNull{it.dayIndex==day.dayIndex}
        for((i,row) in day.items.withIndex()){
            val before=old?.items?.getOrNull(i)
            if(row!=before || row.editorKey(day.dayIndex) in task.editedRows)anchors.add(row.editorKey(day.dayIndex))
            if(row.notes!=before?.notes)notes=true
        }
    }
    return copy(plan=clean,imageProof=null,task=task.copy(privateNotes=notes,editedRows=anchors))
}

internal fun StructuredItinerary.withoutUserLabels(task:PlanningTask):StructuredItinerary{
    if(task.editedRows.isEmpty())return this
    return copy(days=days.map{day->
        day.copy(items=day.items.filterNot{it.editorKey(day.dayIndex) in task.editedRows})
    })
}

internal fun Exchange.editedNames():Set<String>{
    val labels=task?.editedRows?.takeIf{it.isNotEmpty()} ?: return emptySet()
    return plan?.days.orEmpty().flatMap{day->
        day.items.filter{it.editorKey(day.dayIndex) in labels}
            .flatMap{listOfNotNull(it.title,it.address,it.boarding,it.dropoff,it.service)+it.placeHints}
    }.map{it.placeKey()}.filter{it.length>=2}.toSet()
}

private val commitment=Regex("""已(?:经)?(?:买票|订票|出票|付款|支付|付费|预订|预定|订好|订妥|购票|购买|预约成功|预约好)|(?:购票|订票|预订|出票)成功""")
internal fun ParsedItem.needsPreservation(day:Int,task:PlanningTask?)=
    locked || !service.isNullOrBlank() ||
        task?.let{it.editedRows.isNotEmpty() && editorKey(day) in it.editedRows}==true ||
        listOfNotNull(title,sourceText,notes,bookingNote).any{commitment.containsMatchIn(it)}

/** Validate every protected row, including a row omitted by a replacement
 * day. The model never receives private notes. Restore the exact original
 * rather than letting a replacement overwrite an omitted note or lock. */
internal fun StructuredItinerary.preserveRows(
    old:StructuredItinerary?,task:PlanningTask?,cut:DraftCut?=null
):StructuredItinerary{
    if(old==null || task?.tripId!=null)return this
    if(days.size<old.days.size && (cut==null || cut.sourceAt!=task?.parentAt || cut.after!=days.size ||
        cut.before!=old.days.size))throw DraftConflict(listOf("没有明确缩短天数的要求，须保留原有日期"))
    val output=days.toMutableList()
    var changed=false
    val issues=mutableListOf<String>()
    for(before in old.days){
        val day=before.dayIndex
        val anchors=before.items.filter{it.needsPreservation(day,task)}
        if(anchors.isEmpty())continue
        val candidate=output.getOrNull(day-1)
        if(candidate==null || candidate.dayIndex!=day || before.date!=null && candidate.date!=before.date ||
            (before.timezoneId ?: old.timezone)!=(candidate.timezoneId ?: timezone) ||
            currency!=old.currency && anchors.any{it.currency==null && it.cost!=null}){
            issues.add("D$day 含锁定、手动修改或已确认的站点，不能移除日期、更换时区或改变原费用币种")
            continue
        }
        if(candidate==before)continue
        val rows=candidate.items.toMutableList()
        val reserved=mutableSetOf<Int>()
        for(anchor in anchors){
            val slot=rows.indices.firstOrNull{i->
                val row=rows[i]
                val from=anchor.city ?: before.city
                val to=row.city ?: candidate.city
                i !in reserved && row.title==anchor.title && row.startTime==anchor.startTime &&
                    row.type==anchor.type && row.alternative==anchor.alternative &&
                    (row.timezoneId ?: candidate.timezoneId ?: timezone)==(anchor.timezoneId ?: before.timezoneId ?: old.timezone) &&
                    (row.arrivalTimezoneId==null || anchor.arrivalTimezoneId==row.arrivalTimezoneId) &&
                    (row.dateShift ?: 0)==(anchor.dateShift ?: 0) &&
                    row.durationMinutes==anchor.durationMinutes && (from==null || to!=null && sameTown(from,to))
            }
            if(slot==null){
                issues.add("D$day ${anchor.title.take(70)} 已锁定、手动修改或已确认，须保留原站、时刻和停留时长")
                continue
            }
            reserved.add(slot)
            if(rows[slot]!=anchor){
                rows[slot]=anchor
                changed=true
            }
        }
        output[day-1]=candidate.copy(items=rows)
    }
    if(issues.isNotEmpty())throw DraftConflict(issues)
    return (if(changed)copy(days=output).checkSchedule() else this).reconcileArrivals(old)
}

/** The model chooses whether a shorter trip answers the user. A quoted,
 * complete clause must belong to the latest request. Imported text, a prior
 * request, an unconfirmed full generation and a saved trip are ineligible. */
internal fun Exchange.cutFor(args:JsonObject,total:Int):DraftCut?{
    if("throughDay" !in args && "requestQuote" !in args)return null
    val before=plan?.days?.size
    val after=(args["throughDay"] as? JsonPrimitive)?.takeUnless{it.isString}?.intOrNull
    val quote=(args["requestQuote"] as? JsonPrimitive)?.takeIf{it.isString}?.content?.trim()
    val origin=task?.parentAt
    val latest=question.latestCommand()
    val edge=Regex("""[，,。；;！!\n]""")
    if(category!="对话" || task?.tripId!=null || protectedResearchInput() || origin==null ||
        before==null || total!=before || after==null || after !in 1 until before ||
        quote.isNullOrBlank() || quote.length>240 || !safeText(quote) || quote !in latest ||
        quote.none(Char::isLetter) || quote.any{it in "？?{}[]<>"} ||
        (quote!=latest && edge.split(latest).none{it.trim()==quote}))
        throw DraftConflict(listOf("缩短行程仅限未保存草案，请逐字引用本轮明确缩短天数的完整要求，并保留已确认的站点"))
    return DraftCut(origin,before,after,quote)
}
