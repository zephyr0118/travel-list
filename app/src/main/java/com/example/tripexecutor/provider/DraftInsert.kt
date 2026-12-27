package com.example.tripexecutor.provider

import com.example.tripexecutor.domain.str
import kotlinx.serialization.json.*

/**
 * A draft-only insert addresses an unchanged anchor. All offsets refer to
 * the pre-call snapshot, even for several adjacent insertions. No existing
 * stop, payment, gate, guidance, lock or booking can be replaced this way.
 * A changed incoming road requires a full day review instead.
 */
internal fun JsonObject.withInsertions(requests:JsonArray):JsonObject{
    val days=getValue("days").jsonArray
    val queued=linkedMapOf<Int,MutableMap<Int,MutableList<JsonObject>>>()
    require(requests.isNotEmpty())
    for(request in requests){
        val row=request.jsonObject
        val before="before" in row
        val field=if(before)"before" else "after"
        require(row.keys==setOf("dayIndex",field,"title","item"))
        val day=row.getValue("dayIndex").jsonPrimitive.int
        val target=row.getValue(field).jsonPrimitive.int
        val rows=days.getOrNull(day-1)?.jsonObject?.get("items")?.jsonArray
            ?: throw DraftConflict(listOf("D$day 尚未保留，请提交该完整日期"))
        val anchor=rows.getOrNull(target-1)?.jsonObject
        if(anchor==null || row.str("title")!=anchor.str("title"))
            throw DraftConflict(listOf("D$day #$target 原站名称与当前站序不一致，请重新核对后再插入"))
        val position=if(before)target-1 else target
        val next=rows.drop(position).firstOrNull{it.jsonObject["alternative"]?.jsonPrimitive?.booleanOrNull!=true}?.jsonObject
        val previous=rows.take(position).lastOrNull{it.jsonObject["alternative"]?.jsonPrimitive?.booleanOrNull!=true}?.jsonObject
        if((next?.get("approach")?.jsonPrimitive?.intOrNull ?: 0)>0 ||
            previous?.str("type")=="BUFFER" && next?.str("type") in setOf("TRANSPORT","TRANSIT"))
            throw DraftConflict(listOf("D$day #$target 前后已有路程或候车段，插入会改变转场，请重交当天并保留锁定项"))
        val item=row.getValue("item").jsonObject
        require(!item.str("title").isNullOrBlank() && item.str("startTime")!=null &&
            item["alternative"]?.jsonPrimitive?.booleanOrNull!=true && "evidence" !in item)
        queued.getOrPut(day-1){mutableMapOf()}.getOrPut(position){mutableListOf()}.add(item)
    }
    val amended=days.mapIndexed{index,day->
        val edits=queued[index] ?: return@mapIndexed day
        val rows=day.jsonObject.getValue("items").jsonArray
        val revised=buildJsonArray{
            var detach=false
            for(i in 0..rows.size){
                for(item in edits[i].orEmpty()){
                    add(item)
                    detach=true
                }
                rows.getOrNull(i)?.jsonObject?.let{old->
                    if(detach && old["alternative"]?.jsonPrimitive?.booleanOrNull!=true){
                        add(JsonObject(old-"arrivalHint"))
                        detach=false
                    }else add(old)
                }
            }
        }
        JsonObject(day.jsonObject+("items" to revised))
    }
    return JsonObject(this+("days" to JsonArray(amended)))
}
