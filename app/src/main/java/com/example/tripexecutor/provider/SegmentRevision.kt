package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.safeText
import com.example.tripexecutor.domain.str
import kotlinx.serialization.json.*

/**
 * Replace an uncommitted interval in the generated draft. An optional
 * second sequence is stored as ordered, unscheduled choices, not extra
 * elapsed travel or a second set of reservations. This path never runs
 * against a live Book. The merged result still crosses the normal draft,
 * provenance, timing, preservation and adoption boundaries.
 */
private val segmentFields=setOf("dayIndex","slot","title","through","end","choice","items","condition","fallback")
private val transportSegment=setOf(ItemType.TRANSIT,ItemType.TRANSPORT)
private val scheduleOnly=setOf("startTime","endTime","locked","gate","approach","extraMinutes",
    "arrivalTimezoneId","dateShift","arrivalHint","travelWindow","visit","guidance","lastEntry","closingTime")
private val personalOnly=setOf("sourceType","sourceVisit","actualCostMinor","purchased","status","id","dayId",
    "ticket","payment","sourceId","arrivalContext","editedSteps","selected")+localResearchKeys

internal fun ParsedItem.fixedForSegment(day:Int,turn:Exchange):Boolean{
    if(copy(service=null).needsPreservation(day,turn.task))return true
    if(service?.let{it.isNotBlank() && it in turn.question}==true)return true
    if(subtype in setOf("rail","flight","ferry") && (service.identifiesDeparture() || title.identifiesDeparture()))return true
    if(startTime?.let{turn.question.givesClock(it)}==true)return true
    // A retained service from a previous user turn is a protected anchor.
    return turn.plan?.days?.getOrNull(day-1)?.items?.any{old->
        old.title==title && old.type==type && old.startTime==startTime && old.needsPreservation(day,turn.task)
    }==true
}

private data class SegmentEdit(
    val first:Int,val last:Int,val active:List<JsonObject>,val pool:List<JsonObject>,
    val detach:Boolean
)
private fun JsonObject.annotate(why:String):JsonObject{
    val previous=str("notes")?.trim().orEmpty()
    if(why in previous)return this
    val updated=listOf(why,previous).filter{it.isNotBlank()}.joinToString("\n")
    require(safeText(updated))
    return JsonObject(this+("notes" to JsonPrimitive(updated)))
}

private fun JsonObject.segmentEntry(day:ParsedDay,active:Boolean):JsonObject {
    fun blocked(reason:String):Nothing=throw DraftConflict(listOf("D${day.dayIndex} ${str("title").orEmpty().take(56)} · $reason"))
    if(str("title").isNullOrBlank() || keys.any{it in personalOnly} || str("alternative")=="true" ||
        str("locked")=="true" || "sourceText" in this || "guidance" in this)blocked("请只提交新增的普通行程卡，不能附票据、来源或锁定信息")
    val row=normalizePlan(this).jsonObject
    val sample=ParsedItem(requireNotNull(row.str("title")),notes=row.str("notes"),bookingNote=row.str("bookingNote"))
    if(sample.needsPreservation(day.dayIndex,null) || listOfNotNull(sample.title,sample.notes,
            sample.bookingNote,row.str("entranceNote"),row.str("arrivalHint"),row.str("priceNote")).any{
            !safeText(it) || executionClaim.containsMatchIn(it) || "@@" in it
        })blocked("不能加入已经执行、已订或已购的说法")
    if((row.str("dateShift")?.toIntOrNull() ?: 0)!=0 || row.str("arrivalTimezoneId")!=null)
        blocked("跨日或跨时区调整请提交完整日期")
    val type=row.str("type")
    val vehicle=type=="TRANSPORT" || type=="TRANSIT"
    if(vehicle && (row.str("boarding").isNullOrBlank() || row.str("dropoff").isNullOrBlank()))
        blocked("需明确上车和下车地点")
    if(vehicle && row.str("subtype") in setOf("rail","flight","ferry") &&
        (row.str("service").identifiesDeparture() || sample.title.identifiesDeparture()))
        blocked("具体车船或航班需按当日票面重新核实并提交完整日期")
    if(active && row.str("startTime")==null && row["travelWindow"]==null && type!="NOTE")
        blocked("主线须有试排时刻或建议乘车时段")
    if(!active && ("visit" in row || "startTime" in row || "endTime" in row))
        blocked("备选不排入时钟，切换前需另行试算")
    return row
}

private fun ParsedDay.segmentEdit(
    spec:JsonObject,encoded:JsonArray,turn:Exchange,planZone:String,otherEdits:Set<Int>
):SegmentEdit{
    val slot=spec.getValue("slot").jsonPrimitive.int
    val through=spec["through"]?.jsonPrimitive?.int ?: slot
    fun reject(reason:String):Nothing=throw DraftConflict(listOf("D$dayIndex #$slot · $reason"))
    if(spec.keys.any{it !in segmentFields} || slot !in 1..items.size || through !in slot..items.size ||
        items[slot-1].title!=spec.str("title") ||
        (through!=slot || "end" in spec) && items[through-1].title!=spec.str("end"))
        reject("请按当前站序给出首尾原名和范围")
    if(otherEdits.any{it in slot..through})reject("同一站不可同时换线和调整时刻或说明")
    val affected=items.subList(slot-1,through)
    val zone=affected.first().timezoneId ?: timezoneId ?: planZone
    if(affected.any{it.alternative || it.fixedForSegment(dayIndex,turn)})reject("不能绕开备选、已购、已锁、用户指定时刻或手动站点，请保留原安排并说明条件")
    if(affected.any{(it.dateShift ?: 0)!=0 || (it.timezoneId ?: timezoneId ?: planZone)!=zone ||
            it.arrivalTimezoneId?.let{to->to!=zone}==true})reject("涉及日期或时区切换，请保留相关约束后提交完整日期")
    val choice=spec["choice"]?.revisionText() ?: reject("请写明主线取舍和出发前的具体动作")
    val condition=spec["condition"]?.revisionText()
    val newPath=spec["items"]?.jsonArray?.map{it.jsonObject.segmentEntry(this,true)}
    val fallback=spec["fallback"]?.jsonArray?.map{it.jsonObject.segmentEntry(this,false)}
    if(newPath!=null && newPath.isEmpty() || fallback!=null && fallback.isEmpty() ||
        newPath==null && fallback==null)reject("请给出新的主线 items 或可切换的 fallback")
    if(fallback!=null && condition==null)reject("备线缺少启用条件")
    if((newPath.orEmpty()+fallback.orEmpty()).any{(it.str("timezoneId") ?: timezoneId ?: planZone)!=zone})
        reject("跨时区变更请提交完整日期")
    val before=items.take(slot-1).lastOrNull{!it.alternative}
    val after=items.drop(through).firstOrNull{!it.alternative}
    // An unscheduled alternative also advises skipping the original path.
    // It must never strand baggage or replace a hotel independently.
    if(affected.any{it.collectsLuggage() || it.leavesLuggage() || it.type==ItemType.HOTEL})
        reject("涉及住宿或寄存取回，请核对全部相关站点后提交完整日期")
    if(newPath!=null){
        if((after?.approach ?: 0)>0 || affected.last().type==ItemType.BUFFER && after?.type in transportSegment ||
            before?.type==ItemType.BUFFER && affected.first().type in transportSegment &&
                affected.first().hasEarlierGate(before) && newPath.first().str("boarding")!=affected.first().boarding)
            reject("原站已关联路程或进站准备，请提交当天完整衔接，不能继承旧路时或挤掉进站余量")
    }
    val original=encoded.subList(slot-1,through).map{it.jsonObject}
    val primary=(newPath ?: original).toMutableList()
    val alternate=fallback ?: if(condition!=null)original else emptyList()
    val link=after?.let{"接回"+it.title} ?: "当天结束"
    val change=if(condition==null)"" else "。$condition 可考虑待安排中的备线，$link，切换前重核路程、票务和时限"
    primary[0]=primary.first().annotate(choice.trimEnd('。')+change)
    val substitute=primary.first().str("title").orEmpty()+
        if(primary.size==1)"" else " 至 "+primary.last().str("title").orEmpty()
    val pool=alternate.mapIndexed{i,row->
        val window=(row["travelWindow"]?.let{TravelWindow.decode(it.toString())})
        val prefix="D$dayIndex 备线 ${i+1}/${alternate.size} · $condition。替代$substitute，$link。"+
            "使用前核对当日可用性和衔接"+(window?.let{"。"+it.display(date!=null)} ?: "")
        val detached=JsonObject(row.filterKeys{it !in scheduleOnly && it !in personalOnly}+
            ("alternative" to JsonPrimitive(true)))
        detached.annotate(prefix)
    }
    return SegmentEdit(slot-1,through-1,primary,pool,newPath!=null)
}

internal fun JsonObject.withSegments(
    drafts:StructuredItinerary,requests:JsonArray,turn:Exchange,otherEdits:List<JsonObject>
):JsonObject{
    require(requests.isNotEmpty())
    if(turn.category!="对话" || turn.protectedResearchInput() || turn.task?.tripId!=null ||
        turn.task?.privateNotes==true || turn.task?.fromDay!=null)
        throw DraftConflict(listOf("局部换线只用于未采用的普通新草案，实际出行请提交待确认的变更预览"))
    val byDay=requests.map{it.jsonObject}.groupBy{it.getValue("dayIndex").jsonPrimitive.int}
    if(byDay.keys.any{it !in 1..drafts.days.size})throw DraftConflict(listOf("换线只能引用已经保留的日期"))
    val days=getValue("days").jsonArray.mapIndexed{index,d->
        val day=drafts.days[index]
        val specs=byDay[day.dayIndex] ?: return@mapIndexed d
        val rows=d.jsonObject.getValue("items").jsonArray
        val other=otherEdits.filter{it.str("dayIndex")==day.dayIndex.toString()}.mapNotNull{it.str("slot")?.toIntOrNull()}.toSet()
        val edits=specs.map{day.segmentEdit(it,rows,turn,drafts.timezone,other)}.sortedBy{it.first}
        if(edits.zipWithNext().any{(a,b)->a.last>=b.first || a.last+1==b.first && (a.detach || b.detach)})
            throw DraftConflict(listOf("D${day.dayIndex} 换线区间重复或紧邻，请合并为一段并重核连接"))
        val updated=buildJsonArray{
            var start=0
            var detach=false
            fun addOriginal(endExclusive:Int){
                for(i in start until endExclusive){
                    val old=rows[i].jsonObject
                    if(detach && old.str("alternative")!="true"){
                        add(JsonObject(old-"arrivalHint"))
                        detach=false
                    }else add(old)
                }
            }
            for(edit in edits){
                addOriginal(edit.first)
                edit.active.forEach{add(it)}
                start=edit.last+1
                detach=edit.detach
            }
            addOriginal(rows.size)
            edits.forEach{e->e.pool.forEach{add(it)}}
        }
        JsonObject(d.jsonObject+("items" to updated))
    }
    return JsonObject(this+("days" to JsonArray(days)))
}
