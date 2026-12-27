package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*

private val transportCard=setOf(ItemType.TRANSPORT,ItemType.TRANSIT)
private val separateCard=transportCard+setOf(ItemType.BUFFER,ItemType.NOTE)

private data class HintPoint(
    val title:String,val type:ItemType,val city:String?,
    val branch:String?,val primaryZone:String?,val dateShift:Int
)
private fun ParsedDay.point(item:ParsedItem)=HintPoint(
    item.title,item.type,item.city ?: city,item.subtype,
    item.timezoneId ?: timezoneId,item.dateShift ?: 0)
private fun ParsedDay.allPairs()=items.filterNot{it.alternative}.zipWithNext().map{(a,b)->
    (point(a) to point(b)) to (a to b)
}
private fun ParsedItem.sameAddress(other:ParsedItem?)=other!=null &&
    (address==other.address || address==null && other.evidence.any{!it.tentative && it.fromPlace==null})

/**
 * An arrival belongs to an ordered pair, not to one stop. Keep a new hint
 * supplied for a new pair, but never carry over an old direction after
 * swapping, renaming, making an alternative, inserting or deleting a stop.
 * Estimates, booking states and the traveller's edits are independent.
 */
internal fun StructuredItinerary.reconcileArrivals(before:StructuredItinerary?=null):StructuredItinerary{
    val old=before?.days.orEmpty().associateBy{it.dayIndex}
    val priorRows=before?.days.orEmpty().flatMap{it.items}
    val inherited=priorRows.mapNotNullTo(hashSetOf()){it.arrivalHint}
    val receipts=priorRows.asSequence().flatMap{it.evidence}.filter{it.fromPlace!=null}.toHashSet()
    var changed=false
    val cleaned=days.map{day->
        val prior=old[day.dayIndex]?.takeIf{it.date==day.date && before?.startDate==startDate}
        val validPairs=prior?.allPairs().orEmpty().groupBy({it.first},{it.second})
        var last:ParsedItem?=null
        val items=day.items.map{item->
            val from=last
            if(!item.alternative)last=item
            val direct=from!=null && !item.alternative && from.type !in separateCard && item.type !in separateCard
            val original=if(from==null)emptyList() else validPairs[day.point(from) to day.point(item)].orEmpty()
                .filter{(a,b)->a.sameAddress(from) && b.sameAddress(item)}.map{it.second}
            val hint=item.arrivalHint.asArrivalHint()?.takeIf{value->
                direct && (value !in inherited || original.any{it.arrivalHint==value})
            }
            val proof=if(item.type in transportCard || item.evidence.none{it.fromPlace!=null})item.evidence else
                item.evidence.filter{entry->
                    entry.fromPlace==null || direct && (entry !in receipts || original.any{entry in it.evidence})
                }
            if(item.arrivalHint==hint && item.evidence==proof)item else {
                changed=true
                item.copy(arrivalHint=hint,evidence=proof)
            }
        }
        day.copy(items=items)
    }
    return if(changed)copy(days=cleaned) else this
}
