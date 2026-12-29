package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.RoadKey
import com.example.tripexecutor.provider.RouteResult
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class MealWindow90Test {
    private val trip = TripEntity("t", "顺德", TripStatus.IN_PROGRESS, defaultTimezoneId="Asia/Shanghai",
        budgetMinor=10_000L, createdAt="", updatedAt="")
    private val day = DayEntity("d", "t", 2, date="2027-01-10", sortOrder=2)
    private fun at(hm:String) = LocalDateTime.parse("2027-01-10T"+hm).atZone(ZoneId.of("Asia/Shanghai")).toInstant()
    private val now = at("12:05")
    private val origin = GeoPoint(22.83,113.25)
    private val other = GeoPoint(22.831,113.25)
    private val lunch = ItemEntity("meal","t","d",PoolState.SCHEDULED,ItemType.FOOD,"顺记",
        startLocalTime="12:00",durationMinutes=60,minDurationMinutes=20,sortOrder=2,
        address="华盖路1号",datum="WGS84",latitude=origin.latitude,longitude=origin.longitude,
        expectedCostMinor=4500L,openingHoursRaw="11:00-14:00、17:00-20:00",createdAt="",updatedAt="")
    private val spare = lunch.copy(id="other",title="老店",dayId=null,poolState=PoolState.TRIP_POOL,
        startLocalTime=null,durationMinutes=25,address="华盖路7号",latitude=other.latitude,expectedCostMinor=3800L)
    private val onward = lunch.copy(id="garden",title="清晖园",type=ItemType.SIGHTSEEING,
        startLocalTime="13:00",durationMinutes=45,approach=12,extraMinutes=3,sortOrder=3,expectedCostMinor=1800L)
    private val train = onward.copy(id="train",title="已购高铁",type=ItemType.TRANSPORT,subtype="rail",
        purchased=true,gate=45,approach=20,extraMinutes=5,startLocalTime="13:50",sortOrder=4)
    private fun plan(vararg rows:ItemEntity)=Book(trip,listOf(day),rows.toList())
    private val out = RoadKey(origin,other,"步行")
    private val back = RoadKey(other,origin,"步行")
    private val leg = RouteResult(listOf(origin,GeoPoint(22.8305,113.2501),other),3,120,true,
        "OSRM",now.minusSeconds(100).toEpochMilli())
    private val roads = mapOf(out to leg,back to leg.copy(points=leg.points.reversed(),durationMinutes=5))
    private fun window(b:Book=plan(lunch,spare),s:ItemEntity=lunch,time:Instant=now,
                       r:Map<RoadKey,RouteResult> = roads,queue:Int?=null) =
        checkNotNull(b.mealEstimate(s,time,r,queue))

    @Test fun onlyScheduledFoodFromTheSameSnapshotAndNeverInventAWait(){
        assertNull(plan(spare).mealEstimate(spare,now,roads))
        assertNull(plan(onward).mealEstimate(onward,now,roads))
        assertNull(plan(lunch).mealEstimate(lunch.copy(title="别家"),now,roads))
        for(status in listOf(ItemStatus.SKIPPED,ItemStatus.COMPLETED)){
            val s=lunch.copy(status=status)
            assertNull(plan(s).mealEstimate(s,now,roads))
        }
        val x=window()
        assertEquals(55,x.available)
        assertEquals(35,x.queueLimit)
        assertNull(x.afterQueue)
        assertNull(x.queueMinutes)
        assertEquals(40,window(queue=15).afterQueue)
        assertEquals(55,window(queue=0).afterQueue)
        assertEquals(0,window(queue=65).afterQueue)
        assertEquals(60,window(time=at("11:55")).available)
        assertEquals(54,window(time=now.plusSeconds(1)).available)
        assertEquals(0,window(time=at("13:01")).available)
        assertNull(window(time=now.plusSeconds(86_400)).available)
    }

    @Test fun reserveApproachStationAndEarlierDeadlineWithoutBorrowingGaps(){
        assertEquals(40,window(plan(lunch,onward)).available)
        val locked=window(plan(lunch,spare,train))
        assertEquals(35,locked.available)
        assertNull(locked.alternative)
        assertTrue(locked.constraint.contains("进站"))
        val noProof=window(plan(lunch,spare,train.copy(approach=null)))
        assertNull(noProof.available)
        assertNull(noProof.alternative)
        for(edge in listOf(train.copy(gate=null),train.copy(gate=0),
            train.copy(sourceType="手动｜抵达打车",extraMinutes=0),
            onward.copy(approach=null),onward.copy(approach=0))){
            assertNull(window(plan(lunch,spare,edge)).available)
        }
        assertNull(window(plan(lunch,spare,onward,train.copy(approach=null,startLocalTime="15:00"))).available)
        assertNull(window(plan(lunch,spare,onward,train.copy(startLocalTime="14:00"))).available)
    }

    @Test fun alternativesMustPayRoundTripAndHaveTheirOwnWait(){
        val x=window(queue=50)
        val alt=checkNotNull(x.alternative)
        assertEquals("other",alt.stop.id)
        assertEquals(3,alt.outMinutes)
        assertEquals(5,alt.backMinutes)
        assertEquals(22,alt.queueLimit)
        assertEquals(5,x.afterQueue)
        assertNull(window(time=at("12:28")).alternative)
        assertNull(window(r=roads-out).alternative)
        assertNull(window(r=roads-back).alternative)
        val second=spare.copy(id="slow",title="第二店",address="华盖路7号",expectedCostMinor=4400L)
        assertEquals("other",window(plan(lunch,second,spare)).alternative?.stop?.id)
        assertEquals("other",window(plan(lunch,spare.copy(dayId="d",poolState=PoolState.UNSCHEDULED_DAY))).alternative?.stop?.id)
        val same=spare.copy(latitude=lunch.latitude,address=lunch.address)
        assertEquals(0,window(plan(lunch,same),r=emptyMap()).alternative?.backMinutes)
        assertNull(window(plan(lunch,same.copy(address="华盖路3号")),r=emptyMap()).alternative)
    }

    @Test fun savedStreetOnlyAndStaleReceiptsNeverGuaranteeTimeAtTheTable(){
        val visit="a".repeat(64)
        val meal=lunch.copy(travelEvidence=StationSources(emptyList(),cloudVisit=visit).stored())
        val next=onward.copy(approach=null)
        val clock=ConnectionClock("步行",visit,null,600,now.minusSeconds(60).toEpochMilli(),
            now.plusSeconds(600).toEpochMilli(),600)
        fun estimate(c:ConnectionClock):MealEstimate {
            val b=plan(meal,next,spare).copy(readings=mapOf(next.id to RouteReading(meal,next,c)))
            return window(b,meal)
        }
        assertEquals(42,estimate(clock).available)
        assertNull(estimate(clock.copy(streetOnly=true)).available)
        assertNull(estimate(clock.copy(validUntil=now.toEpochMilli())).available)
        assertNull(estimate(clock.copy(fromVisit="b".repeat(64))).available)
    }

    @Test fun rejectOldDisconnectedApproximateOrIncorrectlyBoundRoads(){
        for(bad in listOf(leg.copy(checkedAt=now.minusSeconds(86_400).toEpochMilli()),
            leg.copy(checkedAt=now.plusSeconds(1).toEpochMilli()),leg.copy(checkedAt=0),
            leg.copy(startOffset=160),leg.copy(endOffset=120),leg.copy(breaks=setOf(1)),
            leg.copy(points=leg.points.reversed()),leg.copy(points=emptyList()),
            leg.copy(source="示意"),leg.copy(distanceMeters=7),leg.copy(durationMinutes=0))){
            assertNull(window(r=roads+(out to bad)).alternative)
        }
        val area=StationSources(emptyList(),areaPoint=AreaPoint(other.latitude,other.longitude,"STREET_POINT")).stored()
        for(s in listOf(spare.copy(datum="GCJ02"),spare.copy(travelEvidence=area),spare.copy(address=null),
            spare.copy(entranceNote="仅到临街侧，进店另计"),spare.copy(tripId="other"),
            spare.copy(dayId="another",poolState=PoolState.UNSCHEDULED_DAY),spare.copy(startLocalTime="12:30"))){
            assertNull(window(plan(lunch,s)).alternative)
        }
    }

    @Test fun hoursBillsLocksAndCurrencyCannotBeSilentlyChanged(){
        for(s in listOf(spare.copy(openingHoursRaw="周一休息"),spare.copy(openingHoursRaw="12:10-13:30"),
            spare.copy(openingHoursRaw="11:00-12:30"),spare.copy(lastEntry="12:07"),
            spare.copy(closingTime="12:31"),spare.copy(openingHoursRaw=null),
            spare.copy(actualCostMinor=0L),spare.copy(expectedCostMinor=5000L),spare.copy(currency="HKD"),
            spare.copy(bookingNote="已订位"),spare.copy(purchased=true),spare.copy(durationMinutes=null))){
            assertNull(window(plan(lunch,s)).alternative)
        }
        for(s in listOf(lunch.copy(actualCostMinor=0L),lunch.copy(fixedLevel=FixedLevel.HARD),
            lunch.copy(bookingNote="请确认是否已预约"),lunch.copy(purchased=true))){
            assertNull(window(plan(s,spare),s).alternative)
        }
        assertNull(window(plan(lunch,spare).copy(trip=trip.copy(budgetMinor=3200L))).alternative)
        val closed=lunch.copy(closingTime="12:25")
        assertEquals(20,window(plan(closed,spare),closed).available)
    }

    @Test fun oneEditableQuestionExcludesNotesIdentitiesAndCoordinates(){
        val secret=lunch.copy(notes="订单 999888777",bookingNote="手机 12345678901")
        val draft=mealPrompt(plan(secret),secret,window(plan(secret),secret,queue=17))
        for(key in listOf("999888777","12345678901","22.83","113.25"))assertFalse(key in draft)
        assertTrue("17 分钟" in draft)
        assertTrue("顺记" in draft)
        assertTrue("最多" in mealPrompt())
        assertTrue("不改" in draft)
    }
}
