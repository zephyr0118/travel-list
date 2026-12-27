package com.example.tripexecutor.data

import kotlinx.serialization.Serializable

/** A confirmed delay on the inbound leg. No location or check-in is copied. */
@Serializable data class DepartureShift(val origin:String,val minutes:Int)

/** Travel budget from the verified receipt, bound to one departure and visit pair.
 * Only the full receipt may supply a line, provider or geometry. */
@Serializable data class ConnectionClock(val mode:String,val fromVisit:String,val departure:Long?,val seconds:Int){
    val variable get()=mode in setOf("公交","驾车","打车")
    fun valid()=mode in setOf("公交","驾车","打车","步行","骑行") && seconds in 1..864000 &&
        fromVisit.matches(Regex("[a-f0-9]{64}")) && (departure==null || departure in -62135596800L..253402300799L)
}

internal fun ItemEntity.connectionClock():ConnectionClock? {
    if(travelEvidence?.contains("\"connectionClock\"")!=true)return null
    val sources=stationSources() ?: return null
    return sources.connectionClock?.takeUnless{sources.edited}
}

internal fun ItemEntity.preferredMode()=sourceType?.substringAfter("｜抵达","")
    ?.trim()?.substringBefore(" ")?.takeIf{it.isNotBlank()}

internal fun ItemEntity.timeSensitiveLeg():Boolean=preferredMode()?.let{
    it in setOf("地铁","公共交通","公交","驾车","打车","轮渡","渡轮","巴士","班车")
} ?: connectionClock()?.variable ?: (travelEvidence?.contains("\"incomingReceipt\"")==true)
