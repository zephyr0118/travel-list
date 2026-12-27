package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class EditBoundaryTest {
    private val days=(1..3).map{DayEntity("day$it","trip",it,sortOrder=it)}
    private val cafe=ItemEntity("cafe","trip","day2",PoolState.SCHEDULED,ItemType.FOOD,"新街早茶",
        sortOrder=1,startLocalTime="08:00",durationMinutes=40,status=ItemStatus.ACTIVE,createdAt="",updatedAt="")
    private val park=cafe.copy(id="park",title="南湖公园",type=ItemType.SIGHTSEEING,
        sortOrder=2,startLocalTime="10:00",status=ItemStatus.PLANNED,approach=15)
    private val train=park.copy(id="train",title="南站发车",type=ItemType.TRANSPORT,subtype="rail",
        sortOrder=3,startLocalTime="18:40",gate=30,approach=30)
    private val temple=park.copy(id="temple123456",title="泉州开元寺",city="泉州",dayId="day3",
        startLocalTime="08:45",durationMinutes=120,sortOrder=1)
    private val book=Book(TripEntity("trip","周末",TripStatus.DRAFT,createdAt="a",updatedAt="a"),
        days,listOf(cafe,park,train,temple))
    private val scope=book.editScope(null,"day2",true)
    private val turn=Exchange("晚了45分钟，开元寺还想多逛半小时，别误车",null,focusDay="day2",
        task=PlanningTask("t","trip",book.versionTag(),1000,dayOnly=true))
    private fun request()=conversationBody(ASTRA,Conversation(),turn.question,book,null,"day2",changeScope=scope)
    private fun patch(id:String,mins:Int)=Answer("",Meter(),listOf(Invocation("p$mins","propose",
        """{"summary":"仅预览","changes":[{"kind":"stop","id":"$id","set":{"durationMinutes":"$mins"}}]}""")))

    @Test fun selectedDayIsSeparateFromOtherNamedStops(){
        val limit=requireNotNull(book.editBoundary(turn.question,scope,null,"day2"))
        assertEquals("day3",limit.options.single().dayId)
        assertTrue("泉州开元寺" in limit.outside && "08:45" in limit.outside && "120 分钟" in limit.outside)
        assertTrue("新街早茶" in limit.anchor && "18:40" in limit.anchor)
        assertTrue("本轮改动范围仅限第 2 天" in request().toString())
        assertTrue("第 3 天 08:45" in request().toString())
        assertTrue(book.editBoundary("开元寺东门和开元寺站",scope,null,"day2")!!.options.isEmpty())
        assertNull(book.editBoundary(turn.question,null,null,"day2"))
        assertEquals(emptySet<String>(),book.editScope(null,null,true))
        val otherDay=book.editBoundary(turn.question,book.editScope(null,"day3",true),null,"day3",
            fromDay="day2")!!
        assertTrue("原日期的延误" in otherDay.instruction())
    }

    @Test fun aSecondDeniedAttemptReturnsTheActualDayWithoutRepeatingPaidRecovery()=runBlocking {
        var round=0
        var saved=turn
        val engine=PlanningEngine(turn,book,TaskScope(changeScope=scope,signal={saved=saved.advance(it)}),
            send={packet,_,_->
                when(++round){
                    1->patch("temple1234",150)
                    2->{
                        val response=packet.getValue("messages").jsonArray.last().jsonObject.str("content").orEmpty()
                        assertTrue("第 2 天" in response && "第 3 天" in response && "只读" in response)
                        patch(temple.id,145)
                    }
                    else->error("duplicate out-of-scope charge")
                }
            },lookup={error("unused")})
        val (meta,raw)=engine.run(request())
        val reply=meta.checkedReply(raw,book)
        assertTrue(reply.patch.isEmpty() && !reply.applyRequested)
        assertEquals("已回答",reply.state)
        assertTrue("泉州开元寺" in reply.answer && "18:40" in reply.answer)
        val restored=Conversation(turns=listOf(saved)).row("trip").decode().turns.single().task!!
        assertEquals(setOf(temple.id),restored.outsideIds)
        assertEquals(true,restored.dayOnly)
        assertEquals(2,round)
    }

    @Test fun anIndependentWithinDayCorrectionCanBePreviewedAndCannotWriteImmediately()=runBlocking {
        var round=0
        val engine=PlanningEngine(turn,book,TaskScope(changeScope=scope),
            send={_,_,_->when(++round){
                1->patch(temple.id,150)
                2->patch(park.id,30)
                else->error("unexpected retry")
            }},lookup={error("unused")})
        val (meta,raw)=engine.run(request())
        val reply=meta.checkedReply(raw,book)
        assertEquals(park.id,reply.patch.single().id)
        assertTrue(reply.pendingConflicts(book,scope).isEmpty())
        assertFalse(reply.applyRequested)
        val reassigned=reply.copy(applyRequested=true,task=turn.task!!.copy(fromDay="day1"))
        assertNull(reassigned.reversibleChanges(book,scope))
    }

    @Test fun addingANewStopOrMovingAnOldOneAlsoNeedsTheCorrectDay(){
        fun denied(id:String,day:String)=book.excludedChanges(Json.parseToJsonElement(
            """{"changes":[{"kind":"stop","id":"$id","set":{"dayId":"$day"}}]}""").jsonObject,scope)
        assertEquals(setOf("day3"),denied("","day3"))
        assertEquals(setOf("day1"),denied("park","day1"))
        assertEquals(setOf(temple.id),denied(temple.id,"day2"))
        assertTrue(denied("","day2").isEmpty())
    }
}
