package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TravelWindowTest {
    private val suggestion=TravelWindow("08:30","09:00","09:45")
    private val train=ParsedItem("城际列车",ItemType.TRANSPORT,subtype="rail",boarding="起点站",dropoff="终点站",travelWindow=suggestion)
    private val gate=ParsedItem("起点站进站候车",ItemType.BUFFER,"07:45",durationMinutes=45)
    private val visit=ParsedItem("公园",startTime="10:15",durationMinutes=45)
    private fun draft(vararg rows:ParsedItem,date:String?=null,zone:String="Asia/Shanghai")=
        StructuredItinerary(startDate=date,days=listOf(ParsedDay(1,date,items=rows.toList())),timezone=zone)
    private fun StructuredItinerary.trial(index:Int=1)=tryBoarding(days.first(),days.first().items,index)!!
    private val turn=Exchange("合成测试，计划两日",null)

    @Test fun strictRoomCodecCannotReinterpretAnUnconfirmedClock(){
        assertEquals(suggestion,TravelWindow.decode(suggestion.stored()))
        assertNull(TravelWindow.decode(null))
        assertNull(TravelWindow.decode("""{"earliest":"10:30","unknown":true}"""))
        assertNull(TravelWindow.decode("""{"latest":"10:00","arrivalDayOffset":1}"""))
        assertNull(TravelWindow.decode("""{"arriveBy":"25:30"}"""))
        assertNull(TravelWindow.decode("""{"latest":"10:00","earliest":"10:00"}"""))
        assertNull(TravelWindow.decode("""{"earliest":"07:00","latest":"06:59"}"""))
        assertNull(TravelWindow.decode("""{"earliest":"07:00","latest":"07:30","latestDayOffset":1}"""))
        assertNull(TravelWindow.decode("""{"earliest":"24:00"}"""))
        assertNull(TravelWindow.decode("""{"arriveBy":"14:00","arrivalDayOffset":-3}"""))
        assertNull(TravelWindow.decode("{}"))
        assertTrue(TravelWindow("07:15").valid())
        assertTrue(TravelWindow(latest="07:15").valid())
        assertTrue(TravelWindow(arriveBy="07:15").valid())
        assertTrue(suggestion.display().contains("日期与班次待核"))
        assertTrue(suggestion.display(true).contains("班次待核"))
    }
    @Test fun firstDepartureShowsWhenToBeginPreparingWithoutAnImaginaryPreviousStation(){
        val trip=draft(train.copy(gate=40))
        val start=trip.trial(0).detail.joinToString()
        assertTrue(start,"07:50 前开始准备" in start && "前站结束" !in start)
        assertNull(trip.days.single().items.single().startTime)
        val night=draft(train.copy(gate=40,travelWindow=TravelWindow(latest="00:15"))).trial(0).detail
        assertTrue(night.toString(),night.any{"前一日 23:35 前开始准备" in it && "窗口上限" in it})
    }
    @Test fun fixedOrBoughtTicketWinsButAServiceNameIsNotAlwaysABookedTrain(){
        assertFalse(suggestion.forTransport(ItemType.FOOD))
        assertFalse(suggestion.forTransport(ItemType.BUFFER))
        assertFalse(suggestion.forTransport(ItemType.TRANSPORT,"rail",service="G6123"))
        assertFalse(suggestion.forTransport(ItemType.TRANSPORT,"flight",service="CA 237"))
        assertFalse(suggestion.forTransport(ItemType.TRANSPORT,service="D123"))
        assertFalse(suggestion.forTransport(ItemType.TRANSPORT,"rail",purchased=true))
        assertFalse(suggestion.forTransport(ItemType.TRANSPORT,"ferry",locked=true))
        assertFalse(suggestion.forTransport(ItemType.TRANSIT,"walk"))
        assertTrue(suggestion.forTransport(ItemType.TRANSPORT,"metro",service="机场快线"))
        assertTrue(suggestion.forTransport(ItemType.TRANSIT,"bus",service="G12 路"))
        assertTrue(suggestion.forTransport(ItemType.TRANSPORT,"rail",service="机场支线"))
        assertTrue(suggestion.forTransport(ItemType.TRANSPORT,"bus",service="G12 路"))
        assertNull(train.copy(notes="已购票，票面显示 08:57").proposedTravelWindow(true))
        assertNull(train.copy(alternative=true).proposedTravelWindow(false))
    }
    @Test fun wireRepairsClockWidthAndKeepsTimeGateAndServiceIndependent(){
        val reply=turn.interpret("""@@PLAN {"days":[{"dayIndex":1,"items":[{"title":"去程","type":"TRANSPORT",
            "gate":40,"travelWindow":{"earliest":"8：30","latest":"9:00","arriveBy":"9:45"}}]}]}""",null)
        val route=reply.plan!!
        val row=route.days.single().items.single()
        assertEquals(suggestion,row.travelWindow)
        assertEquals(40,row.gate)
        assertFalse(row.locked)
        assertNull(row.durationMinutes)
        assertNull(row.startTime)
        assertNull(row.endTime)
        assertNull(row.service)
        assertTrue(route.brief().contains("08:30–09:00"))
        assertEquals(suggestion,Conversation(turns=listOf(reply)).row(null).decode().turns.single().plan!!
            .days.single().items.single().travelWindow)
        val assembly=DraftAssembly(reply)
        val checked=turn.interpret(assembly.final(buildJsonObject{put("summary","已排好")}),null)
        assertEquals(suggestion,checked.plan!!.days.single().items.single().travelWindow)
    }
    @Test fun malformedWindowDoesNotDefeatTheDraftOrSupplyAnAction(){
        for(raw in listOf("\"09:00\"","""{"arriveBy":900}""","""{"earliest":"28:00"}""",
            """{"latest":"08:00","earliest":"09:00"}""","""{"latest":"09:00","purchased":true}""",
            """{"latest":"09:00","latestDayOffset":3}""","""{"latest":"09:00","verified":"售票处"}""")){
            val row=turn.interpret("""@@PLAN {"days":[{"dayIndex":1,"items":[
                {"title":"上车","type":"TRANSIT","travelWindow":$raw}]}]}""",null)
                .plan!!.days.single().items.single()
            assertNull(row.travelWindow)
            assertNull(row.startTime)
            assertFalse(row.locked)
        }
        assertNull(AiImportBoundary().stage(draft(train.copy(service="G345"))).days.single().items.single().travelWindow)
    }
    @Test fun legacyAdviceExtractsOnlyOneUnambiguousSuggestion(){
        fun read(note:String)=train.copy(notes=note,travelWindow=null).proposedTravelWindow(true)
        assertEquals(suggestion,read("建议选08:30至09:00出发、09:45前抵达的直达车，票面另核。"))
        assertEquals(suggestion,read("车程约45分钟，非确定班次。优先找8:30至9:00出发、9:45前到市区的直达车。"))
        assertEquals(TravelWindow("19:10"),read("建议按19:10或以后发车预留"))
        assertNull(read("直达车08:30至09:00出发"))
        assertNull(read("建议选23:58至00:30出发"))
        assertNull(read("建议选08:30至09:00出发或09:30至10:00出发"))
        assertNull(read("备选建议08:30至09:00出发"))
        assertNull(read("建议选08:30至09:00出发，若有拥堵改下一班"))
        assertNull(read("建议选08:30至09:00出发；优先09:45至10:00出发"))
        assertNull(read("建议08:30至09:00抵达"))
        assertNull(train.copy(notes="建议选08:30至09:00出发",travelWindow=null).proposedTravelWindow(false))
    }
    @Test fun gateAndUnknownTimeAreNotInventedOrCountedTwice(){
        val planned=draft(gate,train,visit).checkSchedule()
        val result=planned.trial()
        assertTrue(result.notes.isEmpty())
        val text=result.detail.joinToString(" ")
        assertTrue("08:30 结束" in text && "尚余 30 分钟" in text && "未填车程" in text)
        assertFalse("09:15" in text)
        assertTrue(planned.dayChecks(planned.days.first(),false).times.any{"中间有未定交通" in it.detail})
        val repeated=draft(gate,train.copy(gate=45),visit).checkSchedule()
        assertTrue(repeated.warnings.any{"可能重复计算" in it})
        assertFalse(repeated.trial().detail.joinToString("").contains("09:15"))
        assertNull(repeated.days.single().items[1].startTime)
    }
    @Test fun legacyClockAndItsOwnExplicitPlaceholderAreOneSuggestionOnly(){
        fun read(note:String)=train.copy(travelWindow=null,notes=note,startTime="08:20",durationMinutes=22)
            .boardingFor(turn,1)
        val first=read("建议选08:20至08:50间直达车，起始时间仅占位，约22分钟，以购票为准。")
        assertNull(first.startTime)
        assertEquals(22,first.durationMinutes)
        assertEquals(TravelWindow("08:20","08:50"),first.travelWindow)
        assertEquals(TravelWindow("17:30","18:30"),read("17:30仅为倒排示例，建议选17:30至18:30直达车，实际发到时刻与历时按票；若晚返，在进站前备好简餐。").travelWindow)
        assertNull(read("17:15仅为示例，建议选17:30至18:30直达车。").travelWindow)
        assertNull(read("17:30到站，建议选17:30至18:30直达车。").travelWindow)
        assertEquals(TravelWindow("20:30"),read("建议查20:30以后可接续的车，并非确认有车").travelWindow)
        val slack=read("建议找14:10–14:30左右出发的车，整段为弹性窗口，不是列车实际运行时间。")
        assertEquals(TravelWindow("14:10","14:30"),slack.travelWindow)
        assertNull(slack.durationMinutes)
        assertNull(slack.startTime)
        assertNull(slack.endTime)
    }
    @Test fun latestBoardingProtectsOnwardGateAndFallsAwayAfterReplanning(){
        val flight=visit.copy(type=ItemType.TRANSPORT,startTime="10:25",gate=45,locked=true)
        val draft=draft(gate,train.copy(durationMinutes=60),flight).checkSchedule()
        val check=draft.trial()
        assertTrue(check.notes.any{"08:40" in it})
        assertTrue(check.notes.any{"晚于" in it && "5 分钟" in it})
        assertTrue(draft.planningIssues().any{"建议乘车时段" in it.description})
        val relaxed=draft.copy(days=listOf(ParsedDay(1,items=listOf(gate,train.copy(durationMinutes=40),visit))))
        assertFalse(relaxed.checkSchedule().warnings.any{"建议乘车时段" in it})
    }
    @Test fun unanchoredMealDoesNotBecomeAFreeTransfer(){
        val advisory=TravelWindow("11:50","12:15","13:30")
        val itinerary=draft(gate.copy(startTime="11:00",durationMinutes=50),
            train.copy(durationMinutes=75,travelWindow=advisory),ParsedItem("车上简餐",ItemType.FOOD),
            visit.copy(startTime="13:40"))
        val result=itinerary.trial()
        assertTrue(result.notes.isEmpty())
        assertTrue(result.detail.any{"未定项目" in it})
        assertTrue(result.detail.any{"尚余 10 分钟" in it})
        assertNull(itinerary.days.single().items[1].startTime)
    }
    @Test fun impossiblePersonalRangeIsAVisibleWarningNotATimetableOrABooking(){
        val impossible=draft(gate.copy(durationMinutes=85),train.copy(durationMinutes=20),visit).checkSchedule()
        assertTrue(impossible.warnings.any{"至少缺 10 分钟" in it})
        assertTrue(impossible.trial().notes.any{"09:10" in it && "09:00" in it})
        assertTrue(impossible.dayChecks(impossible.days.single(),false).conflicts.isEmpty())
    }
    @Test fun overnightChecksUseActualNextDayAndDst(){
        val trip=draft(gate.copy(startTime="23:25",durationMinutes=20),train.copy(durationMinutes=60,
            travelWindow=TravelWindow("23:45","00:30","01:40",latestDayOffset=1,arrivalDayOffset=1)))
        val withNext=trip.copy(days=trip.days+ParsedDay(2,items=listOf(visit.copy(startTime="01:25",approach=10))))
        val result=withNext.trial()
        assertTrue(result.notes.any{"次日 00:15" in it})
        assertTrue(result.notes.any{"晚于" in it && "25 分钟" in it})
        val spring=draft(train.copy(durationMinutes=70,travelWindow=TravelWindow("00:30","00:45","03:00")),
            date="2028-03-26",zone="Europe/London")
        assertTrue(spring.trial(0).notes.isEmpty())
        val nonexistent=draft(train.copy(travelWindow=TravelWindow("01:30","01:45","03:00")),
            date="2028-03-26",zone="Europe/London")
        assertTrue(nonexistent.trial(0).notes.any{"当地时钟调整" in it})
    }
    @Test fun sampleWindowStartIsNotARealDepartureOrAnArrivalClock(){
        val text="""@@PLAN {"days":[{"dayIndex":1,"items":[{"type":"TRANSPORT","subtype":"rail",
            "title":"城际动车组","boarding":"河畔站","dropoff":"山城站","startTime":"09:45","durationMinutes":8,
            "notes":"建议选09:45–10:10间开出的直达动车组，起点时间为选车窗口起点，历时参考常见直达车，非确认班次。"}]}]}"""
        val result=turn.interpret(text,null).plan!!
        val row=result.days.single().items.single()
        assertNull(row.startTime)
        assertNull(row.endTime)
        assertEquals(8,row.durationMinutes)
        assertEquals(TravelWindow("09:45","10:10"),row.travelWindow)
        assertTrue(result.reviewConnections(1L).any{"相近班次" in it})
        val exact=turn.copy(question="车票09:45发车").interpret(text,null).plan!!.days.single().items.single()
        assertEquals("09:45",exact.startTime)
        assertNull(exact.travelWindow)
        val ranged=turn.copy(question="09:45–10:10间希望有车").interpret(text,null).plan!!.days.single().items.single()
        assertNull(ranged.startTime)
        for(limit in listOf("09:45前到站","09:45之后有票就好","9点45分前进站","抵达 09:45","最早09:45出发")){
            val unconfirmed=turn.copy(question=limit).interpret(text,null).plan!!.days.single().items.single()
            assertNull(limit,unconfirmed.startTime)
            assertNotNull(limit,unconfirmed.travelWindow)
        }
        val protected=turn.copy(category="导入").interpret(text,null).plan!!.days.single().items.single()
        assertEquals("09:45",protected.startTime)
        assertNull(protected.travelWindow)
        val metro=train.copy(type=ItemType.TRANSIT,subtype="metro",service="环线",startTime="08:30")
        assertEquals(metro,metro.boardingFor(turn,1))
    }
    @Test fun tentativeCrossZoneTravelKeepsTheArrivalZoneWithoutManufacturingAClock(){
        val plan="""@@PLAN {"timezone":"Asia/Tokyo","days":[{"dayIndex":1,"items":[{
            "type":"TRANSPORT","subtype":"flight","title":"越洋航段","timezoneId":"Asia/Tokyo","startTime":"00:15",
            "arrivalTimezoneId":"Pacific/Honolulu","durationMinutes":420,
            "travelWindow":{"earliest":"00:15","latest":"00:45","arriveBy":"12:40","arrivalDayOffset":-1}}]}]}"""
        val approved=turn.interpret(plan,null).plan!!
        val row=approved.days.single().items.single()
        assertNull(row.startTime)
        assertEquals("Pacific/Honolulu",row.arrivalTimezoneId)
        assertEquals(420,row.durationMinutes)
        assertTrue(row.unscheduledJourney())
        assertTrue(approved.trial(0).notes.any{"00:40" in it})
        assertThrows(DraftConflict::class.java){
            AiImportBoundary().stage(draft(row.copy(travelWindow=null)))
        }
        assertThrows(DraftConflict::class.java){
            AiImportBoundary().stage(draft(row.copy(travelWindow=TravelWindow(earliest="25:00"))))
        }
    }
    @Test fun nonLocalDestinationDoesNotPermitSubtractionOfUnrelatedClocks(){
        val unknown=draft(train,visit.copy(timezoneId="Europe/London"))
        assertTrue(unknown.trial(0).notes.any{"未明确下车地时区" in it})
        val previousDay=draft(train.copy(timezoneId="Asia/Tokyo",arrivalTimezoneId="Pacific/Honolulu",
            startTime="00:30",durationMinutes=420,travelWindow=TravelWindow("00:15","00:45","12:40",arrivalDayOffset=-1)),
            date="2028-04-08",zone="Asia/Tokyo")
        val result=previousDay.trial(0)
        assertTrue(result.notes.any{"00:40" in it})
        assertTrue(result.detail.any{"前一日 12:40" in it})
    }
}
