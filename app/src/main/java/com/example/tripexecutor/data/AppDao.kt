package com.example.tripexecutor.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface AppDao {
    @Query("SELECT id FROM trips WHERE guideHash=:hash ORDER BY createdAt LIMIT 1")
    suspend fun imported(hash:String):String?
    @Upsert suspend fun writeNote(row:Notebook)
    @Query("SELECT * FROM notebooks WHERE tripId IS :trip ORDER BY modified DESC")
    suspend fun notebooks(trip:String?):List<Notebook>
    @Query("DELETE FROM notebooks WHERE id=:id") suspend fun eraseNote(id:String)
    @Query("SELECT * FROM notebooks WHERE id=:id") suspend fun note(id:String):Notebook?

    @Query("DELETE FROM route_cache WHERE dayId=:id") suspend fun invalidateRoute(id: String)
    @Query("SELECT * FROM revisions WHERE tripId=:id AND (:assistant=0 OR assistant=1) ORDER BY seq DESC LIMIT 1")
    suspend fun lastRevision(id: String, assistant: Boolean): Revision?
    @Query("SELECT EXISTS(SELECT 1 FROM revisions WHERE tripId=:id AND (:assistant=0 OR assistant=1))")
    fun canUndo(id:String,assistant:Boolean): Flow<Boolean>
    @Query("SELECT * FROM revisions WHERE tripId=:id ORDER BY seq")
    suspend fun historyForTrip(id:String):List<Revision>

    // Abort the entire undo if another operation reused any original key.
    @androidx.room.Insert
    suspend fun restoreRemovedRows(
        trip: TripEntity, days: List<DayEntity>, items: List<ItemEntity>,
        checks: List<ChecklistEntity>, snapshots: List<TripPlaceSnapshotEntity>,
        transit: List<TransitDetailEntity>, rates: List<ExchangeRateEntity>,
        routes: List<RouteCacheEntity>, notes: List<Notebook>, revisions: List<Revision>
    )
    @Upsert suspend fun saveRevision(value: Revision)
    @Delete suspend fun removeRevision(value: Revision)
    @Query("DELETE FROM revisions WHERE tripId=:id AND seq NOT IN (SELECT seq FROM revisions WHERE tripId=:id ORDER BY seq DESC LIMIT 25)")
    suspend fun trimHistory(id: String)
    @Query("DELETE FROM revisions WHERE tripId=:id") suspend fun forget(id: String)
    @Query("DELETE FROM revisions") suspend fun forgetAll()
    @Query("SELECT * FROM items WHERE reminderEnabled=1") suspend fun reminders(): List<ItemEntity>
    @Query("SELECT * FROM transit_details WHERE itemId IN (SELECT id FROM items WHERE tripId=:id)") fun transit(id: String): Flow<List<TransitDetailEntity>>

    @Query("SELECT * FROM trips ORDER BY CASE status WHEN 'IN_PROGRESS' THEN 0 WHEN 'UPCOMING' THEN 1 WHEN 'DRAFT' THEN 2 WHEN 'COMPLETED' THEN 3 ELSE 4 END, startDate, updatedAt DESC")
    fun observeTrips(): Flow<List<TripEntity>>
    @Query("SELECT * FROM trips WHERE id=:id") fun observeTrip(id: String): Flow<TripEntity?>
    @Query("SELECT * FROM trips WHERE id=:id") suspend fun getTrip(id: String): TripEntity?
    @Query("SELECT * FROM trips ORDER BY createdAt") suspend fun getAllTrips(): List<TripEntity>
    @Query("SELECT * FROM trips WHERE status='IN_PROGRESS' LIMIT 1") suspend fun getActiveTrip(): TripEntity?
    @Upsert suspend fun upsertTrip(value: TripEntity)
    @Update suspend fun updateTrip(value: TripEntity)
    @Delete suspend fun deleteTrip(value: TripEntity)

    @Query("SELECT * FROM days WHERE tripId=:tripId ORDER BY sortOrder, dayIndex") fun observeDays(tripId: String): Flow<List<DayEntity>>
    @Query("SELECT * FROM days WHERE tripId=:tripId ORDER BY sortOrder, dayIndex") suspend fun getDays(tripId: String): List<DayEntity>
    @Query("SELECT * FROM days WHERE id=:id") suspend fun getDay(id: String): DayEntity?
    @Upsert suspend fun upsertDay(value: DayEntity)
    @Upsert suspend fun upsertDays(values: List<DayEntity>)
    @Delete suspend fun deleteDay(value: DayEntity)

    @Query("SELECT * FROM items WHERE tripId=:tripId ORDER BY sortOrder") fun observeTripItems(tripId: String): Flow<List<ItemEntity>>
    @Query("SELECT * FROM items WHERE dayId=:dayId ORDER BY CASE WHEN startLocalTime IS NULL THEN 1 ELSE 0 END, sortOrder") fun observeDayItems(dayId: String): Flow<List<ItemEntity>>
    @Query("SELECT * FROM items WHERE tripId=:tripId ORDER BY sortOrder") suspend fun getTripItems(tripId: String): List<ItemEntity>
    @Query("SELECT * FROM items WHERE dayId=:dayId ORDER BY sortOrder") suspend fun getDayItems(dayId: String): List<ItemEntity>
    @Query("SELECT * FROM items WHERE id=:id") suspend fun getItem(id: String): ItemEntity?
    @Upsert suspend fun upsertItem(value: ItemEntity)
    @Upsert suspend fun upsertItems(values: List<ItemEntity>)
    @Delete suspend fun deleteItem(value: ItemEntity)

    @Query("SELECT * FROM places ORDER BY countryCode, city, name") fun observePlaces(): Flow<List<PlaceEntity>>
    @Query("SELECT * FROM places ORDER BY countryCode, city, name") suspend fun getPlaces(): List<PlaceEntity>
    @Query("SELECT * FROM places WHERE id=:id") suspend fun getPlace(id: String): PlaceEntity?
    @Upsert suspend fun upsertPlace(value: PlaceEntity)
    @Delete suspend fun deletePlace(value: PlaceEntity)
    @Query("DELETE FROM places") suspend fun deleteAllPlaces()
    @Query("DELETE FROM places WHERE name=:name") suspend fun deletePlaceByName(name: String)

    @Query("SELECT * FROM trip_place_snapshots WHERE tripId=:tripId") suspend fun getSnapshots(tripId: String): List<TripPlaceSnapshotEntity>
    @Upsert suspend fun upsertSnapshot(value: TripPlaceSnapshotEntity)
    @Upsert suspend fun upsertSnapshots(values: List<TripPlaceSnapshotEntity>)

    @Query("SELECT * FROM transit_details WHERE itemId IN (SELECT id FROM items WHERE tripId=:tripId)") suspend fun getTransitDetails(tripId: String): List<TransitDetailEntity>
    @Upsert suspend fun upsertTransit(value: TransitDetailEntity)

    @Query("SELECT * FROM checklists WHERE tripId=:tripId ORDER BY sortOrder") fun observeChecklist(tripId: String): Flow<List<ChecklistEntity>>
    @Query("SELECT * FROM checklists WHERE tripId=:tripId ORDER BY sortOrder") suspend fun getChecklist(tripId: String): List<ChecklistEntity>
    @Upsert suspend fun upsertChecklist(value: ChecklistEntity)
    @Upsert suspend fun upsertChecklists(values: List<ChecklistEntity>)
    @Delete suspend fun deleteChecklist(value: ChecklistEntity)

    @Query("SELECT * FROM exchange_rates WHERE tripId=:tripId") fun observeRates(tripId: String): Flow<List<ExchangeRateEntity>>
    @Query("SELECT * FROM exchange_rates WHERE tripId=:tripId") suspend fun getRates(tripId: String): List<ExchangeRateEntity>
    @Upsert suspend fun upsertRate(value: ExchangeRateEntity)

    @Query("SELECT * FROM route_cache WHERE dayId=:dayId ORDER BY cachedAt DESC") fun observeRoutes(dayId: String): Flow<List<RouteCacheEntity>>
    @Query("SELECT * FROM route_cache WHERE dayId=:dayId ORDER BY cachedAt DESC") suspend fun getRoutes(dayId: String): List<RouteCacheEntity>
    @Upsert suspend fun upsertRoute(value: RouteCacheEntity)

    @Query("SELECT * FROM import_drafts ORDER BY createdAt DESC") fun observeDrafts(): Flow<List<ImportDraftEntity>>
    @Query("SELECT * FROM import_drafts ORDER BY createdAt DESC") suspend fun getAllDrafts(): List<ImportDraftEntity>
    @Query("SELECT * FROM import_drafts WHERE id=:id") suspend fun getDraft(id: String): ImportDraftEntity?
    @Upsert suspend fun upsertDraft(value: ImportDraftEntity)
    @Upsert suspend fun upsertDrafts(values: List<ImportDraftEntity>)
    @Delete suspend fun deleteDraft(value: ImportDraftEntity)
    @Query("DELETE FROM import_drafts") suspend fun deleteAllDrafts()

    @Query("UPDATE trips SET status=:status, archived=:archived, updatedAt=:updatedAt WHERE id=:id") suspend fun setTripStatus(id: String, status: TripStatus, archived: Boolean, updatedAt: String)
    @Query("UPDATE items SET status='PLANNED', updatedAt=:now WHERE tripId=:tripId AND status='ACTIVE'") suspend fun clearActiveItems(tripId: String, now: String)

    @Transaction
    suspend fun activateTrip(id: String, now: String) {
        val current = getActiveTrip()
        if (current != null && current.id != id) setTripStatus(current.id, TripStatus.UPCOMING, false, now)
        setTripStatus(id, TripStatus.IN_PROGRESS, false, now)
    }
}
