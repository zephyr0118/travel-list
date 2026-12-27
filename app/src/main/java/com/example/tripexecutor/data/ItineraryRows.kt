package com.example.tripexecutor.data

import com.example.tripexecutor.domain.clockStart
import com.example.tripexecutor.domain.legMinutes
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Shared by the draft, the local importer and AI adoption. Source times are
 * local clock readings. An explicit duration wins over an inferred one. */
internal fun ParsedItem.itineraryRow(
    key:String,
    trip:String,
    day:DayEntity,
    order:Int,
    timestamp:String,
    source:String?,
    fallbackCurrency:String?=null,
    defaultZoneId:String?=null,
    previous:ParsedItem?=null,
    previousRow:ItemEntity?=null
):ItemEntity {
    val start=startTime.takeUnless{alternative}
    val end=endTime.takeUnless{alternative}
    val arrival=arrivalTimezoneId?.takeIf { type==ItemType.TRANSIT || type==ItemType.TRANSPORT }
    val point=atlasPoint?.takeIf{it.forRow(this,day.primaryCity)}
    val row=ItemEntity(
        id=key,tripId=trip,dayId=day.id.takeUnless{alternative},
        poolState=when{
            alternative->PoolState.TRIP_POOL
            start==null->PoolState.UNSCHEDULED_DAY
            else->PoolState.SCHEDULED
        },
        type=type,title=title.trim().ifBlank{"未命名项目"},city=city ?: day.primaryCity,
        latitude=point?.latitude,longitude=point?.longitude,datum=point?.datum,
        sortOrder=order,createdAt=timestamp,updatedAt=timestamp,
        startLocalTime=start,endLocalTime=end,durationMinutes=durationMinutes,
        arrivalTimezoneId=arrival,dateShift=dateShift.takeUnless{alternative},
        fixedLevel=if(locked)FixedLevel.HARD else FixedLevel.FLEXIBLE,
        sourceType=source,sourceText=sourceText,notes=notes ?: sourceText,
        expectedCostMinor=cost,approach=approach,
        currency=currency ?: fallbackCurrency,
        timezoneId=timezoneId ?: day.timezoneId.takeIf { alternative },
        boarding=boarding,dropoff=dropoff,service=service,gate=gate,extraMinutes=extraMinutes,
        purchased=true.takeIf{confirmedTicket && locked && start!=null && !alternative},
        lastEntry=lastEntry,closingTime=closingTime,subtype=subtype,address=address,
        openingHoursRaw=openingHoursRaw,priceNote=priceNote,
        entranceNote=entranceNote?.trim()?.ifBlank{null},bookingNote=bookingNote?.trim()?.ifBlank{null},
        travelWindow=travelWindow?.takeIf { it.forTransport(type,subtype,locked,service) }?.stored(),
        travelEvidence=StationSources.forStop(this,source,previous,day.primaryCity),
        placeHints=placeHints.distinct().takeIf{it.isNotEmpty()}?.let{Json.encodeToString(it)},
        editedSteps=guidance.takeIf{it.isNotEmpty() && !alternative}?.let{Json.encodeToString(it)}
    ).withArrivalGuide(arrivalHint,previousRow,day)
    if (durationMinutes!=null || start==null || end==null) return row
    val clock=row.clockStart(day,defaultZoneId) ?: return row
    val elapsed=clock.legMinutes(end,timezoneId ?: day.timezoneId ?: defaultZoneId,arrival)
    return if (elapsed!=null && elapsed>0) row.copy(durationMinutes=elapsed.toInt()) else row
}
