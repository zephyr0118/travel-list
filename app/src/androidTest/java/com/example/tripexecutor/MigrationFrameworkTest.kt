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
        ).addMigrations(com.example.tripexecutor.data.Upgrade1,com.example.tripexecutor.data.Upgrade2,com.example.tripexecutor.data.Upgrade3,com.example.tripexecutor.data.Upgrade4).build()
        try {
            database.openHelper.writableDatabase
        } finally {
            database.close()
        }
    }

    private companion object {
        const val DB_NAME = "migration-framework-test"
    }
}
