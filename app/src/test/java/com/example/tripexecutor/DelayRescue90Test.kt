package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import org.junit.Assert.*
import org.junit.Test

class DelayRescue90Test {
    private val trip=TripEntity("t","回程",TripStatus.IN_PROGRESS,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d","t",1,date="2027-01-10",sortOrder=1)
    private val park=ItemEntity("p","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"园林",
        startLocalTime="09:00",durationMinutes=60,sortOrder=1,status=ItemStatus.ACTIVE,createdAt="",updatedAt="")
    private val shop=park.copy(id="s",sortOrder=2,title="步行街",type=ItemType.SHOPPING,
        startLocalTime="10:30",durationMinutes=50,minDurationMinutes=30,approach=10,extraMinutes=5,
        status=ItemStatus.PLANNED,priority=Priority.OPTIONAL)
    private val train=park.copy(id="t",sortOrder=4,title="返程",type=ItemType.TRANSIT,boarding="广州南站",
        startLocalTime="12:25",durationMinutes=30,approach=20,gate=45,extraMinutes=0,
        purchased=true,status=ItemStatus.PLANNED)
    private val original=Book(trip,listOf(day),listOf(park,shop,train))
    private fun Book.later(delay:Int)=disruption(day.id,park.id,delay,false)

    @Test fun aDifferentDoorIsOnlyAnUnconfirmedTargetAfterEverySafeCut(){
        val result=original.later(50)
        assertTrue(result.answer,result.changes.isEmpty() && "还差 15 分钟" in result.answer)
        assertTrue(result.answer,"步行街 → 广州南站" in result.answer && "最多 5 分钟" in result.answer)
        assertTrue(result.answer,"待核" in result.answer && "余量" !in result.answer)
        assertEquals(result,original.local("晚了50分钟",park.id,day.id))
        assertEquals(train,original.stop(train.id))
    }

    @Test fun directWindowDeductsStationLeadAndNeverInventsANewRoute(){
        val result=original.later(60)
        assertTrue(result.answer,result.changes.isEmpty() && "还差 25 分钟" in result.answer)
        assertTrue(result.answer,"步行街" in result.answer && "待安排" in result.answer)
        assertTrue(result.answer,"园林 → 广州南站" in result.answer && "最多 40 分钟" in result.answer && "待核" in result.answer)
        val bags=train.copy(extraMinutes=10,startLocalTime="12:35")
        val linked=original.copy(items=listOf(park,shop,bags))
        assertTrue("最多 40 分钟" in linked.later(60).answer)
        val late=original.later(110)
        assertTrue(late.answer,late.changes.isEmpty() && "待安排" !in late.answer && "还差" in late.answer)
    }

    @Test fun tryAdjacentVisitsBeforeGivingUpAnOptionalStop(){
        val a=shop.copy(startLocalTime="10:20",durationMinutes=20,minDurationMinutes=20,extraMinutes=0,approach=20)
        val b=a.copy(id="b",title="江边",startLocalTime="11:00",sortOrder=3,priority=Priority.PREFER)
        val both=original.copy(items=listOf(park,a,b,train))
        val plan=both.later(30)
        assertTrue(plan.answer,plan.changes.isEmpty() && "还差 30 分钟" in plan.answer)
        assertTrue(plan.answer,"对调" in plan.answer && "3 段" in plan.answer && "最多 30 分钟" in plan.answer && "待核" in plan.answer)
        val entry=both.copy(items=listOf(park,a.copy(lastEntry="10:20"),b,train)).later(30)
        assertFalse(entry.answer,"对调" in entry.answer)
    }

    @Test fun neverOfferToRemoveMealsBookingsFactualRecordsOrBags(){
        for(s in listOf(shop.copy(type=ItemType.FOOD),shop.copy(title="退房后寄存行李"),
            shop.copy(bookingNote="需预约，未预约成功"),shop.copy(priority=Priority.MUST_GO),
            shop.copy(type=ItemType.HOTEL),shop.copy(actualCostMinor=1200),shop.copy(title="午休"),
            shop.copy(purchased=true),shop.copy(fixedLevel=FixedLevel.HARD),shop.copy(arrivedAt="2027-01-10T01:00:00Z"))){
            val result=original.copy(items=listOf(park,s,train)).later(60)
            assertTrue(result.answer,result.changes.isEmpty() && "待安排" !in result.answer)
        }
    }

    @Test fun preserveWorkingPlanWhenAChangeIsNotNeededOrRouteIsUnknown(){
        assertTrue(original.later(10).changes.isEmpty())
        assertTrue(original.later(35).changes.isNotEmpty())
        assertTrue("最多" !in original.later(35).answer)
        val blind=original.copy(items=listOf(park,shop,train.copy(approach=null))).later(50)
        assertTrue(blind.answer,blind.changes.isEmpty() && "路程未核实" in blind.answer && "最多" !in blind.answer)
    }
}
