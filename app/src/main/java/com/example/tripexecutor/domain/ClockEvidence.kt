package com.example.tripexecutor.domain

import java.time.*

/** A narrow calculator. Ambiguous multi-leg and cross-zone queries are left to the editor. */
fun clockEvidence(text:String):String? {
    if(Regex("时区|次日|跨日|当地时间").containsMatchIn(text))return null
    val times=Regex("""(?<!\d)(?:[01]?\d|2[0-3])[:：][0-5]\d(?!\d)""").findAll(text).map{
        LocalTime.parse(it.value.replace('：',':').padStart(5,'0'))
    }.toList()
    fun minutes(key:String):Int? {
        val found=Regex("(?:$key)\\s*([0-9]{1,3})\\s*分").findAll(text).singleOrNull() ?:return null
        return found.groupValues[1].toInt()
    }
    if(times.size==2 && times[1]<times[0] && Regex("开车|发车|起飞|出发").containsMatchIn(text)){
        val route=minutes("路程|车程|路上|交通") ?:return null
        val gate=minutes("进站提前|提前进站|提前|进站") ?:return null
        val buffer=minutes("缓冲|机动") ?:return null
        val start=LocalDate.of(2000,1,1).atTime(times[0]).atZone(ZoneOffset.UTC)
        val now=start.with(times[1]).toInstant()
        val r=connection(start,now,route,gate,buffer) ?:return null
        if(r.leave.toLocalDate()!=start.toLocalDate())return null
        return "${times[0]} − 路程 $route 分 − 提前 $gate 分 − 缓冲 $buffer 分 = 最晚 ${r.leave.toLocalTime()}。"+
            "${times[1]} 走，预计 ${r.arrival.toLocalTime()} 到站。"+when{
                r.slack>=0 -> "另余 ${r.slack} 分钟。"
                r.slack>=-buffer -> "少 ${-r.slack} 分钟缓冲，还剩 ${buffer+r.slack} 分钟缓冲。"
                else -> "已占完缓冲，另缺 ${-r.slack-buffer} 分钟。"
            }
    }
    if(times.size==3 && text.indexOf("结束")>=0 && text.indexOf("最晚入场")>text.indexOf("结束") &&
        text.indexOf("闭馆")>text.indexOf("最晚入场") && times[2]>times[1]){
        val route=minutes("需|路程|车程") ?:return null
        val arrival=times[0].plusMinutes(route.toLong())
        if(arrival<times[0])return null
        val problem=VisitWindow(times[1],times[2]).check(arrival,0)
        return "${times[0]} + $route 分钟 = $arrival，最晚入场 ${times[1]}，闭馆 ${times[2]}。"+(problem ?: "尚需核对停留时长")
    }
    return null
}