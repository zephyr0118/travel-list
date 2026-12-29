package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.platform.reminderSlot
import com.example.tripexecutor.ui.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Pure notification decisions. No Android alarm, device permission, server or provider. */
class NoticeSafety90Test {
    private fun utc(text:String)=Instant.parse(text).toEpochMilli()
    private val day=DayEntity("d","t",1,date="2027-03-02",timezoneId="Asia/Shanghai",sortOrder=1)
    private val plane=ItemEntity("plane","t","d",PoolState.SCHEDULED,ItemType.TRANSIT,"返程航班",
        subtype="flight",purchased=true,boarding="东京机场 T2",dropoff="上海机场",service="AB123",
        startLocalTime="00:05",timezoneId="Asia/Tokyo",dateShift=1,durationMinutes=90,gate=90,
        approach=45,extraMinutes=30,reminderEnabled=true,reminderMinutesBefore=10,
        sortOrder=1,createdAt="",updatedAt="")

    @Test fun manualLeadIsNotAnInstructionToDepartOrAnEstimateOfSlack(){
        val slot=plane.reminderSlot(day)
        assertEquals(utc("2027-03-02T14:55:00Z"),slot.trigger)
        assertEquals(utc("2027-03-02T15:05:00Z"),slot.start)
        assertTrue(slot.localStart,slot.localStart.contains("03/03 00:05"))
        fun title(at:Long)=slot.notice(slot.trigger,slot.binding,at,true)
        assertNull(title(slot.trigger-1))
        assertEquals("行程提醒",title(slot.trigger))
        assertEquals("行程提醒",title(slot.start-1))
        assertEquals("已到计划时间",title(slot.start))
        assertEquals("已到计划时间",title(slot.start+59_000))
        assertNull(title(slot.end))
        val exact=plane.copy(reminderMinutesBefore=0).reminderSlot(day)
        assertEquals(exact.start,exact.trigger)
        assertEquals("已到计划时间",exact.notice(exact.trigger,exact.binding,exact.start,true))
        assertEquals(slot.trigger,plane.copy(gate=120,extraMinutes=45,approach=null).reminderSlot(day).trigger)
    }

    @Test fun alarmFromAnUndoneChangeCannotSurviveEvenWhenItsTriggerMatches(){
        val restored=plane.reminderSlot(day)
        val changes=listOf(
            plane.copy(startLocalTime="00:15",reminderMinutesBefore=20),
            plane.copy(boarding="东京机场 T1"),plane.copy(title="临时航班"),
            plane.copy(timezoneId="Asia/Shanghai",dateShift=0,startLocalTime="23:05"))
        for(changed in changes){
            val old=changed.reminderSlot(day)
            assertEquals(old.trigger,restored.trigger)
            assertNotEquals(old.binding,restored.binding)
            assertNull(restored.notice(old.trigger,old.binding,old.trigger,true))
        }
        assertEquals(restored.binding,plane.copy(notes="随手记",updatedAt="later").reminderSlot(day).binding)
        assertNull(restored.notice(restored.trigger,null,restored.trigger,true))
        assertNull(restored.notice(restored.trigger-1,restored.binding,restored.trigger,true))
        assertNull(restored.notice(restored.trigger,restored.binding,restored.trigger,false))
    }

    @Test fun reminderAcrossSpringTransitionSubtractsRealElapsedMinutes(){
        val spring=day.copy(date="2027-03-14",timezoneId="America/New_York")
        val flight=plane.copy(timezoneId=null,dateShift=null,startLocalTime="03:15",reminderMinutesBefore=30)
        val slot=flight.reminderSlot(spring)
        assertEquals(utc("2027-03-14T07:15:00Z"),slot.start)
        assertEquals(utc("2027-03-14T06:45:00Z"),slot.trigger)
        assertThrows(IllegalArgumentException::class.java){
            flight.copy(startLocalTime="02:15").reminderSlot(spring)
        }
    }

    @Test fun aLateRiskReplyCannotNotifyAfterPauseOrRevocation(){
        val g=DepartureGrant("remote","key",1,"digest","trip","revision","grant",Long.MAX_VALUE,
            state="active",alerts=true,consent="7/3")
        fun permitted(grant:DepartureGrant=g,settings:CloudOptions=CloudOptions(),authorized:Boolean=true,
            consent:String="7/3",enabled:Boolean=true,pausing:Boolean=false,notification:Boolean=true)=
            grant.permitsRiskNotice(settings,authorized,consent,enabled,pausing,notification)
        assertTrue(permitted())
        assertTrue(permitted(grant=g.copy(state="done")))
        for(stopped in listOf(g.command("stop"),g.command("pause"),g.copy(state="paused"),g.copy(alerts=false)))
            assertFalse(permitted(stopped))
        for(off in listOf(CloudOptions(revoking=true),CloudOptions(revoked=true),CloudOptions(localOnly=true)))
            assertFalse(permitted(settings=off))
        assertFalse(permitted(authorized=false))
        assertFalse(permitted(consent="8/3"))
        assertFalse(permitted(consent="7/4"))
        assertFalse(permitted(enabled=false))
        assertFalse(permitted(pausing=true))
        assertFalse(permitted(notification=false))
    }

    @Test fun riskStopsAtEarliestOfLocalDayEvidenceAndGrantExpiry(){
        val now=utc("2027-03-02T14:58:00Z")
        val until=utc("2027-03-02T18:00:00Z")
        val rain=DepartureFact("weather","2027-03-02","Asia/Tokyo","暴雨",2,city="东京",
            checkedAt=now/1000,validUntil=until/1000)
        val midnight=utc("2027-03-02T15:00:00Z")
        assertEquals(midnight,rain.riskNoticeUntil(now,until))
        assertEquals(now+1_000L,rain.riskNoticeUntil(now,now+1_000L))
        assertEquals(now+2_000L,rain.copy(validUntil=now/1000+2).riskNoticeUntil(now,until))
        assertNull(rain.riskNoticeUntil(midnight,until))
        assertNull(rain.riskNoticeUntil(now,now))
        assertNull(rain.copy(level=1).riskNoticeUntil(now,until))
        assertNull(rain.copy(validUntil=Long.MAX_VALUE).riskNoticeUntil(now,until))
        assertNull(rain.copy(zone="Bad/Zone").riskNoticeUntil(now,until))
        val spring=utc("2027-03-14T05:00:00Z")
        val tomorrow=utc("2027-03-15T04:00:00Z")
        assertEquals(tomorrow,rain.copy(zone="America/New_York",day="2027-03-14",
            checkedAt=spring/1000,validUntil=tomorrow/1000+7200).riskNoticeUntil(spring,tomorrow+7200_000L))
    }
}
