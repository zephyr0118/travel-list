package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun Long.offlineDate(zone:ZoneId)=Instant.ofEpochMilli(this).atZone(zone)
    .format(DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm"))

internal data class HistoricTransfer(
    val scheduled:String,val checkedAt:Long,val mode:String,val minutes:Int,val streetOnly:Boolean,
){
    val original get()="原计划 $scheduled 动身，$mode"+"约 $minutes 分钟"+
        (if(streetOnly)"，$STREET_ONLY_NOTICE" else "")
    fun offlineText(zone:ZoneId)=original+"\n历史路线 "+checkedAt.offlineDate(zone)+"，最晚动身待重核"
}

/** Show the original plan for a stale transfer, never a new deadline. Only
 * the same endpoints, direction and departure may retain this reference. */
internal fun Book.historicalTicket(row:ItemEntity,now:Instant):HistoricTransfer?{
    val from=departureFor(row) ?: return null
    val reading=clockFor(row) ?: return null
    val checked=reading.checkedAt ?: return null
    if(reading.fresh(now.toEpochMilli()) || checked>=now.toEpochMilli() ||
        row.status!=ItemStatus.PLANNED || !row.departureAnchor() || row.gate==null ||
        from.stationSources()?.cloudVisit!=reading.fromVisit ||
        (row.preferredMode()!=null && row.preferredMode()!=reading.mode) ||
        plannedApproach(row)==null || skippedOrigin(row) || from.deliversTo(row))return null
    val start=at(from) ?: return null
    val old=departureSeconds(from) ?: return null
    if(reading.departure?.let{it!=old} ?: reading.variable)return null
    val depart=Instant.ofEpochSecond(old).atZone(start.zone)
    if(depart.toLocalDate()!=start.toLocalDate())return null
    val label=depart.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
    return HistoricTransfer(label,checked,reading.mode,(reading.seconds+59)/60,reading.streetOnly)
}

internal data class OfflineDay(
    val rows:List<ItemEntity>,val first:ItemEntity?,val next:ItemEntity?,val last:ItemEntity?,
    val ticketClock:DepartureAdvice?,val legs:Map<String,ConnectionClock>,val historical:Int,val stamp:String,
    private val expiredStreet:Set<String>
){
    val verifiedLegs get()=legs.size

    /** A road ending nearby is never evidence of a door-to-door arrival.
     * Keep the warning with the duration even if this day is reopened offline. */
    fun nextText(book:Book,zone:ZoneId):String {
        val to=next ?: return ""
        book.importedApproachNotice(to)?.let{return it}
        val leg=legs[to.id]
        if(leg?.streetOnly!=true && to.id !in expiredStreet &&
            first?.sameBuildingAs(to)==true && !book.skippedOrigin(to))return "楼内步行 · 请现场确认楼层"
        if(leg==null || book.departureFor(to)?.id!=first?.id)
            return if(to.id in expiredStreet)"历史路线，$STREET_ONLY_NOTICE，路程待重核"
                else "路程待核 · 可查看站间交通"
        val route=listOfNotNull(leg.mode+"约 "+((leg.seconds+59)/60)+" 分钟",leg.metres?.let(::legDistanceText))
            .joinToString(" · ")
        return listOfNotNull(route,STREET_ONLY_NOTICE.takeIf{leg.streetOnly},
            leg.checkedAt?.let{"核对于 "+it.offlineDate(zone)}).joinToString(" · ")
    }
}

/** An index never supplies a past time, address, road or ticket. Build the
 * reader from this revision even if the user never went online after editing. */
internal fun Book.offlineDay(day:DayEntity,now:Instant):OfflineDay {
    val items=on(day.id)
    val rows=items.filter{it.status!=ItemStatus.SKIPPED && it.type!=ItemType.NOTE}
    val first=rows.firstOrNull{it.status==ItemStatus.ACTIVE} ?: rows.firstOrNull{it.status==ItemStatus.PLANNED}
        ?: rows.firstOrNull()
    val next=first?.let{rows.getOrNull(rows.indexOf(it)+1)}
    val last=rows.lastOrNull{it.ticketOrDeparture() || it.departureAnchor()}
    val clock=last?.let{departureFor(it)}?.let{departureAdvice(it,now,true)}?.takeIf{it.target==last}
    val expiredStreet=mutableSetOf<String>()
    var historical=0
    val legs=buildMap {
        for(row in rows){
            val reading=clockFor(row) ?: continue
            val before=departureFor(row)
            if(before==null || before.stationSources()?.cloudVisit!=reading.fromVisit ||
                (row.preferredMode()!=null && row.preferredMode()!=reading.mode) ||
                plannedApproach(row)==null || reading.variable && (reading.departure==null ||
                    reading.departure!=departureSeconds(before)))continue
            if(reading.fresh(now.toEpochMilli()))put(row.id,reading)
            else if(reading.validUntil?.let{it<=now.toEpochMilli()}==true){
                historical++
                if(reading.streetOnly)expiredStreet+=row.id
            }
        }
    }
    val stamp=buildString{
        append(copy(days=listOf(day),items=items).departureStamp())
        for(s in items){
            append(listOf(s.status,s.localName,s.editedSteps,s.bookingNote,s.travelEvidence,clockFor(s),
                s.actualCompletedAt,s.arrivedAt,s.purchased,s.reminderEnabled,s.reminderMinutesBefore))
        }
    }.encodeToByteArray().fingerprint()
    return OfflineDay(rows,first,next,last,clock,legs,historical,stamp,expiredStreet)
}
