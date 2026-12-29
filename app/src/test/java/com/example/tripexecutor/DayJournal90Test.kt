package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import org.junit.Assert.*
import org.junit.Test

class DayJournal90Test {
    private val trip=TripEntity("t","广东",TripStatus.IN_PROGRESS,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d","t",2,date="2027-01-20",sortOrder=2)
    private val site=ItemEntity("s","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"清晖园博物馆",city="佛山市",
        startLocalTime="09:00",durationMinutes=90,status=ItemStatus.COMPLETED,sortOrder=1,
        arrivedAt="2027-01-20T01:03:00Z",actualCompletedAt="2027-01-20T02:45:00Z",actualCostMinor=1500L,
        notes="私人文字",sourceType="ALONG",travelEvidence=StationSources(emptyList(),cloudVisit="a".repeat(64)).stored(),
        createdAt="",updatedAt="")
    private fun journal(vararg rows:ItemEntity)=Book(trip,listOf(day),rows.toList()).journal(day)
    @Test fun onlyRealCheckinsAndActualMoney(){
        val record=journal(site,site.copy(id="p",title="预约票",status=ItemStatus.PLANNED,purchased=true),
            site.copy(id="x",title="放弃的车",status=ItemStatus.SKIPPED),
            site.copy(id="n",title="私密便签",type=ItemType.NOTE),
            site.copy(id="z",title="晚餐",type=ItemType.FOOD,currency="JPY",actualCostMinor=59000L,sortOrder=5,
                arrivedAt=null,actualCompletedAt=null,photoUri="content://local/photo.jpg"))
        assertEquals(2,record.visits.size)
        assertEquals(1,record.planned)
        assertEquals(1,record.skipped)
        assertEquals(1,record.actual)
        assertEquals(2,record.expenses)
        assertEquals("计划 09:00 · 到达 09:03 · 完成 10:45",record.visits.first().clock)
        assertEquals("计划 09:00",record.visits.last().clock)
        assertEquals(moneyAmount(1500L,"CNY")+" CNY",record.visits.first().paid)
        assertEquals("590 JPY",record.visits.last().paid)
        assertEquals(listOf("content://local/photo.jpg"),record.photos)
        assertFalse(Regex("预约|放弃|私密").containsMatchIn(record.suggested))
    }
    @Test fun invalidClockIsNeverGuessed(){
        assertNull(journal(site.copy(actualCompletedAt="2027-01-20T01:00:00Z")).visits.single().finish)
        assertEquals(0,journal(site.copy(arrivedAt="bad")).actual)
        assertEquals("01/21 01:00",journal(site.copy(actualCompletedAt="2027-01-20T17:00:00Z")).visits.single().finish)
        assertTrue(journal(site.copy(photoUri="https://example.org/a.jpg")).photos.isEmpty())
    }
    @Test fun onlyPublicNamesCanBeSelectedAndHtmlHasNoPersonalData(){
        val candidates=listOf("莲花酒店房号","小区花园","电话18600000000","我家花园","订单ｘ１２３","杭州车站",
            "家庭住址","booking ref","东门联系方式").mapIndexed{i,title->site.copy(id=i.toString(),title=title)}
        val private=listOf(site.copy(id="q",travelEvidence=null),site.copy(id="f",purchased=true),
            site.copy(id="r",photoUri="content://mine"),site.copy(id="e",type=ItemType.HOTEL),
            site.copy(id="a",travelEvidence=StationSources(emptyList(),cloudVisit="b".repeat(64),edited=true).stored()))
        assertTrue(journal(*(candidates+private).toTypedArray()).publicEntries().isEmpty())
        val public=journal(site).publicEntries().single()
        assertEquals(site.title,public.second.label)
        val file=html(listOf(public.second),journal=true)
        assertTrue("沿途游记" in file && site.title in file)
        assertFalse(Regex("佛山|01-20|content://|私人文字|CNY|09:03|10:45").containsMatchIn(file))
    }
}
