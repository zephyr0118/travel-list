package com.example.tripexecutor

import com.example.tripexecutor.ui.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import org.junit.Assert.*
import org.junit.Test

class AlbumTest {
    @Test fun separateThemesAndStableDays() {
        assertEquals(Scene.BAY,coverScene("海口和万宁三天"))
        assertNotEquals(coverScene("河南 · 郑州 开封 登封"),coverScene("太原周末"))
        assertNotEquals(Scene.BAY,coverScene("古都周末"))
        assertEquals(Scene.ROOM,scene("今晚入住",ItemType.HOTEL))
        val t=TripEntity("x","海岛",TripStatus.DRAFT,createdAt="",updatedAt="")
        val days=(1..3).map{dayArt(t,DayEntity("day","x",it,sortOrder=it),emptyList())}
        assertEquals(3,days.distinct().size)
        assertEquals(days.last(),dayArt(t,DayEntity("day","x",3,sortOrder=3),emptyList()))
    }
    @Test fun offlineReplacementClearsPointAndKeepsTicket() {
        val sample=JourneyTest().b
        val book=sample.copy(items=sample.items.map{if(it.id=="午餐")it.copy(latitude=19.0,longitude=110.0,datum="GCJ-02") else it})
        val ops=book.local("这个换成室内陶艺馆","午餐","day").changes
        val next=book.withChanges(book.propose(ops,true,scope=setOf("午餐")))
        assertEquals("室内陶艺馆",next.stop("午餐")!!.title)
        assertNull(next.stop("午餐")!!.latitude)
        assertEquals(book.stop("车票"),next.stop("车票"))
        assertTrue(book.local("这个换成室内的","午餐","day").changes.isEmpty())
    }
    @Test fun doNotEmbedUntrustedMetadata() {
        assertFalse(html(emptyList(),"x\" onerror=\"bad").contains("<img"))
        val result=html(listOf(ShareLine(1,"12:30","<style>")),"QUJD")
        assertTrue("data:image/jpeg;base64,QUJD" in result)
        assertTrue("&lt;style&gt;" in result)
    }
}
