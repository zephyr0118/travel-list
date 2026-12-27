package com.example.tripexecutor.data

import java.time.Instant
import java.time.ZoneId

/** Local, on-demand projection. Never include titles, notes, photos or destinations. */
data class CheckInSignal(
    val day:String,
    val arrived:String?,
    val finished:String,
    val zone:String?,
    val selection:String?
)

internal data class HabitSuggestion(val line:String,val evidence:String)

/** A completed visit is evidence of a selection, never proof of the actual
 * journey, queue, expense, or willingness to take the same route next time. */
internal fun List<CheckInSignal>.suggestHabits():List<HabitSuggestion>{
    val modes=setOf("步行","骑行","公交","地铁","公共交通","驾车","打车")
    data class Signal(val day:String,val local:String?,val hour:Int?,val mode:String?)
    val visits=mapNotNull{row->
        val done=runCatching{Instant.parse(row.finished)}.getOrNull() ?: return@mapNotNull null
        val arrival=row.arrived?.let{runCatching{Instant.parse(it)}.getOrNull()}
        if(row.arrived!=null && (arrival==null || arrival>done))return@mapNotNull null
        val started=arrival?.let{runCatching{it.atZone(ZoneId.of(row.zone))}.getOrNull()}
        // Do not infer a traveller's local time from the phone's current zone.
        val mode=row.selection?.trim()?.substringBefore(" ")?.takeIf{it in modes}
        Signal(row.day,started?.toLocalDate()?.toString(),started?.hour,mode)
    }
    return buildList{
        val selected=visits.filter{it.mode!=null}
        val common=selected.groupBy{it.mode}.maxByOrNull{it.value.size}
        if(common!=null && common.value.size>=3 && common.value.size*3>=selected.size*2 &&
            common.value.distinctBy{it.day}.size>=2){
            val mode=common.key
            add(HabitSuggestion("路程合适时优先考虑"+mode,
                "已完成的 "+selected.size+" 段手选交通中，有 "+common.value.size+" 段选了"+mode+"。"))
        }
        // One vote per actual local date, even across duplicated itineraries.
        val days=visits.filter{it.local!=null}.groupBy{it.local}.values
            .map{list->list.minOf{requireNotNull(it.hour)}}
        val early=days.count{it in 5..8}
        if(early>=3 && early*3>=days.size*2)
            add(HabitSuggestion("开门时间合适时，首站可安排在早上 9 点前",
                "有到达打卡的 "+days.size+" 天中，有 "+early+" 天在早上 9 点前到达首站。"))
    }
}
