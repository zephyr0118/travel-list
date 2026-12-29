package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Keep the normalized query profile ("公交") separate from its actual rides.
// Walking to the first platform or from the last one is part of the total.
internal fun List<LegPart>.rideLabel(details:Boolean=true):String {
    val rides=filter{it.mode!="walk"}
    if(rides.isEmpty() || rides.any{it.mode!="bus" && it.mode!="metro"})return "公共交通"
    val modes=rides.map{if(it.mode=="metro")"地铁" else "公交"}
        .fold(mutableListOf<String>()){list,mode->list.apply{if(lastOrNull()!=mode)add(mode)}}
    if(modes.size>1)return if(modes.size==2)modes.joinToString("转") else "公交与地铁"
    val head=modes.first()
    val line=rides.singleOrNull()?.line?.trim()?.substringBefore('(')?.substringBefore('（')?.trim()
    if(!details || line.isNullOrEmpty())return head
    val code=if(head=="地铁"){
        val digits=Regex("""(?:.*地铁)?([A-Za-z]?\d{1,3}[A-Za-z]?)\s*号线.*""").matchEntire(line)
        if(digits!=null)digits.groupValues[1]+" 号线" else line.removePrefix("地铁").trim()
    }else line.removePrefix("公交").trim()
    return if(code.length in 1..8 && code.none{it.isISOControl()})head+" "+code else head
}

internal fun String?.legName(proof:LegProof?,details:Boolean=true)=when(this){
    "公交","公共交通"->proof?.parts.orEmpty().rideLabel(details)
    else->this
}

internal fun LegTiming.caption(view:ConnectionView,measured:Boolean,from:ItemEntity,to:ItemEntity,
    proof:LegProof?=null,checkedAt:Long=0L,expired:Boolean=false,details:Boolean=true,showDistance:Boolean=true,
    loading:Boolean=false):String {
    val conflictLabel=when{
        spare!=null && spare<0 -> (if(streetOnly)"至少缺 " else "缺 ")+roadMinutes(-spare)
        travelBudget!=null && travelBudget<0 -> "至少缺 "+roadMinutes(-travelBudget)
        gap!=null && gap<0 -> "重叠 "+roadMinutes(-gap)
        else->null
    }
    val history=if(expired && checkedAt>0L){
        val zone=runCatching{ZoneId.of(proof?.zone)}.getOrNull() ?: ZoneId.systemDefault()
        "参考 "+Instant.ofEpochMilli(checkedAt).atZone(zone).format(DateTimeFormatter.ofPattern("MM-dd HH:mm",Locale.ROOT))
    }else if(expired)"历史参考" else null
    val name=view.mode.legName(proof,details && !expired && conflictLabel==null)
    val duration=if(measured && travel!=null && travel>0)"约 "+roadMinutes(travel) else null
    val main=when{
        includesApproach -> "上一段已到站"
        view.indoor -> "楼内步行"
        loading && duration==null -> listOfNotNull(name,"正在读取路线").joinToString(" · ")
        duration==null && transferCheck(from,to,view.mode)!=null ->
            listOfNotNull(name,"未留间隔","用时待核").joinToString(" · ")
        duration==null -> if(name==null)"交通待核实" else name+" · 用时待核"
        else -> listOfNotNull(name ?: "路程",duration,
            view.distance.takeIf{showDistance && !expired && !conflict && view.mode in setOf("步行","骑行")}).joinToString(" · ")
    }
    val taxi=when{
        duration==null || name!="打车" -> null
        proof==null || proof.carTime -> "按驾车估算，不含等车"
        else -> "不含等车"
    }
    return listOfNotNull(main,conflictLabel,STREET_ONLY_NOTICE.takeIf{streetOnly},history,taxi).joinToString(" · ")
}
