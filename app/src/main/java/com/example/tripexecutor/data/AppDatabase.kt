package com.example.tripexecutor.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class EnumConverters {
    @TypeConverter fun toTripStatus(value: String) = TripStatus.valueOf(value)
    @TypeConverter fun fromTripStatus(value: TripStatus) = value.name
    @TypeConverter fun toCoverType(value: String) = CoverType.valueOf(value)
    @TypeConverter fun fromCoverType(value: CoverType) = value.name
    @TypeConverter fun toPoolState(value: String) = PoolState.valueOf(value)
    @TypeConverter fun fromPoolState(value: PoolState) = value.name
    @TypeConverter fun toItemType(value: String) = ItemType.valueOf(value)
    @TypeConverter fun fromItemType(value: ItemType) = value.name
    @TypeConverter fun toFixedLevel(value: String) = FixedLevel.valueOf(value)
    @TypeConverter fun fromFixedLevel(value: FixedLevel) = value.name
    @TypeConverter fun toPriority(value: String) = Priority.valueOf(value)
    @TypeConverter fun fromPriority(value: Priority) = value.name
    @TypeConverter fun toItemStatus(value: String) = ItemStatus.valueOf(value)
    @TypeConverter fun fromItemStatus(value: ItemStatus) = value.name
    @TypeConverter fun toViewMode(value: String) = DayViewMode.valueOf(value)
    @TypeConverter fun fromViewMode(value: DayViewMode) = value.name
    @TypeConverter fun toParserType(value: String) = ParserType.valueOf(value)
    @TypeConverter fun fromParserType(value: ParserType) = value.name
}

@Database(
    entities = [TripEntity::class, DayEntity::class, ItemEntity::class, PlaceEntity::class,
        TripPlaceSnapshotEntity::class, TransitDetailEntity::class, ChecklistEntity::class,
        ExchangeRateEntity::class, RouteCacheEntity::class, ImportDraftEntity::class, Revision::class, Notebook::class, PlanVersion::class],
    version = 10,
    exportSchema = true,
)
@TypeConverters(EnumConverters::class)
abstract class AppDatabase : RoomDatabase() { abstract fun dao(): AppDao }

val Upgrade1 = object : androidx.room.migration.Migration(1, 2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE trips ADD COLUMN people INTEGER")
        db.execSQL("ALTER TABLE trips ADD COLUMN budgetMinor INTEGER")
        db.execSQL("ALTER TABLE trips ADD COLUMN pace TEXT")
        db.execSQL("ALTER TABLE trips ADD COLUMN theme TEXT")
        db.execSQL("ALTER TABLE trips ADD COLUMN preferences TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN boarding TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN dropoff TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN service TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN purchased INTEGER")
        db.execSQL("ALTER TABLE items ADD COLUMN approach INTEGER")
        db.execSQL("ALTER TABLE items ADD COLUMN gate INTEGER")
        db.execSQL("ALTER TABLE items ADD COLUMN nights INTEGER")
        db.execSQL("ALTER TABLE items ADD COLUMN section TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN payer TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN arrivedAt TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN datum TEXT")
        db.execSQL("CREATE TABLE IF NOT EXISTS revisions (seq INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, tripId TEXT NOT NULL, assistant INTEGER NOT NULL, changes TEXT NOT NULL)")
        db.execSQL("DELETE FROM route_cache")
    }
}

val Upgrade2 = object : androidx.room.migration.Migration(2,3) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS notebooks (id TEXT NOT NULL PRIMARY KEY, tripId TEXT, payload TEXT NOT NULL, modified INTEGER NOT NULL, FOREIGN KEY(tripId) REFERENCES trips(id) ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_notebooks_tripId ON notebooks(tripId)")
    }
}

val Upgrade3 = object : androidx.room.migration.Migration(3,4) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE items ADD COLUMN extraMinutes INTEGER")
        db.execSQL("ALTER TABLE items ADD COLUMN lastEntry TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN closingTime TEXT")
    }
}

val Upgrade4 = object : androidx.room.migration.Migration(4,5) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE trips ADD COLUMN guideHash TEXT")
        db.execSQL("ALTER TABLE trips ADD COLUMN guideInfo TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN sourceVisit TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN editedSteps TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN dateShift INTEGER")
    }
}

val Upgrade5 = object : androidx.room.migration.Migration(5,6) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE items ADD COLUMN subtype TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN placeHints TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN notePhotos TEXT")
    }
}

val Upgrade6 = object : androidx.room.migration.Migration(6,7) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        // Legacy transit_details have their own provenance. Do not silently
        // attach an old ticket's destination to an edited itinerary row.
        db.execSQL("ALTER TABLE items ADD COLUMN arrivalTimezoneId TEXT")
    }
}

val Upgrade7 = object : androidx.room.migration.Migration(7,8) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        // A missing value means no record. In particular, an older ticket
        // without a booking note must never be inferred to be unreserved.
        db.execSQL("ALTER TABLE items ADD COLUMN entranceNote TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN bookingNote TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN travelEvidence TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN arrivalHint TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN arrivalContext TEXT")
    }
}

/** A research window is a hint, never a departure instant or a booked service. */
val Upgrade8 = object : androidx.room.migration.Migration(8,9) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE items ADD COLUMN travelWindow TEXT")
    }
}

/** Keep 8.0's undo stack intact. The first local edit captures the baseline lazily. */
val Upgrade9 = object : androidx.room.migration.Migration(9,10) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS plan_versions (seq INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, tripId TEXT NOT NULL, createdAt INTEGER NOT NULL, label TEXT NOT NULL, departure INTEGER NOT NULL, fingerprint TEXT NOT NULL, payload TEXT NOT NULL, FOREIGN KEY(tripId) REFERENCES trips(id) ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_plan_versions_tripId ON plan_versions(tripId)")
    }
}
