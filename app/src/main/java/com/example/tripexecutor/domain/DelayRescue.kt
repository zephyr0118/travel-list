package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*

/** These are limits for a new query. They are never route durations, saved
 * operations, or authorisation to move a ticket, a visit or a reservation. */
internal data class DelayOption(val label:String,val condition:String,val from:ItemEntity?=null,val to:ItemEntity?=null){
    val text get()="$label · $condition"
}

internal data class DelayTrial(val suggestion:Suggestions,val options:List<DelayOption> = emptyList())

internal class DelayConflict(message:String,val options:List<DelayOption>):IllegalArgumentException(message)

private fun ItemEntity.canReorder()=canShift() &&
    type in setOf(ItemType.ACTIVITY,ItemType.SHOPPING,ItemType.SIGHTSEEING) &&
    gate==null && bookingNote.isNullOrBlank() && subtype !in setOf("luggage_drop","luggage_pickup") &&
    !Regex("行李|寄存|取包|退房|还车|休息|午休|如厕|补给|排队|吃饭|用餐|安检|检票|登机|办理入住").containsMatchIn(title)

/** Look only inside the conflict found by adjustDay. No estimate made from a
 * schedule gap is passed to the map, the reminder clock or the edit history. */
internal fun Book.delayOptions(rows:List<ItemEntity>,last:Int,short:Int,shifts:IntArray,cuts:IntArray):List<DelayOption>{
    if(last<1 || short<=0)return emptyList()
    val start=rows.first()
    val anchor=rows[last]
    val options=mutableListOf<DelayOption>()
    val prior=anchor.boarding ?: anchor.title
    // A shorter leg helps only if all of the reclaimed time can propagate.
    // Do not round up the budget or consume the entry/waiting allowance.
    var effect=Int.MAX_VALUE
    for(i in last downTo 1){
        effect=minOf(effect,shifts[i])
        if(effect<short)break
        val from=rows[i-1]
        val to=rows[i]
        if(from.dayId!=to.dayId || from.deliversTo(to))continue
        val limit=(plannedApproach(to) ?: continue)-short
        if(limit<=0)continue
        val edge=(from.dropoff ?: from.title)+" → "+(to.boarding ?: to.title)
        val saved=cuts.sum()
        val base=if(saved>0)"停留合计缩短 $saved 分钟后，" else ""
        options+=DelayOption("换出入口或交通","$base$edge 最多 $limit 分钟，改程后的路线和费用待核",from,to)
        break
    }
    // For a changed order all original leg estimates are invalid. Bound the
    // entire trip to this anchor, including the holds at each retained stop.
    if(start.dayId!=anchor.dayId || anchor.canShift() || start.durationMinutes==null ||
        rows.take(last+1).any{it.dayId!=start.dayId} || anchor.departureAnchor() && anchor.gate==null)return options
    val middle=rows.subList(1,last)
    if(middle.isEmpty() || middle.any{it.durationMinutes==null || !it.canShift()})return options
    val window=(gapTo(start,anchor) ?: return options)-shifts[0]-anchor.requiredTravel(0)
    if(window<=0)return options
    val available=window-middle.sumOf{requireNotNull(it.durationMinutes).toLong()+it.requiredTravel(0)}
    val pair=middle.zipWithNext().firstOrNull{(a,b)->
        a.canReorder() && b.canReorder() && listOf(a,b).all{it.lastEntry==null && it.closingTime==null &&
            it.openingHoursRaw.isNullOrBlank() && it.timezoneId==a.timezoneId}
    }
    if(available>=last && pair!=null){
        val (a,b)=pair
        options+=DelayOption("对调「"+a.title+"」和「"+b.title+"」",
            "到"+prior+"前 $last 段交通合计最多 $available 分钟，路线和开放时间待核")
    }
    val optional=middle.filter{it.canReorder() && it.priority==Priority.OPTIONAL}
        .maxByOrNull{requireNotNull(it.durationMinutes)}
    if(optional!=null){
        val remaining=available+requireNotNull(optional.durationMinutes)+optional.requiredTravel(0)
        val count=last-1
        if(remaining>=count){
            val route=if(count==1)(start.dropoff ?: start.title)+" → "+prior else "到"+prior+"前 $count 段交通合计"
            options+=DelayOption("将「"+optional.title+"」移到待安排",
                "$route 最多 $remaining 分钟，新接驳和费用待核")
        }
    }
    return options
}
