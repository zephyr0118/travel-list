package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.Instant
import kotlinx.coroutines.delay

/** The countdown belongs to the open guide. It cannot update an itinerary,
 * change its exit or turn a self-reported duration into route evidence. */
internal data class VisitLimit(val budget:Int,val reserve:Int?,val door:String,
    val pace:VisitPace,val began:Long,val chosen:List<String> = emptyList()) {
    fun minutes(now:Long,maximum:Long?):Int {
        val age=((now-began)/60L).coerceIn(0,1440)
        return minOf(budget-age,maximum ?: 1440).coerceIn(0,1440).toInt()
    }
}

@Composable internal fun visitTick():Long {
    val now by produceState(Instant.now().epochSecond) {
        while(true){delay(10000);value=Instant.now().epochSecond}
    }
    return now
}

internal fun Book.visitLimit(row:ItemEntity,now:Long):Long?{
    if(row.status!=ItemStatus.ACTIVE || current?.id!=row.id)return null
    val instant=Instant.ofEpochSecond(now)
    val remaining=departureAdvice(row,instant)?.remaining
    val closing=at(row)?.let{start->
        row.closingTime?.let{time->
            runCatching{start.toLocalDate().atTime(java.time.LocalTime.parse(time))
                .uniqueTime(start.zone)?.toEpochSecond()?.minus(now)?.let{Math.floorDiv(it,60L)}}.getOrNull()
        }
    }
    return listOfNotNull(remaining,closing).minOrNull()
}

@Composable internal fun VisitTimeSheet(
    row:ItemEntity,book:Book,reading:SiteReading,limit:VisitLimit?,done:Set<Int>,now:Long,
    close:()->Unit,apply:(VisitLimit?)->Unit
){
    val prior=row.visitNotes()
    val plannedExit=prior?.leave.orEmpty()
    val after=book.on(row.dayId).dropWhile{it.id!=row.id}.drop(1).firstOrNull{it.status==ItemStatus.PLANNED}
    val upper=book.visitLimit(row,now)
    var time by rememberSaveable{mutableStateOf((limit?.minutes(now,upper) ?: upper?.coerceIn(0,1440)?.toInt()
        ?: row.durationMinutes)?.toString().orEmpty())}
    var reserve by rememberSaveable{mutableStateOf(limit?.reserve?.toString().orEmpty())}
    var gate by rememberSaveable{mutableStateOf(limit?.door ?: plannedExit)}
    var pace by rememberSaveable{mutableStateOf(limit?.pace ?: VisitPace.CORE)}
    val minutes=time.toIntOrNull()?.takeIf{it in 1..1440}
    val extra=reserve.toIntOrNull()?.takeIf{it in 1..1440}
    val valid=minutes!=null && (reserve.isEmpty() || extra!=null)
    var began by rememberSaveable{mutableLongStateOf(now)}
    val clock=VisitLimit(minutes ?: 0,extra,gate.trim(),pace,began)
    val result=reading.tripWindow(clock.minutes(now,upper),extra,clock.door,pace,done,row.durationMinutes)
    val different=clock.door.isNotBlank() && (plannedExit!=clock.door || prior?.leaveReference==true)
    val exitOptions=reading.walk?.access.orEmpty().filter{it.role in setOf("EXIT","GATE")}.map{it.name}.distinct()
    AiSheet(onDismissRequest=close,title={Head("按剩余时间走",21)},scrollBody=true,
        modifier=Modifier.testTag("visit:timing"),text={
        Column(Modifier.fillMaxWidth()){
            if(upper!=null)Caption(if(upper>0)"按当前行程最多 "+upper+" 分钟，离园也算在内" else "已到动身时刻，请先核对下一站",if(upper>0)muted else C.error)
            else Caption("填入到动身前的时间，包含走到出口的时间。")
            Gap(5)
            Row(Modifier.fillMaxWidth()){
                AiField(time,"剩余分钟",Modifier.weight(1f).testTag("visit:minutes"),keyboard=KeyboardType.Number){
                    if(it.length<=4 && it.all(Char::isDigit)){time=it;began=Instant.now().epochSecond}
                }
                Space(12)
                AiField(reserve,"另留离园分钟",Modifier.weight(1f).testTag("visit:reserve"),hint="按现场估计",keyboard=KeyboardType.Number){
                    if(it.length<=4 && it.all(Char::isDigit))reserve=it
                }
            }
            AiField(gate,"从哪里离开",Modifier.testTag("visit:exit"),hint="按现场指引选择出口"){
                if(it.length<=100 && it.none(Char::isISOControl))gate=it
            }
            if(exitOptions.isNotEmpty())Row(Modifier.horizontalScroll(rememberScrollState())){
                exitOptions.take(6).forEach{pin->Action(pin){gate=pin}}
            }
            if(after!=null){
                Gap(5)
                val note=when{
                    different->"换了离开位置，请重新核对接驳"
                    row.status!=ItemStatus.ACTIVE->"保留原安排，出发时核对接驳"
                    upper==null->book.departureAdvice(row,Instant.ofEpochSecond(now))?.reason ?: "接驳待核"
                    else->"保留后续安排"
                }
                Caption("下一站 · "+after.title+"  "+after.startLocalTime.orEmpty()+"\n"+note)
            }
            Gap(6)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
                horizontalArrangement=Arrangement.spacedBy(16.dp)){
                VisitPace.entries.forEach{choice->
                    AiTab(choice.label,pace==choice,Modifier.testTag("visit:pace-"+choice.name)){pace=choice}
                }
            }
            Gap(10)
            if(valid){
                Head(result.summary,17)
                if(result.usable){
                    Gap(5)
                    Caption(result.indexes.joinToString(" → "){reading.choices[it].name},Ink)
                }
                Gap(6)
                Caption(result.breakdown)
                Gap(6)
                Caption(if(result.walking==null)"步行和排队也要占用这段时间，请按现场情况缩短停留，优先留够离园时间。"
                    else "沿原步道经过略去的看点，停留按计划估算。排队和临时封路请现场确认。")
            }else Caption("请用 1 至 1440 的整数填写分钟。",C.error)
        }
    },dismissButton={Action(if(limit!=null)"恢复全部" else "取消"){if(limit!=null)apply(null) else close()}},
    confirmButton={Action("查看走法",filled=true,enabled=valid && result.usable){
        val keys=reading.stopKeys(row)
        apply(clock.copy(chosen=result.indexes.map{keys[it]}))
    }})
}
