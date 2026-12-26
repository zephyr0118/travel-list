package com.example.tripexecutor

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.tripexecutor.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TripDeletionTest {
    @Test fun removalAndUndoAreIsolatedAndTransactional() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try {
            val dao = db.dao()
            val repo = TravelRepository(db,dao)
            val first = db.island()
            val second = repo.createTrip("同名对照")
            val target = dao.getTrip(first)!!
            dao.updateTrip(dao.getTrip(second)!!.copy(name=target.name))
            val note = Notebook("n1",first,"{}",1L)
            val other = Notebook("n2",second,"{}",2L)
            dao.writeNote(note)
            dao.writeNote(other)
            dao.saveRevision(Revision(tripId=first,assistant=false,changes="[]"))
            val history = dao.historyForTrip(first)
            val original = repo.tripBundle(first)
            val keep = repo.tripBundle(second)
            assertTrue(runCatching{repo.deleteTrip(target.copy(name="旧状态"))}.isFailure)
            assertEquals(original,repo.tripBundle(first))
            val removed = repo.deleteTrip(target)
            assertNull(dao.getTrip(first))
            assertTrue(dao.getDays(first).isEmpty())
            assertTrue(dao.getTripItems(first).isEmpty())
            assertTrue(dao.historyForTrip(first).isEmpty())
            assertNull(dao.note(note.id))
            assertEquals(keep,repo.tripBundle(second))
            assertEquals(other,dao.note(other.id))
            dao.writeNote(note.copy(tripId=second))
            assertTrue(runCatching{repo.restoreTrip(removed)}.isFailure)
            assertNull(dao.getTrip(first))
            assertEquals(second,dao.note(note.id)?.tripId)
            dao.eraseNote(note.id)
            repo.restoreTrip(removed)
            assertEquals(original,repo.tripBundle(first))
            assertEquals(note,dao.note(note.id))
            assertEquals(history,dao.historyForTrip(first))
            assertTrue(runCatching{repo.restoreTrip(removed)}.isFailure)
            assertEquals(keep,repo.tripBundle(second))
            repo.deleteTrip(target)
            repo.deleteTrip(keep.trip)
            assertTrue(dao.getAllTrips().isEmpty())
        } finally {
            db.close()
        }
    }
}
