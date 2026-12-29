package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.pacing
import java.time.ZoneId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class Reader90Test {
    @Test fun onlyTheExactUncitedFirstTripHeadingGetsSmaller() {
        val title="南京两日慢游·钟山陵道与朝天宫"
        val heading="南京两日慢游｜钟山陵道与朝天宫"
        val article="# $heading\n\n两晚住在同一家酒店。\n\n## 次日\n\n闭馆日调整。"
        val blocks=article.cloudGuide(emptyList())
        val saved=blocks.toList()
        assertTrue(blocks.compactTripTitle(title))
        assertEquals(saved,blocks)
        assertEquals(heading,blocks.first().text?.plain)
        assertEquals("次日",blocks[2].text?.plain)
        assertFalse(blocks.compactTripTitle(null))
        assertFalse(blocks.take(1).compactTripTitle(title))
        assertFalse(("#"+article).cloudGuide(emptyList()).compactTripTitle(title))
        assertFalse(("导语\n\n"+article).cloudGuide(emptyList()).compactTripTitle(title))
        assertFalse(article.replace(heading,"$heading · 周一闭馆").cloudGuide(emptyList()).compactTripTitle(title))
        assertFalse("# 1｜2 号口\n\n正文".cloudGuide(emptyList()).compactTripTitle("12 号口"))
        val cited=article.replace(heading,"$heading[1]").cloudGuide(listOf(CloudSource("景区","https://example.org")))
        assertEquals(listOf(0),cited.first().links)
        assertFalse(cited.compactTripTitle(title))
    }

    @Test fun aRealConnectionWarningLeadsWithoutHidingOtherNotes() {
        val place="未自动落点，请核对同名地点 甲园、乙园"
        val ticket="北京首都机场 T3 07:10 固定出发，路上时间未核实。请核对接驳，提前到站。"
        val night="第2天到大良为夜间接驳，班次未核实，出发前查首末班并备好替代交通。"
        val normal="出发前再次确认开放日。"
        val notes=listOf(place,normal,night,ticket,ticket).guideNotices()
        assertEquals(ticket,notes.lead)
        assertEquals(listOf(place,normal,night),notes.more)
        assertEquals(night,notes.more.guideNotices().lead)
        assertEquals(place,listOf(place,normal).guideNotices().lead)
        assertNull(listOf(normal,"请核对是否已购票").guideNotices().lead)
    }

    private fun weather(place:String,from:Long,until:Long)=WeatherSnapshot(
        place,ZoneId.of("Asia/Shanghai"),from,until,listOf("12/30 晴"),
        emptyList(),listOf("和风天气","https://www.qweather.com/"),false
    )

    @Test fun anExpiredCityDoesNotHideALiveForecastOrPromoteAFutureOne() {
        val old=weather("南京",100,200)
        val live=weather("苏州",200,300)
        val future=weather("杭州",301,400)
        val view=listOf(old,live,future).guideWeather(200)
        assertSame(live,view.first)
        assertEquals(1,view.currentDays)
        assertEquals(2,view.outsideWindow)
        assertNull(listOf(old,live,future).guideWeather(300).first)
        assertEquals("https://www.qweather.com/",old.credits.weatherAttributionLink())
        assertNull((old.credits+"地方气象部门").weatherAttributionLink())
    }

    @Test fun warningTtlIsIndependentIncludingTheExactExpiryBoundary() {
        val old=weather("南京",100,200).copy(warningsFrom=201,
            warnings=listOf("大风预警" to 250L,"低温预警" to null))
        val rows=listOf(old,old)
        assertTrue(rows.guideWeather(200).alerts.isEmpty())
        assertEquals(listOf("南京 · 大风预警","南京 · 低温预警"),rows.guideWeather(201).alerts)
        assertEquals(listOf("南京 · 低温预警"),rows.guideWeather(250).alerts)
        assertTrue(rows.guideWeather(1101).alerts.isEmpty())
        assertTrue(listOf(old.copy(until=3000)).guideWeather(1101).alerts.isEmpty())
    }

    private val day=DayEntity("d","t",1,primaryCity="佛山市",sortOrder=1)
    private val names=listOf("澄漪亭","碧溪草堂","六角亭","船厅","惜阴书屋与真砚斋","竹苑","归寄庐与小蓬瀛","沐英涧")
    private val info=VisitNotes("佛山市顺德区清晖园博物馆",day.primaryCity,null,
        tips=names.map{VisitTip(it,"观察窗景和倒影")})
    private fun saved(visit:VisitNotes=info)=ParsedItem(visit.station,startTime="12:30",
        durationMinutes=65,onSite=visit).itineraryRow("s","t",day,1,"","ALONG")

    @Test fun followUsesTheOriginalEightUntimedNamesWithoutSavingStepsOrLegs() {
        val row=saved()
        val steps=row.beats().ifEmpty{row.pacing(day)}
        assertEquals(names,steps.map{it.action.substringBefore(" · ")})
        assertTrue(steps.all{it.time.isEmpty() && it.origin.startsWith("AI 看点建议")})
        assertEquals(steps,row.copy(startLocalTime="13:05",durationMinutes=30).pacing(day))
        assertTrue(row.beats().isEmpty())
        assertNull(row.editedSteps)
        assertNull(row.latitude)
        assertNull(row.approach)
        assertNull(row.stationSources()?.incomingReceipt)
    }

    @Test fun sameStationChecksAndStoredEditsTakePrecedenceEvenWhenEmpty() {
        val row=saved()
        val proof=requireNotNull(row.stationSources())
        val timed=listOf(Beat("own","12:35","听讲解","手动编辑"))
        val edited=row.copy(editedSteps=Json.encodeToString(timed))
        assertEquals(timed,edited.beats().ifEmpty{edited.pacing(day)})
        for(other in listOf(edited,row.copy(editedSteps="[]"),row.copy(sourceVisit="{}"),
            row.copy(title="另一家博物馆"),row.copy(city="苏州"),row.copy(address="新址"),
            row.copy(type=ItemType.HOTEL),row.copy(sourceType="手动落点"),
            row.copy(travelEvidence=proof.copy(edited=true).stored()),
            row.copy(travelEvidence=proof.copy(restored=true).stored()),
            row.copy(travelEvidence=proof.copy(pendingName=row.title,pendingCity=row.city).stored()),
            row.copy(latitude=22.8,longitude=113.2,datum="WGS84",
                travelEvidence=proof.copy(areaPoint=AreaPoint(22.8,113.2,"STREET_POINT")).stored()))) {
            assertFalse(other.title,other.pacing(day).any{it.origin.startsWith("AI 看点建议")})
        }
    }

    @Test fun untimedStepsDoNotRepeatDirectionsOrSuggestAnInventedClock() {
        val tips=listOf(VisitTip("澄漪亭","建议停留15分钟"),VisitTip("碧溪草堂","按导航前往"))
        val rows=saved(info.copy(tips=tips)).pacing(day)
        assertEquals(tips.map{it.name},rows.map{it.action})
        assertTrue(rows.all{it.time.isEmpty()})
    }
}
