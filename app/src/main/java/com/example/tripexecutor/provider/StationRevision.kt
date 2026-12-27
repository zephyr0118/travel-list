package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.clockAfter
import com.example.tripexecutor.domain.safeText
import com.example.tripexecutor.domain.str
import java.time.Duration
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.*

/** The reviewer may improve a generated station without re-transcribing
 * every field, citation, ticket or time on its day. The address is checked
 * on the pre-insert snapshot and again by the normal adoption pipeline. */
private val revisionFields=setOf("dayIndex","slot","title","add","visit","arrivalHint","travelWindow","fallback")
private val explicitClock=Regex("""\d{1,2}[:：]\d{2}""")
internal fun JsonElement.revisionText():String{
    val p=jsonPrimitive
    require(p.isString)
    val clean=plainAnswer(p.content).trim()
    require(clean.isNotEmpty() && "@@" !in clean && clean.none{it in "<>{}"} && safeText(clean) &&
        !executionClaim.containsMatchIn(clean))
    return clean
}

private fun ParsedItem.appendAdvice(text:String):ParsedItem{
    val existing=notes.orEmpty().trim()
    if(text in existing)return this
    val joined=listOf(existing,text).filter{it.isNotBlank()}.joinToString("\n")
    require(safeText(joined))
    return copy(notes=joined)
}

/**
 * A contingency replaces a precise interval, then rejoins the original
 * itinerary before a named station. Render relative offsets, do not move
 * the booking or add a second copy of the same elapsed journey.
 * Where no clock can be proved, use conditional prose via 'add' instead.
 */
internal fun ParsedDay.branchNotes(
    request:JsonObject,slot:Int,planZone:String,task:PlanningTask?
):String{
    val host=items[slot-1]
    fun blocked(why:String):Nothing=throw DraftConflict(listOf(
        "D$dayIndex #$slot ${host.title.take(60)} · 备线$why。无精确时刻时用 add 说明条件、路径与取舍"))
    require(request.keys==setOf("condition","rejoin","title","minutes","steps"))
    val reason=request.getValue("condition").revisionText().removePrefix("如果").removePrefix("若")
        .trim().trimEnd('，',',','。','；',';','：',':')
    if(reason.isBlank())blocked("缺少切换条件")
    val end=request.getValue("rejoin").jsonPrimitive.int
    val duration=request.getValue("minutes").jsonPrimitive.int
    val rejoin=items.getOrNull(end-1)
    if(end<=slot || rejoin==null || rejoin.alternative || request.str("title")!=rejoin.title)
        blocked("需回到同一天已排的后续站点，核对 rejoin 站序和原名")
    val affected=items.subList(slot-1,end-1).filterNot{it.alternative}
    if(host.alternative || affected.any{stop->
        val travel=if(stop.travelWindow!=null)stop.copy(service=null) else stop
        travel.needsPreservation(dayIndex,task)
    })
        blocked("不能绕过锁定、已订或手动站点")
    val zone=host.timezoneId ?: timezoneId ?: planZone
    if(affected.any{(it.timezoneId ?: timezoneId ?: planZone)!=zone || it.arrivalTimezoneId?.let{to->to!=zone}==true} ||
        (rejoin.timezoneId ?: timezoneId ?: planZone)!=zone)blocked("涉及换时区")
    val start=guideStart(host,planZone) ?: blocked("缺少明确起始时刻")
    val until=guideStart(rejoin,planZone) ?: blocked("缺少明确回接时刻")
    val reserve=listOfNotNull(rejoin.gate,rejoin.approach,rejoin.extraMinutes).sum()
    val available=Duration.between(start,until).toMinutes()-reserve
    if(duration !in 1..1440 || duration>available)
        blocked("用时 $duration 分钟，回接 ${rejoin.title.take(46)} 前已知时段最多 $available 分钟")
    fun at(offset:Int):String{
        val clock=start.clockAfter(offset.toLong()) ?: blocked("遇到当地时钟切换")
        val shift=ChronoUnit.DAYS.between(start.toLocalDate(),start.plusMinutes(offset.toLong()).toLocalDate())
        return localDayPrefix(shift,date?.let{java.time.LocalDate.parse(it)})+clock
    }
    val stops=request.getValue("steps").jsonArray
    var last=-1
    val actions=stops.mapIndexed{index,raw->
        val pair=raw.jsonArray
        if(pair.size!=2)blocked("请用 [相对分钟,动作] 表示每一步")
        val offset=pair[0].jsonPrimitive.int
        val action=pair[1].revisionText()
        if(index==0 && offset!=0 || offset<=last || offset>=duration || explicitClock.containsMatchIn(action))
            blocked("各步从 0 分开始递增、小于备线用时，动作中不另写钟点")
        last=offset
        at(offset)+" "+action
    }
    if(actions.size<2)blocked("需要具体走法和回接动作")
    val omitted=affected.joinToString("、"){it.title}
    val preflight=if(reserve==0)"未填的转场仍需另核" else "已另留 $reserve 分钟，仍需核对实际转场"
    return "若$reason，改走备线，替代$omitted。"+actions.joinToString("，")+
        "。按 $duration 分钟试排，${at(duration)} 结束，接回 ${until.toLocalTime()} ${rejoin.title}。$preflight，换时或换站请重算。"
}

internal fun StructuredItinerary.refineStations(rows:JsonArray,turn:Exchange):StructuredItinerary{
    require(rows.isNotEmpty() && turn.category=="对话" && !turn.protectedResearchInput())
    val seen=mutableSetOf<Pair<Int,Int>>()
    val output=days.toMutableList()
    for(raw in rows){
        val proposal=raw.jsonObject
        require(proposal.keys.all{it in revisionFields} && proposal.keys.size>3)
        val number=proposal.getValue("dayIndex").jsonPrimitive.int
        val slot=proposal.getValue("slot").jsonPrimitive.int
        val day=output.getOrNull(number-1)
        val original=day?.items?.getOrNull(slot-1)
        fun reject(why:String):Nothing=throw DraftConflict(listOf("D$number #$slot · $why"))
        if(day==null || day.dayIndex!=number || original==null || original.title!=proposal.str("title"))
            reject("请核对原站名和当前站序")
        if(!seen.add(number to slot))reject("同一站的说明和动作应合并为一项")
        val anchor=turn.plan?.days?.getOrNull(number-1)?.items?.any{
            it.title==original.title && it.type==original.type && it.startTime==original.startTime &&
                it.needsPreservation(number,turn.task)
        }
        if(anchor==true || turn.task?.editedRows?.let{it.isNotEmpty() && original.editorKey(number) in it}==true)
            reject("保留用户编辑、票面或锁定的原文。请把条件写到相关未固定站或总结")
        var row:ParsedItem=original
        proposal["add"]?.let{row=row.appendAdvice(it.revisionText())}
        proposal["fallback"]?.let{row=row.appendAdvice(day.branchNotes(it.jsonObject,slot,timezone,turn.task))}
        proposal["travelWindow"]?.let{
            val data=it.windowJson() ?: reject("请给当地上车范围，勿凭建议写班次")
            val window=Json.decodeFromJsonElement(TravelWindow.serializer(),data)
            val checked=original.copy(travelWindow=window).proposedTravelWindow(false)
                ?: reject("时段不适用，请核对车票状态、锁定条件和当地钟点")
            row=row.copy(travelWindow=checked)
        }
        proposal["arrivalHint"]?.let{
            val note=it.revisionText().asArrivalHint() ?: reject("建议走法只写一句方向，不填路程时长或班次")
            val before=day.items.take(slot-1).lastOrNull{item->!item.alternative}
            val excluded=setOf(ItemType.BUFFER,ItemType.NOTE,ItemType.TRANSPORT,ItemType.TRANSIT)
            if(before==null || before.type in excluded || original.type in excluded || original.alternative)
                reject("首站或已有独立接驳，不再附走法")
            row=row.copy(arrivalHint=note)
        }
        proposal["visit"]?.let{visit->
            if(original.guidance.any{!it.origin.startsWith("AI 游览建议")})reject("保留原有分时导览")
            val updated=day.items.toMutableList().apply{set(slot-1,row.copy(guidance=emptyList()))}
            val packet=buildJsonObject{put("visits",buildJsonArray{add(buildJsonArray{add(slot);add(visit)})})}
            val result=day.copy(items=updated).addVisits(packet.toString(),true,timezone){index,problem->
                if(index==slot-1)reject(problem.instruction.ifBlank{problem.label})
            }
            val steps=result.items[slot-1].guidance
            if(steps.isEmpty())reject("分时步骤限有明确起止时段的游览、活动和购物站点，其余用 add 补充")
            row=row.copy(guidance=steps)
        }
        output[number-1]=day.copy(items=day.items.toMutableList().apply{set(slot-1,row)})
    }
    return copy(days=output)
}
