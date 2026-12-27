package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*

/** A route line has much less space than the editable schedule. Keep
 * consecutive events in one hotel legible without merging any actual row. */
internal fun ParsedDay.compactRoute():String {
    fun ParsedItem.action():String?=when(type){
        ItemType.HOTEL->when(subtype){
            "check_in"->"入住"
            "check_out"->"退房"
            "luggage_drop"->"寄存"
            "luggage_pickup"->"取行李"
            else->"住宿"
        }
        ItemType.FOOD->"用餐"
        else->null
    }
    val active=items.filterNot{it.alternative}
    return buildList {
        var i=0
        while(i<active.size){
            val head=active[i]
            val town=head.city ?: city
            val roles=linkedSetOf<String>()
            var j=i
            var hotel=false
            while(j<active.size && !town.isNullOrBlank()){
                val next=active[j]
                if(head.title!=next.title || (next.city ?: city)!=town || next.address!=head.address ||
                    next.boarding!=null || next.dropoff!=null || next.service!=null)break
                val role=next.action() ?: break
                if(!roles.add(role))break
                if(next.type==ItemType.HOTEL)hotel=true
                j++
            }
            if(hotel && roles.size>1){
                add(head.title+" · "+roles.joinToString("、"))
                i=j
            }else{
                add(head.title)
                i++
            }
        }
    }.joinToString(" → ")
}
