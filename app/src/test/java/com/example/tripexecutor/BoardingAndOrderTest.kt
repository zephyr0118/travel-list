package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import org.junit.Assert.*
import org.junit.Test

class BoardingAndOrderTest {
    private val trip=TripEntity("t","短途",TripStatus.DRAFT,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d","t",1,date="2027-01-10",sortOrder=1000)
    private val window=TravelWindow("17:30","18:15","19:20")
    private val unbooked=ParsedItem("城际",type=ItemType.TRANSIT,subtype="rail",
        boarding="甲站",dropoff="乙站",travelWindow=window)
    private val ticket=unbooked.itineraryRow("rail","t",day,2000,"","AI")
    private fun visit(name:String,at:String,rank:Int)=ParsedItem(name,startTime=at)
        .itineraryRow(name,"t",day,rank,"","AI")
    private fun add(name:String,at:String)=Op("stop",set=mapOf("dayId" to day.id,"title" to name,"startLocalTime" to at))
    private fun book(vararg rows:ItemEntity)=Book(trip,listOf(day),rows.toList())

    @Test fun selectionShowsBriefAccessAndKnownDurationWithoutAFakeStart(){
        val museum=ParsedItem("陶瓷馆",subtype="museum",durationMinutes=80,notes="先看窑址剖面",
            entranceNote="从北门进入",bookingNote="当天须实名预约")
            .itineraryRow("s","t",day,1000,"","ALONG")
        val card=museum.stationView(1)
        assertEquals("约 1小时20分钟",card.clock)
        assertNull(card.start)
        assertEquals("当天须实名预约\n先看窑址剖面",card.copy)
        assertEquals("从北门进入\n先看窑址剖面",museum.copy(subtype="trail").stationView(1).copy)
        assertEquals("从北门进入，沿山道往上",museum.copy(subtype="trail",notes="从北门进入，沿山道往上").stationView(1).copy)
        assertEquals("当天须实名预约，先看展",museum.copy(notes="当天须实名预约，先看展").stationView(1).copy)
        assertEquals("当天须实名预约\n先看窑址剖面",museum.copy(subtype="trail",entranceNote=null).stationView(1).copy)
        assertTrue(museum.copy(lastEntry="16:30").stationView(1).copy!!.startsWith("最晚 16:30 入场"))
    }

    @Test fun windowIsNotAnAppointmentOrAlarm(){
        val b=book(ticket)
        assertEquals(window,ticket.suggestedBoarding())
        assertEquals(PoolState.UNSCHEDULED_DAY,ticket.poolState)
        assertNull(b.at(ticket))
        assertNull(b.ticketArrive(ticket))
        assertFalse(ticket.reminderEnabled)
        assertTrue(ticket.boardingLabel(day)!!.contains("17:30"))
        assertTrue(ticket.boardingLabel(day.copy(date=null))!!.contains("日期"))
        assertNull(unbooked.copy(service="G8295").itineraryRow("i","t",day,1,"","AI").travelWindow)
        assertNull(ticket.copy(purchased=true).suggestedBoarding())
        assertNull(ticket.copy(travelWindow="""{"earliest":"19:84"}""").suggestedBoarding())
        assertNull(ticket.copy(type=ItemType.FOOD).suggestedBoarding())
    }

    @Test fun changingCalendarOrTicketInvalidatesWindowWhileANoteDoesNot(){
        val b=book(ticket)
        fun apply(op:Op):ItemEntity{
            val delta=b.propose(listOf(op),false)
            return requireNotNull(b.withChanges(delta).stop(ticket.id))
        }
        fun edit(k:String,v:String)=apply(Op("stop",ticket.id,mapOf(k to v)))
        assertEquals(window,edit("notes","携带行李").suggestedBoarding())
        assertEquals(window,edit("boarding","甲站").suggestedBoarding())
        assertNull(edit("dropoff","丙站").travelWindow)
        assertNull(edit("startLocalTime","17:42").travelWindow)
        assertNull(edit("purchased","true").travelWindow)
        assertNull(edit("service","G377").travelWindow)
        assertNull(apply(Op("day",day.id,mapOf("date" to "2027-01-11"))).travelWindow)
        assertNull(apply(Op("trip",trip.id,mapOf("defaultTimezoneId" to "Asia/Seoul"))).travelWindow)
        assertEquals(window,apply(Op("day",day.id,mapOf("date" to day.date!!))).suggestedBoarding())
    }

    @Test fun insertionUsesOnlyAdvisoryOrderWithoutRetimingTheTicket(){
        val b=book(visit("早","08:00",1000),ticket,visit("晚","21:00",3000))
        val result=b.withChanges(b.propose(listOf(add("晚餐","20:00"),add("取包","16:45")),true))
        assertEquals(listOf("早","取包","城际","晚餐","晚"),result.route.map{it.title})
        assertEquals(ticket,result.stop(ticket.id))
    }

    @Test fun batchAndTimeEditsShareOneGapAndHonorManualRanks(){
        val b=book(visit("开","08:00",100),visit("闭","15:00",101),visit("调整","20:00",999))
        val manual=Op("stop","开",mapOf("sortOrder" to "100"))
        val ops=listOf(add("甲","10:00"),add("乙","09:00"),add("丙","10:00"),
            Op("stop","调整",mapOf("startLocalTime" to "11:00")),manual)
        val edits=b.propose(ops,false)
        assertEquals(edits.size,edits.distinctBy{it.id}.size)
        val result=b.withChanges(edits)
        assertEquals(listOf("开","乙","甲","丙","调整","闭"),result.route.map{it.title})
        assertEquals(100,result.route.first().sortOrder)
        assertTrue(result.route.zipWithNext().all{it.first.sortOrder<it.second.sortOrder})
        assertEquals(b.route,result.withChanges(edits.map{it.copy(before=it.after,after=it.before)}).route)
    }

    @Test fun cannotMoveAPaidOrOutOfScopeRowToMakeSpace(){
        val b=book(visit("开","08:00",100).copy(actualCostMinor=2500),visit("闭","15:00",101))
        assertTrue(runCatching{b.propose(listOf(add("甲","09:00")),true,scope=setOf(day.id))}.isFailure)
        val delta=b.propose(listOf(add("乙","09:00")),true,scope=setOf(day.id,"闭"))
        assertFalse(delta.any{it.id=="开"})
        b.requirePlannerSafe(delta)
        assertEquals(listOf("开","乙","闭"),b.withChanges(delta).route.map{it.title})
    }

    @Test fun manyPeersAtTheIntegerCeilingKeepDeterministicInputOrder(){
        val b=book(visit("开","08:00",Int.MAX_VALUE))
        val ops=(0..64).map{add("第$it","09:00")}
        val result=b.withChanges(b.propose(ops,false))
        assertEquals(listOf("开")+(0..64).map{"第$it"},result.route.map{it.title})
        assertEquals(66,result.route.map{it.sortOrder}.toSet().size)
    }
}
