package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale

/** A choice of weekday is useful before tickets exist. A recurring closure
 * is not evidence of opening on any of the other days. In particular never
 * assign a date, a ticket, or a holiday exception from this calculation. */
internal data class WeekdayConstraint(
    val day:Int,val slot:Int,val title:String,val shift:Int,val closed:Set<DayOfWeek>,val date:LocalDate?
){
    fun possible(start:DayOfWeek)=start.plus(day-1L+shift) !in closed
    fun describe()="D$day #$slot $title 通常"+closed.labels()+"休息"
}
internal data class WeekdayOptions(val constraints:List<WeekdayConstraint>){
    val candidates=DayOfWeek.values().filter{start->constraints.all{it.possible(start)}}
    fun advice(number:Int?=null):String?{
        val here=constraints.filter{number==null || it.day==number}
        if(here.isEmpty())return null
        val text=here.joinToString("；"){it.describe()}
        if(constraints.any{it.date!=null}){
            val risk=here.filter{it.date?.dayOfWeek?.let(it.closed::contains)==true}
            if(risk.isEmpty())return null
            return risk.joinToString("；"){it.describe()}+"，排定日期与例休相遇，请先核对调休、换日或替代。"
        }
        if(candidates.isEmpty())return "常规例休可能冲突。$text。仅换出发星期无法全部避开，请换日或复核当期公告。"
        return "按全程已列例休倒推，出发可优先考虑"+candidates.labels()+"。$text。实际开放以当期公告为准。"
    }
}

private fun Collection<DayOfWeek>.labels()=sorted().joinToString("、"){"周"+"一二三四五六日"[it.value-1]}

/**
 * Find the closest same-town exchange that removes every known weekly
 * conflict for that starting weekday. This is evidence about weekdays
 * only. No ticket, slot, dated event or itinerary is moved by this check.
 */
internal fun WeekdayOptions.swaps(plan:StructuredItinerary,task:PlanningTask?):List<String>{
    if(constraints.isEmpty() || candidates.size==7 || plan.days.size<2)return emptyList()
    val calendar=constraints.map{it.date?.minusDays(it.day-1L+it.shift)?.dayOfWeek}.distinct()
    if(calendar.size!=1)return emptyList()
    val start=calendar.single()
    val types=setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING)
    val groups=plan.days.mapNotNull{day->
        val visits=day.items.filter{!it.alternative && it.type in types}
        if(visits.isEmpty() || visits.any{v->v.needsPreservation(day.dayIndex,task) || (v.dateShift ?: 0)!=0 ||
            v.evidence.any{it.applicableDate!=null} || (v.city ?: day.city).isNullOrBlank()})
            return@mapNotNull null
        val cities=visits.mapNotNull{it.city ?: day.city}.distinct()
        if(cities.any{a->cities.any{b->!sameTown(a,b)}})return@mapNotNull null
        day.dayIndex to cities.first()
    }.toMap()
    if(groups.size<2)return emptyList()
    val proposals=linkedMapOf<Pair<Int,Int>,MutableList<DayOfWeek>>()
    for(w in (start?.let{listOf(it)} ?: DayOfWeek.values().asList())){
        val blocked=constraints.filterNot{it.possible(w)}.map{it.day}.distinct()
        // A two-day swap cannot solve a third independent conflict.
        if(blocked.size !in 1..2)continue
        val a=blocked.first()
        val city=groups[a] ?: continue
        val b=groups.keys.filter{it!=a && sameTown(city,groups.getValue(it)) &&
            (blocked.size==1 || it==blocked.last())}.filter{to->
            constraints.all{rule->
                val moved=rule.day==a || rule.day==to
                val target=if(rule.day==a)to else a
                if(moved && plan.days[rule.day-1].items[rule.slot-1].type in types)
                    rule.copy(day=target).possible(w)
                else rule.possible(w)
            }
        }.minByOrNull{kotlin.math.abs(it-a)} ?: continue
        proposals.getOrPut(minOf(a,b) to maxOf(a,b)){mutableListOf()}.add(w)
    }
    return proposals.map{(pair,days)->
        val whenLeaving=if(start==null)"若只能"+days.labels()+"出发" else "按这次出发日"
        "$whenLeaving，可评估 D${pair.first} 与 D${pair.second} 的同城游览对调，仅按已列例休可避开冲突。保留住宿、车票和锁点，重查入场、预约和两端衔接后再决定。"
    }
}
private val daysClosed=Regex("""(?:每逢?|逢)?(?:周|星期|礼拜|週)([一二三四五六日天](?:(?:、|及|和|与)(?:周|星期|礼拜|週)?[一二三四五六日天])*)\s*(?:[（(](?:(?:国家)?法定)?节假日除外[）)])?\s*(?:全天)?(?:闭馆|閉館|闭园|闭店|休息|休馆|休園|休园|休業|休业|公休|店休|不开放|不营业|不接待)""")
private val englishClosed=Regex("""(?i)\bclosed\s+(?:on\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?\b""")
private val limited=Regex("""临时|暂停|往年|本周|下周|这周|上周|第[一二三四五六七八九\d]|单双周|隔周|每月|已取消|旧版|旧规|不再|过去|曾经|可能|待核|未证实|尚未|不确定|有时|上半天|下午|上午|更改|调整为|至(?:周|星期)|周[一二三四五六日天][-–~到至]|(?:\d{1,2}月|\d{1,2}[./-]\d{1,2})""")
// Only remove an explicitly positive opening range. "周一至周二闭馆"
// must never be read as "周二闭馆". Keep all temporal qualifiers.
private val openWeek=Regex("""(?:每|逢)?(?:周|星期|礼拜|週)([一二三四五六日天])\s*[-–—~～到至]\s*(?:周|星期|礼拜|週)?([一二三四五六日天])\s*(?:正常)?(?:开放|营业|开馆|(?:[01]?\d|2[0-3])[:：][0-5]\d\s*[-–—~～到至]\s*(?:[01]?\d|2[0-3])[:：][0-5]\d)\s*(?=[，,])""")
private fun Char.weekIndex()="一二三四五六日".indexOf(if(this=='天')'日' else this)
private val relativeWeek=Regex("""(?:本|上|这|下|今)(?:周|星期|礼拜|週)""")
private fun MatchResult.includesDay(n:Int):Boolean{
    val from=groupValues[1].single().weekIndex()
    val to=groupValues[2].single().weekIndex()
    return if(from<=to)n in from..to else n>=from || n<=to
}
internal fun String.regularClosures():Set<DayOfWeek> = buildSet {
    for(raw in split('。','；',';','\n')){
        if(relativeWeek.containsMatchIn(raw))continue
        val open=openWeek.findAll(raw).toList()
        val part=if(open.isEmpty())raw else raw.replace(openWeek,"")
        if(limited.containsMatchIn(part))continue
        for(match in daysClosed.findAll(part)){
            for(day in match.groupValues[1]){
                val n=day.weekIndex()
                if(n>=0 && open.none{it.includesDay(n)})add(DayOfWeek.of(n+1))
            }
        }
        englishClosed.findAll(part).forEach{add(DayOfWeek.valueOf(it.groupValues[1].uppercase(Locale.ROOT)))}
    }
}

private val statedClosure=Regex("""^闭馆\s*[｜|：:]\s*(?:常规|通常)?(?:每逢?|逢)?(?:周|星期|礼拜|週)([一二三四五六日天])(?:[，,]法定节假日除外)?[。.]?$""")
private fun String.reportedClosure():Set<DayOfWeek>{
    val label=statedClosure.matchEntire(trim())?.groupValues?.get(1)?.single()
    return if(label==null)regularClosures() else setOf(DayOfWeek.of(label.weekIndex()+1))
}

internal fun StructuredItinerary.weekdayOptions(now:Long=System.currentTimeMillis()):WeekdayOptions{
    val constraints=mutableListOf<WeekdayConstraint>()
    for(day in days)for((index,row) in day.items.withIndex()){
        if(row.alternative || row.type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING,ItemType.FOOD))continue
        val date=day.localVisitDate(row,startDate)
        val matching=row.evidence.filter{it.topic=="开放预约" && it.fromPlace==null}
        val current=matching.filter{it.currentFor(date,now) && !it.tentative}
        // A previously copied opening-hours field must not revive an
        // expired citation when a restored notebook is viewed later.
        val source=if(matching.isNotEmpty())current.map{it.fact.reportedClosure()}
            else listOfNotNull(row.openingHoursRaw?.regularClosures())
        val sets=source.filter{it.isNotEmpty()}.distinct()
        val closed=sets.singleOrNull() ?: continue
        constraints.add(WeekdayConstraint(day.dayIndex,index+1,row.title.take(54),row.dateShift ?: 0,closed,date?.let(LocalDate::parse)))
    }
    return WeekdayOptions(constraints)
}

/** A second, explicitly conditional what-if. No suggested weekday here
 * enters the verified calendar, determines a visit date or moves a ticket. */
internal fun StructuredItinerary.conditionalClosures(options:WeekdayOptions,now:Long,number:Int?=null):String?{
    val weak=mutableListOf<WeekdayConstraint>()
    for(day in days)for((index,row) in day.items.withIndex()){
        if(row.alternative || row.type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING,ItemType.FOOD))continue
        if(options.constraints.any{it.day==day.dayIndex && it.slot==index+1})continue
        val date=day.localVisitDate(row,startDate)
        val statements=row.evidence.filter{it.topic=="开放预约" && it.fromPlace==null &&
            it.currentFor(date,now) && it.tentative}
        val printed=row.openingHoursRaw.orEmpty().removePrefix("待核 · ").regularClosures()
        val reported=statements.map{it.fact.reportedClosure()}.filter{it.isNotEmpty()}.distinct()
            .singleOrNull() ?: continue
        if(printed.isNotEmpty() && printed!=reported)continue
        if(printed.isEmpty() && statements.none{it.fact.startsWith("闭馆｜") && it.fact.reportedClosure()==reported})continue
        weak.add(WeekdayConstraint(day.dayIndex,index+1,row.title.take(54),row.dateShift ?: 0,reported,date?.let(LocalDate::parse)))
    }
    val here=weak.filter{number==null || it.day==number}
    if(here.isEmpty())return null
    val combined=WeekdayOptions(options.constraints+weak)
    val risk=here.filter{it.date==null || it.date.dayOfWeek in it.closed}
    if(risk.isEmpty())return null
    val alternatives=when{
        here.any{it.date!=null}->"若属实会遇到例休，先复核当日公告，再考虑换日"
        combined.candidates.isEmpty()->"若属实，仅更换出发星期无法避开全部例休"
        else->"若属实，兼顾全程例休可考虑"+combined.candidates.labels()+"出发"
    }
    return "例休待核。"+risk.joinToString("；"){it.describe()}+"。$alternatives。请核对调休和实际开放。"
}
