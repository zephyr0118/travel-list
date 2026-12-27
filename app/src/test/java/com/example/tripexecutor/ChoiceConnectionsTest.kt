package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ChoiceConnectionsTest {
    private val from=GeoPoint(29.1,117.6)
    private val end=GeoPoint(29.1,117.61)
    private fun branch(id:String,lat:Double,role:PlaceRole=PlaceRole.BRANCH)=
        PlaceOption(id,id,"片区","cafe",lat,117.605,"本机","",role)
    private val a=branch("a",29.1)
    private val b=branch("b",29.11)
    private val gate=branch("gate",29.109,PlaceRole.ENTRANCE)
    private val region=branch("area",29.17,PlaceRole.AREA)

    @Test fun walkingFollowsDirectionAndOnlyComparesEquivalentOptions()=runBlocking {
        val pairs=mutableListOf<Pair<GeoPoint,GeoPoint>>()
        val hints=compareConnections(from,end,listOf(a,b,gate,region)){start,finish->
            pairs+=start to finish
            val middle=if(start==from)finish else start
            val distance=if(middle==a.point)500 else 1200
            WalkPath(listOf(start,finish),distance,8,11,middle==b.point,middle==gate.point)
        }
        assertTrue(pairs.all{it.first==from || it.second==end})
        assertEquals(6,pairs.size)
        assertEquals(500,hints["a"]!!.before)
        assertEquals(500,hints["a"]!!.after)
        assertTrue(hints["b"]!!.walking)
        assertEquals(1400,hints["b"]!!.extra)
        assertTrue(hints["b"]!!.caution()!!.contains("台阶"))
        assertNull(hints["gate"]!!.extra)
        assertTrue(hints["gate"]!!.caution()!!.contains("坡道"))
        assertNull(hints["area"])
    }

    @Test fun aMissingOrDistantSnapNeverMakesACompetingBranchLookCloser()=runBlocking {
        for(offset in listOf(null,61)){
            val hints=compareConnections(from,null,listOf(a,b)){x,y->
                when {
                    y==a.point->WalkPath(listOf(x,y),700,12,9,true,true)
                    offset==null->null
                    else->WalkPath(listOf(x,y),1000,offset,0,false,false)
                }
            }
            assertFalse(hints.getValue("a").walking)
            assertFalse(hints.getValue("b").walking)
            assertNull(hints.getValue("a").after)
            assertTrue(hints.getValue("a").before!! in 480..500)
            assertTrue(hints.getValue("b").label().startsWith("直线"))
            assertNull(hints.getValue("a").caution())
        }
        assertTrue(compareConnections(null,null,listOf(a,b)){_,_->error("no anchors")}.isEmpty())
    }

    @Test fun skipsAreIgnoredButLocationUncertaintyIsNeverSilentlyBridged(){
        val trip=TripEntity("trip","演练",TripStatus.DRAFT,createdAt="",updatedAt="")
        val day=DayEntity("d","trip",1,sortOrder=1000)
        fun stop(id:String,ordinal:Int)=ParsedItem(id).itineraryRow(id,"trip",day,ordinal,"",null)
        val old=stop("old",0)
        val unknown=stop("unknown",1)
        val skipped=stop("skipped",2).copy(status=ItemStatus.SKIPPED)
        val target=stop("target",3)
        val ticket=stop("rail",4).copy(type=ItemType.TRANSIT,boarding="A站",dropoff="B站")
        val last=stop("end",5)
        val book=Book(trip,listOf(day),listOf(last,ticket,old,unknown,skipped,target))
        assertEquals(unknown to ticket,book.choiceNeighbors(target))
        assertEquals(null to last,book.choiceNeighbors(ticket))
        assertEquals(null to null,book.choiceNeighbors(skipped))
        assertEquals(null to null,book.choiceNeighbors(target.copy(dayId=null)))
    }
}
