package com.example.tripexecutor

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.AppDatabase
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MigrationFrameworkTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java.canonicalName!!,
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun exportedVersion1SchemaOpensWithoutDestructiveFallback() {
        helper.createDatabase(DB_NAME, 1).apply {
            execSQL("INSERT INTO trips(id,name,status,baseCurrency,coverType,countries,cities,archived,createdAt,updatedAt) VALUES('test','关西秋日行','DRAFT','CNY','AUTO','','',0,'now','now')")
            close()
        }
        helper.runMigrationsAndValidate(DB_NAME,2,true,com.example.tripexecutor.data.Upgrade1).use {
            it.query("SELECT name,people FROM trips WHERE id='test'").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0)=="关西秋日行" && cursor.isNull(1))
            }
        }
        val database = Room.databaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
            DB_NAME,
        ).addMigrations(com.example.tripexecutor.data.Upgrade1,com.example.tripexecutor.data.Upgrade2,com.example.tripexecutor.data.Upgrade3,com.example.tripexecutor.data.Upgrade4,com.example.tripexecutor.data.Upgrade5,com.example.tripexecutor.data.Upgrade6,com.example.tripexecutor.data.Upgrade7,com.example.tripexecutor.data.Upgrade8,com.example.tripexecutor.data.Upgrade9).build()
        try {
            database.openHelper.writableDatabase
        } finally {
            database.close()
        }
    }

    @Test
    fun existingStopAndHistorySurviveVersionFive() {
        val name="migration-5-6-retain"
        helper.createDatabase(name,5).use { db->
            db.execSQL("""INSERT INTO trips(id,name,status,baseCurrency,coverType,countries,cities,archived,createdAt,updatedAt)
                VALUES('trip','往返','DRAFT','CNY','AUTO','','',0,'then','then')""")
            db.execSQL("""INSERT INTO days(id,tripId,dayIndex,sortOrder,viewMode)
                VALUES('day','trip',1,0,'LIST')""")
            db.execSQL("""INSERT INTO items(id,tripId,dayId,poolState,type,title,fixedLevel,priority,status,
                reminderEnabled,bufferLocked,sortOrder,createdAt,updatedAt,notes,photoUri,purchased,actualCostMinor)
                VALUES('item','trip','day','SCHEDULED','TRANSIT','末班车','HARD','MUST_GO','COMPLETED',
                1,1,100,'then','then','行李','content://example.test/pic',1,3590)""")
            db.execSQL("INSERT INTO revisions(seq,tripId,assistant,changes) VALUES(1,'trip',1,'[]')")
            db.execSQL("INSERT INTO notebooks(id,tripId,payload,modified) VALUES('test','trip','prior conversation',10)")
        }
        helper.runMigrationsAndValidate(name,6,true,com.example.tripexecutor.data.Upgrade5).use { db->
            db.query("""SELECT i.notes,i.photoUri,i.purchased,i.actualCostMinor,i.status,i.reminderEnabled,
                i.bufferLocked,i.subtype,i.notePhotos,i.placeHints,n.payload,r.changes FROM items i
                JOIN notebooks n ON n.tripId=i.tripId JOIN revisions r ON r.tripId=i.tripId
                WHERE i.id='item' AND i.dayId='day'""").use { c->
                check(c.moveToFirst() && c.count==1)
                check(c.getString(0)=="行李" && c.getString(1)=="content://example.test/pic")
                check(c.getInt(2)==1 && c.getLong(3)==3590L && c.getString(4)=="COMPLETED")
                check(c.getInt(5)==1 && c.getInt(6)==1)
                check(c.isNull(7) && c.isNull(8) && c.isNull(9))
                check(c.getString(10)=="prior conversation" && c.getString(11)=="[]")
            }
            db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
        }
    }

    @Test
    fun legacyTicketKeepsItsOriginalDatesAndTimeZones() {
        val name="migration-6-7-local-clock"
        helper.createDatabase(name,6).use { db->
            db.execSQL("""INSERT INTO trips(id,name,status,baseCurrency,coverType,countries,cities,archived,createdAt,updatedAt)
                VALUES('trip','跨日','DRAFT','CNY','AUTO','','',0,'then','then')""")
            db.execSQL("""INSERT INTO items(id,tripId,poolState,type,title,fixedLevel,priority,status,
                reminderEnabled,bufferLocked,sortOrder,createdAt,updatedAt,subtype,notePhotos,placeHints,timezoneId)
                VALUES('flight','trip','TRIP_POOL','TRANSIT','飞行','HARD','MUST_GO','PLANNED',
                0,1,100,'then','then','航班','["local"]','["站台"]','Pacific/Auckland')""")
            db.execSQL("""INSERT INTO transit_details(id,itemId,departurePlace,arrivalPlace,departureTimezoneId,
                arrivalTimezoneId,departureLocalDateTime,arrivalLocalDateTime)
                VALUES('t','flight','奥克兰','檀香山','Pacific/Auckland','Pacific/Honolulu','2026-04-02T09:00','2026-04-01T19:00')""")
        }
        helper.runMigrationsAndValidate(name,7,true,com.example.tripexecutor.data.Upgrade6).use { db->
            db.query("""SELECT i.subtype,i.notePhotos,i.placeHints,i.timezoneId,i.arrivalTimezoneId,
                t.departureTimezoneId,t.arrivalTimezoneId,t.departureLocalDateTime,t.arrivalLocalDateTime
                FROM items i JOIN transit_details t ON i.id=t.itemId""").use { c->
                check(c.moveToFirst() && c.count==1)
                check(c.getString(0)=="航班" && c.getString(1)=="""["local"]""" && c.getString(2)=="""["站台"]""")
                check(c.getString(3)=="Pacific/Auckland" && c.isNull(4))
                check(c.getString(5)=="Pacific/Auckland" && c.getString(6)=="Pacific/Honolulu")
                check(c.getString(7)=="2026-04-02T09:00" && c.getString(8)=="2026-04-01T19:00")
            }
            db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
        }
    }

    @Test fun oldArrivalDateAndPaidTicketKeepTheirOriginalMeaning() {
        val name="migration-7-8-public-references"
        helper.createDatabase(name,7).use { db->
            db.execSQL("""INSERT INTO trips(id,name,status,baseCurrency,coverType,countries,cities,archived,createdAt,updatedAt)
                VALUES('trip','旧票','DRAFT','CNY','AUTO','','',0,'then','then')""")
            db.execSQL("""INSERT INTO items(id,tripId,poolState,type,title,fixedLevel,priority,status,
                reminderEnabled,bufferLocked,sortOrder,createdAt,updatedAt,dateShift,arrivalTimezoneId,
                notes,purchased,actualCostMinor,notePhotos)
                VALUES('ticket','trip','TRIP_POOL','TRANSIT','轮渡','HARD','MUST_GO','PLANNED',
                0,1,100,'then','then',1,'Pacific/Apia','行李已寄存',1,4321,'["local"]')""")
        }
        helper.runMigrationsAndValidate(name,8,true,com.example.tripexecutor.data.Upgrade7).use { db->
            db.query("""SELECT dateShift,arrivalTimezoneId,notes,purchased,actualCostMinor,notePhotos,
                entranceNote,bookingNote,travelEvidence,arrivalHint,arrivalContext FROM items WHERE id='ticket'""").use { c->
                check(c.moveToFirst() && c.count==1)
                check(c.getInt(0)==1 && c.getString(1)=="Pacific/Apia" && c.getString(2)=="行李已寄存")
                check(c.getInt(3)==1 && c.getLong(4)==4321L && c.getString(5)=="""["local"]""")
                check(c.isNull(6) && c.isNull(7) && c.isNull(8) && c.isNull(9) && c.isNull(10))
            }
            db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
        }
    }

    @Test fun unbookedTicketsDontAcquireASyntheticDepartureWindow() {
        val name="migration-8-9-boarding-windows"
        helper.createDatabase(name,8).use { db->
            db.execSQL("""INSERT INTO trips(id,name,status,baseCurrency,coverType,countries,cities,archived,createdAt,updatedAt)
                VALUES('trip','车票','DRAFT','CNY','AUTO','','',0,'then','then')""")
            db.execSQL("""INSERT INTO items(id,tripId,poolState,type,title,fixedLevel,priority,status,
                reminderEnabled,bufferLocked,sortOrder,createdAt,updatedAt,travelEvidence,boarding,dropoff,notes)
                VALUES('rail','trip','TRIP_POOL','TRANSIT','动车','FLEXIBLE','PREFER','PLANNED',
                0,0,20,'then','then','{}','长春站','吉林站','17:30 左右，班次待核')""")
        }
        helper.runMigrationsAndValidate(name,9,true,com.example.tripexecutor.data.Upgrade8).use { db->
            db.query("SELECT travelWindow,startLocalTime,travelEvidence,boarding,dropoff,notes FROM items").use { c->
                check(c.moveToFirst() && c.count==1 && c.isNull(0) && c.isNull(1))
                check(c.getString(2)=="{}" && c.getString(3)=="长春站" && c.getString(4)=="吉林站")
                check(c.getString(5)=="17:30 左右，班次待核")
            }
            db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
        }
    }

    @Test fun versionNineAddsHistoryAndPreservesTravelRecords() {
        val name="migration-9-10-history"
        helper.createDatabase(name,9).use { db->
            db.execSQL("""INSERT INTO trips(id,name,status,baseCurrency,coverType,countries,cities,archived,createdAt,updatedAt)
                VALUES('trip','沿途','UPCOMING','CNY','AUTO','','',0,'then','then')""")
            db.execSQL("""INSERT INTO items(id,tripId,poolState,type,title,fixedLevel,priority,status,
                reminderEnabled,bufferLocked,sortOrder,createdAt,updatedAt,travelWindow,purchased,photoUri,actualCostMinor)
                VALUES('a','trip','TRIP_POOL','TRANSIT','列车','HARD','PREFER','PLANNED',
                0,0,20,'then','then','window',1,'content://original',28300)""")
            db.execSQL("INSERT INTO revisions(seq,tripId,assistant,changes) VALUES(5,'trip',1,'[]')")
        }
        helper.runMigrationsAndValidate(name,10,true,com.example.tripexecutor.data.Upgrade9).use{db->
            db.query("SELECT travelWindow,purchased,photoUri,actualCostMinor FROM items").use{c->
                check(c.moveToFirst() && c.getString(0)=="window" && c.getInt(1)==1 &&
                    c.getString(2)=="content://original" && c.getInt(3)==28300)
            }
            db.query("SELECT seq FROM revisions").use{check(it.moveToFirst() && it.getInt(0)==5)}
            db.query("SELECT seq FROM plan_versions").use{check(!it.moveToFirst())}
            db.query("PRAGMA foreign_key_check").use{check(!it.moveToFirst())}
        }
    }

    private companion object {
        const val DB_NAME = "migration-framework-test"
    }
}
