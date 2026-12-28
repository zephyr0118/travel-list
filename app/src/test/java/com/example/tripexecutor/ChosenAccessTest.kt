package com.example.tripexecutor.provider

import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.PoolState
import org.junit.Assert.*
import org.junit.Test

class ChosenAccessTest {
    private val center = GeoPoint(32.0,118.0)
    private val other = GeoPoint(32.01,118.0)
    private val from = ItemEntity("a","trip","day",PoolState.SCHEDULED,ItemType.SIGHTSEEING,
        "公园",sortOrder=0, createdAt="",updatedAt="")
    private val to = from.copy(id="b",title="展馆")
    private fun pin(id:String,title:String,kind:String="gate",lat:Double=32.005) =
        RoadAccess(id,GeoPoint(lat,118.0),title,"",500,0,true,kind)

    @Test fun mainGateOrCorrectDirectionWinsOverClosest() {
        val north=pin("n","北门",lat=32.009)
        val main=pin("m","正门",lat=32.001)
        val leave=pin("e","北出口","exit")
        val pins=listOf(north,leave,main)
        assertEquals(main.copy(automatic=true),recommendedAccess(pins,false,other,"公园"))
        assertEquals(leave.copy(automatic=true),recommendedAccess(pins,true,other,"公园"))
        assertEquals(north.copy(automatic=true),recommendedAccess(pins,false,other,"公园","公园北门"))
        assertNull(recommendedAccess(pins,true,other,"公园","东门"))
        assertNull(recommendedAccess(pins+pin("n2","北门"),false,other,"公园","北门"))
    }

    @Test fun rejectsUnlinkedRestrictedWrongWayOrIdenticalPoints() {
        val candidates=listOf(pin("a","正门").copy(linked=false),pin("b","员工专用门"),
            pin("c","公园东站","bus_stop"),pin("d","北门",lat=other.latitude),
            pin("e","团体门"),pin("f","东门",lat=Double.NaN))
        assertNull(recommendedAccess(candidates+pin("x","南出口"),false,other,"公园"))
        assertNull(recommendedAccess(candidates+pin("i","南入口","entrance"),true,other,"公园"))
        val visitor=pin("v","游客中心","visitor")
        assertEquals(visitor.copy(automatic=true),recommendedAccess(candidates+visitor,true,other,"公园"))
        assertEquals("y",recommendedAccess(candidates+pin("y","东出入口"),false,other,"公园")?.ref)
    }

    @Test fun preferencesAreScopedToBothEndpointsButSurviveTimingChanges() {
        fun key(a:ItemEntity=from,b:ItemEntity=to,start:Boolean=true,end:GeoPoint=other) =
            ChosenAccess.key(a,b,start,center,end,"南京")
        val saved=requireNotNull(key())
        assertEquals(64,saved.length)
        assertEquals(saved,key(b=to.copy(approach=22,startLocalTime="08:00")))
        assertNotEquals(saved,key(start=false))
        assertNotEquals(saved,key(to,from))
        assertNotEquals(saved,key(b=to.copy(id="next")))
        assertNotEquals(saved,key(a=from.copy(title="古城")))
        assertNotEquals(saved,key(end=GeoPoint(32.04,118.0)))
        assertNull(key(b=to.copy(dayId="next")))
        assertNull(key(b=to.copy(tripId="other")))
        assertNull(key(from.copy(tripId="preview"),to.copy(tripId="preview")))
        val door=pin("n","北门")
        assertNotEquals(ChosenAccess.signature(door),ChosenAccess.signature(door.copy(point=center)))
        assertNotEquals(ChosenAccess.signature(door),ChosenAccess.signature(door.copy(ref="different")))
    }
}
