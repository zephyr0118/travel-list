package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import java.time.LocalTime

/** A venue's displayed hours are a reason to check the handoff, never an
 * assertion that its counter exists, accepts these bags or shares its hours. */
internal const val HANDOFF_MARKER=" · 取件时限，"
private val handoffLabel=Regex("""(?:退房(?:并)?)?(?:(?:取回|取走|提取|领取|取|寄存|寄|存|放)(?:寄存的?)?(?:行李|包|箱子|箱|件)(?:及候车)?|(?:行李)?(?:取回|寄存点|寄存))$""")
private val collectsBags=Regex("""(?:取回|取走|提取|领取|取)(?:寄存的?)?(?:行李|包|箱子?|件)""")
private val mentionsBags=Regex("""寄存|暂存|存包|寄包|寄行李|寄箱""")
private val openRange=Regex("""(?<!\d)((?:[01]?\d|2[0-3])[:：][0-5]\d)\s*[-–—~～至到]\s*((?:[01]?\d|2[0-3])[:：][0-5]\d)(?!\d)""")

internal fun ParsedItem.collectsLuggage()=subtype=="luggage_pickup" ||
    (type !in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) && collectsBags.containsMatchIn(title))
internal fun ParsedItem.leavesLuggage()=subtype=="luggage_drop" ||
    (type !in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) && mentionsBags.containsMatchIn(title+" "+notes.orEmpty()))
private fun ParsedItem.handoffLabel()=title.replace(handoffLabel,"").trim(' ','·','•','-').normalizedLabel()
private fun String.handoffTime()=runCatching{LocalTime.parse(replace('：',':').padStart(5,'0'))}.getOrNull()
private fun ParsedItem.handoffClose():LocalTime?{
    val hours=openingHoursRaw.orEmpty()
    // Multiple sessions or seasonal schedules need the actual date and
    // session. Do not mistake the end of a morning session for closing.
    val range=openRange.findAll(hours).singleOrNull()?.let{
        val start=it.groupValues[1].handoffTime() ?: return@let null
        it.groupValues[2].handoffTime()?.takeIf{end->end>start}
    }
    return listOfNotNull(range,closingTime?.handoffTime()).minOrNull()
}

internal fun StructuredItinerary.handoffRisks():List<PlanningIssue> = buildList{
    for(day in days){
        val stops=day.items.withIndex().filterNot{it.value.alternative}
        for((n,visit) in stops.withIndex()){
            val pickup=visit.value
            if(!pickup.collectsLuggage())continue
            val name=pickup.handoffLabel()
            val town=pickup.city ?: day.city ?: continue
            val zone=pickup.timezoneId ?: day.timezoneId ?: timezone
            val ref="D${day.dayIndex} #${visit.index+1} ${pickup.title.take(48)}"
            val key="handoff/${day.dayIndex}/${visit.index+1}"
            val possible=stops.take(n).filter{(_,s)->
                val city=s.city ?: day.city
                val other=s.handoffLabel()
                val address=if(!s.address.isNullOrBlank() && !pickup.address.isNullOrBlank())
                    s.address==pickup.address else null
                city!=null && sameTown(town,city) && zone==(s.timezoneId ?: day.timezoneId ?: timezone) &&
                    (s.dateShift ?: 0)==(pickup.dateShift ?: 0) && s.leavesLuggage() && !s.collectsLuggage() &&
                    address!=false && (address==true || name.length>=2 &&
                        (other==name || name.length>=4 && other.endsWith(name)))
            }
            if(possible.isEmpty())continue
            if(possible.map{it.value.handoffLabel()}.distinct().size>1 ||
                possible.mapNotNull{it.value.address}.distinct().size>1){
                add(PlanningIssue(key,ref+HANDOFF_MARKER+"存在同名寄存处，请先核对柜台、地点和最迟取回时间"))
                continue
            }
            val close=(possible.map{it.value}+pickup).mapNotNull{it.handoffClose()}.minOrNull() ?: continue
            val start=day.guideStart(pickup,zone)
            val finish=pickup.durationMinutes?.let{start?.plusMinutes(it.toLong())}
            if(start!=null && finish!=null && start.toLocalDate()==finish.toLocalDate() &&
                start.toLocalTime()<close && finish.toLocalTime()<close)continue
            val whenLeaving=when {
                start==null->"取件时刻待定"
                finish==null->"${start.toLocalTime()} 到场，取件用时未定"
                finish.toLocalDate()!=start.toLocalDate()->"取件跨日"
                else->"试排 ${start.toLocalTime()} 到场、${finish.toLocalTime()} 取完"
            }
            val source=possible.first().value.title.take(44)
            add(PlanningIssue(key,ref+HANDOFF_MARKER+"$whenLeaving。${source}所列营业时段截至 $close，"+
                "不代表柜台接受取件到此时。提前取完并核对柜台截止，未确认前改用可随身携带的轻装或另选已确认的寄存点"))
        }
    }
}
