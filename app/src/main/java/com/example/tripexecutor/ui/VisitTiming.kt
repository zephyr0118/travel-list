package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import java.time.LocalTime

/** A reading aid, separate from a ticket or check-in. Shortening the list
 * never creates a shortcut between two trail nodes. */
internal enum class VisitPace(val label:String) { CORE("短游"), NORMAL("标准"), LONG("深度") }

internal data class VisitWindow(
    val indexes:List<Int>, val budget:Int, val exit:Int?, val walking:Int?,
    val viewing:Int, val shortage:Int=0, val allDone:Boolean=false, val minimum:Int?=null,
    val exitIncluded:Boolean=false
) {
    val usable get()=indexes.isNotEmpty() && shortage==0
    val remaining get()=(budget-(exit ?: 0)-(walking ?: 0)-viewing).coerceAtLeast(0)
    val summary:String get()=when {
        allDone->"本次看点已完成，按现场指引离开"
        minimum!=null->"短线建议至少 "+minimum+" 分钟，已入园请优先离园"
        shortage>0->"至少还差 "+shortage+" 分钟，先去出口"
        !usable->"不再增加停留，请先核对出口"
        walking==null->"看 "+indexes.size+" 处 · 停留上限 "+viewing+" 分钟"
        else->"看 "+indexes.size+" 处 · 建议停留共 "+viewing+" 分钟"
    }
    val breakdown:String get()=listOfNotNull(
        walking?.let{"原步道约 "+it+" 分钟"+if(exitIncluded)"（含到出口）" else ""} ?: "未核步道，仅供顺序参考",
        exit?.let{if(it>0)"另留 "+it+" 分钟离园" else null} ?: if(exitIncluded)null else "离园时间待核",
        if(usable && remaining>0)if(walking==null)"余 "+remaining+" 分钟供步行和排队" else "留 "+remaining+" 分钟机动" else null
    ).joinToString(" · ")
}

internal fun SiteReading.stopKeys(row:ItemEntity):List<String>{
    val owner=listOf(row.tripId,row.id,row.routeTitle(),row.city,row.latitude,row.longitude,
        row.stationSources()?.cloudVisit,parentName).joinToString("\u0000")
    return choices.mapIndexed{i,s->
        val key=reference?.steps?.singleOrNull{it.named(s.name)}?.ref ?: s.name
        val rank=choices.take(i).count{it.name==s.name}
        (owner+"\u0000"+key+"\u0000"+rank).encodeToByteArray().fingerprint()
    }
}

internal fun SiteReading.tripWindow(
    budget:Int, reserve:Int?, exitName:String?, pace:VisitPace, done:Set<Int>, planned:Int?,
    selected:Set<Int>?=null
):VisitWindow {
    val left=budget.coerceIn(0,1440)
    val exit=reserve?.takeIf{it in 1..1440}
    // A check-off frees time. Only an explicit new preview can spend it on
    // sights the visitor did not choose.
    val rest=choices.indices.filter{it !in done && (selected==null || it in selected)}
    if(rest.isEmpty())return VisitWindow(emptyList(),left,exit,null,0,allDone=true)
    val minimum=original?.minimumVisitMinutes()
    if(minimum!=null && left<minimum && done.isEmpty())
        return VisitWindow(emptyList(),left,exit,null,0,minimum-left,minimum=minimum)
    // Only use an unbroken path in the same order. If a sight is omitted
    // the original walking cost remains. No new edge or exit is inferred.
    val route=walk?.takeIf{w->
        w.measured && w.names.size==w.nodes.size && w.legs.all{
            it!=null && it.durationMinutes in 1..1440 && it.distanceMeters>0 && it.breaks.isEmpty()
        } && w.names.size in choices.size..choices.size+1 &&
            choices.indices.all{i->w.names[i]==choices[i].name ||
                reference?.steps?.singleOrNull{it.named(choices[i].name)}?.named(w.names[i])==true}
    }
    val atExit=route!=null && !exitName.isNullOrBlank() && route.names.last()==exitName &&
        route.roles.lastOrNull() in setOf("EXIT","GATE")
    val first=(choices.indices.firstOrNull{it !in done}?.minus(1) ?: 0).coerceAtLeast(0)
    val walking=route?.legs?.drop(first)?.sumOf{it!!.durationMinutes}
    val moving=(walking ?: 0)+(exit ?: 0)
    val originalWalk=route?.legs?.sumOf{it!!.durationMinutes} ?: 0
    val paceBase=planned?.takeIf{it in 1..1440} ?: original?.suggestedMinutes()
    val average=paceBase?.let{((it-originalWalk).coerceAtLeast(0)/choices.size).coerceIn(6,45)}
    fun minute(s:String?)=s?.let{runCatching{LocalTime.parse(it).toSecondOfDay()/60}.getOrNull()}
    fun dwell(i:Int):Int{
        val start=minute(choices[i].time)
        val end=minute(choices.getOrNull(i+1)?.time)
        val booked=if(start!=null && end!=null)(end-start-(route?.legs?.getOrNull(i)?.durationMinutes ?: 0))
            .takeIf{it in 3..180} else null
        val base=booked ?: average ?: return 0
        return when(pace){
            VisitPace.CORE->if(booked!=null)booked else (base/2).coerceAtLeast(5)
            VisitPace.NORMAL->base
            VisitPace.LONG->base+maxOf(3,base/3)
        }
    }
    fun priority(i:Int):Int{
        val item=choices[i]
        val ref=reference?.steps?.singleOrNull{it.named(item.name)}
        return when{
            item.optional || ref?.optional==true->2
            ref?.highlight==true->0
            else->1
        }
    }
    val candidates=rest.sortedBy{priority(it)}.filter{pace!=VisitPace.CORE || priority(it)!=2}
        .ifEmpty{rest.take(1)}
    var used=0
    val included=mutableListOf<Int>()
    for(i in candidates){
        val minutes=dwell(i)
        if(minutes==0 || moving+used+minutes>left)break
        included+=i
        used+=minutes
        if(selected==null && pace==VisitPace.CORE && included.size>=maxOf(1,(rest.size+1)/2))break
    }
    val missing=if(included.isEmpty())(moving+dwell(candidates.first())-left).coerceAtLeast(0) else 0
    return VisitWindow(included.sorted(),left,exit,walking,used,missing,exitIncluded=atExit)
}

/** Keep the original trail as a separate layer when the order is filtered.
 * Numbered pins are tied to their original entity, even after a check-off. */
internal fun GuideMap.forWindow(order:List<Int>):GuideMap?{
    if(facilities || venueOnly)return this
    val labels=markers.mapNotNull{pin->
        val position=pin.number ?: return@mapNotNull pin
        val i=order.indexOf(position-1)
        if(i<0)null else pin.copy(number=i+1)
    }
    if(labels.isEmpty())return null
    return if(labels==markers)this else copy(markers=labels,lines=emptyList(),measured=false)
}
