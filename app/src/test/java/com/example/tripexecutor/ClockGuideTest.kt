package com.example.tripexecutor

import com.example.tripexecutor.domain.*
import com.example.tripexecutor.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class ClockGuideTest {
    @Test fun theatreStaysIndoorsInCoastalRegions(){
        for(title in listOf("闽南木偶剧场","海湾剧院","沙坡尾音乐厅")){
            assertEquals(com.example.tripexecutor.ui.Scene.MUSEUM,
                com.example.tripexecutor.ui.scene(title,ItemType.ACTIVITY,"厦门"))
        }
    }
    private val day=DayEntity("d","t",1,date="2027-01-10",sortOrder=1)
    private val trip=TripEntity("t","旅行",TripStatus.DRAFT,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val a=ItemEntity("a","t","d",PoolState.SCHEDULED,ItemType.FOOD,"午饭",startLocalTime="12:45",durationMinutes=35,sortOrder=1,createdAt="",updatedAt="")
    private val mid=a.copy(id="b",startLocalTime="13:35",durationMinutes=30,sortOrder=2)
    private val z=a.copy(id="c",type=ItemType.TRANSIT,startLocalTime="15:00",approach=35,gate=15,sortOrder=3)
    private fun at(value:String)=LocalDateTime.parse(value).atZone(ZoneId.of("Asia/Shanghai")).toInstant()
    @Test fun distinguishPreviewFromConstraints(){
        assertFalse("下雨换成展馆，不要改开始时间、不要新增，晚班车别动。".previewOnly())
        assertFalse("换个室内的，晚上的火车别动".previewOnly())
        assertTrue("换成展馆，先给我看方案，别动原计划".previewOnly())
        assertTrue("车票别动，其他只看方案".previewOnly())
        assertTrue("先不要改".previewOnly())
    }
    @Test fun replaceMustNotNavigateToOldAddress(){
        val original=a.copy(address="旧店",photoUri="content://old",notes="原备注")
        val b=Book(trip,listOf(day),listOf(original))
        val changed=b.withChanges(b.propose(listOf(Op("stop","a",mapOf("title" to "新店"))),true,"这家换成新店")).stop("a")!!
        assertEquals("新店",changed.destination())
        assertNull(changed.photoUri)
        assertTrue(changed.notes!!.contains("原备注"))
    }
    @Test fun browsingNeverUsesToday(){
        val b=Book(trip,listOf(day),listOf(a,mid,z))
        val g=b.guide(a,z,at("2027-01-09T09:55"))!!
        assertFalse(g.live)
        val c=g.margin!!
        assertEquals("14:10",g.clock(c.leave))
        assertEquals("14:40",g.clock(c.arrival))
        assertEquals(5L,c.slack)
        assertEquals(15L,b.gapTo(a,mid))
    }
    @Test fun activeOnlyAndUnknown(){
        val s=a.copy(status=ItemStatus.ACTIVE)
        val b=Book(trip,listOf(day),listOf(s,mid,z))
        val now=at("2027-01-10T14:20")
        assertTrue(b.guide(s,z,now)!!.live)
        assertEquals(15L,b.guide(s,z,at("2027-01-10T13:55"))!!.margin!!.slack)
        val g=b.guide(s,z,now)!!
        assertEquals(-10L,g.margin!!.slack)
        assertEquals("14:55",g.clock(g.margin!!.arrival))
        assertFalse(b.guide(mid,z,now)!!.live)
        assertNull(b.guide(s,z.copy(approach=null),now)!!.margin)
        assertNull(b.copy(days=listOf(day.copy(date=null))).guide(s,z,now))
    }
}
