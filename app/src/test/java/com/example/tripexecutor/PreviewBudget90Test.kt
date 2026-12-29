package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import org.junit.Assert.*
import org.junit.Test

/** Probe only the review. A planned allocation is kept for editing, but does
 * not imply a route duration or authorize a request. No map call is made. */
class PreviewBudget90Test {
    private val trip=TripEntity("t","进山接驳",TripStatus.DRAFT,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d",trip.id,1,date="2027-01-10",sortOrder=1)
    private val origin="a".repeat(64)
    private val rail=ItemEntity("out","t","d",PoolState.SCHEDULED,ItemType.TRANSPORT,"犀浦站",
        subtype="rail",boarding="犀浦站",dropoff="青城山站",startLocalTime="08:40",durationMinutes=29,
        gate=30,sortOrder=1,sourceType="ALONG",travelEvidence=StationSources(emptyList(),cloudVisit=origin).stored(),
        createdAt="",updatedAt="")
    private val data=StationSources(emptyList(),cloudVisit="b".repeat(64),incomingReceipt="c".repeat(64))
    private val park=ItemEntity("park","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"前山",
        startLocalTime="10:00",durationMinutes=230,approach=51,sourceType="ALONG",sortOrder=2,
        travelEvidence=data.stored(),createdAt="",updatedAt="")
    private val home=rail.copy(id="in",title="青城山站",boarding="青城山站",dropoff="犀浦站",
        startLocalTime="15:39",durationMinutes=23,approach=45,purchased=true,extraMinutes=15,sortOrder=3,
        travelEvidence=data.copy(cloudVisit="d".repeat(64),incomingReceipt="e".repeat(64)).stored())
    private val book=Book(trip,listOf(day),listOf(rail,park,home))
    private fun moved(row:ItemEntity):ChangedConnection {
        val b=book.copy(items=listOf(rail,row,home))
        val changed=b.withChanges(b.propose(listOf(Op("stop",row.id,
            mapOf("startLocalTime" to "10:06","durationMinutes" to "224"))),false))
        return b.connectionChanges(changed).single()
    }
    @Test fun aScheduleAllocationNeverBecomesSpareTimeInThePreview(){
        val leg=moved(park)
        assertEquals(51,leg.to.approach)
        assertEquals(57L,leg.gap)
        assertEquals(ConnectionCause.TIMING,leg.cause)
        assertNull(leg.planned)
        assertNull(leg.net)
        assertTrue(leg.needsRoute() && "待核" in leg.reviewText && "余" !in leg.reviewText)
        val changed=book.withChanges(book.propose(listOf(Op("stop",home.id,mapOf("extraMinutes" to "10"))),false))
        val back=book.connectionChanges(changed).routeQueue().single()
        assertEquals(0,back.routePriority())
        assertEquals(109L,back.gap)
        assertEquals(45,back.to.approach)
        assertNull(back.net)
        assertEquals(home.copy(extraMinutes=10),back.to.copy(updatedAt=home.updatedAt))
    }

    @Test fun freshEvidenceRetainsTheLargerAllowanceButAnExpiredOrShiftedOneDoesNot(){
        val now=System.currentTimeMillis()
        val clock=ConnectionClock("公交",origin,book.departureSeconds(rail),2400,now-30_000,now+60_000)
        fun review(value:ConnectionClock)=moved(park.copy(travelEvidence=data.copy(connectionClock=value).stored()))
        val fresh=review(clock)
        assertEquals(51,fresh.planned)
        assertEquals(6L,fresh.net)
        assertFalse(fresh.needsCheck)
        for(invalid in listOf(clock.copy(validUntil=now-1000),clock.copy(departure=null),
            clock.copy(departure=clock.departure!!+60),clock.copy(fromVisit="f".repeat(64)))){
            val leg=review(invalid)
            assertTrue(leg.needsRoute())
            assertNull(leg.net)
        }
        val manual=moved(park.copy(sourceType="手动",travelEvidence=null))
        assertEquals(51,manual.planned)
        assertEquals(6L,manual.net)
    }
}
