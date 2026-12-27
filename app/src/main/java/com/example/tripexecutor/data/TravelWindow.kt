package com.example.tripexecutor.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalTime

/**
 * A traveler's preferred boarding window, never a timetable or a booking.
 * Times use each endpoint's local calendar. Offsets are relative to the
 * local departure date, not to the start of the trip.
 */
@Serializable data class TravelWindow(
    val earliest:String?=null,
    val latest:String?=null,
    val arriveBy:String?=null,
    val latestDayOffset:Int=0,
    val arrivalDayOffset:Int=0
){
    /** One typed JSON object for Room, history and private backups. */
    fun stored():String{
        require(valid())
        return Json.encodeToString(serializer(),this)
    }
    companion object{
        fun decode(raw:String?):TravelWindow?{
            if(raw.isNullOrBlank() || raw.length>1024)return null
            return runCatching{Json.decodeFromString(serializer(),raw)}.getOrNull()?.takeIf{it.valid()}
        }
    }
}

private val suggestedClock=Regex("""(?:[01]\d|2[0-3]):[0-5]\d""")
fun TravelWindow.valid():Boolean{
    val clocks=listOfNotNull(earliest,latest,arriveBy)
    if(clocks.isEmpty() || clocks.any{!suggestedClock.matches(it)})return false
    if(latestDayOffset !in 0..1 || arrivalDayOffset !in -2..2)return false
    if(arriveBy==null && arrivalDayOffset!=0)return false
    if(earliest==null || latest==null)return latestDayOffset==0
    val first=LocalTime.parse(earliest).toSecondOfDay()
    val last=LocalTime.parse(latest).toSecondOfDay()+latestDayOffset*86400
    return last-first in 60..86400
}

private val datedDeparture=Regex("""(?i)(?:^|[^a-z0-9])(?:[gdkcztysl]\d{1,6}|(?:[a-z][a-z0-9]|[0-9][a-z])\s*\d{2,5})(?:$|[^a-z0-9])""")
internal fun String?.identifiesDeparture():Boolean=datedDeparture.containsMatchIn(orEmpty())
/** Public bus or metro line numbers do not identify a reserved departure. */
fun TravelWindow.forTransport(
    type:ItemType,subtype:String?=null,locked:Boolean=false,
    service:String?=null,purchased:Boolean=false
):Boolean{
    if(!valid() || type !in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) || locked || purchased)return false
    if(subtype in setOf("walk","taxi","private_car","bike"))return false
    val individual=subtype in setOf("rail","flight") ||
        type==ItemType.TRANSPORT && subtype.isNullOrBlank()
    return !individual || !service.identifiesDeparture()
}

private fun windowDay(shift:Int)=when(shift){
    1->"次日 "
    -1->"前一日 "
    2->"两天后 "
    -2->"两天前 "
    else->""
}

/** Always a suggestion. A known calendar date is not a verified departure. */
fun TravelWindow.display(dated:Boolean=false):String{
    if(!valid())return "建议时段需重新核对"
    val whenToBoard=when{
        earliest!=null && latest!=null->"$earliest–${windowDay(latestDayOffset)}$latest 上车"
        earliest!=null->"$earliest 起上车"
        latest!=null->"$latest 前上车"
        else->null
    }
    val target=arriveBy?.let{windowDay(arrivalDayOffset)+it+" 前抵达"}
    val timing=listOfNotNull(whenToBoard,target).joinToString("，")
    return if(dated)"建议 $timing · 班次待核" else "常规建议 $timing · 日期与班次待核"
}
