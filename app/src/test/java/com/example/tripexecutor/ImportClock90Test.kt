package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ImportClock90Test {
    private val now=Instant.parse("2027-01-20T03:15:00Z")
    private val trip=TripEntity("t","顺德",TripStatus.IN_PROGRESS,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d","t",2,date="2027-01-20",sortOrder=2)
    private val bag=ItemEntity("bag","t","d",PoolState.SCHEDULED,ItemType.ACTIVITY,"取行李",
        startLocalTime="15:30",durationMinutes=25,status=ItemStatus.PLANNED,sortOrder=1,sourceType="ALONG",
        travelEvidence=StationSources(emptyList(),cloudVisit="b".repeat(64)).stored(),createdAt="",updatedAt="")
    private val receipt=ConnectionClock("公交","b".repeat(64),Instant.parse("2027-01-20T07:55:00Z").epochSecond,
        3300,now.minusSeconds(60).toEpochMilli(),now.plusSeconds(120).toEpochMilli(),30000,1200)
    private val ticket=bag.copy(id="rail",title="广州南站",type=ItemType.BUFFER,sortOrder=2,
        startLocalTime="18:30",durationMinutes=0,subtype="rail",purchased=true,gate=45,extraMinutes=35,
        fixedLevel=FixedLevel.HARD,approach=55,sourceType="ALONG｜抵达公交")

    private fun sample(restore:Boolean=true,clock:ConnectionClock?=receipt,row:ItemEntity=ticket):Book {
        val saved=StationSources(emptyList(),cloudVisit="c".repeat(64),incomingReceipt="d".repeat(64),
            connectionClock=clock)
        val items=listOf(bag,row.copy(travelEvidence=saved.stored()))
        return Book(trip,listOf(day),if(restore)items.map{it.copy(travelEvidence=it.importedSources())} else items)
    }

    @Test fun restoredTimesStayReadableWithoutBecomingADeadline(){
        val b=sample()
        val row=b.stop("rail")!!
        assertEquals("18:30",row.startLocalTime)
        assertEquals(true,row.purchased)
        assertEquals(55,row.approach)
        assertEquals(receipt,row.stationSources()!!.connectionClock)
        assertTrue(row.stationSources()!!.restored)
        assertFalse(row.connectionClock()?.fresh(now.toEpochMilli())==true)
        assertNull(b.plannedApproach(row))
        assertNull(b.connectionTo(row,now))
        val dayView=b.offlineDay(day,now)
        assertEquals(0,dayView.verifiedLegs)
        val advice=checkNotNull(dayView.ticketClock)
        assertFalse(advice.measured)
        assertNull(advice.latest)
        assertTrue("恢复" in advice.reason && "核对" in advice.reason)
    }

    @Test fun frontageAndAnOldModeChoiceCannotBecomeAManualDoorToDoorTransfer(){
        val b=sample(clock=receipt.copy(streetOnly=true),
            row=ticket.copy(sourceType="手动｜抵达步行 55 分钟"))
        val row=b.stop("rail")!!
        assertTrue(row.connectionClock()?.streetOnly==true)
        assertNull(b.plannedApproach(row))
        val advice=checkNotNull(b.departureAdvice(b.stop("bag")!!,now,true))
        assertNull(advice.latest)
        assertTrue("临街" in advice.reason && "核对" in advice.reason)
        assertNull(b.connectionView(b.stop("bag")!!,row).slack)
    }

    @Test fun restoredReceiptWithoutClockCannotBorrowTheOldAllowance(){
        val b=sample(clock=null)
        val row=b.stop("rail")!!
        assertEquals(55,row.approach)
        assertNull(b.plannedApproach(row))
        assertNull(b.connectionTo(row,now))
    }

    @Test fun liveRoomAndAnExactNewReadingRemainUsableButAnUnrelatedReadingDoesNot(){
        assertEquals(1,sample(restore=false).offlineDay(day,now).verifiedLegs)
        val b=sample()
        val from=b.stop("bag")!!
        val to=b.stop("rail")!!
        val fresh=receipt.copy(seconds=3480)
        val live=b.copy(readings=mapOf(to.id to RouteReading(from,to,fresh)))
        assertEquals(58,live.plannedApproach(to))
        assertTrue(live.offlineDay(day,now).ticketClock?.measured==true)
        val unrelated=b.copy(readings=mapOf(to.id to RouteReading(from.copy(title="另一个地点"),to,fresh)))
        assertNull(unrelated.plannedApproach(to))
        assertNull(unrelated.offlineDay(day,now).ticketClock?.latest)
    }

    @Test fun aRealManualPlanWithoutAnImportedReceiptIsStillAnEstimate(){
        val row=ticket.copy(sourceType="手动｜抵达步行",approach=18,
            travelEvidence=StationSources(emptyList(),cloudVisit="c".repeat(64),restored=true).stored())
        val b=Book(trip,listOf(day),listOf(bag,row))
        assertEquals(18,b.plannedApproach(row))
        val advice=checkNotNull(b.departureAdvice(bag,now,true))
        assertNotNull(advice.latest)
        assertFalse(advice.measured)
    }
}
