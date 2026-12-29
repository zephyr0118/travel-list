package com.example.tripexecutor.data

import com.example.tripexecutor.domain.Delta
import com.example.tripexecutor.domain.str
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId

/** Local, on-demand projection. Never include titles, notes, photos or destinations. */
data class CheckInSignal(
    val day:String,
    val arrived:String?,
    val finished:String,
    val zone:String?,
    val selection:String?,
    val item:String?=null,
    val planned:Int?=null,
    val exception:Boolean=false
)

internal data class HabitSuggestion(val line:String,val evidence:String)

/** A completed visit is evidence of a selection, never proof of the actual
 * journey, queue, expense, or willingness to take the same route next time. */
internal fun List<CheckInSignal>.suggestHabits(adjustments:List<String> = emptyList()):List<HabitSuggestion>{
    val modes=setOf("步行","骑行","公交","地铁","公共交通","驾车","打车")
    data class Signal(val day:String,val local:String?,val hour:Int?,val mode:String?,val item:String?,val planned:Int?)
    val visits=mapNotNull{row->
        if(row.exception)return@mapNotNull null
        val done=runCatching{Instant.parse(row.finished)}.getOrNull() ?: return@mapNotNull null
        val arrival=row.arrived?.let{runCatching{Instant.parse(it)}.getOrNull()}
        if(row.arrived!=null && (arrival==null || arrival>done))return@mapNotNull null
        val started=arrival?.let{runCatching{it.atZone(ZoneId.of(row.zone))}.getOrNull()}
        // Do not infer a traveller's local time from the phone's current zone.
        val mode=row.selection?.trim()?.substringBefore(" ")?.takeIf{it in modes}
        Signal(row.day,started?.toLocalDate()?.toString(),started?.hour,mode,row.item,row.planned)
    }
    return buildList{
        val selected=visits.filter{it.mode!=null && it.local!=null}
            .distinctBy{it.local to it.mode}
        val common=selected.groupBy{it.mode}.maxByOrNull{it.value.size}
        if(common!=null && common.value.size>=3 && common.value.size*3>=selected.size*2 &&
            common.value.distinctBy{it.day}.size>=3){
            val mode=common.key
            add(HabitSuggestion("路程合适时优先考虑"+mode,
                "有 "+common.value.size+" 天在已完成的行程中手选了"+mode+"，同一天的相同选择只计一次。"))
        }
        // One vote per actual local date, even across duplicated itineraries.
        val days=visits.filter{it.local!=null}.groupBy{it.local}.values
            .map{list->list.minOf{requireNotNull(it.hour)}}
        val early=days.count{it in 5..8}
        if(early>=3 && early*3>=days.size*2)
            add(HabitSuggestion("开门时间合适时，首站可安排在早上 9 点前",
                "有到达打卡的 "+days.size+" 天中，有 "+early+" 天在早上 9 点前已打卡。"))
        val eligible=visits.filter{it.item!=null && it.planned!=null && it.local!=null}.associateBy{it.item}
        val changes=mutableMapOf<String,Int>()
        for(text in adjustments){
            val delta=runCatching{Json.decodeFromString<List<Delta>>(text).singleOrNull()}.getOrNull() ?: continue
            val s=eligible[delta.id] ?: continue
            if(delta.kind!="stop" || s.local in changes)continue
            val before=delta.before ?: continue
            val after=delta.after ?: continue
            val minutes=runCatching{
                if(listOf("type","title","dayId","startLocalTime").any{before.str(it)!=after.str(it)} ||
                    before.str("dayId")!=s.day || after.str("durationMinutes")?.toIntOrNull()!=s.planned)
                    return@runCatching null
                s.planned!!-(before.str("durationMinutes")?.toIntOrNull() ?: return@runCatching null)
            }.getOrNull() ?: continue
            if(kotlin.math.abs(minutes) in 10..180)changes[requireNotNull(s.local)]=minutes
        }
        val longer=changes.values.count{it>0}
        if(longer>=3 && longer*3>=changes.size*2)
            add(HabitSuggestion("重点景点尽量多留一些游览时间","有 "+longer+" 天手动延长过游览，且已在当地完成打卡。"))
    }
}
