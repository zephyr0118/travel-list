package com.example.tripexecutor

import com.example.tripexecutor.domain.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import org.junit.Test
import org.junit.Assert.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

class FifthJourneyTest {
    private val row=ItemEntity("v","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"海边公园",
        startLocalTime="07:20",durationMinutes=35,sortOrder=1,createdAt="a",updatedAt="a",
        editedSteps=Json.encodeToString(listOf(Beat("a","07:20","看旧船"),Beat("b","07:35","走步道"),Beat("c","07:45","联系司机，返回街边入口"))))
    private val book=Book(TripEntity("t","出发",TripStatus.DRAFT,createdAt="x",updatedAt="x"),
        listOf(DayEntity("d","t",1,sortOrder=1)),listOf(row))
    @Test fun twoAlternativesPersistAndKeepDeadline(){
        val response=Conversation().localVisit(book,row,"晚到十分钟，07:55 必须走，给两个方案先别改")!!
        assertTrue(response.patch.isEmpty())
        assertEquals(2,response.choices.size)
        assertEquals(2,response.choices.distinctBy{it.key}.size)
        val thread=Conversation(turns=listOf(response))
        val ask=thread.localVisit(book,row,"第二个会少看什么")!!
        assertTrue(ask.answer.contains("略过看旧船"))
        val resumed=thread.copy(turns=thread.turns+ask).row("t").decode()
        val accepted=resumed.localVisit(book,row,"用它")!!
        val revised=book.withChanges(book.propose(accepted.patch,true,"用它")).route.single()
        assertEquals(25,revised.durationMinutes)
        assertEquals("07:30",revised.startLocalTime)
        assertEquals("07:55",revised.finishLabel())
        assertEquals("07:45",revised.departureTask()!!.time)
        assertTrue(resumed.localVisit(book.copy(items=listOf(revised)),revised,"用它")!!.patch.isEmpty())
        assertTrue(resumed.localVisit(book,row,"第二个少看什么，先别改")!!.patch.isEmpty())
        assertEquals(3,book.route.single().beats().size)
    }
    @Test fun recoverOnlyMalformedRows(){
        val park=ParsedItem("园林",startTime="09:00",durationMinutes=55)
        val day=ParsedDay(1,items=listOf(park,park.copy(title="故居",startTime="11:00")))
        val partial=day.addVisits("""{"visits":[[1,[[0,"入园观景"],[43,"沿水边返回"]]], [2,[[0,"看门楼"],["错","歇脚"]]]]}""",true)
        assertEquals("09:43",partial.items[0].guidance.last().time)
        assertTrue(partial.items[1].guidance.isEmpty())
        val fixed=partial.addVisits("""{"visits":[[1,[[0,"晚到的回复"]]],[2,[[0,"看门楼"],[27,"歇脚"]]]]}""",true)
        assertEquals(partial.items[0],fixed.items[0])
        assertEquals("11:27",fixed.items[1].guidance.last().time)
        assertEquals(day,day.addVisits("""{"visits":[[1,["入园观景","沿水边返回"]]]}""",true))
    }
    @Test fun bagDropWinsOverFutureCheckIn(){
        val early=row.copy(title="住宿区寄存行李",type=ItemType.NOTE,notes="夜间回来办理入住",nights=3)
        assertEquals(StayAction.DROP,early.stayWindow().action)
        assertNull(early.stayWindow().nights)
        assertEquals(StopLayout.LUGGAGE,early.layout())
        assertEquals(StopLayout.RESERVATION,early.copy(title="核销预约票").layout())
        assertEquals(StayAction.AREA,early.copy(title="市中心住宿区").stayWindow().action)
    }
    @Test fun preserveBookingAndLuggageVerbs(){
        val rows=LocalParser().parse("08:00 行李寄存\n09:00 预约入馆\n10:00 网约车").days.single().items
        assertEquals("预约入馆",rows[1].title)
        assertEquals(ItemType.NOTE,rows[0].type)
        assertEquals(ItemType.NOTE,rows[1].type)
        assertEquals("网约车",rows[2].title)
        assertEquals(ItemType.TRANSPORT,rows[2].type)
    }
    @Test fun ordinaryTripIsDetailed(){
        assertTrue(wantsDetails("带妈妈去厦门两天，想看老建筑和海，她走不远"))
        assertTrue(overridesSolo("这次带父母去"))
        assertFalse(wantsDetails("只咨询天气"))
    }
    @Test fun mergeDoesNotUndoUserChanges(){
        val item=ParsedItem("园林",startTime="10:00",durationMinutes=55)
        val days=(1..7).map{ParsedDay(it,items=listOf(item))}
        val baseline=StructuredItinerary(days=days)
        val updated=baseline.copy(days=days.map{if(it.dayIndex==6)it.copy(items=listOf(item.copy(notes="手改"))) else it})
        val refined=baseline.copy(days=days.map{it.addVisits("""{"visits":[[1,[[0,"观水"],[18,"看花"],[50,"离开"]]]]}""")})
        val merged=updated.mergeVisits(baseline,refined)
        assertEquals("手改",merged.days[5].items.first().notes)
        assertTrue(merged.days[5].items.first().guidance.isEmpty())
        assertEquals(listOf("10:00","10:18","10:50"),merged.days[6].items.first().guidance.map{it.time})
        assertEquals(days.first(),days.first().addVisits("""{"visits":[[1,[[0,"观水"],[55,"离开"]]]]}"""))
    }
    @Test fun privateDataIsNotAPublicQuery(){
        for(n in listOf("五公祠","蔡家宅","凤凰九里书屋","骑楼老街")){
            val place=row.copy(title=n,photoUri="private",latitude=19.0,longitude=110.0)
            assertEquals("海口|$n",place.lookupKey("海口"))
            assertNull(place.copy(sourceType="手动落点").lookupKey("海口"))
        }
        for(n in listOf("我家公园","父母住宅","老街","朋友家书屋","某小区公园"))assertNull(row.copy(title=n).lookupKey("文昌"))
    }
    @Test fun staysAreNotAutomaticallyPurchased(){
        val stay=row.copy(title="老街住宿区",type=ItemType.HOTEL,notes="建议先寄存行李",editedSteps=null)
        assertEquals(StayAction.DROP,stay.stayWindow().action)
        assertFalse(stay.stayWindow().summary.contains("入住"))
        assertEquals(StayAction.CHECK_IN,stay.copy(notes="取行李入住").stayWindow().action)
        assertEquals(StayAction.CHECK_OUT,stay.copy(title="酒店退房").stayWindow().action)
    }
    @Test fun streetsNeedStrongNeighborhoodEvidence(){
        val a=Site("西街",GeoPoint(24.92,118.58),"a",2,"tertiary")
        val b=a.copy(point=GeoPoint(24.81,118.41),id="b")
        assertNull(streetRepresentative(listOf(a,b),emptyList()))
        assertNull(streetRepresentative(listOf(a,b),listOf(a.point,b.point)))
        assertEquals(a,streetRepresentative(listOf(a,b),listOf(GeoPoint(24.917,118.581))))
    }
}
