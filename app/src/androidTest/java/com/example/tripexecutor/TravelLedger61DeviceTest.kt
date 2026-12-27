package com.example.tripexecutor

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.tripexecutor.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TravelLedger61DeviceTest {
    private fun isolated(block:suspend (AppDao,TravelRepository)->Unit)=runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try { block(db.dao(),TravelRepository(db,db.dao())) } finally { db.close() }
    }

    @Test fun appendUsesEachStopClockAndOriginalUnit()=isolated { dao,repo->
        val id=repo.createTrip("跨区演练",timezone="Asia/Shanghai",currency="CNY")
        val plan=StructuredItinerary(timezone="Europe/Paris",currency="EUR",days=listOf(
            ParsedDay(1,city="巴黎",items=listOf(
                ParsedItem("市场",startTime="08:00",cost=1234L),
                ParsedItem("备选",alternative=true,cost=420L))),
            ParsedDay(2,city="伦敦",timezoneId="Europe/London",items=listOf(
                ParsedItem("车站",startTime="10:30",cost=1895L,currency="GBP",timezoneId="Europe/London")))))
        repo.importItinerary(plan,targetTripId=id)
        val days=dao.getDays(id).sortedBy{it.dayIndex}
        val stops=dao.getTripItems(id).associateBy{it.title}
        assertEquals("CNY",dao.getTrip(id)!!.baseCurrency)
        assertEquals("Europe/Paris",days[0].timezoneId)
        assertEquals("Europe/London",days[1].timezoneId)
        assertEquals("EUR",stops.getValue("市场").currency)
        assertEquals("GBP",stops.getValue("车站").currency)
        assertEquals(1895L,stops.getValue("车站").expectedCostMinor)
        assertNull(stops.getValue("备选").dayId)
        assertEquals("Europe/Paris",stops.getValue("备选").timezoneId)
        val old=ExchangeRateEntity(id,"EUR","CNY",7.2,"")
        repo.saveRate(old)
        val paid=stops.getValue("市场")
        dao.upsertItem(paid.copy(actualCostMinor=1350L,status=ItemStatus.COMPLETED))
        val prior=dao.getRates(id).single()
        val next=prior.copy(rate=7.3)
        assertTrue(runCatching{repo.saveRate(next)}.isFailure)
        assertEquals(prior,dao.getRates(id).single())
        repo.saveRate(next,true,prior)
        assertTrue(runCatching{repo.saveRate(prior,true,prior)}.isFailure)
        assertEquals(7.3,dao.getRates(id).single().rate,0.0)
        assertEquals(1350L,dao.getItem(paid.id)!!.actualCostMinor)
    }

    @Test fun multiMegabyteHistorySurvivesReadDeleteAndUndo()=isolated { dao,repo->
        val id=repo.createTrip("长任务演练")
        val text="【第㊿站】🚆行李路线与车站 ".repeat(81001)+"末尾"
        assertTrue(text.encodeToByteArray().size>2*1024*1024)
        val note=Notebook("local-only",id,text,1L)
        dao.writeNote(note)
        dao.saveRevision(Revision(tripId=id,assistant=true,changes=text))
        dao.saveRevision(Revision(tripId=id,assistant=false,changes="[]"))
        assertEquals(note,dao.note(note.id))
        assertEquals(note,dao.notebooks(id).single())
        assertEquals(text,dao.lastRevision(id,true)!!.changes)
        assertEquals("[]",dao.lastRevision(id,false)!!.changes)
        val original=dao.historyForTrip(id)
        assertEquals(2,original.size)
        assertEquals(text,original.first().changes)
        val removed=repo.deleteTrip(dao.getTrip(id)!!)
        assertTrue(dao.historyForTrip(id).isEmpty())
        assertNull(dao.note(note.id))
        repo.restoreTrip(removed)
        assertEquals(original,dao.historyForTrip(id))
        assertEquals(note,dao.note(note.id))
    }
}
