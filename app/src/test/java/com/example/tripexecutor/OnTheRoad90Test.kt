package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class OnTheRoad90Test {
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

    @Test fun countEveryLegAndStayBackFromTrainNotFromLastHotel(){
        val advice=checkNotNull(booked.departureAdvice(garden,time("09:35")))
        assertEquals("10:15",advice.latest!!.toLocalTime().toString())
        assertEquals(40L,advice.remaining)
        assertEquals(train,advice.target)
        assertEquals(3,advice.stops)
        assertEquals(-1L,booked.departureAdvice(garden,time("10:16"))!!.remaining)
        assertNull(booked.departureAdvice(garden,time("09:35").minusSeconds(86400))!!.remaining)
        val changed=booked.withChanges(booked.delayChanges(garden,35))
        assertEquals(0L,changed.departureAdvice(garden,time("10:35"))!!.remaining)
        assertEquals("10:35",changed.departureAdvice(garden,time("10:00"))!!.latest!!.toLocalTime().toString())
    }

    @Test fun missingAndStaleLegsMustNotShowAnOptimisticMargin(){
        for(row in listOf(tea.copy(approach=null),tea.copy(sourceType="ALONG"),
            tea.copy(approach=0),tea.copy(sourceType="手动｜抵达打车",extraMinutes=0))){
            val b=booked.copy(items=listOf(garden,row,luggage,train))
            val advice=b.departureAdvice(garden,time("09:35"))!!
            assertNull(advice.latest)
            assertNull(advice.remaining)
            assertTrue(advice.reason,"午餐" in advice.reason)
        }
        val oldOrigin=StationSources(emptyList(),cloudVisit="1".repeat(64))
        val start=garden.copy(travelEvidence=oldOrigin.stored())
        val stop=tea.copy(travelEvidence=StationSources(emptyList(),cloudVisit="2".repeat(64),
            incomingReceipt="3".repeat(64),connectionClock=ConnectionClock("步行","1".repeat(64),null,600,
                time("08:00").toEpochMilli(),time("09:30").toEpochMilli())).stored())
        val b=booked.copy(items=listOf(start,stop,luggage,train))
        assertNotNull(b.departureAdvice(start,time("09:29"))!!.remaining)
        assertNull(b.departureAdvice(start,time("09:30"))!!.remaining)
        assertNull(booked.copy(items=listOf(garden,tea,luggage,train.copy(gate=null)))
            .departureAdvice(garden,time("09:35"))!!.latest)
    }

    @Test fun reportTheFirstUnusableTransferAndDoNotSilentlyReplaceItWithAHotelDeadline(){
        val first=tea.copy(approach=null)
        val end=train.copy(approach=null)
        val route=booked.copy(items=listOf(garden,first,luggage,end))
        val issue=route.departureAdvice(garden,time("09:35"))!!
        assertNull(issue.latest)
        assertTrue(issue.reason,issue.reason.contains("清晖园 → 午餐"))
        val active=booked.copy(items=listOf(garden,tea,luggage.copy(type=ItemType.HOTEL),train))
        assertEquals(luggage.id,active.departureAdvice(garden,time("09:35"))!!.target.id)
        val through=active.departureAdvice(garden,time("09:35"),throughTicket=true)!!
        assertEquals(train.id,through.target.id)
        assertEquals("10:15",through.latest!!.toLocalTime().toString())
        val broken=active.copy(items=active.items.dropLast(1)+train.copy(approach=null))
        assertNull(broken.departureAdvice(garden,time("09:35"),throughTicket=true)!!.remaining)
        val slack=active.copy(items=active.items.dropLast(1)+train.copy(startLocalTime="16:00"))
        assertEquals(40L,slack.departureAdvice(garden,time("09:35"),throughTicket=true)!!.remaining)
    }

    @Test fun urgentThirdLegIsFirstAndNoEligibleConnectionIsLost(){
        fun leg(a:ItemEntity,b:ItemEntity,cause:ConnectionCause)=ChangedConnection(a,b,cause,null,45,null,false)
        val walk=leg(garden,tea,ConnectionCause.ENDPOINT)
        val changed=leg(tea,luggage,ConnectionCause.PROFILE)
        val departure=leg(luggage,train,ConnectionCause.DEPARTURE)
        val extra=leg(train,tea.copy(id="other",sourceType="手动｜抵达地铁"),ConnectionCause.TIMING)
        val queue=listOf(walk,changed,departure,extra,walk,
            changed.copy(indoor=true),departure.copy(to=train.copy(id="done",status=ItemStatus.COMPLETED)),
            departure.copy(to=train.copy(id="renewed"),planned=10,renewed=true)).routeQueue()
        assertEquals(listOf(departure,extra,walk,changed),queue)
        assertTrue(departure.needsCheck)
        assertFalse(departure.copy(renewed=true,planned=10).needsCheck)
    }

    @Test fun namedDelayNeverUsesAnUnrelatedSelection(){
        val solution=booked.local("清晖园多逛 35 分钟",null,day.id)
        assertEquals(solution.answer,1,solution.changes.size)
        val next=booked.withChanges(booked.propose(solution.changes,true))
        assertEquals("10:50",next.stop("meal")!!.startLocalTime)
        assertEquals(30,next.stop("meal")!!.durationMinutes)
        for(row in listOf(garden,luggage,train))assertEquals(row,next.stop(row.id))
        assertTrue(solution.answer,"15 分钟空档" in solution.answer && "缩短 20 分钟" in solution.answer)
        assertTrue(booked.local("清晖园多逛 35 分钟",tea.id,day.id).changes.isEmpty())
        assertTrue(booked.local("清晖园多逛 36 分钟",null,day.id).answer.contains("还差 1 分钟"))
        assertTrue(booked.local("在清晖园多游览10分钟",null,day.id).answer.contains("不变"))
    }

    @Test fun aHotelBranchIsNotASecondMuseumVisit(){
        val site=garden.copy(title="佛山市顺德区清晖园博物馆")
        val hotel=luggage.copy(type=ItemType.HOTEL,title="园林酒店(清晖园店)")
        val b=booked.copy(items=listOf(site,tea,hotel,train))
        assertEquals(site,b.namedClock("清晖园多逛 35 分钟")?.first)
        assertEquals(hotel,b.namedClock("园林酒店(清晖园店)晚了10分钟")?.first)
        assertNull(b.copy(items=b.items+site.copy(id="again",status=ItemStatus.PLANNED)).namedClock("清晖园多逛35分钟"))
    }

    @Test fun anUnroutedStreetCanKeepItsWindowButCannotSupplyOneMinuteOfSlack(){
        fun visit(i:Int)=StationSources(emptyList(),cloudVisit=i.toString().repeat(64),
            incomingReceipt=if(i==1)null else "a".repeat(64)).stored()
        val park=garden.copy(sourceType="ALONG",travelEvidence=visit(1))
        val street=tea.copy(sourceType="ALONG",travelEvidence=visit(2),approach=null,
            startLocalTime="10:10",durationMinutes=60,extraMinutes=0)
        val ridge=street.copy(id="ridge",title="栈道",type=ItemType.SIGHTSEEING,sortOrder=5,
            startLocalTime="11:20",travelEvidence=visit(3),minDurationMinutes=40)
        val bag=luggage.copy(type=ItemType.BUFFER,sortOrder=6,startLocalTime="12:30",approach=10)
        val ticket=train.copy(sortOrder=7,startLocalTime="14:10")
        val original=booked.copy(items=listOf(park,street,ridge,bag,ticket))
        val preview=original.local("清晖园多逛 35 分钟",null,day.id)
        assertTrue(preview.answer,preview.changes.isNotEmpty())
        val after=original.withChanges(original.propose(preview.changes,true))
        val a=after.stop(street.id)!!
        val b=after.stop(ridge.id)!!
        assertEquals("10:45",a.startLocalTime)
        assertEquals(10L,after.gapTo(park,a))
        assertEquals(10L,after.gapTo(a,b))
        assertNull(after.plannedApproach(a))
        assertNull(after.plannedApproach(b))
        assertEquals(85,a.durationMinutes!!+b.durationMinutes!!)
        assertEquals(bag,after.stop(bag.id))
        assertEquals(ticket,after.stop(ticket.id))
        assertNull(after.departureAdvice(park,time("09:35"))!!.latest)
        assertTrue(preview.answer,"待核" in preview.answer && "空档" !in preview.answer && "余 " !in preview.answer)
        for(row in listOf(street.copy(purchased=true),street.copy(status=ItemStatus.SKIPPED),
                street.copy(startLocalTime="10:00"),street.copy(lastEntry="10:20"))){
            val fail=original.copy(items=listOf(park,row,ridge,bag,ticket)).disruption(day.id,park.id,35,false)
            assertTrue(fail.answer,fail.changes.isEmpty())
        }
    }
}
