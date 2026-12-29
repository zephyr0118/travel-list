package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class DisplayBudget90Test {
    private val trip=TripEntity("t","回程",TripStatus.DRAFT,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d","t",1,date="2027-01-10",sortOrder=1)
    private val origin="a".repeat(64)
    private val park=ItemEntity("p","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"游览区",
        startLocalTime="10:00",durationMinutes=230,sortOrder=1,sourceType="ALONG",
        travelEvidence=StationSources(emptyList(),cloudVisit=origin).stored(),createdAt="",updatedAt="")
    private val data=StationSources(emptyList(),cloudVisit="b".repeat(64),incomingReceipt="c".repeat(64))
    private val ticket=ItemEntity("t","t","d",PoolState.SCHEDULED,ItemType.TRANSPORT,"返程",
        subtype="rail",boarding="青城山站",dropoff="犀浦站",startLocalTime="15:39",durationMinutes=23,
        gate=30,extraMinutes=15,approach=45,purchased=true,sortOrder=2,sourceType="ALONG",
        travelEvidence=data.stored(),createdAt="",updatedAt="")
    private val now=System.currentTimeMillis()
    private val at=Instant.ofEpochMilli(now)
    private fun plan(z:ItemEntity=ticket)=Book(trip,listOf(day),listOf(park,z))
    private val proof=ConnectionClock("公交",origin,plan().departureSeconds(park),1800,now-300_000,now+600_000,16000,600)
    private fun withProof(value:ConnectionClock)=ticket.copy(travelEvidence=data.copy(connectionClock=value).stored())
    private fun pending(z:ItemEntity){
        val b=plan(z)
        assertEquals(45,z.approach)
        assertNull(b.approachEvidence(park,z,now))
        assertNull(b.legTiming(park,z).latestStart)
        assertNull(b.legTiming(park,z).arrival)
        assertNull(b.legTiming(park,z).spare)
        assertNull(b.connectionView(park,z).slack)
        assertNull(b.guide(park,z,at)?.margin)
        assertNull(b.connectionTo(z,at))
        assertNull(b.usableGap(park,z,at))
    }

    @Test fun aPlannedAllocationOrHistoricalRouteNeverSetsALastDeparture(){
        pending(ticket)
        pending(ticket.copy(travelEvidence=null))
        pending(withProof(proof.copy(validUntil=now-1)))
        pending(withProof(proof.copy(departure=null)))
        pending(withProof(proof.copy(departure=proof.departure!!+60)))
        pending(withProof(proof.copy(fromVisit="e".repeat(64))))
        pending(withProof(proof).copy(travelEvidence=withProof(proof).importedSources()))
        val trial=plan(withProof(proof))
        assertNull(trial.approachEvidence(park.copy(durationMinutes=200),withProof(proof),now))
    }

    @Test fun explicitManualAllowanceAndMeasuredElapsedRemainDistinct(){
        val manual=ticket.copy(sourceType="手动",travelEvidence=null)
        assertEquals(45,plan(manual).approachEvidence(park,manual,now)?.minutes)
        assertEquals("14:09",plan(manual).legTiming(park,manual).latestStart)
        val checked=withProof(proof)
        val b=plan(checked)
        val value=checkNotNull(b.approachTo(checked,now))
        assertEquals(45,value.minutes)
        assertEquals(30,value.displayMinutes)
        assertEquals(19L,b.usableGap(park,checked,at))
        assertNull(b.approachTo(checked,proof.validUntil!!))
    }

    @Test fun partialWalkMayProveAShortfallButCannotPromiseADoorTime(){
        val walk=withProof(proof.copy(mode="步行",departure=null,walkingMetres=null,streetOnly=true))
        val b=plan(walk)
        assertEquals(45,b.approachEvidence(park,walk,now)?.minutes)
        assertNull(b.approachEvidence(park,walk,now)?.displayMinutes)
        assertNull(b.usableGap(park,walk,at))
        assertNull(b.legTiming(park,walk).latestStart)
        assertNull(b.legTiming(park,walk).spare)
        assertNull(b.connectionTo(walk,at))
        assertTrue(b.legTiming(park,walk,late=30).conflict)
    }

    @Test fun recurringStationNameAndDetachedOvernightClockCannotCarryAnOldRoute(){
        val nextDay=day.copy(id="tomorrow",date="2027-01-11",dayIndex=2,sortOrder=2)
        val z=ticket.copy(dayId=nextDay.id,startLocalTime="00:30",travelEvidence=null,sourceType="手动｜抵达公交")
        val first=park.copy(startLocalTime="22:00",durationMinutes=45,sourceType="手动",travelEvidence=null)
        val b=Book(trip,listOf(day,nextDay),listOf(first,z))
        assertNull(b.approachEvidence(first,z,now))
        assertNull(b.legTiming(first,z).latestStart)
        val typed=z.copy(sourceType="手动")
        assertEquals(45,b.copy(items=listOf(first,typed)).approachEvidence(first,typed,now)?.minutes)
    }
}
