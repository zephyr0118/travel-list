package com.example.tripexecutor.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TravelRepository @Inject constructor(
    private val db: AppDatabase,
    private val dao: AppDao,
) {
    val trips: Flow<List<TripEntity>> = dao.observeTrips()
    val places: Flow<List<PlaceEntity>> = dao.observePlaces()
    val drafts: Flow<List<ImportDraftEntity>> = dao.observeDrafts()
    fun trip(id: String) = dao.observeTrip(id)
    fun days(tripId: String) = dao.observeDays(tripId)
    fun tripItems(tripId: String) = dao.observeTripItems(tripId)
    fun dayItems(dayId: String) = dao.observeDayItems(dayId)
    fun checklist(tripId: String) = dao.observeChecklist(tripId)
    fun rates(tripId: String) = dao.observeRates(tripId)
    fun routes(dayId: String) = dao.observeRoutes(dayId)

    private fun id() = UUID.randomUUID().toString()
    private fun now() = Instant.now().toString()

    suspend fun createTrip(
        name: String,
        startDate: String? = null,
        endDate: String? = null,
        timezone: String? = null,
        currency: String = "CNY",
        cities: String = "",
    ): String {
        val tripId = id(); val timestamp = now()
        dao.upsertTrip(TripEntity(tripId, name.trim().ifBlank { "未命名旅行" }, if (startDate == null) TripStatus.DRAFT else TripStatus.UPCOMING,
            startDate, endDate, timezone, currency.uppercase(), cities = cities, createdAt = timestamp, updatedAt = timestamp))
        return tripId
    }

    suspend fun updateTrip(value: TripEntity) = dao.updateTrip(value.copy(updatedAt = now()))
    suspend fun setTripStatus(id: String, status: TripStatus) {
        if (status == TripStatus.IN_PROGRESS) dao.activateTrip(id, now())
        else dao.setTripStatus(id, status, status == TripStatus.ARCHIVED, now())
    }
    internal data class RemovedTrip(
        val data: TripBundle, val notes: List<Notebook>, val history: List<Revision>
    )

    internal suspend fun deleteTrip(target: TripEntity): RemovedTrip = db.withTransaction {
        val id = target.id
        check(dao.getTrip(id) == target) { "旅行已变化，请重新确认" }
        val removed = RemovedTrip(tripBundle(id), dao.notebooks(id), dao.historyForTrip(id))
        dao.forget(id)
        dao.deleteTrip(target)
        removed
    }

    internal suspend fun restoreTrip(removed: RemovedTrip) = db.withTransaction {
        val b = removed.data
        check(dao.getTrip(b.trip.id) == null) { "旅行已经存在" }
        check(b.trip.status != TripStatus.IN_PROGRESS || dao.getActiveTrip() == null) {
            "已有其他旅行正在进行"
        }
        dao.restoreRemovedRows(b.trip, b.days, b.items, b.checklist, b.snapshots, b.transit,
            b.rates, b.routes, removed.notes, removed.history)
    }

    suspend fun addDay(tripId: String, city: String? = null, date: String? = null, timezone: String? = null): String {
        val existing = dao.getDays(tripId)
        val day = DayEntity(id(), tripId, (existing.maxOfOrNull { it.dayIndex } ?: 0) + 1, date = date,
            primaryCity = city?.ifBlank { null }, timezoneId = timezone?.ifBlank { null }, sortOrder = (existing.maxOfOrNull { it.sortOrder } ?: 0) + 1000)
        dao.upsertDay(day)
        refreshTripRoute(tripId)
        return day.id
    }

    suspend fun updateDay(value: DayEntity) { dao.upsertDay(value); refreshTripRoute(value.tripId) }
    suspend fun deleteDay(value: DayEntity) { dao.deleteDay(value); normalizeDays(value.tripId) }
    suspend fun duplicateDay(dayId: String): String = db.withTransaction {
        val source = requireNotNull(dao.getDay(dayId)); val newId = addDay(source.tripId, source.primaryCity, null, source.timezoneId)
        val timestamp = now()
        dao.upsertItems(dao.getDayItems(dayId).mapIndexed { index, item ->
            item.copy(id = id(), dayId = newId, status = ItemStatus.PLANNED, actualCompletedAt = null, skippedAt = null, arrivedAt=null, purchased=null, actualCostMinor=null, reminderEnabled=false,
                sortOrder = (index + 1) * 1000, createdAt = timestamp, updatedAt = timestamp)
        })
        newId
    }
    suspend fun reorderDays(tripId: String, ids: List<String>) = db.withTransaction {
        val map = dao.getDays(tripId).associateBy { it.id }
        require(ids.toSet() == map.keys && ids.size == map.size)
        dao.upsertDays(map.values.mapIndexed { i, day -> day.copy(dayIndex = -1-i) })
        dao.upsertDays(ids.mapIndexedNotNull { i, id -> map[id]?.copy(dayIndex = i + 1, sortOrder = (i + 1) * 1000) })
    }
    private suspend fun normalizeDays(tripId: String) = reorderDays(tripId, dao.getDays(tripId).sortedBy { it.sortOrder }.map { it.id })

    suspend fun saveItem(value: ItemEntity) {
        require(value.fixedLevel != FixedLevel.HARD || value.startLocalTime != null || value.poolState != PoolState.SCHEDULED) {
            "Hard Fixed 项目必须设置开始时间"
        }
        val completedAt = if (value.status == ItemStatus.COMPLETED) value.actualCompletedAt ?: now() else null
        dao.upsertItem(value.copy(actualCompletedAt = completedAt, updatedAt = now()))
    }
    suspend fun newItem(
        tripId: String, dayId: String?, title: String, type: ItemType, start: String? = null,
        duration: Int? = null, fixed: FixedLevel = FixedLevel.FLEXIBLE, priority: Priority = Priority.PREFER,
        notes: String? = null,
    ): String {
        val timestamp = now(); val poolState = when { dayId == null -> PoolState.TRIP_POOL; start == null -> PoolState.UNSCHEDULED_DAY; else -> PoolState.SCHEDULED }
        val existing = if (dayId != null) dao.getDayItems(dayId) else dao.getTripItems(tripId).filter { it.dayId == null }
        val item = ItemEntity(id(), tripId, dayId, poolState, type, title.trim().ifBlank { "未命名项目" }, startLocalTime = start,
            durationMinutes = duration, fixedLevel = fixed, priority = priority, sortOrder = (existing.maxOfOrNull { it.sortOrder } ?: 0) + 1000,
            notes = notes, createdAt = timestamp, updatedAt = timestamp)
        saveItem(item); return item.id
    }
    suspend fun duplicateItem(itemId: String): String {
        val item = requireNotNull(dao.getItem(itemId)); val timestamp = now(); val newId = id()
        dao.upsertItem(item.copy(id = newId, title = "${item.title}（副本）", status = ItemStatus.PLANNED,
            actualCompletedAt = null, skippedAt = null, sortOrder = item.sortOrder + 10, createdAt = timestamp, updatedAt = timestamp))
        return newId
    }
    suspend fun deleteItem(id: String) { dao.getItem(id)?.let { dao.deleteItem(it) } }
    suspend fun moveItem(itemId: String, dayId: String?, start: String? = null) {
        val item = requireNotNull(dao.getItem(itemId)); val state = when { dayId == null -> PoolState.TRIP_POOL; start == null -> PoolState.UNSCHEDULED_DAY; else -> PoolState.SCHEDULED }
        saveItem(item.copy(dayId = dayId, poolState = state, startLocalTime = start, status = ItemStatus.PLANNED, actualCompletedAt = null, skippedAt = null))
    }
    suspend fun reorderItems(dayId: String, orderedIds: List<String>) = db.withTransaction {
        val map = dao.getDayItems(dayId).associateBy { it.id }
        dao.upsertItems(orderedIds.mapIndexedNotNull { index, id -> map[id]?.copy(sortOrder = (index + 1) * 1000, updatedAt = now()) })
    }
    suspend fun setDayView(dayId: String, mode: DayViewMode) { dao.getDay(dayId)?.let { dao.upsertDay(it.copy(viewMode = mode)) } }

    suspend fun completeItem(itemId: String): ItemEntity {
        val old = requireNotNull(dao.getItem(itemId)); saveItem(old.copy(status = ItemStatus.COMPLETED, actualCompletedAt = now(), skippedAt = null)); return old
    }
    suspend fun activateItem(itemId: String): ItemEntity = db.withTransaction {
        val old = requireNotNull(dao.getItem(itemId)); val timestamp = now(); dao.clearActiveItems(old.tripId, timestamp)
        dao.upsertItem(old.copy(status = ItemStatus.ACTIVE, actualCompletedAt = null, skippedAt = null, updatedAt = timestamp)); old
    }
    suspend fun skipItem(itemId: String, moveToPool: Boolean): ItemEntity {
        val old = requireNotNull(dao.getItem(itemId))
        if (moveToPool) moveItem(itemId, null) else saveItem(old.copy(status = ItemStatus.SKIPPED, skippedAt = now(), actualCompletedAt = null))
        return old
    }
    suspend fun restoreItem(snapshot: ItemEntity) = dao.upsertItem(snapshot)

    suspend fun savePlace(value: PlaceEntity) = dao.upsertPlace(value.copy(updatedAt = now()))
    suspend fun newPlace(name: String, country: String?, city: String?, localName: String? = null, tags: String = "", notes: String? = null, address: String? = null, latitude: Double? = null, longitude: Double? = null, sourceType: String? = null, sourceText: String? = null, openingHours: String? = null, suggestedDuration: Int? = null, priceNote: String? = null): String {
        val timestamp = now(); val place = PlaceEntity(id(), name.trim(), localName, country, city, address, latitude, longitude, sourceType, sourceText, notes, tags, openingHours, suggestedDuration, priceNote, createdAt = timestamp, updatedAt = timestamp)
        dao.upsertPlace(place); return place.id
    }
    suspend fun deletePlace(id: String) { dao.getPlace(id)?.let { dao.deletePlace(it) } }
    suspend fun isPlaceInTrip(placeId: String, tripId: String) = dao.getSnapshots(tripId).any { it.sourcePlaceId == placeId }

    suspend fun addPlaceToTrip(placeId: String, tripId: String): String = db.withTransaction {
        val place = requireNotNull(dao.getPlace(placeId)); val snapshotId = id(); val timestamp = now()
        dao.upsertSnapshot(TripPlaceSnapshotEntity(snapshotId, tripId, place.id, place.name, place.localName, place.countryCode, place.city,
            place.address, place.latitude, place.longitude, place.sourceType, place.sourceText, place.notes, place.tags, place.openingHoursRaw,
            place.suggestedDurationMinutes, place.priceNote, timestamp))
        val itemId = id()
        dao.upsertItem(ItemEntity(itemId, tripId, null, PoolState.TRIP_POOL, ItemType.SIGHTSEEING, place.name, place.localName,
            place.countryCode, place.city, place.address, place.latitude, place.longitude, durationMinutes = place.suggestedDurationMinutes,
            notes = place.notes, sourceType = place.sourceType, sourceText = place.sourceText, openingHoursRaw = place.openingHoursRaw,
            priceNote = place.priceNote, sortOrder = (dao.getTripItems(tripId).maxOfOrNull { it.sortOrder } ?: 0) + 1000,
            createdAt = timestamp, updatedAt = timestamp))
        itemId
    }

    suspend fun refreshSnapshot(itemId: String, placeId: String) {
        val item = requireNotNull(dao.getItem(itemId)); val p = requireNotNull(dao.getPlace(placeId))
        saveItem(item.copy(title = p.name, localName = p.localName, countryCode = p.countryCode, city = p.city, address = p.address,
            latitude = p.latitude, longitude = p.longitude, notes = p.notes, sourceText = p.sourceText, openingHoursRaw = p.openingHoursRaw))
    }

    suspend fun saveChecklist(value: ChecklistEntity) = dao.upsertChecklist(value)
    suspend fun newChecklist(tripId: String, itemId: String?, text: String, notes: String? = null) {
        val existing = dao.getChecklist(tripId); dao.upsertChecklist(ChecklistEntity(id(), tripId, itemId, text, notes, false, (existing.maxOfOrNull { it.sortOrder } ?: 0) + 1000))
    }
    suspend fun deleteChecklist(value: ChecklistEntity) = dao.deleteChecklist(value)
    suspend fun reorderChecklist(tripId: String, ids: List<String>) = db.withTransaction {
        val map = dao.getChecklist(tripId).associateBy { it.id }
        dao.upsertChecklists(ids.mapIndexedNotNull { index, id -> map[id]?.copy(sortOrder = (index + 1) * 1000) })
    }
    suspend fun saveRate(value: ExchangeRateEntity, forceRecalculate: Boolean = false) {
        val existing = dao.getRates(value.tripId).any { it.fromCurrency == value.fromCurrency && it.toCurrency == value.toCurrency }
        val affectsCompleted = dao.getTripItems(value.tripId).any { it.status == ItemStatus.COMPLETED && it.currency == value.fromCurrency && it.actualCostMinor != null }
        require(forceRecalculate || !existing || !affectsCompleted) { "该汇率已用于已完成 Summary；请勾选主动重算后再保存" }
        dao.upsertRate(value.copy(capturedAt = now()))
    }
    suspend fun saveDraft(value: ImportDraftEntity) = dao.upsertDraft(value)

    suspend fun importItinerary(value: StructuredItinerary, selected: Set<Pair<Int, Int>>? = null, targetTripId: String? = null): String = db.withTransaction {
        require(value.schemaVersion == 1) { "不支持 schemaVersion ${value.schemaVersion}" }
        val tripId = targetTripId ?: createTrip(value.tripName, value.startDate ?: value.days.firstOrNull()?.date,
            value.days.lastOrNull()?.date,timezone=value.timezone,
            cities=value.days.mapNotNull { it.city?.trim()?.takeIf(String::isNotEmpty) }.distinct().joinToString(" → "))
        if(targetTripId==null) updateTrip(requireNotNull(dao.getTrip(tripId)).copy(
            people=value.people,budgetMinor=value.budgetMinor,preferences=value.preferences,baseCurrency=value.currency))
        value.days.forEachIndexed { dayPosition, parsedDay ->
            val dayId = addDay(tripId, parsedDay.city, parsedDay.date)
            parsedDay.items.forEachIndexed { itemPosition, item ->
                if (selected?.contains(dayPosition to itemPosition) ?: item.selected) {
                    val key=newItem(tripId, dayId.takeUnless{item.alternative}, item.title, item.type, item.startTime.takeUnless{item.alternative}, item.durationMinutes,
                        fixed=if(item.locked) FixedLevel.HARD else FixedLevel.FLEXIBLE, notes = item.notes ?: item.sourceText)
                    saveItem(requireNotNull(dao.getItem(key)).copy(city=item.city ?: parsedDay.city,
                        approach=item.approach,expectedCostMinor=item.cost,sourceText=item.sourceText,
                        editedSteps=item.guidance.takeIf{it.isNotEmpty() && !item.alternative}?.let{Json.encodeToString(it)}))
                }
            }
        }
        tripId
    }

    suspend fun copyTrip(sourceTripId: String, keepDates: Boolean): String = db.withTransaction {
        val source = requireNotNull(dao.getTrip(sourceTripId)); val timestamp = now(); val newTripId = id()
        dao.upsertTrip(source.copy(id = newTripId, name = "${source.name}（副本）", status = TripStatus.DRAFT,
            startDate = if (keepDates) source.startDate else null, endDate = if (keepDates) source.endDate else null,
            archived = false, createdAt = timestamp, updatedAt = timestamp))
        val dayIdMap = mutableMapOf<String, String>()
        dao.getDays(sourceTripId).forEach { day ->
            val newDayId = id(); dayIdMap[day.id] = newDayId
            dao.upsertDay(day.copy(id = newDayId, tripId = newTripId, date = if (keepDates) day.date else null))
        }
        val itemIdMap = mutableMapOf<String, String>()
        dao.upsertItems(dao.getTripItems(sourceTripId).map { item -> val newItemId = id(); itemIdMap[item.id] = newItemId; item.copy(id = newItemId, tripId = newTripId,
            dayId = item.dayId?.let(dayIdMap::get), status = ItemStatus.PLANNED, actualCompletedAt = null, skippedAt = null,
            actualCostMinor = null, purchased = null, arrivedAt = null, reminderEnabled = false, createdAt = timestamp, updatedAt = timestamp) })
        dao.upsertChecklists(dao.getChecklist(sourceTripId).map { it.copy(id = id(), tripId = newTripId, itemId = it.itemId?.let(itemIdMap::get), checked = false) })
        dao.upsertSnapshots(dao.getSnapshots(sourceTripId).map { it.copy(id = id(), tripId = newTripId, capturedAt = timestamp) })
        dao.getRates(sourceTripId).forEach { dao.upsertRate(it.copy(tripId = newTripId)) }
        dao.getTransitDetails(sourceTripId).forEach { dao.upsertTransit(it.copy(id=id(), itemId=itemIdMap.getValue(it.itemId))) }
        newTripId
    }

    suspend fun applyChanges(changes: List<ItemChange>, targetDayId: String? = null): List<ItemEntity> = db.withTransaction {
        val before = changes.mapNotNull { dao.getItem(it.itemId) }
        changes.forEach { change ->
            val item = dao.getItem(change.itemId) ?: return@forEach
            when (change.type) {
                ChangeType.MOVE_TIME -> saveItem(item.copy(startLocalTime = change.newStart))
                ChangeType.CHANGE_DURATION -> saveItem(item.copy(durationMinutes = change.newDuration))
                ChangeType.MOVE_TO_POOL -> moveItem(item.id, null)
                ChangeType.SKIP -> saveItem(item.copy(status = ItemStatus.SKIPPED, skippedAt = now()))
                ChangeType.INSERT -> moveItem(item.id, targetDayId, change.newStart)
                else -> Unit
            }
        }
        before
    }
    suspend fun restoreItems(values: List<ItemEntity>) = db.withTransaction { dao.upsertItems(values) }

    suspend fun tripBundle(tripId: String) = TripBundle(
        requireNotNull(dao.getTrip(tripId)), dao.getDays(tripId), dao.getTripItems(tripId), dao.getChecklist(tripId),
        dao.getSnapshots(tripId), dao.getTransitDetails(tripId), dao.getRates(tripId), dao.getDays(tripId).flatMap { dao.getRoutes(it.id) },
    )
    suspend fun activeTrip() = dao.getActiveTrip()
    suspend fun day(id: String) = dao.getDay(id)
    suspend fun item(id: String) = dao.getItem(id)
    suspend fun dayItemsSnapshot(dayId: String) = dao.getDayItems(dayId)

    private suspend fun refreshTripRoute(tripId: String) {
        val trip = dao.getTrip(tripId) ?: return
        val cities = dao.getDays(tripId).mapNotNull { it.primaryCity }.distinct().joinToString(" → ")
        dao.upsertTrip(trip.copy(cities = cities, updatedAt = now()))
    }
}

data class TripBundle(
    val trip: TripEntity,
    val days: List<DayEntity>,
    val items: List<ItemEntity>,
    val checklist: List<ChecklistEntity>,
    val snapshots: List<TripPlaceSnapshotEntity>,
    val transit: List<TransitDetailEntity>,
    val rates: List<ExchangeRateEntity>,
    val routes: List<RouteCacheEntity>,
)
