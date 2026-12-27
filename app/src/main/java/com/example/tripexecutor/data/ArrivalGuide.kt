package com.example.tripexecutor.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Only the suggested directions are shown. They cannot change the planned
 * transfer, consume slack, trigger routing or authorise a map request. */
private val separateSegment=setOf(ItemType.TRANSIT,ItemType.TRANSPORT,ItemType.BUFFER,ItemType.NOTE)

private fun ItemEntity.legIdentity(day:DayEntity):List<String?> = listOf(
    routeTitle(),city ?: day.primaryCity,type.name,address,localName,countryCode,
    boarding,dropoff,service,dateShift?.toString(),timezoneId ?: day.timezoneId,arrivalTimezoneId,
    latitude?.toString(),longitude?.toString(),datum
)

/** Copying a trip changes Room IDs. Bind to the two immutable endpoint
 * descriptions in order, without duplicating personal addresses or notes. */
private fun ItemEntity.incomingKey(from:ItemEntity,day:DayEntity):String =
    Json.encodeToString(listOf(day.date)+from.legIdentity(day)+legIdentity(day))
        .encodeToByteArray().fingerprint()

internal fun ItemEntity.reviewedOriginKey(from:ItemEntity,day:DayEntity):String=
    Json.encodeToString(listOf(from.id,id,incomingKey(from,day),from.entranceNote,entranceNote))
        .encodeToByteArray().fingerprint()

internal fun ItemEntity.shiftOrigin(from:ItemEntity,day:DayEntity):String=
    Json.encodeToString(listOf(reviewedOriginKey(from,day),from.startLocalTime,from.durationMinutes?.toString()))
        .encodeToByteArray().fingerprint()

private fun ItemEntity.linked(from:ItemEntity,day:DayEntity)=
    day.id==dayId && from.dayId==dayId && tripId==day.tripId && tripId==from.tripId && from.id!=id &&
        type !in separateSegment && from.type !in separateSegment &&
        from.status!=ItemStatus.SKIPPED && status!=ItemStatus.SKIPPED

private fun String.isDirection()=asArrivalHint()!=null

internal fun ItemEntity.withArrivalGuide(hint:String?,from:ItemEntity?,day:DayEntity):ItemEntity {
    if(hint==null || !hint.isDirection() || from==null || !linked(from,day))return this
    return copy(arrivalHint=hint.trim(),arrivalContext=incomingKey(from,day))
}

internal fun ItemEntity.arrivalGuideFrom(from:ItemEntity,day:DayEntity?):String? {
    if(day==null || arrivalHint==null || arrivalContext==null || !linked(from,day))return null
    if(sourceType?.contains("｜抵达")==true || !arrivalHint.isDirection())return null
    return arrivalHint.takeIf{arrivalContext==incomingKey(from,day)}
}

internal fun ItemEntity.hasValidDirectionRecord():Boolean =
    (arrivalHint==null && arrivalContext==null) ||
        (arrivalHint!=null && arrivalHint.isDirection() && arrivalContext?.matches(Regex("[a-f0-9]{64}"))==true)
