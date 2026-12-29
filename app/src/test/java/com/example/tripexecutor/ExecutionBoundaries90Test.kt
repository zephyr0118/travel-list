package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.*
import org.junit.Assert.*
import org.junit.Test

/** Deterministic, synthetic itineraries. No alarm, geolocation or map requests. */
class ExecutionBoundaries90Test {
    private val zone=ZoneId.of("Asia/Shanghai")
    private val trip=TripEntity("trip","夜游",TripStatus.IN_PROGRESS,defaultTimezoneId=zone.id,createdAt="",updatedAt="")
    private val day=DayEntity("d1",trip.id,1,date="2027-03-02",primaryCity="厦门",sortOrder=1)
    private val tomorrow=day.copy(id="d2",dayIndex=2,date="2027-03-03",sortOrder=2)
    private fun time(hm:String)=LocalDateTime.parse("2027-03-02T"+hm).atZone(zone).toInstant()
    private val night=ItemEntity("walk",trip.id,day.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,"滨海步道",
        status=ItemStatus.ACTIVE,startLocalTime="23:20",durationMinutes=30,sortOrder=1,
        arrivedAt=time("23:20").toString(),createdAt="",updatedAt="")
    private val last=night.copy(id="ferry",dayId=tomorrow.id,type=ItemType.TRANSIT,subtype="ferry",
        title="末班轮渡",boarding="东码头",dropoff="西码头",startLocalTime="00:30",durationMinutes=20,
        gate=15,approach=20,sortOrder=3,status=ItemStatus.PLANNED,arrivedAt=null,purchased=true)
    private fun book(vararg stops:ItemEntity)=Book(trip,listOf(day,tomorrow),stops.toList())

    @Test fun midnightTicketHasTheSameDeadlineWithEitherCalendarRepresentation(){
        for(ticket in listOf(last.copy(dayId=day.id,dateShift=1),last)){
            val b=book(night,ticket)
            val advice=b.departureAdvice(night,time("23:43"),throughTicket=true)
            assertNotNull(ticket.dayId,advice)
            assertEquals(ticket,advice!!.target)
            assertEquals(time("23:55"),advice.latest?.toInstant())
            assertEquals(12L,advice.remaining)
            assertFalse(advice.measured)
            assertEquals(-1L,b.departureAdvice(night,time("23:56"),true)?.remaining)
        }
    }

    @Test fun lateAtAnActiveNightVisitCannotHideAMissedNextDayTicket(){
        val b=book(night,last)
        val late=b.disruption(day.id,night.id,16,false)
        assertTrue(late.answer,late.changes.isEmpty() && "还差 11 分钟" in late.answer)
        assertEquals(5,b.adjustDay(night,5).freeMinutes)
        assertEquals(last,b.stop(last.id))
        assertEquals(night,b.current)
    }

    @Test fun aDetachedBusAllowanceOrAnUnknownOriginNeverProvesAnOvernightRoute(){
        val detached=last.copy(sourceType="手动｜抵达公交",arrivalHint="旧班次")
        val generated=last.copy(sourceType="ALONG｜抵达步行")
        val noPlace=night.copy(type=ItemType.FREE_TIME,title="休息")
        val oneSided=night.copy(type=ItemType.TRANSPORT,subtype="flight",boarding="机场 T2",dropoff=null)
        for((from,ticket) in listOf(night to detached,night to generated,noPlace to last,
            oneSided to last,night to last.copy(boarding=null))){
            val b=book(from,ticket)
            val advice=checkNotNull(b.departureAdvice(from,time("23:43"),true))
            assertNull(advice.latest)
            assertNull(advice.remaining)
            assertEquals(1,advice.missingLeg)
            val late=b.disruption(from.dayId!!,from.id,5,false)
            assertTrue(late.answer,late.changes.isEmpty() && "核对" in late.answer)
        }
    }

    @Test fun lastNamedBusWithoutAGateNeedsConfirmationEvenWithoutAPurchase(){
        val bus=last.copy(title="末班公交",subtype="bus",purchased=null,gate=null)
        val b=book(night,bus)
        val advice=checkNotNull(b.departureAdvice(night,time("23:43"),true))
        assertEquals(bus,advice.target)
        assertNull(advice.latest)
        assertTrue(advice.reason,"预留" in advice.reason)
        val late=b.disruption(day.id,night.id,10,false)
        assertTrue(late.answer,late.changes.isEmpty() && "核实" in late.answer)
    }

    @Test fun unknownApproachToMidnightTicketIsARiskAndAnUnrelatedMorningStaysSeparate(){
        val missing=last.copy(approach=null)
        val b=book(night,missing)
        val advice=b.departureAdvice(night,time("23:43"),true)
        assertNotNull(advice)
        assertEquals(1,advice!!.missingLeg)
        assertNull(advice.latest)
        assertNull(advice.remaining)
        assertTrue(b.disruption(day.id,night.id,10,false).answer.contains("核实"))
        val morning=missing.copy(startLocalTime="09:30")
        val separate=book(night,morning)
        assertNull(separate.departureAdvice(night,time("23:43"),true))
        assertNull(separate.adjustDay(night,10).protectedId)
        val coffee=morning.copy(type=ItemType.FOOD,subtype=null,title="夜宵",purchased=false,
            boarding=null,dropoff=null,startLocalTime="00:30",gate=null)
        assertEquals(listOf(night),book(night,coffee).dependentRows(night))
    }

    // Cloud titles may consist only of the hotel or reception desk.
    private val garden=night.copy(title="公园",startLocalTime="09:00",arrivedAt=time("09:00").toString())
    private val desk=ItemEntity("desk",trip.id,day.id,PoolState.SCHEDULED,ItemType.ACTIVITY,"酒店前台",
        startLocalTime="10:00",durationMinutes=45,approach=10,sortOrder=2,createdAt="",updatedAt="")
    private val later=last.copy(dayId=day.id,startLocalTime="14:00",title="已购船票")
    private val tasks=listOf("luggage_drop","luggage_pickup","check_out").map{desk.copy(subtype=it)}

    @Test fun typedHotelTasksConstrainTheCountdownEvenWithoutActionWordsInTheirTitle(){
        for(task in tasks){
            val b=book(garden,task,later)
            val advice=checkNotNull(b.departureAdvice(garden,time("09:25"),throughTicket=true))
            assertEquals(task.subtype,time("09:50"),advice.latest?.toInstant())
            assertEquals(25L,advice.remaining)
            assertEquals(later,advice.target)
        }
    }

    @Test fun delayCannotShiftOrShortenAStructuredBaggageOrCheckoutTask(){
        for(task in tasks){
            val b=book(garden,task,later)
            val preview=b.disruption(day.id,garden.id,25,false)
            assertTrue(task.subtype+" "+preview.answer,preview.changes.isEmpty() && "还差 5 分钟" in preview.answer)
            assertEquals(task,b.stop(task.id))
        }
    }

    @Test fun switchingTheFlightTerminalRetiresTheOldJourneyAndKeepsTheTicket(){
        val plane=later.copy(title="机场",subtype="flight",boarding="机场T2航站楼",dropoff="目的地机场",
            gate=90,service="AB1234",sourceType="手动｜抵达公交",arrivalHint="直达 T2")
        val b=book(garden,plane)
        val edit=Op("stop",plane.id,mapOf("boarding" to "机场T1航站楼"))
        val changed=b.withChanges(b.propose(listOf(edit),false))
        val ticket=checkNotNull(changed.stop(plane.id))
        assertEquals(true,ticket.purchased)
        assertEquals(plane.startLocalTime,ticket.startLocalTime)
        assertNull(ticket.approach)
        assertNull(ticket.arrivalHint)
        assertNull(changed.departureAdvice(garden,time("09:25"),true)?.latest)
        assertEquals(ConnectionCause.ENDPOINT,b.connectionChanges(changed).single().cause)
    }

    @Test fun rainQuestionDoesNotTurnASavedAlternativeIntoAConfirmedVisit(){
        val park=garden.copy(status=ItemStatus.PLANNED,arrivedAt=null,city="厦门")
        val indoor=desk.copy(dayId=null,poolState=PoolState.TRIP_POOL,city="厦门",title="同城展馆")
        val b=book(park,indoor,later)
        val suggestion=b.local("如果下雨，换成室内的",park.id,day.id)
        assertTrue(suggestion.answer,suggestion.changes.isEmpty())
        assertTrue(suggestion.answer,"核对" in suggestion.answer && "开放" in suggestion.answer)
        assertEquals(park,b.stop(park.id))
        assertEquals(later,b.stop(later.id))
    }
}
