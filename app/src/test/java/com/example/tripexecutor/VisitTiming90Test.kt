package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import org.junit.Assert.*
import org.junit.Test

class VisitTiming90Test {
    private val labels=listOf("山门","东廊","正殿","北门")
    private val stops=labels.take(3).mapIndexed{i,n->VisitRead(n,optional=i==1)}
    private val pins=labels.indices.map{GeoPoint(30.0+it*.001,104.0)}
    private val walk=CloudWalk(labels,pins,pins.zipWithNext().map{(a,b)->
        RouteResult(listOf(a,b),4,125,true)
    },"","实查",roles=listOf("GATE","SIGHT","SIGHT","EXIT"))
    private val reading=SiteReading(null,stops,"走法",null,null,null,null,null,walk,null)
    private fun plan(budget:Int=40,exit:String="北门",done:Set<Int> = emptySet())=
        reading.tripWindow(budget,8,exit,VisitPace.CORE,done,72)

    @Test fun fortyMinutesPreservesEveryLegAndTheExit(){
        val p=plan()
        assertEquals(listOf(0,2),p.indexes)
        assertEquals(12,p.walking)
        assertEquals(20,p.viewing)
        assertTrue(p.exitIncluded)
        assertFalse(plan(exit="南门").exitIncluded)
        assertEquals(0,p.remaining)
        val late=plan(25)
        assertFalse(late.usable)
        assertEquals(5,late.shortage)
        assertEquals(8,plan(done=setOf(0,1)).walking)
        assertTrue(plan(done=setOf(0,1,2)).allDone)
    }

    @Test fun checkingOffDoesNotBuyAnUnselectedSightOrSkipAWalk(){
        val site=reading.copy(choices=stops.map{it.copy(optional=false)})
        val chosen=site.tripWindow(40,8,"北门",VisitPace.CORE,emptySet(),72).indexes.toSet()
        assertEquals(setOf(0,1),chosen)
        fun after(vararg done:Int)=site.tripWindow(40,8,"北门",VisitPace.CORE,done.toSet(),72,chosen)
        assertEquals(listOf(1),after(0).indexes)
        assertEquals(12,after(0).walking)
        assertTrue(after(0,1).allDone)
        assertEquals(12,site.tripWindow(40,8,"北门",VisitPace.CORE,emptySet(),72,setOf(2)).walking)
    }

    @Test fun aShortListNeverAddsANonexistentTrail(){
        val map=walk.routeMap()
        val cut=map.forWindow(listOf(0,2))!!
        assertEquals(2,cut.markers.size)
        assertFalse(cut.measured)
        assertTrue(cut.lines.isEmpty())
        assertEquals("正殿",cut.markers.last().name)
        assertEquals(1,cut.indexOfPoint(map.markers[2]))
        val missing=reading.copy(walk=walk.copy(legs=listOf(null,null,null)))
            .tripWindow(40,null,null,VisitPace.NORMAL,emptySet(),75)
        assertTrue(missing.usable)
        assertNull(missing.walking)
        assertTrue(missing.breakdown.contains("待核"))
        assertFalse(reading.copy(walk=null).tripWindow(40,null,null,VisitPace.LONG,emptySet(),null).usable)
    }

    @Test fun clockDoesNotResetAndNameChangesCannotInheritAVisit(){
        val limit=VisitLimit(40,8,"北门",VisitPace.CORE,1000)
        assertEquals(34,limit.minutes(1360,null))
        assertEquals(11,limit.minutes(1360,11L))
        assertEquals(0,limit.minutes(4000,null))
        val row=ItemEntity("a","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"景点",
            sortOrder=1,createdAt="",updatedAt="")
        val before=reading.stopKeys(row)
        assertEquals(before,reading.stopKeys(row.copy(durationMinutes=4)))
        assertEquals(before.last(),reading.copy(choices=stops.drop(1)).stopKeys(row).last())
        assertNotEquals(before,reading.stopKeys(row.copy(title="其他景点")))
    }
}
