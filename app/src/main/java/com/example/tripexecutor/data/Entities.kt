package com.example.tripexecutor.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "trips", indices = [Index("status"), Index("startDate")])
data class TripEntity(
    @PrimaryKey val id: String,
    val name: String,
    val status: TripStatus,
    val startDate: String? = null,
    val endDate: String? = null,
    val defaultTimezoneId: String? = null,
    val baseCurrency: String = "CNY",
    val coverType: CoverType = CoverType.AUTO,
    val coverValue: String? = null,
    val countries: String = "",
    val cities: String = "",
    val archived: Boolean = false,
    val createdAt: String,
    val updatedAt: String,
    val people: Int? = null,
    val budgetMinor: Long? = null,
    val pace: String? = null,
    val theme: String? = null,
    val preferences: String? = null,
    val guideHash:String?=null,
    val guideInfo:String?=null,
)

@Serializable
@Entity(
    tableName = "days",
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["tripId", "dayIndex"], unique = true), Index("tripId")],
)
data class DayEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val dayIndex: Int,
    val date: String? = null,
    val title: String? = null,
    val primaryCity: String? = null,
    val timezoneId: String? = null,
    val sortOrder: Int,
    val viewMode: DayViewMode = DayViewMode.TIMELINE,
)

@Serializable
@Entity(
    tableName = "items",
    foreignKeys = [
        ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = DayEntity::class, parentColumns = ["id"], childColumns = ["dayId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("tripId"), Index("dayId"), Index(value = ["dayId", "sortOrder"])],
)
data class ItemEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val dayId: String? = null,
    val poolState: PoolState,
    val type: ItemType,
    val title: String,
    val localName: String? = null,
    val countryCode: String? = null,
    val city: String? = null,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val startLocalTime: String? = null,
    val endLocalTime: String? = null,
    val durationMinutes: Int? = null,
    val minDurationMinutes: Int? = null,
    val fixedLevel: FixedLevel = FixedLevel.FLEXIBLE,
    val priority: Priority = Priority.PREFER,
    val status: ItemStatus = ItemStatus.PLANNED,
    val actualCompletedAt: String? = null,
    val skippedAt: String? = null,
    val timezoneId: String? = null,
    val reminderMinutesBefore: Int? = null,
    val reminderEnabled: Boolean = false,
    val bufferLocked: Boolean = false,
    val notes: String? = null,
    val photoUri: String? = null,
    val sourceType: String? = null,
    val sourceText: String? = null,
    val openingHoursRaw: String? = null,
    val priceNote: String? = null,
    val expectedCostMinor: Long? = null,
    val actualCostMinor: Long? = null,
    val currency: String? = null,
    val sortOrder: Int,
    val createdAt: String,
    val updatedAt: String,
    val boarding: String? = null,
    val dropoff: String? = null,
    val service: String? = null,
    val purchased: Boolean? = null,
    val approach: Int? = null,
    val gate: Int? = null,
    val extraMinutes:Int?=null,
    val lastEntry:String?=null,
    val closingTime:String?=null,
    val nights: Int? = null,
    val section: String? = null,
    val payer: String? = null,
    val arrivedAt: String? = null,
    val datum: String? = null,
    val sourceVisit:String?=null,
    val editedSteps:String?=null,
    val dateShift:Int?=null,
    val subtype:String?=null,
    val placeHints:String?=null,
    val notePhotos:String?=null,
    val arrivalTimezoneId:String?=null,
    val entranceNote:String?=null,
    val bookingNote:String?=null,
    val travelEvidence:String?=null,
    val arrivalHint:String?=null,
    val arrivalContext:String?=null,
    val travelWindow:String?=null,
)

@Serializable
@Entity(tableName = "places", indices = [Index("countryCode"), Index("city"), Index("name")])
data class PlaceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val localName: String? = null,
    val countryCode: String? = null,
    val city: String? = null,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val sourceType: String? = null,
    val sourceText: String? = null,
    val notes: String? = null,
    val tags: String = "",
    val openingHoursRaw: String? = null,
    val suggestedDurationMinutes: Int? = null,
    val priceNote: String? = null,
    val createdAt: String,
    val updatedAt: String,
)

@Serializable
@Entity(
    tableName = "trip_place_snapshots",
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("tripId"), Index("sourcePlaceId")],
)
data class TripPlaceSnapshotEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val sourcePlaceId: String? = null,
    val name: String,
    val localName: String? = null,
    val countryCode: String? = null,
    val city: String? = null,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val sourceType: String? = null,
    val sourceText: String? = null,
    val notes: String? = null,
    val tags: String = "",
    val openingHoursRaw: String? = null,
    val suggestedDurationMinutes: Int? = null,
    val priceNote: String? = null,
    val capturedAt: String,
)

@Serializable
@Entity(
    tableName = "transit_details",
    foreignKeys = [ForeignKey(entity = ItemEntity::class, parentColumns = ["id"], childColumns = ["itemId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("itemId", unique = true)],
)
data class TransitDetailEntity(
    @PrimaryKey val id: String,
    val itemId: String,
    val departurePlace: String? = null,
    val arrivalPlace: String? = null,
    val departureTimezoneId: String? = null,
    val arrivalTimezoneId: String? = null,
    val departureLocalDateTime: String? = null,
    val arrivalLocalDateTime: String? = null,
    val carrier: String? = null,
    val serviceNumber: String? = null,
    val bookingNote: String? = null,
)

@Serializable
@Entity(
    tableName = "checklists",
    foreignKeys = [
        ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = ItemEntity::class, parentColumns = ["id"], childColumns = ["itemId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("tripId"), Index("itemId")],
)
data class ChecklistEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val itemId: String? = null,
    val text: String,
    val notes: String? = null,
    val checked: Boolean = false,
    val sortOrder: Int,
)

@Serializable
@Entity(
    tableName = "exchange_rates",
    primaryKeys = ["tripId", "fromCurrency", "toCurrency"],
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("tripId")],
)
data class ExchangeRateEntity(val tripId: String, val fromCurrency: String, val toCurrency: String, val rate: Double, val capturedAt: String)

@Serializable
@Entity(
    tableName = "route_cache",
    foreignKeys = [ForeignKey(entity = DayEntity::class, parentColumns = ["id"], childColumns = ["dayId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("dayId"), Index(value = ["providerId", "requestHash"], unique = true)],
)
data class RouteCacheEntity(
    @PrimaryKey val id: String,
    val dayId: String,
    val providerId: String,
    val requestHash: String,
    val routeSummary: String,
    val polylineEncoded: String? = null,
    val durationMinutes: Int,
    val distanceMeters: Int,
    val cachedAt: String,
)

@Serializable
@Entity(tableName = "import_drafts")
data class ImportDraftEntity(
    @PrimaryKey val id: String,
    val rawText: String,
    val parserType: ParserType,
    val structuredJson: String,
    val schemaVersion: Int,
    val createdAt: String,
)

@Entity(tableName = "revisions")
data class Revision(@PrimaryKey(autoGenerate = true) val seq: Long = 0, val tripId: String, val assistant: Boolean, val changes: String)

// Private by construction: never part of the portable trip or of a shared copy.
@Entity(tableName="notebooks",indices=[Index("tripId")],foreignKeys=[
    ForeignKey(entity=TripEntity::class,parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
data class Notebook(@PrimaryKey val id:String,val tripId:String?,val payload:String,val modified:Long)
