package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** A timed approach may end at a station with the same name in another town.
 * Risk and deadline views must agree on that distinction, even without a route. */
class StationHandoff90Test {
    private val trip=TripEntity("t","换乘",TripStatus.IN_PROGRESS,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d",trip.id,1,date="2027-01-10",sortOrder=1)
    private val now=Instant.parse("2027-01-10T03:00:00Z")
    private val ride=ItemEntity("ride",trip.id,day.id,PoolState.SCHEDULED,ItemType.TRANSIT,
        "前往车站",subtype="metro",boarding="广场",dropoff="中心站",countryCode="CN",city="成都",
        status=ItemStatus.ACTIVE,startLocalTime="11:00",durationMinutes=40,sortOrder=1,createdAt="",updatedAt="")
    private val ticket=ride.copy(id="rail",title="已购高铁",subtype="rail",boarding="中心站",dropoff="目的地",
        status=ItemStatus.PLANNED,startLocalTime="12:30",durationMinutes=90,purchased=true,gate=20,sortOrder=2)
    private fun book(a:ItemEntity,z:ItemEntity)=Book(trip,listOf(day),listOf(a,z))

    private fun unknown(a:ItemEntity,z:ItemEntity){
        val b=book(a,z)
        val advice=checkNotNull(b.departureAdvice(a,now,true))
        val timing=b.legTiming(a,z)
        assertNull("错把同名地点当作已送抵，原段 "+a.city+"，下站 "+z.city+"，算出 "+advice.latest+"，余 "+timing.spare,
            b.plannedApproach(z))
        assertFalse(timing.includesApproach)
        assertNull(timing.spare)
        assertNull(timing.arrival)
        assertNull(advice.latest)
        assertNull(advice.remaining)
        assertEquals(1,advice.missingLeg)
        assertNull(b.usableGap(a,z,now))
        assertEquals(z,b.stop(z.id))
    }

    @Test fun sameLabelAcrossCitiesOrCountriesCannotEraseTheApproach(){
        for(mode in listOf("taxi","bus","metro")){
            unknown(ride.copy(subtype=mode),ticket.copy(city="都江堰"))
            unknown(ride.copy(subtype=mode),ticket.copy(countryCode="JP"))
        }
    }

    @Test fun anExplicitEntranceChangeReopensTheLinkAndPreservesTheTicket(){
        val b=book(ride,ticket)
        val edit=b.propose(listOf(Op("stop",ticket.id,mapOf("entranceNote" to "城北候车厅东门"))),false)
        val after=b.withChanges(edit)
        val changed=checkNotNull(after.stop(ticket.id))
        assertEquals(ticket.purchased,changed.purchased)
        assertEquals(ticket.startLocalTime,changed.startLocalTime)
        unknown(ride,changed)
        val edge=b.connectionChanges(after).routeQueue().single()
        assertEquals(ConnectionCause.ENDPOINT,edge.cause)
        assertEquals(0,edge.routePriority())
    }

    @Test fun knownArrivalTownTakesPriorityOverBoardingTown(){
        val start=DeparturePoint(30.75,103.97,ride.boarding!!,ride.title,ride.city,ride.dropoff,30.89,103.61,"都江堰市")
        val from=ride.copy(latitude=start.arrivalLat,longitude=start.arrivalLon,datum="WGS84",sourceType="ALONG",
            travelEvidence=StationSources(emptyList(),departure=start).stored())
        assertEquals("都江堰市",from.cloudBoardingPoint()?.arrivalCity)
        val matching=ticket.copy(city="都江堰")
        assertEquals(0,book(from,matching).plannedApproach(matching))
        unknown(from,ticket)
    }

    @Test fun zeroDurationDoesNotProveArrivalAndLegacyCoveredRidesAreStillCountedOnce(){
        unknown(ride.copy(durationMinutes=0),ticket)
        for(city in listOf("成都市",null)){
            val a=ride.copy(city=city)
            val z=ticket.copy(city=city?.let{"成都"},approach=40)
            val b=book(a,z)
            assertEquals(0,b.plannedApproach(z))
            assertTrue(b.legTiming(a,z).includesApproach)
            assertEquals(30L,b.usableGap(a,z,now))
        }
    }

    @Test fun matchingStationTextCannotBypassAnExpiredIndependentWalk(){
        val first="a".repeat(64)
        val from=ride.copy(travelEvidence=StationSources(emptyList(),cloudVisit=first).stored())
        val prior=ConnectionClock("步行",first,null,720,now.toEpochMilli()-300000,now.toEpochMilli()-1,900)
        val proof=StationSources(emptyList(),cloudVisit="b".repeat(64),incomingReceipt="c".repeat(64),connectionClock=prior)
        val z=ticket.copy(travelEvidence=proof.stored())
        val b=book(from,z)
        assertEquals(12,b.plannedApproach(z))
        assertNull(b.usableGap(from,z,now))
        assertNull(b.departureAdvice(from,now,true)?.latest)
    }
}
