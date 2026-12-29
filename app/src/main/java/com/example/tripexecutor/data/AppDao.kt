package com.example.tripexecutor.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// Room maps every selected row through a CursorWindow. Read long history
// fields in pieces, leaving their on-disk representation unchanged. SQLite
// substr offsets count Unicode code points, not Kotlin's UTF-16 units.
private const val TEXT_SLICE=65536
private suspend fun wholeField(head:String,read:suspend (Int)->String?):String {
    if(head.length<TEXT_SLICE)return head
    val result=StringBuilder(head)
    var offset=TEXT_SLICE+1
    while(true) {
        val next=requireNotNull(read(offset)){"读取记录时数据已变化"}
        result.append(next)
        if(next.length<TEXT_SLICE)return result.toString()
        offset+=TEXT_SLICE
    }
}

data class DepartureDay(val city:String,val date:String)

/** Minimal local shelf projection. No notes, costs, private media or addresses. */
data class TripHighlight(val id:String,val title:String,val city:String,val type:ItemType,
    val sourceType:String?,val canUseCache:Boolean,val latitude:Double?=null,val longitude:Double?=null,
    val renamedEvidence:String?=null)

/** Read-only profile. Titles and display coordinates only, no tickets, notes or photos. */
data class FootprintRow(
    val id:String, val tripId:String, val title:String, val dayId:String?, val type:ItemType,
    val city:String?, val countryCode:String?, val latitude:Double?, val longitude:Double?,
    val datum:String?, val date:String?, val unresolved:Boolean,
)

@Dao
interface AppDao {
    // Read only the fields needed for an explicitly requested on-device summary.
    @Query("""SELECT i.dayId AS day, i.arrivedAt AS arrived, i.actualCompletedAt AS finished,
       COALESCE(i.timezoneId,d.timezoneId,t.defaultTimezoneId) AS zone,
       i.id AS item, CASE WHEN i.type IN ('SIGHTSEEING','ACTIVITY') THEN i.durationMinutes END AS planned,
       CASE WHEN COALESCE(t.people,1)>1 OR i.notes LIKE '%临时打车%' OR i.notes LIKE '%大雨%'
           OR i.notes LIKE '%暴雨%' OR i.notes LIKE '%航班取消%' OR i.notes LIKE '%临时改签%'
           OR i.notes LIKE '%同行人%' OR i.notes LIKE '%紧急%' THEN 1 ELSE 0 END AS exception,
       CASE WHEN instr(i.sourceType,'｜抵达')>0 THEN
         substr(i.sourceType, instr(i.sourceType,'｜抵达')+3,16) END AS selection
       FROM items i JOIN trips t ON i.tripId=t.id JOIN days d ON d.id=i.dayId AND d.tripId=t.id
       WHERE t.status IN ('IN_PROGRESS','COMPLETED') AND t.archived=0
       AND COALESCE(t.theme,'')<>'虚构演练' AND COALESCE(i.sourceType,'') NOT LIKE '%示例%'
       AND COALESCE(i.notes,'') NOT LIKE '河南四日示例路线%'
       AND i.poolState='SCHEDULED' AND i.status='COMPLETED' AND i.actualCompletedAt IS NOT NULL
       AND i.type IN ('FOOD','SIGHTSEEING','SHOPPING','ACTIVITY')
       ORDER BY i.actualCompletedAt DESC LIMIT 360""")
    suspend fun checkInSignals():List<CheckInSignal>

    // Only short, manual versions of trips that contain genuine check-ins.
    // Filter entirely on device. Never copy an edit into a preference.
    @Query("""SELECT r.changes FROM revisions r JOIN trips t ON t.id=r.tripId
        WHERE r.assistant=0 AND t.status IN ('IN_PROGRESS','COMPLETED') AND t.archived=0
        AND COALESCE(t.theme,'')<>'虚构演练' AND COALESCE(t.people,1)=1
        AND length(r.changes)<=65536 AND instr(r.changes,'durationMinutes')>0
        AND EXISTS (SELECT 1 FROM items i WHERE i.tripId=r.tripId AND i.status='COMPLETED'
            AND i.arrivedAt IS NOT NULL AND i.actualCompletedAt IS NOT NULL)
        ORDER BY r.seq DESC LIMIT 60""")
    suspend fun recentManualAdjustments():List<String>

    @Query("""SELECT i.id,i.tripId,i.title,i.dayId,i.type,COALESCE(NULLIF(TRIM(i.city),''),d.primaryCity) AS city,
        i.countryCode,i.latitude,i.longitude,i.datum,d.date,
        (INSTR(COALESCE(i.travelEvidence,''),'"pendingName"')>0) AS unresolved
        FROM items i JOIN trips t ON i.tripId=t.id LEFT JOIN days d ON d.id=i.dayId AND i.tripId=d.tripId
        WHERE i.status='COMPLETED' AND COALESCE(t.theme,'')!='虚构演练' AND COALESCE(i.datum,'')!='示意'
        AND i.type NOT IN ('BUFFER','NOTE','FREE_TIME')
        ORDER BY COALESCE(i.actualCompletedAt,i.updatedAt) DESC, i.id""")
    fun watchFootprints():Flow<List<FootprintRow>>

    // Only city/day rows from upcoming public itineraries. No itinerary text,
    // user coordinates, attachments or booking fields leave Room for this job.
    @Query("""
        SELECT DISTINCT COALESCE(NULLIF(TRIM(s.city),''),d.primaryCity) AS city,
          DATE(d.date,COALESCE(s.dateShift,0)||' days') AS date
        FROM days d JOIN trips t ON d.tripId=t.id
        JOIN items s ON s.dayId=d.id AND s.tripId=t.id
        WHERE t.archived=0 AND t.status IN ('UPCOMING','IN_PROGRESS')
        AND t.guideHash IS NULL AND t.guideInfo IS NULL AND COALESCE(t.theme,'')!='虚构演练'
        AND DATE(d.date,COALESCE(s.dateShift,0)||' days') BETWEEN :first AND :last
        AND COALESCE(NULLIF(TRIM(s.city),''),d.primaryCity) IS NOT NULL AND s.status IN ('PLANNED','ACTIVE')
        AND NOT EXISTS (SELECT 1 FROM items i WHERE i.tripId=t.id AND (
            i.sourceVisit IS NOT NULL OR i.sourceType LIKE '导入%' OR i.sourceType IN ('HTML','LOCAL')
            OR (COALESCE(i.sourceType,'')='' AND COALESCE(i.sourceText,'')!='')
        )) ORDER BY date,city
    """)
    suspend fun departureDays(first:String,last:String):List<DepartureDay>

    @Transaction suspend fun departureBook(id:String):com.example.tripexecutor.domain.Book? {
        val trip=getTrip(id) ?: return null
        return com.example.tripexecutor.domain.Book(trip,getDays(id),getTripItems(id))
    }

    @Query("SELECT id FROM trips WHERE guideHash=:hash ORDER BY createdAt LIMIT 1")
    suspend fun imported(hash:String):String?
    @Upsert suspend fun writeNote(row:Notebook)

    // Index operations should not materialize full conversations. A missing
    // note and a note owned by another trip are different write conditions.
    @Query("SELECT (tripId IS :trip) FROM notebooks WHERE id=:id")
    suspend fun ownsNote(id:String,trip:String?):Boolean?
    @Query("SELECT id FROM notebooks WHERE tripId IS :trip ORDER BY modified DESC, id ASC")
    suspend fun noteIds(trip:String?):List<String>
    @Query("SELECT id FROM notebooks WHERE tripId IS :trip ORDER BY modified DESC, id ASC LIMIT 1")
    suspend fun latestNoteId(trip:String?):String?

    @Query("SELECT id,tripId,substr(payload,1,65536) AS payload,modified FROM notebooks WHERE tripId IS :trip ORDER BY modified DESC")
    suspend fun noteHeads(trip:String?):List<Notebook>
    @Query("SELECT substr(payload,:first,65536) FROM notebooks WHERE id=:id")
    suspend fun readNotePiece(id:String,first:Int):String?
    @Transaction suspend fun notebooks(trip:String?):List<Notebook> = noteHeads(trip).map { n->
        n.copy(payload=wholeField(n.payload){readNotePiece(n.id,it)})
    }
    @Query("DELETE FROM notebooks WHERE id=:id") suspend fun eraseNote(id:String)
    @Query("SELECT id,tripId,substr(payload,1,65536) AS payload,modified FROM notebooks WHERE id=:id")
    suspend fun noteHead(id:String):Notebook?
    @Transaction suspend fun note(id:String):Notebook? = noteHead(id)?.let { n->
        n.copy(payload=wholeField(n.payload){readNotePiece(id,it)})
    }

    @Query("DELETE FROM route_cache WHERE dayId=:id") suspend fun invalidateRoute(id: String)
    @Query("SELECT seq,tripId,assistant,substr(changes,1,65536) AS changes FROM revisions WHERE tripId=:id AND (:assistant=0 OR assistant=1) ORDER BY seq DESC LIMIT 1")
    suspend fun revisionHead(id:String,assistant:Boolean):Revision?
    @Query("SELECT substr(changes,:first,65536) FROM revisions WHERE seq=:seq")
    suspend fun readRevisionPiece(seq:Long,first:Int):String?
    @Transaction suspend fun lastRevision(id:String,assistant:Boolean):Revision? = revisionHead(id,assistant)?.let { r->
        r.copy(changes=wholeField(r.changes){readRevisionPiece(r.seq,it)})
    }
    @Query("SELECT EXISTS(SELECT 1 FROM revisions WHERE tripId=:id AND (:assistant=0 OR assistant=1))")
    fun canUndo(id:String,assistant:Boolean): Flow<Boolean>
    @Query("SELECT seq,tripId,assistant,substr(changes,1,65536) AS changes FROM revisions WHERE tripId=:id AND seq>:after ORDER BY seq")
    suspend fun revisionHeads(id:String,after:Long):List<Revision>
    @Transaction suspend fun historyForTrip(id:String,after:Long=Long.MIN_VALUE):List<Revision> = revisionHeads(id,after).map { r->
        r.copy(changes=wholeField(r.changes){readRevisionPiece(r.seq,it)})
    }

    // Abort the entire undo if another operation reused any original key.
    @androidx.room.Insert
    suspend fun restoreRemovedRows(
        trip: TripEntity, days: List<DayEntity>, items: List<ItemEntity>,
        checks: List<ChecklistEntity>, snapshots: List<TripPlaceSnapshotEntity>,
        transit: List<TransitDetailEntity>, rates: List<ExchangeRateEntity>,
        routes: List<RouteCacheEntity>, notes: List<Notebook>, revisions: List<Revision>
    )
    @Query("SELECT seq,createdAt,label,departure FROM plan_versions WHERE tripId=:id ORDER BY departure DESC,seq DESC")
    fun planVersions(id:String):Flow<List<PlanStamp>>
    @Query("SELECT EXISTS(SELECT 1 FROM plan_versions WHERE tripId=:id AND departure=1)")
    suspend fun hasDeparture(id:String):Boolean
    @Query("SELECT fingerprint FROM plan_versions WHERE tripId=:id ORDER BY seq DESC LIMIT 1")
    suspend fun lastFingerprint(id:String):String?
    @androidx.room.Insert suspend fun saveVersion(version:PlanVersion)
    @Query("DELETE FROM plan_versions WHERE tripId=:id AND departure=0 AND seq NOT IN (SELECT seq FROM plan_versions WHERE tripId=:id AND departure=0 ORDER BY seq DESC LIMIT 25)")
    suspend fun trimVersions(id:String)
    @Query("SELECT seq,tripId,createdAt,label,departure,fingerprint,substr(payload,1,65536) AS payload FROM plan_versions WHERE tripId=:id AND (:seq IS NULL OR seq=:seq) ORDER BY seq")
    suspend fun versionHeads(id:String,seq:Long?):List<PlanVersion>
    @Query("SELECT substr(payload,:first,65536) FROM plan_versions WHERE seq=:seq")
    suspend fun readVersionPiece(seq:Long,first:Int):String?
    @Transaction suspend fun versions(id:String,seq:Long?):List<PlanVersion> = versionHeads(id,seq).map { r->
        r.copy(payload=wholeField(r.payload){readVersionPiece(r.seq,it)})
    }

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
    @Query("""SELECT i.id,i.title,COALESCE(NULLIF(TRIM(i.city),''),d.primaryCity) AS city,i.type,i.sourceType,i.latitude,i.longitude,
        CASE WHEN INSTR(i.travelEvidence,'"displayName"')>0 THEN i.travelEvidence ELSE NULL END AS renamedEvidence,
        (i.sourceVisit IS NULL AND (i.sourceType IS NOT NULL OR COALESCE(i.sourceText,'')='')) AS canUseCache
        FROM days d JOIN items i ON i.dayId=d.id AND i.tripId=d.tripId
        WHERE d.tripId=:tripId AND i.type IN ('SIGHTSEEING','ACTIVITY') AND i.status!='SKIPPED'
          AND ((i.latitude IS NULL AND i.longitude IS NULL) OR
              (i.datum='WGS84' AND i.latitude IS NOT NULL AND i.longitude IS NOT NULL AND
               INSTR(COALESCE(i.travelEvidence,''),'"cloudVisit"')>0 AND
               (i.sourceType='ALONG' OR i.sourceType='导入｜ALONG' OR i.sourceType LIKE 'ALONG｜抵达%' OR i.sourceType LIKE '导入｜ALONG｜抵达%')))
          AND COALESCE(NULLIF(TRIM(i.city),''),d.primaryCity,'')!=''
          AND COALESCE(i.sourceType,'') NOT LIKE '手动落点%'
          AND INSTR(COALESCE(i.travelEvidence,''),'"pendingName"')=0
        ORDER BY d.dayIndex,i.sortOrder,i.id""")
    fun watchHighlights(tripId:String):Flow<List<TripHighlight>>

    @Query("SELECT * FROM items WHERE tripId=:tripId ORDER BY sortOrder") suspend fun getTripItems(tripId: String): List<ItemEntity>
    @Query("SELECT * FROM items WHERE dayId=:dayId ORDER BY sortOrder") suspend fun getDayItems(dayId: String): List<ItemEntity>
    @Query("UPDATE items SET travelWindow=NULL WHERE tripId=:tripId AND travelWindow IS NOT NULL")
    suspend fun clearTravelWindows(tripId:String)
    @Query("UPDATE items SET travelWindow=NULL WHERE dayId=:dayId AND travelWindow IS NOT NULL")
    suspend fun clearDayTravelWindows(dayId:String)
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
