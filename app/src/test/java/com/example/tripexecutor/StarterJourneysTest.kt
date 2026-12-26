package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class StarterJourneysTest {
    @Test fun threeUnbookedOfflineDrafts() {
        assertEquals(3,starterJourneys.size)
        for (source in starterJourneys) {
            val (trip,days,items)=source.rows(Instant.EPOCH)
            assertEquals(TripStatus.DRAFT,trip.status)
            assertEquals(2,days.size)
            for(day in days) assertEquals(listOf("07:00","10:00","13:00","19:00"),items.filter { it.dayId==day.id }.map { it.startLocalTime })
            assertTrue(items.all { !it.reminderEnabled && it.purchased!=true && it.status==ItemStatus.PLANNED && it.boarding==null })
            assertEquals(8,items.distinctBy{it.id}.size)
            val b=Book(trip,days,items)
            assertEquals(items[0],b.current)
            assertTrue(items.last().protected())
            val stop=items[6]
            val op=Op("stop",stop.id,mapOf("title" to source.indoors,"type" to "ACTIVITY","durationMinutes" to "40"))
            val result=b.withChanges(b.propose(listOf(op),true,"只把这一站换成${source.indoors}，停留40分钟，保留车次",setOf(stop.id)))
            assertEquals(source.indoors,result.stop(stop.id)!!.title)
            assertEquals(items.last(),result.route.last())
            assertEquals(b.current,result.current)
        }
    }
}
