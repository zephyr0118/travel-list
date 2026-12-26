package com.example.tripexecutor

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.tripexecutor.data.AppDatabase
import com.example.tripexecutor.data.TripEntity
import com.example.tripexecutor.data.TripStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseSchemaTest {
    private lateinit var db: AppDatabase
    @Before fun setUp() { db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).allowMainThreadQueries().build() }
    @After fun close() = db.close()
    @Test fun roomIsSourceOfTruth() = runBlocking {
        db.dao().upsertTrip(TripEntity("trip", "多城市", TripStatus.DRAFT, cities = "大阪 → 京都 → 奈良", createdAt = "now", updatedAt = "now"))
        assertEquals("多城市", db.dao().observeTrips().first().single().name)
    }
}
