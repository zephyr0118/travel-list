package com.example.tripexecutor.data

import kotlinx.serialization.Serializable

@Serializable enum class TripStatus { DRAFT, UPCOMING, IN_PROGRESS, COMPLETED, ARCHIVED }
@Serializable enum class CoverType { AUTO, PHOTO }
@Serializable enum class PoolState { SCHEDULED, UNSCHEDULED_DAY, TRIP_POOL }
@Serializable enum class ItemType { SIGHTSEEING, FOOD, HOTEL, TRANSIT, TRANSPORT, SHOPPING, ACTIVITY, FREE_TIME, BUFFER, NOTE }
@Serializable enum class FixedLevel { HARD, SOFT, FLEXIBLE }
@Serializable enum class Priority { MUST_GO, PREFER, OPTIONAL }
@Serializable enum class ItemStatus { PLANNED, ACTIVE, COMPLETED, SKIPPED }
@Serializable enum class DayViewMode { TIMELINE, MAP }
@Serializable enum class ParserType { LOCAL, ALONG, BEE, OPENAI, GEMINI, DEEPSEEK, CUSTOM }
@Serializable enum class Confidence { HIGH, MEDIUM, LOW }

@Serializable
data class ParsedItem(
    val title: String,
    val type: ItemType = ItemType.SIGHTSEEING,
    val startTime: String? = null,
    val endTime: String? = null,
    val durationMinutes: Int? = null,
    val notes: String? = null,
    val sourceText: String = "建议",
    val confidence: Confidence = Confidence.MEDIUM,
    val cost: Long? = null,
    val approach: Int? = null,
    val locked: Boolean = false,
    val alternative:Boolean=false,
    val selected: Boolean = confidence != Confidence.LOW,
    val city:String?=null,
    val guidance:List<Beat> = emptyList(),
    val boarding:String? = null,
    val dropoff:String? = null,
    val service:String? = null,
    val gate:Int? = null,
    val extraMinutes:Int? = null,
    val lastEntry:String? = null,
    val closingTime:String? = null,
    val subtype:String? = null,
    val address:String? = null,
    val openingHoursRaw:String? = null,
    val priceNote:String? = null,
    val placeHints:List<String> = emptyList(),
    val timezoneId:String? = null,
    val currency:String? = null,
    val arrivalTimezoneId:String? = null,
    val dateShift:Int? = null,
    val bookingNote:String? = null,
    val entranceNote:String? = null,
    val evidence:List<TravelEvidence> = emptyList(),
    val arrivalHint:String? = null,
    val travelWindow:TravelWindow? = null,
    // Only the authenticated atlas receipt may fill this. Importing or
    // restoring model JSON must never create a navigation coordinate.
    @kotlinx.serialization.Transient val atlasPoint:AtlasPoint? = null,
    @kotlinx.serialization.Transient val pendingPlace:Boolean = false,
    @kotlinx.serialization.Transient internal val departurePoint:DeparturePoint? = null,
    @kotlinx.serialization.Transient internal val siteGuide:SiteGuide? = null,
    @kotlinx.serialization.Transient internal val onSite:VisitNotes? = null,
    // Opaque visit and route receipts come only from the checked cloud response.
    // They cannot grant access to another trip or supply coordinates themselves.
    @kotlinx.serialization.Transient internal val cloudVisit:String? = null,
    @kotlinx.serialization.Transient internal val incomingReceipt:String? = null,
    @kotlinx.serialization.Transient internal val connectionClock:ConnectionClock? = null,
    @kotlinx.serialization.Transient internal val confirmedTicket:Boolean = false,
)

data class AtlasPoint(val latitude:Double,val longitude:Double,val datum:String,
    val station:String,val city:String?,val address:String?,val role:String="",
    val selection:String?=null,val destination:String?=null) {
    internal fun forRow(item:ParsedItem,town:String?):Boolean =
        station==item.title && city==(item.city ?: town) && address==item.address &&
            (destination==null || destination==item.dropoff && item.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)) &&
            datum in setOf("WGS84","GCJ-02") && latitude in -85.0..85.0 && longitude in -180.0..180.0 &&
            (latitude!=0.0 || longitude!=0.0)
}

@Serializable
data class ParsedDay(
    val dayIndex: Int,
    val date: String? = null,
    val city: String? = null,
    val items: List<ParsedItem>,
    val timezoneId:String? = null,
)

@Serializable
data class StructuredItinerary(
    val schemaVersion: Int = 1,
    val tripName: String = "导入的旅行",
    val startDate: String? = null,
    val days: List<ParsedDay>,
    val people: Int? = null,
    val budgetMinor: Long? = null,
    val preferences: String? = null,
    val timezone: String = "Asia/Shanghai",
    val currency: String = "CNY",
    val warnings:List<String> = emptyList(),
)

@Serializable
data class ItemChange(
    val itemId: String,
    val type: ChangeType,
    val oldStart: String? = null,
    val newStart: String? = null,
    val oldDuration: Int? = null,
    val newDuration: Int? = null,
    val description: String,
    val requiresSoftFixedConfirmation: Boolean = false,
)

@Serializable enum class ChangeType { MOVE_TIME, CHANGE_DURATION, MOVE_TO_POOL, SKIP, REORDER, INSERT, NO_CHANGE }

@Serializable
data class AdjustmentProposal(
    val proposalId: String,
    val changes: List<ItemChange>,
    val warnings: List<String>,
    val consumedBufferMinutes: Int,
    val remainingDelayMinutes: Int,
    val maximumShiftMinutes: Int? = null,
)
