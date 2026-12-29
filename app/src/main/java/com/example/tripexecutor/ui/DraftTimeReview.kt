package com.example.tripexecutor.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.dayChecks

internal data class DraftTransfer(val index:Int,val minutes:Int,val short:Long?,val streetOnly:Boolean)

/** Like adoption, retain the larger of the planned allowance and the verified
 * route. Never use the gap to fill an unknown route or apply a comparison. */
internal fun Book.draftTransfers():List<DraftTransfer>{
    val day=days.singleOrNull() ?: return emptyList()
    return on(day.id).zipWithNext().mapNotNull{(a,z)->
        val minutes=plannedApproach(z) ?: return@mapNotNull null
        val clock=clockFor(z) ?: return@mapNotNull null
        if(clock.fromVisit!=a.stationSources()?.cloudVisit || z.preferredMode()?.let{it!=clock.mode}==true)
            return@mapNotNull null
        DraftTransfer(z.sortOrder,minutes,gapTo(a,z)?.let{z.requiredTravel(minutes)-it},clock.streetOnly)
    }
}

/** Pure local check. The same day and its predecessor are recalculated after
 * an edit. The dialog can show every result without expanding the map header. */
@Composable internal fun DraftTimeReview(draft:StructuredItinerary,day:ParsedDay,meals:Boolean,
    preview:Book?=null,edit:(Int)->Unit={}){
    val links=remember(preview){preview?.draftTransfers().orEmpty().associateBy{it.index}}
    val missed=links.values.firstOrNull{(it.short ?: 0)>0}
    val review=remember(draft,day,meals,links){
        if(links.isEmpty())draft.dayChecks(day,meals) else{
            val measured=day.copy(items=day.items.mapIndexed{i,s->
                links[i]?.let{s.copy(approach=it.minutes)} ?: s
            })
            val checked=draft.copy(days=draft.days.map{if(it.dayIndex==day.dayIndex)measured else it})
                .dayChecks(measured,meals)
            val incomplete=links.values.filter{it.streetOnly}.map{link->
                day.items[link.index].title+" · 仅核算临街步行段，进出及过街另计"
            }
            checked.copy(open=(incomplete+checked.open).distinct())
        }
    }
    val amounts=remember(draft,day.dayIndex){
        day.items.filter{!it.alternative && it.cost!=null}.groupBy{it.currency ?: draft.currency}
            .map{(unit,items)->moneyAmount(items.sumOf{it.cost ?: 0L},unit)+" "+unit}
    }
    if(review.warnings==0 && review.times.isEmpty() && amounts.isEmpty())return
    var shown by remember(day.dayIndex){mutableStateOf(false)}
    val alert=review.warnings>0
    val tint=if(alert)C.error else coal
    Row(Modifier.fillMaxWidth().clickable{shown=true}.heightIn(min=44.dp).padding(horizontal=20.dp),
        verticalAlignment=Alignment.CenterVertically){
        Icon(if(alert)Icons.Rounded.Info else Icons.Rounded.Schedule,null,tint=tint,modifier=Modifier.size(17.dp))
        Space()
        Text(if(missed!=null)"接驳至少缺 "+missed.short+" 分钟" else if(alert)"当天有 ${review.warnings} 条提醒" else "当天时间安排",
            Modifier.weight(1f),fontSize=14.sp,color=tint)
        Caption("查看试算",muted)
    }
    if(shown)AiSheet(onDismissRequest={shown=false},title={Head("第 ${day.dayIndex} 天 · 时间试算")},text={
        LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(review.conflicts.isNotEmpty()){
                item{Head("时间或预算冲突",16,C.error)}
                items(review.conflicts){Text(it,lineHeight=22.sp)}
                if(missed!=null && preview?.items?.getOrNull(missed.index)?.protected()==false){
                    item{
                        if(missed.streetOnly)Caption("只核到临街侧，请另留进出时间。")
                        Action("调整到达时间"){shown=false;edit(missed.index)}
                    }
                }
            }
            if(review.open.isNotEmpty()){
                item{Head("需要核对",16)}
                items(review.open){Text(it,lineHeight=22.sp)}
            }
            if(amounts.isNotEmpty())item{
                Head("当天已填估价",16)
                Text(amounts.joinToString("  ·  "),lineHeight=22.sp)
                Caption("按原币种汇总，仅含已填费用。")
            }
            if(review.times.isNotEmpty()){
                item{
                    Head("按当前安排试算",16,coal)
                    Caption("仅扣除已填时长，空档还需留出路程。入场和班次以当天公告为准。")
                }
                items(review.times){line->
                    Column {
                        Head(line.title,15)
                        Text(line.detail,fontSize=14.sp,lineHeight=21.sp,color=Sub)
                    }
                }
            }
        }
    },confirmButton={Action("知道了",filled=true){shown=false}})
}
