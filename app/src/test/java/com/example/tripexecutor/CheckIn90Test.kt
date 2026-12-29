package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class CheckIn90Test {
    private val trip=TripEntity("t","顺德两日",TripStatus.DRAFT,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d","t",2,date="2027-01-10",sortOrder=2)
    private val garden=ItemEntity("garden","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"清晖园",
        startLocalTime="09:00",durationMinutes=60,sortOrder=3,status=ItemStatus.ACTIVE,
        arrivedAt="2027-01-10T01:00:00Z",createdAt="",updatedAt="")
    private val tea=garden.copy(id="meal",title="午餐",type=ItemType.FOOD,status=ItemStatus.PLANNED,
        arrivedAt=null,startLocalTime="10:30",durationMinutes=50,minDurationMinutes=30,approach=10,
        extraMinutes=5,sortOrder=4)
    private val luggage=tea.copy(id="bag",title="取行李",type=ItemType.ACTIVITY,startLocalTime="11:30",
        durationMinutes=15,minDurationMinutes=null,approach=10,extraMinutes=0,sortOrder=5)
    private val train=tea.copy(id="train",title="固定高铁",type=ItemType.TRANSPORT,purchased=true,
        startLocalTime="12:50",durationMinutes=90,gate=45,extraMinutes=0,approach=20,sortOrder=6,
        boarding="广州南站",dropoff="长沙南站",subtype="rail")
    private val booked=Book(trip,listOf(day.copy(id="d1",dayIndex=1,date="2027-01-09",sortOrder=1),day),
        listOf(tea.copy(id="canal",dayId="d1",title="逢简水乡",status=ItemStatus.COMPLETED),
            tea.copy(id="checkout",title="退房和寄存行李",status=ItemStatus.COMPLETED,sortOrder=1,startLocalTime="07:00",durationMinutes=15),
            tea.copy(id="tea",title="早茶",status=ItemStatus.COMPLETED,sortOrder=2,startLocalTime="07:40"),
            garden,tea,luggage,train))
    private fun time(hm:String)=LocalDateTime.parse("2027-01-10T"+hm).atZone(ZoneId.of("Asia/Shanghai")).toInstant()

    private fun Book.mark(item:ItemEntity, state:ItemStatus, extra:Map<String,String> = emptyMap()) =
        propose(listOf(Op("stop",item.id,extra+("status" to state.name))),false)

    @Test fun repeatedArrivalKeepsFirstTimeWithoutChangingHistory(){
        assertTrue(booked.mark(garden,ItemStatus.ACTIVE).isEmpty())
        val original=booked.withChanges(booked.mark(garden,ItemStatus.ACTIVE,mapOf("actualCostMinor" to "1500")))
        val paid=requireNotNull(original.stop(garden.id))
        assertEquals(garden.arrivedAt,paid.arrivedAt)
        assertEquals(1500L,paid.actualCostMinor)
        assertEquals(train,original.stop(train.id))
    }

    @Test fun repeatedFinishOrSkipIsNoOpAndExplicitCorrectionRemainsUndoable(){
        for(status in listOf(ItemStatus.COMPLETED,ItemStatus.SKIPPED)){
            val row=garden.copy(status=status,actualCostMinor=1500,
                actualCompletedAt="2027-01-10T02:10:00Z".takeIf{status==ItemStatus.COMPLETED},
                skippedAt="2027-01-10T01:16:00Z".takeIf{status==ItemStatus.SKIPPED})
            val b=booked.copy(items=booked.items.map{if(it.id==row.id)row else it})
            assertTrue(b.mark(row,status).isEmpty())
            val revised=b.withChanges(b.mark(row,status,mapOf("notes" to "私人记录")))
            val changed=requireNotNull(revised.stop(row.id))
            assertEquals("私人记录",changed.notes)
            assertEquals(row.actualCompletedAt,changed.actualCompletedAt)
            assertEquals(row.arrivedAt,changed.arrivedAt)
            assertEquals(row.skippedAt,changed.skippedAt)
            val reset=b.mark(row,ItemStatus.PLANNED)
            val cleared=requireNotNull(b.withChanges(reset).stop(row.id))
            assertEquals(ItemStatus.PLANNED,cleared.status)
            assertNull(cleared.arrivedAt)
            assertNull(cleared.actualCompletedAt)
            assertNull(cleared.skippedAt)
            assertEquals(1500L,cleared.actualCostMinor)
            assertEquals(row,b.withChanges(reset).withChanges(reset.map{it.copy(after=it.before,before=it.after)}).stop(row.id))
        }
    }

    @Test fun oldStationDirectionsStayDistinctFromTheCurrentInboundLeg(){
        val from=luggage.copy(travelEvidence=StationSources(emptyList(),cloudVisit="1".repeat(64)).stored())
        val notes="建议 15:55 出发，正常约 16:50 抵达"
        val leg=ConnectionClock("步行","1".repeat(64),null,480,time("09:00").toEpochMilli(),
            time("10:00").toEpochMilli(),445)
        fun title(clock:ConnectionClock?,hour:String="09:35"):String?{
            val ticket=train.copy(notes=notes,travelEvidence=StationSources(emptyList(),cloudVisit="2".repeat(64),
                incomingReceipt="3".repeat(64),connectionClock=clock).stored())
            val book=booked.copy(items=listOf(from,ticket))
            return book.ticketTravelCaption(ticket,time(hour))
        }
        assertEquals("原计划备注 · 交通待重核",title(null))
        assertEquals("原计划备注 · 交通待重核",title(leg,"10:00"))
        assertEquals("原计划备注 · 以当前接驳为准",title(leg))
        assertTrue(STREET_ONLY_NOTICE in title(leg.copy(streetOnly=true))!!)
        assertTrue(STREET_ONLY_NOTICE in title(leg.copy(streetOnly=true),"10:00")!!)
        assertNull(booked.ticketTravelCaption(train.copy(notes="身份证放在背包里"),time("09:35")))
        assertNull(booked.ticketTravelCaption(garden.copy(notes=notes),time("09:35")))
        val pickup=luggage.copy(notes="凭寄存凭证取回行李。15:55建议出发，最迟16:15离开。")
        val trip=booked.copy(items=listOf(pickup,train))
        assertEquals("原计划备注 · 交通待重核",trip.ticketTravelCaption(pickup,time("09:35")))
    }
}
