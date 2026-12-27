package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.safeText
import com.example.tripexecutor.domain.str
import com.example.tripexecutor.domain.elapsedTo
import com.example.tripexecutor.domain.clockAfter
import kotlinx.serialization.json.*
import java.time.LocalTime

/** These are advisory checks for a generated draft, never facts about a
 * traveller or a venue. A missing meal or an unmeasured walk can be left
 * unresolved with an explanation, never treated as a verified booking. */
internal data class PlanningIssue(val key:String,val description:String)
private data class MealWindow(val label:String,val minute:Int,val window:IntRange)
private val meals=listOf(
    MealWindow("早餐",480,300..599),
    MealWindow("午餐",750,630..869),
    MealWindow("晚餐",1110,960..1289)
)
private fun ParsedItem.minute()=startTime?.let{LocalTime.parse(it).toSecondOfDay()/60}
private val absentMeal=Regex("没有准备|未备|未带|不带|不吃|不买|不能打包|无法打包|没有打包")
private val mealPreparations=listOf("随身","自备","自带","便携","带好","前晚备","车上","上车吃","提前买","打包","带上")
private fun ParsedItem.hasPackedMeal(meal:String):Boolean{
    val text=title+" "+notes.orEmpty()
    return text.split('。','；','！','\n',';').any{clause->
        (meal in clause || meal.replace("餐","饭") in clause) &&
            mealPreparations.any{it in clause} && !absentMeal.containsMatchIn(clause)
    }
}

internal fun ParsedDay.mealIssues():List<PlanningIssue> = buildList {
    for((shift,active) in items.filterNot{it.alternative}.groupBy{it.dateShift ?: 0}){
        val first=active.mapNotNull{it.minute()}.minOrNull() ?: continue
        val last=active.mapNotNull{s->s.minute()?.plus(s.durationMinutes ?: 0)}.maxOrNull() ?: continue
        for(meal in meals){
            if(meal.minute !in first..last || active.any{it.hasPackedMeal(meal.label)})continue
            val options=active.filter{it.type==ItemType.FOOD &&
                (it.minute()?.let{m->m in meal.window}==true || meal.label in it.title)}
            val missing=when{
                options.isEmpty()->"未见独立餐次"
                options.all{it.subtype=="food_area"}->"只有片区建议"
                else->continue
            }
            add(PlanningIssue("meal/$dayIndex/${meal.label}"+if(shift==0)"" else "/$shift",
                "D$dayIndex ${localDayPrefix(shift.toLong(),null)}${meal.label}$missing"))
        }
    }
}

/** Flag a genuinely repeated dining stop, not returning to the same lodging,
 * a similar brand in another city or a branch in a different district.
 * This is a choice to revisit, never a requirement to substitute a meal. */
internal fun StructuredItinerary.diningChoices():List<PlanningIssue>{
    data class Meal(val day:Int,val slot:Int,val city:String,val item:ParsedItem)
    val choices=days.flatMap{d->d.items.mapIndexedNotNull{i,s->
        val city=s.city ?: d.city
        if(city.isNullOrBlank() || s.alternative || s.type!=ItemType.FOOD ||
            s.subtype=="food_area" || !s.title.placeKey().usablePlace())null
        else Meal(d.dayIndex,i+1,city,s)
    }}
    return choices.groupBy{it.city.normalizedLabel() to it.item.title.placeKey()}.mapNotNull{(k,rows)->
        if(rows.size<2 || rows.all{it.item.locked || !it.item.service.isNullOrBlank()})return@mapNotNull null
        val locations=rows.mapNotNull{it.item.address?.placeKey()}.distinct()
        if(locations.size>1)return@mapNotNull null
        val visits=rows.joinToString("、"){"D${it.day} #${it.slot}"}
        val name=rows.first().item.title.take(60)
        PlanningIssue("repeatMeal/${k.first}/${k.second}","$visits 同一家 $name，核对是否有意回访")
    }
}

internal fun StructuredItinerary.planningIssues(walks:WalkReview?=null):List<PlanningIssue> = buildList {
    for(gap in walkingGaps()){
        val estimate=walks?.estimates?.get(gap)
        if(gap.available>0 && (estimate==null || gap.available>=estimate))continue
        val day=days[gap.day]
        val from=day.items[gap.from]
        val to=day.items[gap.to]
        val key="leg/${day.dayIndex}/${from.title}/${to.title}/$estimate"
        val proof=if(estimate!=null)"，按地标路网步行估${estimate}分，入口另核" else "，路程未知"
        val limits=listOfNotNull(to.lastEntry?.let{"最晚入场$it"},to.closingTime?.let{"闭馆$it"},
            to.gate?.let{"进站$it 分"},to.extraMinutes?.let{"缓冲$it 分"},"时刻锁定".takeIf{to.locked})
        val end=day.guideStart(from,timezone)?.clockAfter(requireNotNull(from.durationMinutes).toLong())
            ?.toString() ?: "需核对当地时区"
        val text="D${day.dayIndex} #${gap.from+1}${from.title} $end 离开→#${gap.to+1}${to.title} ${to.startTime} 开始，余${gap.available}分$proof"
        add(PlanningIssue(key,(listOf(text)+limits).joinToString("，")))
    }
    days.forEach{addAll(it.mealIssues())}
    addAll(diningChoices())
    addAll(handoffRisks())
    for(note in warnings){
        if(HANDOFF_MARKER in note)continue
        if(listOf("寄存点","取回行李","跨城接驳","进站或安检","核对上下车地点","缺少开始或停留时间","可能重复计算"," · 建议乘车时段，").any{it in note} && safeText(note))
            add(PlanningIssue("missing/$note",note))
    }
}

internal fun List<PlanningIssue>.advice():String=buildString{
    if(this@advice.isNotEmpty() && this@advice.all{it.key.startsWith("choice/")}){
        append(this@advice.joinToString("；"){it.description})
        append("。复用已有资料，按原需求说明即可。无关项目可保留原稿。")
        return@buildString
    }
    append("试算提醒（D天 #站序）。")
    append(this@advice.joinToString("；"){it.description})
    append("。先守硬时限。不同地点不能无缝转场，必要时缩短或调整相邻游玩时段，留步行余量；勿编路程，未知保留待核。")
    if(this@advice.any{it.key.startsWith("meal/")})append("餐食按需求和作息判断，优先用已查分店，不把片区当成店；餐中在途给可执行办法。")
    if(this@advice.any{it.key.startsWith("repeatMeal/")})
        append("顺路选不同餐种，优先已查的同区门店。点名复访、酒店含餐、受饮食或交通约束时可保留并说明，不为去重虚构替代。")
    if(this@advice.any{it.key.startsWith("handoff/")})
        append("从最早已列营业截止倒推取件、回程和排队。柜台时间另核，不能靠一句到时再问让旅客冒取不到行李的风险。")
    append("只补说明用 refine，只改时间用 retime，插入餐次或单站用 insert，不要重写已排好的整天。其他改动仅重交有变化的完整天。无需或无法安全修改时在 summary 说明风险和替代。")
}

/** Address by (day, one-based slot, exact title). All three must still
 * agree. No metadata, station, ticket, route duration or lock can be edited
 * through this compact time-only path. The merged plan is checked again. */
internal fun StructuredItinerary.adjustTimes(rows:JsonArray):StructuredItinerary {
    require(rows.isNotEmpty())
    val seen=mutableSetOf<Pair<Int,Int>>()
    val out=days.toMutableList()
    for(raw in rows){
        val row=raw.jsonObject
        require(row.keys.all{it in setOf("dayIndex","slot","title","startTime","durationMinutes")})
        val date=row.getValue("dayIndex").jsonPrimitive.int
        val slot=row.getValue("slot").jsonPrimitive.int
        val day=out.getOrNull(date-1) ?: error("日期已更新")
        require(day.dayIndex==date && seen.add(date to slot))
        val original=day.items.getOrNull(slot-1) ?: error("站点已更新")
        require(original.title==row.str("title") && !original.locked && !original.alternative && original.service.isNullOrBlank())
        require(original.type in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.FOOD,ItemType.SHOPPING,ItemType.FREE_TIME))
        val start=row.str("startTime")?.let{LocalTime.parse(it).also{t->require(t.second==0 && t.nano==0)}.toString()}
            ?: original.startTime
        val duration=row["durationMinutes"]?.jsonPrimitive?.int ?: original.durationMinutes
        require(start!=null && duration!=null && duration in 1..1440)
        require(start!=original.startTime || duration!=original.durationMinutes)
        val steps=if(original.guidance.isEmpty() || original.startTime==null || original.durationMinutes!=duration)emptyList()
            else {
                val old=requireNotNull(day.guideStart(original,timezone))
                val revised=day.guideStart(original.copy(startTime=start),timezone)
                    ?: throw DraftConflict(listOf("D$date 重新安排的钟点处于时区切换，需另选时刻"))
                original.guidance.map{beat->
                    val offset=old.elapsedTo(LocalTime.parse(beat.time))
                    val clock=offset?.let(revised::clockAfter)
                        ?: throw DraftConflict(listOf("D$date 分时步骤处于时区切换，需另选时刻"))
                    beat.copy(time=clock.toString())
                }
            }
        val stops=day.items.toMutableList()
        stops[slot-1]=original.copy(startTime=start,durationMinutes=duration,endTime=null,guidance=steps)
        out[date-1]=day.copy(items=stops)
    }
    return copy(days=out)
}
