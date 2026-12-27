package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.Site
import com.example.tripexecutor.provider.accessPoints
import org.junit.Assert.*
import org.junit.Test

class Journey61Test {
    private val t=TripEntity("trip","周末",TripStatus.DRAFT,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val d=DayEntity("d","trip",1,sortOrder=1)
    private fun place(id:String,n:Int,time:String)=ItemEntity(id,t.id,d.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,id,
        sortOrder=n*1000,createdAt="",updatedAt="",startLocalTime=time,durationMinutes=45,city="洛阳")
    private val a=place("a",1,"10:00")
    private val b=place("b",2,"12:55").copy(approach=12,sourceType="ALONG｜抵达步行 OSRM")
    private val c=place("c",3,"15:00").copy(approach=20,gate=10,extraMinutes=5)
    private val book=Book(t,listOf(d),listOf(a,b,c))

    @Test fun distinguishGapTravelAndReservation() {
        val v=book.connectionView(a,b.copy(approach=null,sourceType=null))
        assertEquals(130L,v.gap)
        assertNull(v.slack)
        assertTrue(v.caption.contains("可用间隔"))
        assertEquals(45L,book.connectionView(b,c).slack)
        val short=book.connectionView(b,c.copy(startLocalTime="13:54"))
        assertTrue(short.conflict)
        assertEquals(-21L,short.slack)
        assertEquals(10L,book.gapTo(a.copy(startLocalTime="23:30"),b.copy(startLocalTime="00:25",dateShift=1)))
    }
    @Test fun adjacentConnectionInvalidatedWhenReplacingPlace() {
        val change=book.propose(listOf(Op("stop","b",mapOf("title" to "新地点"))),true)
        assertEquals(setOf("b","c"),change.map{it.id}.toSet())
        assertTrue(change.all{it.clearsLeg()})
        val next=book.withChanges(change)
        assertNull(next.stop("c")!!.approach)
        assertNull(next.stop("b")!!.approach)
        assertEquals(10,next.stop("c")!!.gate)
        assertEquals("ALONG",next.stop("b")!!.sourceType)
        val memo=book.propose(listOf(Op("stop","b",mapOf("notes" to "先看展厅"))),true)
        assertEquals(1,memo.size)
        assertEquals(20,book.withChanges(memo).stop("c")!!.approach)
    }
    @Test fun preserveFactsAtCommitEvenIfAProposalDescribesThem() {
        val completed=book.propose(listOf(Op("stop","b",mapOf("status" to "COMPLETED"))),true,"午餐已完成")
        assertTrue(runCatching{book.requirePlannerSafe(completed)}.isFailure)
        val explicit=book.propose(listOf(Op("stop","b",mapOf("purchased" to "true"))),true,"车票已购买")
        assertTrue(runCatching{book.requirePlannerSafe(explicit)}.isFailure)
        val manual=book.propose(listOf(Op("stop","c",delete=true)),false)
        assertTrue(runCatching{book.requirePlannerSafe(manual)}.isFailure)
        val protected=book.copy(items=listOf(a,b,c.copy(actualCostMinor=1200)))
        val hypothetical=protected.propose(listOf(Op("stop","c",mapOf("startLocalTime" to "16:00"))),true)
        assertTrue(runCatching{protected.requirePlannerSafe(hypothetical)}.isFailure)
        val predecessor=protected.propose(listOf(Op("stop","b",mapOf("title" to "换地方"))),true)
        assertEquals(protected.stop("c"),protected.withChanges(predecessor).stop("c"))
        assertTrue(runCatching{protected.requirePlannerSafe(predecessor)}.isFailure)
    }
    @Test fun accessPickerUsesOnlyProvenParentRelations() {
        val center=GeoPoint(30.0,110.0)
        val subject=Site("河岸公园",center,"w18",1,"park")
        val gate=Site("公园东门",GeoPoint(30.0,110.008),"n11",1,"entrance",parentId="w18")
        val wrong=gate.copy(name="教学楼主入口",point=GeoPoint(30.0,110.0006),parentId="w98",id="n27")
        val other=gate.copy(name="中山站",point=GeoPoint(30.0,110.001),kind="metro",id="n13",parentId="")
        val results=accessPoints(center,false,sequenceOf(wrong,other,gate),subject)
        assertEquals(listOf(gate.name,other.name),results.map{it.name})
        assertTrue(results.first().linked)
        assertFalse(results.last().linked)
        val moved=subject.copy(point=GeoPoint(30.2,110.0))
        assertFalse(accessPoints(center,true,sequenceOf(gate),moved).single().linked)
    }

    @Test fun relativeDayBadgesAndStationFactsFollowEvidence() {
        val leg=a.copy(startLocalTime="23:40",durationMinutes=55,dateShift=-1)
        assertEquals("00:35",leg.finishLabel())
        assertEquals("2天后 00:35",leg.copy(dateShift=1).finishLabel())
        assertEquals("次日 00:05",leg.copy(dateShift=null,durationMinutes=null,endLocalTime="00:05").finishLabel())
        val stay=a.copy(type=ItemType.HOTEL,subtype="check_in",nights=2)
        assertEquals("入住",stay.stationView(1).category)
        assertTrue(stay.stationView(1).copy.orEmpty().contains("计划入住 2 晚"))
        assertEquals("退房",stay.copy(subtype="check_out").stationView(1).category)
        val food=b.copy(type=ItemType.FOOD,subtype="restaurant",priceNote="人均约 30 元",notes="人均约 30 元，午间排队。")
        assertEquals(1,Regex("人均").findAll(food.stationView(1).copy.orEmpty()).count())
        assertNotEquals("完成本站",food.copy(status=ItemStatus.ACTIVE).stationView(1).action)
    }

    @Test fun explicitSubtypesAndConfirmedStatus() {
        val ticket=b.copy(type=ItemType.TRANSIT,subtype="flight",boarding="始发航站楼",dropoff="到达航站楼",service="示例班次")
        assertEquals(StopLayout.AIR,ticket.layout())
        assertNull(ticket.stationView(1).number)
        assertNull(ticket.stationView(1).status)
        assertEquals("已购",ticket.copy(purchased=true).stationView(1).status)
        assertEquals("用餐片区",b.copy(type=ItemType.FOOD,subtype="food_area").stationView(1).category)
        assertEquals(StopFace.NOTE,a.copy(type=ItemType.BUFFER).face())
        assertEquals(StopFace.LUGGAGE,a.copy(type=ItemType.HOTEL,subtype="luggage_pickup").face())
        assertEquals("取行李",a.copy(type=ItemType.HOTEL,subtype="luggage_pickup").stationView(1).category)
    }
    @Test fun notePicturesArePrivateOrderedAndValidated() {
        val list=List(5){"content://test/photo/$it"}
        val encoded=list.asPhotos()!!
        val changes=book.propose(listOf(Op("stop","a", mapOf("notePhotos" to encoded))),false)
        assertEquals(list,book.withChanges(changes).stop("a")!!.attachments())
        assertTrue(runCatching{book.propose(listOf(Op("stop","a", mapOf("notePhotos" to encoded))),true)}.isFailure)
        assertTrue(runCatching{(list+"content://test/photo/6").asPhotos()}.isFailure)
        assertTrue(runCatching{listOf("file:///private").asPhotos()}.isFailure)
        assertTrue(runCatching{listOf("https://example.org/1.jpg").asPhotos()}.isFailure)
    }
}
