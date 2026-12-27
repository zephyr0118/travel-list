package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*

enum class StopLayout { RAIL, BUS, METRO, AIR, FERRY, LINK, TRANSFER, VISIT, MEAL, STAY, EVENT, BREAK, LUGGAGE, RESERVATION }
private val railCode=Regex("""(?<![A-Za-z0-9])[GDCZKTSY][0-9]{1,5}(?![0-9路])""",RegexOption.IGNORE_CASE)
private val flight=Regex("""(?<![A-Z0-9])[A-Z][A-Z0-9][0-9]{3,4}(?![0-9])""")
fun ItemEntity.layout():StopLayout {
    val travel=type==ItemType.TRANSIT || type==ItemType.TRANSPORT
    if(travel) when(subtype) {
        "rail" -> return StopLayout.RAIL
        "flight" -> return StopLayout.AIR
        "ferry" -> return StopLayout.FERRY
        "metro" -> return StopLayout.METRO
        "bus" -> return StopLayout.BUS
        "taxi","walk" -> return StopLayout.LINK
    }
    if(isDepartureOnly()) return when(subtype) {
        "flight" -> StopLayout.AIR
        "ferry" -> StopLayout.FERRY
        "rail" -> StopLayout.RAIL
        else -> StopLayout.RESERVATION
    }
    if(subtype=="luggage_drop" || subtype=="luggage_pickup" || subtype=="check_out") return StopLayout.LUGGAGE
    // Most stops are ordinary places. Avoid parsing a guide or allocating
    // matching expressions just to number or reuse their list rows.
    if(!travel && type==ItemType.SIGHTSEEING && '→' !in title && !isStayTask())return StopLayout.VISIT
    val v=visit()?.takeIf{it.title==title}
    val connection=v!=null && "→" in title && type==ItemType.SIGHTSEEING
    val text=listOfNotNull(v?.type,service,title).joinToString(" ")
    fun has(vararg words:String)=words.any{text.contains(it)}
    return when {
        isStayTask() && "→" !in title -> StopLayout.LUGGAGE
        !travel && type in setOf(ItemType.NOTE,ItemType.ACTIVITY) &&
            has("预约","取票","核销","兑票","检票") -> StopLayout.RESERVATION
        type==ItemType.HOTEL -> StopLayout.STAY
        type==ItemType.FOOD -> StopLayout.MEAL
        type in listOf(ItemType.BUFFER,ItemType.FREE_TIME,ItemType.NOTE) -> StopLayout.BREAK
        type in listOf(ItemType.ACTIVITY,ItemType.SHOPPING) -> StopLayout.EVENT
        connection && has("快车","预约车","专线","步行") -> StopLayout.LINK
        !travel -> StopLayout.VISIT
        has("地铁","轨道交通","轻轨") -> StopLayout.METRO
        has("公交","专线","巴士","公共汽车") || Regex("[0-9]+路").containsMatchIn(text) -> StopLayout.BUS
        has("飞机","航班","飞往","航线") -> StopLayout.AIR
        has("硬卧","软卧","市郊","动车","高铁","列车") || railCode.containsMatchIn(text) -> StopLayout.RAIL
        flight.containsMatchIn(text) -> StopLayout.AIR
        has("轮渡","渡轮","客轮","船票","渡船") -> StopLayout.FERRY
        has("打车","出租","网约","快车","步行","自驾","预约车","骑行") -> StopLayout.LINK
        has("卧铺","火车","高铁","动车","硬卧","软卧") || type==ItemType.TRANSIT && railCode.containsMatchIn(text) -> StopLayout.RAIL
        else -> StopLayout.TRANSFER
    }
}
