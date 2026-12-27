package com.example.tripexecutor

import com.example.tripexecutor.data.DepartureDay
import com.example.tripexecutor.platform.*
import com.example.tripexecutor.provider.ForecastResult
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.junit.Assert.*
import org.junit.Test

class DepartureWeatherTest {
    private val now=Instant.parse("2030-05-05T16:50:00Z")
    private val t=ForecastTarget("上海",LocalDate.parse("2030-05-06"),"Asia/Shanghai")
    private val first=ForecastResult("",false,now.toEpochMilli(),t.date,t.city,35,20.0,30.0,t.zone)
    private val earlier=now.minus(6,ChronoUnit.HOURS)
    private val before=first.copy(recorded=earlier.toEpochMilli())

    @Test fun datesUseDestinationCalendarAcrossMidnight() {
        val days=listOf("上海","上海市","巴黎","演练私人地址").flatMap{city->
            listOf("2030-05-04","2030-05-05","2030-05-06","2030-05-07","2030-05-08","2030-05-09","明天")
                .map{day->DepartureDay(city,day)}
        }
        val selected=forecastTargets(days,now){ city->
            when(city){
                "上海","上海市" -> "上海" to t.zone
                "巴黎" -> city to "Europe/Paris"
                else -> null
            }
        }
        assertEquals(listOf(6,7,8),selected.filter{it.city==t.city}.map{it.date.dayOfMonth})
        assertEquals(listOf(5,6,7),selected.filter{it.city=="巴黎"}.map{it.date.dayOfMonth})
        assertEquals(6,selected.size)
        assertTrue(forecastTargets(days,now){it to "invalid"}.isEmpty())
    }

    @Test fun onlyNewerSourceChangesRiskAndCacheReusePreservesOriginalTime() {
        val previous=t.verified(before,earlier,null)!!
        assertFalse(previous.needsDecision)
        val wet=first.copy(rainProbability=72)
        val changed=t.verified(wet,now,previous)!!
        assertTrue(changed.needsDecision)
        assertTrue(changed.increasedRisk)
        assertEquals(changed,t.verified(wet.copy(cached=true),now.plusSeconds(900),changed))
        assertFalse(changed.current(now.plus(12,ChronoUnit.HOURS)))
        assertFalse(changed.current(now.minusSeconds(1)))
        assertTrue(t.verified(first.copy(highCelsius=35.0),now,null)!!.needsDecision)
        assertTrue(t.verified(first.copy(lowCelsius=-2.0),now,null)!!.needsDecision)
    }

    @Test fun neverTransferWarningAcrossDaysOrDropEvidenceOfMissingFields() {
        val previous=t.verified(before,earlier,null)!!
        val different=t.copy(date=t.date.plusDays(1))
        val next=different.verified(first.copy(date=different.date,rainProbability=84),now,previous)!!
        assertNull(next.previousRain)
        assertFalse(next.increasedRisk)
        listOf(before,first.copy(recorded=now.toEpochMilli()+1),first.copy(zoneId="Europe/Paris"),first.copy(city="上海周边"),
            first.copy(date=different.date),first.copy(lowCelsius=Double.NaN),first.copy(rainProbability=101),
            first.copy(lowCelsius=40.0),first.copy(highCelsius=null),ForecastResult("晴",true)
        ).forEach { assertNull(t.verified(it,now,null)) }
    }

    @Test fun yesterdayExpiresEvenBeforeTwelveHours() {
        val midnight=Instant.parse("2030-05-06T16:00:00Z")
        val a=t.verified(first.copy(recorded=midnight.minusSeconds(1).toEpochMilli()),midnight.minusSeconds(1),null)!!
        assertFalse(a.current(midnight))
    }
}
