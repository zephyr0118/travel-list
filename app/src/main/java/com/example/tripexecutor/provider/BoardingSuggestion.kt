package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import java.time.LocalTime
import kotlinx.serialization.json.*

/** Parse only a stated, single suggestion in an older generated note.
 * Do not infer a scheduled service from an example, an opening time,
 * a previous day's trip, an alternative or a queueing buffer. */
private const val CLOCK="""(?<!\d)((?:[01]?\d|2[0-3])[:：][0-5]\d)(?!\d)"""
private const val DEPARTURE="""(?:出发|上车|乘车|发车|登车|开车|开出|的?直达(?:车|列车|动车|班车)|可接续的(?:车|列车|班次))"""
private val departureRange=Regex("""$CLOCK\s*(?:至|到|[-–—~～])\s*$CLOCK\s*(?:之间|间|期间|左右)?\s*$DEPARTURE""")
private val later=Regex("""$CLOCK\s*(?:或以后|或之后|起|以后|之后)\s*$DEPARTURE""")
private val illustrativeStart=Regex("""^\s*$CLOCK\s*(?:仅|只)?(?:为|作|是)(?:倒排)?(?:示例|占位|举例)[，,]\s*""")
private val illustrativeDuration=Regex("""(?:不(?:是|代表)|并非|非)(?:列车|火车|飞机|航班|车辆)?(?:的)?实际(?:运行时间|运行时长|车程|历时|耗时|飞行时间)""")
private val beforeArrival=Regex("""$CLOCK\s*(?:前|之前|以前)\s*(?:抵达|到达|到站|到)""")
private val suggestedBoarding=Regex("""建议|优先|目标|尽量|争取|计划|拟选|可选|试排|预留|参考""")
private val ambiguousBoarding=Regex("""(?:曾经|原计划|已取消|改为|不要|不能|不宜|无法|不选|备选|替代|如果|假如|若|次日|翌日|跨日|跨夜|前日|前一日)""")
private val ticketClaim=Regex("""(?:已购票|已买票|已出票|已订票|出票成功|已锁定|票面显示|已订妥|出票完成)""")
private fun String.asWindowClock():String?=
    runCatching{LocalTime.parse(trim().replace('：',':').padStart(5,'0')).toString()}
        .getOrNull()?.takeIf{it.length==5}
private fun MatchResult.clock(position:Int)=groupValues[position].asWindowClock()

internal fun ParsedItem.proposedTravelWindow(fromNotes:Boolean):TravelWindow?{
    if(locked || type !in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) || alternative ||
        ticketClaim.containsMatchIn(listOfNotNull(title,sourceText,notes).joinToString(" ")))return null
    val identity=if(type==ItemType.TRANSPORT && subtype in setOf("rail","flight"))
        listOfNotNull(service,title).joinToString(" ") else service
    val supplied=travelWindow
    if(supplied!=null)return supplied.takeIf{it.forTransport(type,subtype,locked,identity)}
    if(!fromNotes || notes.isNullOrBlank())return null
    val candidates=notes.split('。','；',';','\n').filter{part->
        suggestedBoarding.containsMatchIn(part) && !ambiguousBoarding.containsMatchIn(part) &&
            (departureRange.containsMatchIn(part) || later.containsMatchIn(part))
    }
    val raw=candidates.singleOrNull() ?: return null
    val placeholder=illustrativeStart.find(raw)
    val sentence=raw.removePrefix(placeholder?.value.orEmpty())
    val interval=departureRange.findAll(sentence).toList()
    val lower=later.findAll(sentence).toList()
    if(interval.size+lower.size!=1)return null
    // A clock elsewhere in the clause may refer to another stop, service or date.
    if(Regex(CLOCK).findAll(sentence).count()!=interval.size*2+lower.size+beforeArrival.findAll(sentence).count())return null
    val arrivals=beforeArrival.findAll(sentence).toList()
    if(arrivals.size>1)return null
    val departure=(interval+lower).single()
    if(placeholder!=null && placeholder.clock(1)!=departure.clock(1))return null
    val tentative=TravelWindow(departure.clock(1),interval.singleOrNull()?.clock(2),arrivals.singleOrNull()?.clock(1))
    return tentative.takeIf{it.forTransport(type,subtype,locked,identity)}
}

private val explicitDeparture=Regex(CLOCK)
private val requestedRange=Regex("""$CLOCK\s*(?:至|到|[-–—~～])\s*$CLOCK""")
private val approximateClock=Regex("""^(?:之?[前后](?!往)|以[前后]|起|左右|上下|抵达|到达|到站|进站|到[场馆店])""")
private val arrivalOrLimit=Regex("""(?:抵达|到达|到站|进站|最晚|最早|不早于|不晚于|须在|必须在|大约|大概)$""")
internal fun String.givesClock(clock:String):Boolean{
    val single=replace(requestedRange,"")
    fun quotedDeparture(m:MatchResult):Boolean{
        val before=single.substring(0,m.range.first).trimEnd().trimEnd('：',':')
        val after=single.substring(m.range.last+1).trimStart()
        return !approximateClock.containsMatchIn(after) && !arrivalOrLimit.containsMatchIn(before)
    }
    if(explicitDeparture.findAll(single).any{it.clock(1)==clock && quotedDeparture(it)})return true
    val parsed=runCatching{LocalTime.parse(clock)}.getOrNull() ?: return false
    val hour=parsed.hour
    val minute=parsed.minute
    return Regex("""(?<!\d)0?$hour[点时]0?$minute(?!\d)分?""").findAll(single).any(::quotedDeparture)
}

/** A proposed rail or flight range is not a scheduled departure. Avoid
 * manufacturing an itinerary clock, reminder or arrival from the beginning
 * of that range. A ticket, user clock, or editable transit plan takes priority. */
internal fun ParsedItem.boardingFor(turn:Exchange,day:Int):ParsedItem{
    val automatic=turn.category=="对话" && !turn.protectedResearchInput() &&
        turn.task?.let{it.editedRows.isNotEmpty() && editorKey(day) in it.editedRows}!=true
    val window=proposedTravelWindow(fromNotes=automatic)
    if(window==null)return copy(travelWindow=null)
    if(!automatic || type!=ItemType.TRANSPORT || subtype !in setOf("rail","flight"))
        return copy(travelWindow=window)
    if(startTime!=null && turn.question.givesClock(startTime))
        return copy(travelWindow=null)
    if((dateShift ?: 0)!=0)
        throw DraftConflict(listOf("D$day ${title.take(55)} · 未定班次请把乘车窗口放在当地出发日期，不把区间起点当成跨日票面"))
    // Some older notes explicitly label the whole block as a planning
    // allowance. Its length cannot be used to infer a train arrival.
    val elapsed=durationMinutes?.takeUnless{illustrativeDuration.containsMatchIn(notes.orEmpty())}
    return copy(travelWindow=window,startTime=null,endTime=null,durationMinutes=elapsed)
}

internal fun ParsedItem.unscheduledJourney()=startTime==null && endTime==null &&
    travelWindow!=null && proposedTravelWindow(false)!=null

internal fun JsonElement.windowJson():JsonObject?{
    val record=this as? JsonObject ?: return null
    if(record.keys.any{it !in setOf("earliest","latest","arriveBy","latestDayOffset","arrivalDayOffset")})return null
    val fields=linkedMapOf<String,JsonElement>()
    for((key,v) in record){
        if(v==JsonNull)continue
        val value=v as? JsonPrimitive ?: return null
        if(key.endsWith("Offset")){
            fields[key]=JsonPrimitive(value.intOrNull ?: return null)
        }else{
            if(!value.isString)return null
            fields[key]=JsonPrimitive(value.content.asWindowClock() ?: return null)
        }
    }
    return JsonObject(fields)
}
