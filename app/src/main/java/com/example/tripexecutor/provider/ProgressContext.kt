package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*

internal fun Book.editScope(target:String?,day:String?,dayOnly:Boolean):Set<String>?=when{
    target!=null->setOf(target)
    dayOnly->day?.let{d->on(d).map{it.id}.toSet()+d} ?: emptySet()
    else->null
}

/** Use recorded progress, not an inference from wall time. When there is
 * no live check-in, the next untouched row is a hypothesis only. */
internal data class JourneyEvidence(
    val active:ItemEntity?,val completed:ItemEntity?,val pending:ItemEntity?,val constraint:ItemEntity?
){
    private fun ItemEntity.label()=listOfNotNull(id.take(10),title,startLocalTime).joinToString(" ")
    fun describe():String=buildString{
        completed?.let{append("最近已完成 ${it.label()}。")}
        if(active!=null)append("已打卡正在进行 ${active.label()}。")
        else if(pending!=null)append("当前位置未确认。如已延误，可假设从 ${pending.label()} 开始受影响，仅预览，说明假设。")
        else append("当前位置未确认。")
        constraint?.let{append("后续需守住 ${it.label()}，保留进站、接驳和安检。")}
    }
}

internal fun Book.journeyEvidence(focus:String?,day:String?):JourneyEvidence{
    val selected=day ?: stop(focus)?.dayId
    val items=route.filter{(selected==null || it.dayId==selected) && it.status!=ItemStatus.SKIPPED}
    val active=items.singleOrNull{it.status==ItemStatus.ACTIVE}
    val completed=items.lastOrNull{it.status==ItemStatus.COMPLETED}
    val index=items.indexOfLast{it.id==(active ?: completed)?.id}
    val rest=items.drop(index+1)
    val pending=rest.firstOrNull{it.status==ItemStatus.PLANNED}
    val constraint=rest.firstOrNull{it.status==ItemStatus.PLANNED &&
        (it.protected() || it.actualCostMinor!=null || it.subtype in setOf("rail","flight","ferry") || !it.service.isNullOrBlank())}
    return JourneyEvidence(active,completed,pending,constraint)
}

// Fail closed on an automatic write tied to an uncertain position. This
// check does not determine whether a request is planned or how it is solved.
private val delayMention=Regex("""晚了|迟到|晚点|晚到|误点|延误|耽搁|堵车|赶不上|落后|晚\s*[0-9一二三四五六七八九十半]""")
internal fun Exchange.uncertainDelay(book:Book)=delayMention.containsMatchIn(question) &&
    book.journeyEvidence(target,focusDay).active==null

/** Run the exact preview checks before notifying the user of a proposal.
 * The transaction and the UI both re-check after a selection or version change. */
internal fun Exchange.pendingConflicts(book:Book,scope:Set<String>?):List<String>{
    if(patch.isEmpty())return emptyList()
    val issues=try{
        val changes=book.propose(patch,true,question,scope)
        book.requirePlannerSafe(changes)
        book.withChanges(changes).issues()-book.issues().toSet()
    }catch(e:IllegalArgumentException){
        listOf(e.message?.takeIf{it.isNotBlank() && safeText(it) && "@@" !in it && "{" !in it} ?: "超出已选范围或保护项冲突")
    }catch(_:IllegalStateException){listOf("改动涉及受保护记录")}
    return issues.distinct().map{if(safeText(it))it.take(180) else "变更后存在时窗冲突"}
}

private val heading=Regex("""(?m)^[ \t]*#{1,6}[ \t]+""")
private val bulletMarker=Regex("""(?m)^[ \t]*[-*+][ \t]+""")
private val visibleLink=Regex("""\[([^\]\n]{1,160})]\(https?://[^)\s]+\)""")
internal fun plainAnswer(text:String):String{
    val body=heading.replace(text,"").replace("**","").replace("__","")
    return bulletMarker.replace(visibleLink.replace(body,"$1"),"• ").trim()
}
