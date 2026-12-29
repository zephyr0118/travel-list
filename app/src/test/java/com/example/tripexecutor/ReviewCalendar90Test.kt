package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.ui.*
import com.example.tripexecutor.platform.reminderSlot
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ReviewCalendar90Test {
    private val now=Instant.parse("2027-03-02T15:50:00Z").toEpochMilli()
    private val trip=TripEntity("t","拂晓",TripStatus.IN_PROGRESS,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d","t",1,"2027-03-02",primaryCity="广州",sortOrder=0)
    private val flight=ItemEntity("f","t","d",PoolState.SCHEDULED,ItemType.TRANSPORT,"机场",city="东京",
        dateShift=1,timezoneId="Asia/Tokyo",startLocalTime="01:45",durationMinutes=80,sortOrder=0,
        reminderEnabled=true,reminderMinutesBefore=45,createdAt="",updatedAt="")
    private val book=Book(trip,listOf(day),listOf(flight))
    private val weather=DepartureFact("weather","2027-03-03","Asia/Tokyo","大雨",2,city="东京",
        checkedAt=now/1000,validUntil=now/1000+60)
    private val scope="东京|2027-03-03"
    private val grant=DepartureGrant("remote","key",1,"digest",trip.id,book.departureStamp(),"grant",
        now+3_600_000,state="active",facts=listOf(weather),cities=setOf(scope),pending=1)

    @Test fun calendarFiltersUseTheItineraryDayButCompareLocalDate(){
        assertEquals(listOf(weather),grant.visibleFacts(book,now,"d"))
        assertTrue(grant.visibleFacts(book,now,"other").isEmpty())
        assertEquals(listOf(scope),book.weatherSlots().map{it.cityDay})
        assertTrue(grant.copy(facts=listOf(weather.copy(city=null))).visibleFacts(book,now).isEmpty())
        val rail=weather.copy(kind="rail",row="r",city=null)
        assertEquals(listOf(rail),grant.copy(stops=mapOf("r" to flight.id),
            facts=listOf(rail,rail.copy(day="2027-03-04"),rail.copy(zone="Asia/Shanghai"))).visibleFacts(book,now))
    }

    @Test fun onlyAnActiveCheckOrUnexpiredForecastSuppressesLocalWeather(){
        val complete=grant.copy(state="done",pending=0)
        for(g in listOf(complete,grant,grant.copy(state="sending",action="start")))
            assertEquals(setOf(scope),g.coveredCities(book,now))
        for(g in listOf(grant.command("pause"),grant.command("stop"),grant.copy(state="paused"),
            grant.copy(failures=4),complete.copy(facts=emptyList()),complete.copy(expires=now)))
            assertTrue(g.coveredCities(book,now).isEmpty())
        assertTrue(complete.coveredCities(book,now+60_000).isEmpty())
        assertTrue(grant.coveredCities(book,now+60_000).isEmpty())
        assertTrue(grant.copy(facts=listOf(weather.copy(level=0))).coveredCities(book,now).isEmpty())
        assertTrue(grant.coveredCities(book.copy(items=listOf(flight.copy(status=ItemStatus.COMPLETED))),now).isEmpty())
        assertTrue(grant.coveredCities(book.copy(items=listOf(flight.copy(dateShift=0))),now).isEmpty())
    }

    @Test fun aTriggerRetainsTheStopZoneAndRejectsObsoleteOrAmbiguousRows(){
        val slot=flight.reminderSlot(day)
        assertEquals(Instant.parse("2027-03-02T16:00:00Z").toEpochMilli(),slot.trigger)
        assertEquals(45*60_000L,slot.start-slot.trigger)
        assertEquals(80*60_000L,slot.end-slot.start)
        for(row in listOf(flight.copy(reminderEnabled=false),flight.copy(tripId="other"),
            flight.copy(dayId=null),flight.copy(status=ItemStatus.SKIPPED)))
            assertThrows(IllegalArgumentException::class.java){row.reminderSlot(day)}
        val dst=flight.copy(timezoneId="America/New_York",dateShift=null)
        assertThrows(IllegalArgumentException::class.java){dst.reminderSlot(day.copy(date="2027-11-07"))}
        assertThrows(IllegalArgumentException::class.java){dst.copy(startLocalTime="02:20").reminderSlot(day.copy(date="2027-03-14"))}
    }
}
