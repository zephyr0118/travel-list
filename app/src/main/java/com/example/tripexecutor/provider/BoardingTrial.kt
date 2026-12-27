package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.forDate
import com.example.tripexecutor.domain.uniqueTime
import java.time.*
import java.time.temporal.ChronoUnit

internal data class BoardingTrial(val detail:List<String>,val notes:List<String>)

private data class BoundaryStop(
    val day:ParsedDay,val row:ParsedItem,val unanchored:Boolean
)

/** Only use the immediately adjacent timetable day. A meal on board, an
 * untimed transfer, or a night between two anchors is not "free" time. */
private fun StructuredItinerary.edgeOfTrip(
    day:ParsedDay,stations:List<ParsedItem>,index:Int,forward:Boolean
):BoundaryStop?{
    val same=if(forward)stations.drop(index+1) else stations.take(index).asReversed()
    val nearest=same.indexOfFirst{it.startTime!=null}
    if(nearest>=0)return BoundaryStop(day,same[nearest],nearest!=0)
    val adjacent=days.getOrNull(if(forward)day.dayIndex else day.dayIndex-2) ?: return null
    val others=adjacent.items.filterNot{it.alternative}.let{if(forward)it else it.asReversed()}
    val pos=others.indexOfFirst{it.startTime!=null}
    return if(pos<0)null else BoundaryStop(adjacent,others[pos],same.isNotEmpty() || pos>0)
}

internal fun ParsedItem.hasEarlierGate(previous:ParsedItem?):Boolean=
    previous?.type==ItemType.BUFFER && (previous.durationMinutes ?: 0)>0 &&
        (boarding?.takeIf{it.isNotBlank()}?.let{it in previous.title}==true ||
            Regex("进站|安检|候车|值机|候机|登机|登船").containsMatchIn(previous.title))

/**
 * Intersect a preference with independent lower and upper bounds. A range
 * is never converted into a departure, a confirmed journey time or a gate.
 * All sums use instants, including on overnight and clock-change days.
 */
internal fun StructuredItinerary.tryBoarding(
    day:ParsedDay,stations:List<ParsedItem>,index:Int
):BoardingTrial?{
    val item=stations[index]
    val window=item.travelWindow?.takeIf{
        it.forTransport(item.type,item.subtype,item.locked,item.service)
    } ?: return null
    fun actual(d:ParsedDay)=d.date?.let(LocalDate::parse) ?: startDate?.let{LocalDate.parse(it).plusDays(d.dayIndex-1L)}
    fun localDate(d:ParsedDay,s:ParsedItem)=(actual(d) ?: provisionalDate.plusDays(d.dayIndex-1L))
        .plusDays(s.dateShift?.toLong() ?: 0L)
    fun zone(d:ParsedDay,s:ParsedItem)=ZoneId.of(s.timezoneId ?: d.timezoneId ?: timezone)
    val date=actual(day)
    val effective=localDate(day,item)
    val origin=zone(day,item)
    val destination=item.arrivalTimezoneId?.let(ZoneId::of) ?: origin
    val visible=mutableListOf(window.display(date!=null))
    val checks=linkedSetOf<String>()
    fun note(reason:String){checks.add("D${day.dayIndex} ${item.title.take(64)} · 建议乘车时段，$reason")}
    fun result()=BoardingTrial(visible,checks.toList())
    fun ambiguous():BoardingTrial{
        note("当地时钟调整，需按实际票面重新核对")
        return result()
    }
    if(destination!=origin)visible.add("出发用 ${origin.id}，抵达用 ${destination.id}")
    val local=origin.forDate(date)
    fun read(clock:String,shift:Int=0,clockZone:ZoneId=local)=
        effective.plusDays(shift.toLong()).atTime(LocalTime.parse(clock)).uniqueTime(clockZone)?.toInstant()
    fun Instant.show():String{
        val at=atZone(local)
        val offset=ChronoUnit.DAYS.between(effective,at.toLocalDate())
        val suffix=if(local.rules.getValidOffsets(at.toLocalDateTime()).size>1)"（UTC${at.offset}）" else ""
        return localDayPrefix(offset,date)+at.toLocalTime()+suffix
    }
    fun certain(a:ZoneId,b:ZoneId):Boolean{
        if(date!=null || !changingOffset(a,b))return true
        note("日期未定，需按实际时差复核衔接")
        return false
    }
    fun BoundaryStop.instant():Instant?{
        val clock=zone(this.day,row)
        if((actual(this.day)==null)!=(date==null) || !certain(origin,clock))return null
        val value=localDate(this.day,row).atTime(LocalTime.parse(row.startTime)).uniqueTime(clock.forDate(date))
        if(value==null)note("相邻时刻遇到当地时钟调整，需按实际日期复核")
        return value?.toInstant()
    }
    val low=window.earliest?.let{read(it) ?: return ambiguous()}
    val high=window.latest?.let{read(it,window.latestDayOffset) ?: return ambiguous()}
    val selected=item.startTime?.let{read(it) ?: return ambiguous()}
    if(selected==null && item.subtype in setOf("rail","flight","ferry")){
        visible.add("尚未选定班次。先按实际出发日期和两端站点核对，若该时段没有车船或航班，需改乘或提前出发。")
    }
    val next=edgeOfTrip(day,stations,index,true)
    val prior=edgeOfTrip(day,stations,index,false)
    val direct=stations.getOrNull(index+1) ?: if(index==stations.lastIndex)
        days.getOrNull(day.dayIndex)?.items?.firstOrNull{!it.alternative} else null
    val ambiguousZone=window.arriveBy!=null && item.arrivalTimezoneId==null &&
        direct!=null && (direct.timezoneId ?: if(index==stations.lastIndex)days.getOrNull(day.dayIndex)?.timezoneId else day.timezoneId)
            ?.let{ZoneId.of(it).rules!=origin.rules}==true
    if(ambiguousZone)note("未明确下车地时区，不能按出发地钟点倒推抵达")
    val target=window.arriveBy?.takeIf{!ambiguousZone && certain(origin,destination)}?.let{
        read(it,window.arrivalDayOffset,destination.forDate(date)) ?: return ambiguous()
    }
    if(selected!=null && (low!=null && selected<low || high!=null && selected>high))
        note("试排的 ${selected.show()} 不在建议上车范围，请核对具体班次")
    val duplicate=prior!=null && !prior.unanchored && item.hasEarlierGate(prior.row) && item.gate==prior.row.durationMinutes
    if(duplicate)visible.add("进站准备可能重复，以下仅计前一段，请确认是否另需安检")
    val gate=item.gate?.takeUnless{duplicate}
    val gap=listOfNotNull(gate,item.approach,item.extraMinutes).sum()
    val reserved=listOfNotNull(
        item.approach?.takeIf{it>0}?.let{"路程 $it 分钟"},
        gate?.takeIf{it>0}?.let{"进站 $it 分钟"},
        item.extraMinutes?.takeIf{it>0}?.let{"缓冲 $it 分钟"}
    ).joinToString("，")
    val ready=prior?.let{prev->
        val start=prev.instant() ?: return@let null
        val duration=prev.row.durationMinutes ?: return@let null
        val before=start.plusSeconds(duration*60L)
        val free=before.plusSeconds(gap*60L)
        visible.add("${prev.row.title.take(34)} ${before.show()} 结束"+if(gap>0)"，$reserved，最早 ${free.show()} 上车" else "")
        if(prev.unanchored)visible.add("中间还有未定项目，实际可乘时间需另算")
        free
    }
    if(ready==null && gap>0){
        val first=day.dayIndex==1 && index==0
        val candidate=selected ?: low ?: high
        if(first && candidate!=null){
            val basis=when{
                selected!=null->"按试排时刻"
                low!=null->"按窗口起点"
                else->"按窗口上限"
            }
            val begin=candidate.minusSeconds(gap*60L).show()
            visible.add("$basis 倒推，$begin 前开始准备（$reserved），实际按所选班次调整")
        }else visible.add("上车前另需$reserved"+if(first)"，选定班次后再倒推到站时刻" else "，前站结束时刻待核")
    }
    val onward=next?.let{stop->
        val start=stop.instant() ?: return@let null
        if(stop.unanchored)visible.add("与后续已排时刻之间另有未定项目，需留出时间")
        val allowance=listOfNotNull(stop.row.gate,stop.row.approach,stop.row.extraMinutes).sum()
        if(allowance>0)visible.add("到达后需为 ${stop.row.title.take(34)} 预留 $allowance 分钟")
        start.minusSeconds(allowance*60L)
    }
    val duration=item.durationMinutes?.takeIf{it>0}
    if(duration==null)visible.add("未填车程，不能从期望抵达时间反推班次")
    else visible.add("按车程 $duration 分钟试算")
    val earliest=listOfNotNull(low,ready).maxOrNull()
    val finishBy=listOfNotNull(target,onward).minOrNull()
    val cutoff=duration?.let{finishBy?.minusSeconds(it*60L)}
    val latest=listOfNotNull(high,cutoff).minOrNull()
    if(earliest!=null && latest!=null && earliest>latest){
        note("最早 ${earliest.show()} 才可出发，最晚 ${latest.show()} 上车，至少缺 ${Duration.between(latest,earliest).toMinutes()} 分钟")
    }else if(duration==null && earliest!=null && finishBy!=null && earliest>=finishBy){
        note("预留后已无乘车时间，需调整接驳或抵达目标")
    }else{
        if(high!=null && cutoff!=null && high>cutoff)
            note("若按已填车程衔接，最晚 ${cutoff.show()} 上车，实际班次另核")
        if(selected!=null && cutoff!=null && selected>cutoff)
            note("当前试排出发时间晚于 ${cutoff.show()}，请核对乘车目标或后续安排")
        if(low!=null && ready!=null && ready>low)
            visible.add("前站安排限制了上车范围，请从 ${ready.show()} 起选车")
    }
    if(onward!=null && target!=null){
        val margin=Duration.between(target,onward).toMinutes()
        val name=requireNotNull(next).row.title.take(46)
        if(margin<0)note("目标到达晚于 $name 所需衔接 ${-margin} 分钟，须提前抵达")
        else visible.add("若按目标时间抵达，至 $name 尚余 $margin 分钟，未给的转场另计")
    }
    if(selected==null && high==null && cutoff!=null)
        visible.add("按已填车程最晚 ${cutoff.show()} 上车，实际班次另核")
    return result()
}
