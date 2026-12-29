package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Offline, synthetic receipts. Never schedule an OS alarm or contact a provider. */
class AlertMatrix90Test {
    private val now=Instant.parse("2027-03-02T15:30:00Z").toEpochMilli()
    private val trip=TripEntity("t","行前核对",TripStatus.IN_PROGRESS,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d","t",1,"2027-03-02",primaryCity="厦门",sortOrder=1)
    private val park=ItemEntity("p","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"园林",
        startLocalTime="22:30",durationMinutes=30,sortOrder=0,createdAt="",updatedAt="")
    private val boat=park.copy(id="ship",title="厦门邮轮中心厦鼓码头",type=ItemType.TRANSPORT,
        subtype="ferry",boarding="厦门邮轮中心厦鼓码头",dropoff="三丘田码头",purchased=true,
        startLocalTime="23:35",approach=15,gate=20,sortOrder=1)
    private val rain=DepartureFact("weather","2027-03-02","Asia/Shanghai","夜间暴雨",2,
        city="厦门",checkedAt=now/1000,validUntil=now/1000+7200)
    private val ferry=rain.copy(kind="notice",row="remote",message="轮渡运行有变化，待确认")

    private fun book(vararg rows:ItemEntity)=Book(trip,listOf(day),rows.toList())
    private fun Book.watch(vararg facts:DepartureFact)=DepartureGrant("pln_example","key",1,"a".repeat(64),
        trip.id,departureStamp(),"b".repeat(32),now+8_000_000,state="active",facts=facts.toList(),
        stops=mapOf("remote" to boat.id),alerts=true)

    @Test fun rainBelongsToTheRemainingCityAndZoneOnly(){
        val other=park.copy(id="other",city="泉州",sortOrder=2)
        val itinerary=book(park,other)
        val grant=itinerary.watch(rain,rain.copy(city="漳州"),rain.copy(zone="Asia/Tokyo"))
        assertEquals(listOf(rain),grant.visibleFacts(itinerary,now))
        val left=book(park.copy(status=ItemStatus.COMPLETED),other)
        assertTrue(grant.visibleFacts(left,now).isEmpty())
    }

    @Test fun nextLocalDayMayStillBeInTheSameItineraryDay(){
        val later=park.copy(city="东京",timezoneId="Asia/Tokyo",dateShift=1,startLocalTime="00:45")
        val itinerary=book(later)
        val tokyo=rain.copy(city="东京",zone="Asia/Tokyo",day="2027-03-03")
        val grant=itinerary.watch(tokyo,rain)
        assertTrue(tokyo.isRisk(now))
        assertEquals(listOf(tokyo),grant.visibleFacts(itinerary,now))
        assertFalse(tokyo.copy(day="2027-03-02").isRisk(now))
        assertFalse(rain.isRisk(now+1_800_000))
    }

    @Test fun alarmEndsAtExpiryOrWhenTheFerryIsPausedStoppedOrCompleted(){
        val itinerary=book(park,boat)
        val grant=itinerary.watch(ferry)
        assertEquals(listOf(ferry),grant.visibleFacts(itinerary,now))
        assertFalse(ferry.copy(validUntil=now/1000).isRisk(now))
        assertFalse(ferry.copy(checkedAt=now/1000+1).isRisk(now))
        for(quiet in listOf(grant.command("pause"),grant.command("stop"),
            grant.copy(state="paused"),grant.copy(expires=now))){
            assertTrue(quiet.visibleFacts(itinerary,now).isEmpty())
        }
        val done=book(park,boat.copy(status=ItemStatus.COMPLETED))
        assertTrue(grant.visibleFacts(done,now).isEmpty())
        assertEquals(ferry.fingerprint(),ferry.copy(checkedAt=now/1000-1).fingerprint())
        assertNotEquals(ferry.fingerprint(),ferry.copy(level=1).fingerprint())
    }

    @Test fun aDifferentTerminalOrLocalDepartureMustRetireTheOldAlert(){
        val plane=boat.copy(title="白云机场",subtype="flight",boarding="广州白云机场T2航站楼",
            dropoff="羽田机场",service="CZ123",gate=90,city="广州")
        val itinerary=book(plane)
        val fact=ferry.copy(kind="flight",city="广州",message="航站楼变动，请向航司核对")
        val grant=itinerary.watch(fact)
        assertEquals(listOf(fact),grant.visibleFacts(itinerary,now))
        for(changed in listOf(plane.copy(boarding="广州白云机场T1航站楼"),
            plane.copy(dateShift=1),plane.copy(startLocalTime="23:55"),plane.copy(timezoneId="Asia/Tokyo"))){
            assertTrue(grant.visibleFacts(book(changed),now).isEmpty())
        }
    }

    @Test fun missingTheLastDepartureCannotMoveThePurchasedTicket(){
        val current=park.copy(status=ItemStatus.ACTIVE,arrivedAt="2027-03-02T14:30:00Z")
        val last=boat.copy(title="末班轮渡")
        val itinerary=book(current,last)
        val preview=itinerary.disruption(day.id,current.id,10,false)
        assertTrue(preview.answer,preview.changes.isEmpty())
        assertTrue(preview.answer,"还差 10 分钟" in preview.answer)
        assertEquals(last,itinerary.stop(last.id))
    }
}
