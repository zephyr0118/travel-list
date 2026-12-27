package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.ui.savedPlace
import org.junit.Assert.*
import org.junit.Test

class ItineraryRowTest {
    private val day=DayEntity("d","t",3,primaryCity="演练市",sortOrder=3)
    private val ticket=ParsedItem("夜行车",type=ItemType.TRANSIT,startTime="23:40",endTime="01:25",
        boarding="甲站",dropoff="乙站",locked=true,service="演练班次",gate=20,approach=45,
        placeHints=listOf("东门","东门"))
    private fun row(item:ParsedItem)=item.itineraryRow("id","t",day,1,"stamp","ALONG")

    @Test fun preserveArrivalAndCalculateAcrossMidnight() {
        val s=row(ticket)
        assertEquals("01:25",s.endLocalTime)
        assertEquals("次日 01:25",s.finishLabel())
        assertEquals(105,s.durationMinutes)
        assertEquals("演练市",s.city)
        assertEquals("甲站",s.boarding)
        assertEquals("乙站",s.dropoff)
        assertEquals(45,s.approach)
        assertEquals(FixedLevel.HARD,s.fixedLevel)
        assertNotEquals(true,s.purchased)
    }

    @Test fun noInventedDurationForUnspecifiedOrAlternativeClocks() {
        val s=row(ticket.copy(alternative=true))
        assertNull(s.startLocalTime)
        assertNull(s.endLocalTime)
        assertNull(s.durationMinutes)
        assertNull(s.dayId)
        assertEquals(PoolState.TRIP_POOL,s.poolState)
        assertNull(row(ticket.copy(startTime=null)).durationMinutes)
        assertNull(row(ticket.copy(endTime="23:40")).durationMinutes)
        assertEquals(70,row(ticket.copy(endTime=null,durationMinutes=70)).durationMinutes)
    }

    @Test fun multipleBranchesDoNotShareABookmark() {
        val first=row(ParsedItem("演练分店",address="甲路 8 号"))
        val saved=PlaceEntity("p",first.title,city=day.primaryCity,address="甲路 8 号",createdAt="",updatedAt="")
        assertEquals(saved,first.savedPlace(listOf(saved),day.primaryCity))
        assertNull(first.copy(address="乙路 9 号").savedPlace(listOf(saved),day.primaryCity))
        assertNull(first.savedPlace(listOf(saved),"另一市"))
    }
}
