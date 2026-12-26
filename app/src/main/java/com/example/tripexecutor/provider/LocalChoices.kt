package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import kotlinx.serialization.*
import kotlinx.serialization.json.Json
import java.time.LocalTime

@Serializable data class VisitOption(
    val key:String,val start:String,val minutes:Int,val kept:List<Beat>,val omitted:List<String>
){
    fun summary()=kept.joinToString("，"){it.time+" "+it.action}+"。略过"+omitted.joinToString("、")
}
internal fun ItemEntity.lateOptions(delay:Int):List<VisitOption>{
    val minutes=durationMinutes ?: return emptyList()
    val start=startLocalTime?.let{LocalTime.parse(it)} ?: return emptyList()
    val beats=beats()
    val task=departureTask() ?: return emptyList()
    val offset=elapsedStep(task.time) ?: return emptyList()
    if(offset>=minutes || delay !in 1 until offset || minutes-delay<(minDurationMinutes ?: 1))return emptyList()
    val choices=beats.takeWhile{it!=task}
    if(choices.size!=2 || choices.any{Regex("必须|预约|检票|联系|取票|集合").containsMatchIn(it.action)})return emptyList()
    val at=start.plusMinutes(delay.toLong()).toString()
    return choices.map{step->
        VisitOption("$id/${step.id}/$at",at,minutes-delay,
            listOf(step.copy(time=at,origin="压缩建议"))+beats.drop(choices.size),
            choices.filterNot{it==step}.map{it.action})
    }
}

internal fun Conversation.localVisit(b:Book,stop:ItemEntity,q:String):Exchange? {
    val delay=Regex("""(?:晚到|迟到|晚了|推迟|延误)\s*(\d{1,3}|十|一刻钟|半小时)\s*(?:分钟|分)?""").find(q)
        ?.groupValues?.get(1)?.let{when(it){"十"->10;"一刻钟"->15;"半小时"->30;else->it.toInt()}}
    val tag=b.versionTag()
    val response=Exchange(q,stop.id,base=tag,focusName=stop.title,focusDay=stop.dayId,state="已回答",source="本地试算")
    if(delay!=null){
        val end=stop.finishLabel() ?: return null
        if(Regex("""\d{1,2}[:：]\d{2}""").findAll(q).any{it.value.replace("：",":")!=end})return null
        if(stop.type==ItemType.TRANSIT){
            val next=b.route.dropWhile{it.id!=stop.id}.getOrNull(1) ?: return null
            if(next.type!=ItemType.TRANSIT || next.boarding==null || stop.dropoff!=next.boarding)return null
            val gap=b.gapTo(stop,next) ?: return null
            val alt=next.visit()?.fallback?.takeIf{it.isNotBlank()}
            return response.copy(answer="原换乘 $gap 分钟，晚到 $delay 分钟后"+(if(gap>=delay)"只剩 ${gap-delay} 分钟。" else "已错过 ${delay-gap} 分钟。")+
                "出站、进站和停止检票时间需另核。"+(alt?.let{"原攻略备选（待核）$it"} ?: "请核对下一班车。")+"未改日程。")
        }
        val options=stop.lateOptions(delay)
        if(options.size!=2)return null
        return response.copy(choices=options,answer="${options[0].start}–$end，剩 ${options[0].minutes} 分钟。保留离开准备，下一段时间不变。\n"+
            options.mapIndexed{i,o->"方案${i+1}  "+o.summary()}.joinToString("\n")+"\n还没有改动计划。")
    }
    if(q.length>32 || !Regex("第二|第一|方案[12]|用它|就它|用那个|后者|前者").containsMatchIn(q))return null
    val previous=turns.lastOrNull{it.target==stop.id && it.choices.isNotEmpty()} ?: return null
    if(previous.base!=tag || previous.state in setOf("已撤销","已采纳","已拒绝"))return response.copy(answer="之前的方案已失效，请按现在的日程重新试算。")
    val option=when{
        Regex("第二|方案2|后者").containsMatchIn(q)->previous.choices.getOrNull(1)
        Regex("第一|方案1|前者").containsMatchIn(q)->previous.choices.firstOrNull()
        else->previous.choices.find{it.key==previous.selectedOption}
    } ?: return null
    val choose=Regex("""^(就用|选|用|采纳|采用|就按|就它|按)(刚才)?(第[一二]个?|方案[12]|它|那个|前者|后者)?(吧|执行|安排)?[。！!]?$""").matches(q.trim())
    if(!choose && !Regex("少看|略过|放弃|舍弃|错过|保留").containsMatchIn(q))return null
    val result=response.copy(choices=previous.choices,selectedOption=option.key,answer=option.summary()+"。${stop.finishLabel()} 离开。")
    if(!choose || q.previewOnly() || stop.protected())return result
    val op=Op("stop",stop.id,mapOf("startLocalTime" to option.start,"durationMinutes" to option.minutes.toString(),
        "editedSteps" to Json.encodeToString(option.kept)))
    b.propose(listOf(op),true,q)
    return result.copy(state="待确认",patch=listOf(op))
}
