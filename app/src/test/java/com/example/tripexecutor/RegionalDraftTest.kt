package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.moneyChanges
import com.example.tripexecutor.provider.*
import java.time.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RegionalDraftTest {
    @Test fun explicitMidnightTransferCanProveNextDayOnlyWithEnoughTime(){
        val first=ParsedItem("出站",ItemType.BUFFER,"23:27",durationMinutes=13,timezoneId="Asia/Shanghai")
        val change=ParsedItem("步行终点",ItemType.BUFFER,"00:10",durationMinutes=30,approach=30,dateShift=1)
        val hotel=ParsedItem("酒店",ItemType.HOTEL,"00:40",durationMinutes=0,dateShift=1)
        assertTrue(interval(first,change,hotel).shiftConflicts().isEmpty())
        assertTrue(interval(first,change.copy(approach=null),hotel).shiftConflicts().isNotEmpty())
        assertTrue(interval(first,change.copy(approach=31),hotel).shiftConflicts().isNotEmpty())
        assertTrue(interval(first,change.copy(approach=3),hotel).shiftConflicts().isNotEmpty())
        assertTrue(interval(first,change.copy(dateShift=2)).shiftConflicts().isNotEmpty())
    }

    private fun interval(from:ParsedItem,vararg next:ParsedItem,date:String?="2028-04-08"):StructuredItinerary{
        val day=ParsedDay(1,date,items=listOf(from,*next))
        return StructuredItinerary(days=listOf(day),startDate=date,timezone=requireNotNull(from.timezoneId))
    }

    @Test fun datelineNeedsRealArrivalAndRemainsSubjectToTheConnectionWindow(){
        val flight=ParsedItem("越洋飞行",ItemType.TRANSPORT,"00:30",durationMinutes=420,
            timezoneId="Asia/Tokyo",arrivalTimezoneId="Pacific/Honolulu")
        val next=ParsedItem("机场巴士",ItemType.TRANSIT,"13:05",durationMinutes=30,gate=20,
            timezoneId="Pacific/Honolulu",dateShift=-1)
        val hotel=ParsedItem("入住",ItemType.HOTEL,"14:50",durationMinutes=10,timezoneId="Pacific/Honolulu",dateShift=-1)
        val trip=AiImportBoundary().stage(interval(flight,next,hotel)).checkSchedule()
        val lines=trip.dayChecks(trip.days.first()).times
        assertTrue(lines.first().detail,"前一日 12:30" in lines.first().detail)
        assertTrue(lines[1].detail,"前一日 13:05" in lines[1].detail && "余 15 分钟" in lines[1].detail)
        assertTrue(runCatching{interval(flight,next.copy(startTime="12:40")).checkSchedule()}.exceptionOrNull() is DraftConflict)
        assertTrue(runCatching{AiImportBoundary().stage(interval(flight,next.copy(dateShift=1)))}.isFailure)
        assertTrue(runCatching{AiImportBoundary().stage(interval(flight.copy(arrivalTimezoneId=null),next))}.isFailure)
        assertTrue(runCatching{AiImportBoundary().stage(interval(flight,next.copy(timezoneId="Asia/Tokyo")))}.isFailure)
    }

    @Test fun twoCalendarDaysMayPassDuringOneFlightButCannotHideOrdinaryOverlaps(){
        val flight=ParsedItem("越洋飞行",ItemType.TRANSPORT,"23:00",durationMinutes=540,
            timezoneId="Pacific/Honolulu",arrivalTimezoneId="Asia/Tokyo")
        val after=ParsedItem("抵达",ItemType.BUFFER,"03:10",durationMinutes=5,timezoneId="Asia/Tokyo",dateShift=2)
        val plan=AiImportBoundary().stage(interval(flight,after)).checkSchedule()
        assertTrue("2028-04-10 03:00" in plan.dayChecks(plan.days.single()).times[0].detail)
        assertTrue(plan.days.first().mealIssues().isEmpty())
        val first=ParsedItem("公园",startTime="09:00",durationMinutes=60,timezoneId="Asia/Tokyo")
        val second=first.copy(title="塔楼",startTime="09:15",dateShift=1)
        assertTrue(runCatching{interval(first,second).checkSchedule()}.isFailure)
        assertTrue(runCatching{AiImportBoundary().stage(interval(first,second.copy(dateShift=3)))}.isFailure)
        assertTrue(runCatching{AiImportBoundary().stage(interval(first,second.copy(alternative=true)))}.isFailure)
    }

    @Test fun undatedClockChangesDoNotCreateAnEstimatedLandingOrAllowSubtraction(){
        val train=ParsedItem("跨区列车",ItemType.TRANSIT,"22:00",durationMinutes=140,
            timezoneId="Europe/London",arrivalTimezoneId="Europe/Paris")
        val draft=interval(train,date=null).checkSchedule()
        val detail=draft.dayChecks(draft.days.first()).times.first().detail
        assertTrue(detail,"当地钟点待核" in detail && "01:20" !in detail)
        assertTrue(draft.warnings.any{"日期待定" in it && "抵达" in it})
        val raw=train.copy(endTime="01:20",durationMinutes=null)
        assertTrue(runCatching{raw.normalizedTimes()}.isFailure)
        assertTrue(runCatching{AiImportBoundary().stage(interval(raw))}.isFailure)
        val next=ParsedItem("下车",ItemType.BUFFER,"01:30",durationMinutes=5,timezoneId="Europe/Paris",dateShift=1)
        assertTrue(interval(train,next,date=null).shiftConflicts().isNotEmpty())
        assertTrue(interval(train,next).shiftConflicts().isEmpty())
        val unknown=raw.copy(arrivalTimezoneId=null)
        val implicit=interval(unknown,next)
        assertTrue(runCatching{unknown.requireElapsedTravel(implicit.days.first(),implicit,0)}.isFailure)
    }

    @Test fun destinationRegionFromDropoffDoesNotRewriteTheOrigin(){
        val item=raw("""{"days":[{"dayIndex":1,"city":"北岸","items":[
            {"title":"航段","type":"TRANSPORT","startTime":"09:00","durationMinutes":300,
            "city":"北岸","dropoff":"南岸","arrivalTimezoneId":"Asia/Bangkok"}]}]}""")
        val plan=decode(item.regionalDraft(resolve=::regional).data)
        assertEquals("Asia/Tokyo",plan.timezone)
        assertEquals("Asia/Bangkok",plan.days.first().items.first().arrivalTimezoneId)
        val missing=raw(item.toString().replace(",\"arrivalTimezoneId\":\"Asia/Bangkok\"",""))
        val inferred=decode(missing.regionalDraft(resolve=::regional).data)
        assertEquals("Asia/Bangkok",inferred.days.first().items.first().arrivalTimezoneId)
        val noElapsed=raw(missing.toString().replace("\"durationMinutes\":300","\"endTime\":\"11:20\""))
        assertTrue(runCatching{noElapsed.regionalDraft(resolve=::regional)}.exceptionOrNull() is DraftConflict)
        for(wrong in listOf("Asia/Tokyo","JST","+09:00","Etc/GMT-9")){
            val replacement=raw(item.toString().replace("Asia/Bangkok",wrong))
            assertTrue(wrong,runCatching{replacement.regionalDraft(resolve=::regional)}.exceptionOrNull() is DraftConflict)
        }
    }

    private fun raw(text:String)=Json.parseToJsonElement(text).jsonObject

    @Test fun curatedActionsUseElapsedTimeAndRegionalGuidanceGetsTheRealLocalDate(){
        val visit=VisitSource("试算馆","https://example.org/guide","缘由","观察石像","查看壁画","看天窗","出馆")
        val item=ParsedItem("试算馆",startTime="00:55",durationMinutes=80)
        val day=ParsedDay(1,"2028-03-26",items=listOf(item),timezoneId="Europe/London")
        val steps=day.curatedSteps(item,"Europe/London",visit)
        assertEquals(listOf("00:55","02:05","02:35","03:03"),steps.map{it.time})
        assertEquals("2028-03-25",day.localVisitDate(item.copy(dateShift=-1),null))
        val inferred=day.copy(dayIndex=2,date=null)
        assertEquals("2028-03-28",inferred.localVisitDate(item.copy(dateShift=1),"2028-03-26"))
        assertNull(inferred.localVisitDate(item.copy(dateShift=1),null))
        assertTrue(day.copy(date="2028-10-29").curatedSteps(item,"Europe/London",visit).isEmpty())
    }
    private fun decode(value:JsonObject)=Json.decodeFromJsonElement<StructuredItinerary>(value)
    private fun regional(name:String?)=when(name){
        "北岸"->regionFor("Asia/Tokyo","JP")
        "南岸"->regionFor("Asia/Bangkok","TH")
        "西岸"->regionFor("Europe/Paris","FR")
        "港口"->regionFor("Asia/Kuwait","KW")
        "东岸"->regionFor("Europe/London","GB")
        else->null
    }

    @Test fun originalAmountsAreHundredthsEvenForCurrenciesWithDifferentPrecision(){
        assertEquals("1000",moneyAmount(100000L,"JPY"))
        assertEquals("1000.01",moneyAmount(100001L,"JPY"))
        assertEquals("10.10",moneyAmount(1010L,"EUR"))
        assertEquals("10.100",moneyAmount(1010L,"KWD"))
        assertEquals(100000L,moneyMinor("1000.00","JPY"))
        assertEquals(1010L,moneyMinor("10.100","KWD"))
        assertEquals(1255L,moneyMinor("12.55","THB"))
        assertNull(moneyMinor("10.101","KWD"))
        assertNull(moneyMinor("1000.2","JPY"))
        assertNull(moneyMinor("1e8","CNY"))
        assertNull(moneyMinor("922337203685477580","CNY"))
        assertNull(moneyMinor("10","wrong"))
    }

    @Test fun inferFromLocalCountryAndDoNotConflateNativeCostsWithTheBudget(){
        val request=raw("""{"currency":"JPY","budgetAmount":"1500","days":[{"dayIndex":1,"city":"北岸","items":[
            {"title":"旅馆","startTime":"08:00","durationMinutes":20,"costAmount":"1200"},
            {"title":"展馆","city":"南岸","startTime":"10:00","durationMinutes":60,"costAmount":"500.50"},
            {"title":"咖啡","city":"西岸","startTime":"13:00","durationMinutes":20,"costAmount":"4.25"},
            {"title":"画册","city":"港口","costAmount":"1.235","priceNote":"同行总价"}]}]}""")
        val draft=decode(request.regionalDraft(resolve=::regional).data)
        val rows=draft.days.single().items
        assertEquals("Asia/Tokyo",draft.timezone)
        assertEquals(150000L,draft.budgetMinor)
        assertEquals(listOf("JPY","THB","EUR","KWD"),rows.map{it.currency})
        assertEquals(listOf(120000L,50050L,425L,null),rows.map{it.cost})
        assertEquals("Asia/Bangkok",rows[1].timezoneId)
        assertEquals("Europe/Paris",rows[2].timezoneId)
        assertTrue("1.235" in rows[3].priceNote!! && "同行总价" in rows[3].priceNote!!)
        val notes=draft.checkSchedule().warnings
        assertTrue(notes.any{"500.50 THB" in it && "未折算" in it})
        assertTrue(notes.any{"1.235 KWD" in it && "精度" in it})
        val legacy=decode(raw("""{"currency":"JPY","budgetMinor":300000,"days":[{"dayIndex":1,"items":[
            {"title":"旧票据","cost":100001}]}]}""").regionalDraft(resolve=::regional).data)
        assertEquals(100001L,legacy.days.single().items.single().cost)
        assertEquals(300000L,legacy.budgetMinor)
    }

    @Test fun zoneConversionCanAllowEarlierLocalArrivalAndRejectALaterLookingOverlap(){
        val date="2028-04-08"
        fun plan(first:String,second:String)=StructuredItinerary(timezone=first,currency="THB",days=listOf(
            ParsedDay(1,date=date,items=listOf(
                ParsedItem("出发",ItemType.TRANSPORT,startTime="14:00",durationMinutes=90,timezoneId=first),
                ParsedItem("抵达",startTime="14:30",durationMinutes=10,timezoneId=second)
            ))))
        val early=plan("Asia/Tokyo","Asia/Bangkok")
        AiImportBoundary().stage(early).checkSchedule()
        val overlap=plan("Asia/Bangkok","Asia/Tokyo")
        assertThrows(DraftConflict::class.java){AiImportBoundary().stage(overlap)}
        assertThrows(DraftConflict::class.java){overlap.checkSchedule()}
        val gap=early.copy(days=listOf(ParsedDay(1,date="2028-03-26",timezoneId="Europe/Paris",
            items=listOf(ParsedItem("换乘",startTime="02:20",durationMinutes=10)))))
        assertThrows(DraftConflict::class.java){AiImportBoundary().stage(gap)}
        val uncertain=early.copy(days=listOf(ParsedDay(1,items=listOf(
            ParsedItem("出发",startTime="11:00",durationMinutes=20,timezoneId="Europe/Paris"),
            ParsedItem("抵达",startTime="14:00",durationMinutes=15,timezoneId="Asia/Tokyo")))))
        assertTrue(uncertain.checkSchedule().warnings.any{"夏令时" in it})
    }

    @Test fun namedDestinationsRepairAbbreviationsWithoutReinterpretingImportedZonesOrUnknownPrices(){
        fun sample(zone:String)=raw("""{"timezone":"$zone","currency":"CNY","days":[{"dayIndex":1,"city":"东岸",
            "timezoneId":"GMT","items":[{"title":"馆舍","costAmount":"10.50"},
            {"title":"异地分店","city":"没有唯一定位的分店","costAmount":"19.25"}]}]}""")
        val generated=sample("BST").regionalDraft(resolve=::regional)
        val result=decode(generated.data)
        assertEquals("Europe/London",result.timezone)
        assertEquals("Europe/London",result.days.first().timezoneId)
        assertEquals("CNY",result.currency)
        val first=result.days.first().items.first()
        val last=result.days.first().items.last()
        assertEquals("GBP",first.currency)
        assertEquals(1050L,first.cost)
        assertNull(last.cost)
        assertTrue("19.25" in last.priceNote!! && "币种不明" in last.priceNote!!)
        val original=sample("Asia/Bangkok").regionalDraft(true,::regional)
        assertEquals("Asia/Bangkok",decode(original.data).timezone)
        assertEquals("GMT",decode(original.data).days.first().timezoneId)
        assertTrue(original.notices.any{"票面" in it})
        assertThrows(DraftConflict::class.java){
            raw("""{"timezone":"XYZ","days":[{"dayIndex":1,"items":[]}]}""").regionalDraft(resolve=::regional)
        }
    }

    private val london=TripEntity("t","合成时区",TripStatus.DRAFT,defaultTimezoneId="Europe/London",createdAt="",updatedAt="")
    private val spring=DayEntity("d","t",1,date="2028-03-26",sortOrder=1)
    private val museum=ItemEntity("m","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"展馆",
        startLocalTime="00:50",durationMinutes=60,sortOrder=1,createdAt="",updatedAt="")

    @Test fun springTransitionRespectsElapsedTimeFromDraftToStepValidationAndTravelLabel(){
        val book=Book(london,listOf(spring),listOf(museum))
        assertEquals("02:50",book.ticketArrive(museum))
        assertEquals("02:05",book.stepAt(museum,15L))
        assertEquals(15,book.elapsedStep(museum,"02:05"))
        assertNull(book.elapsedStep(museum,"01:20"))
        val start=book.at(museum)!!
        assertNotNull(VisitWindow(null,LocalTime.parse("02:30")).check(start,60))
        assertNull(VisitWindow(null,LocalTime.parse("02:50")).check(start,60))
        val row="""{"title":"展馆","startTime":"00:50","endTime":"02:50",
            "visit":[[0,"看碑文"],[15,"看石塔"],[50,"从庭院离开"]]}"""
        val text="""初步预览
            @@PLAN
            {"timezone":"Europe/London","currency":"GBP","startDate":"2028-03-26","days":[{"dayIndex":1,"items":[$row]}]}"""
        val turn=Exchange("3月26日看展",null).interpret(text,null)
        val plan=turn.plan!!
        val item=plan.days.first().items.single()
        assertEquals(60,item.durationMinutes)
        assertEquals(listOf("00:50","02:05","02:40"),item.guidance.map{it.time})
        assertTrue(plan.dayChecks(plan.days.first()).times.single().detail.contains("时钟调整"))
        val full=DraftAssembly(turn).final(raw("""{"summary":"保留原版"}"""))
        val restored=turn.interpret(full,null).plan!!
        assertEquals(item,restored.days.first().items.single())
        val booking=museum.copy(startLocalTime="23:00",durationMinutes=180,timezoneId="Asia/Tokyo")
        assertEquals("次日 02:00",book.ticketArrive(booking))
        assertEquals("次日 00:00",book.ticketArrive(booking,"Asia/Bangkok"))
    }

    @Test fun overlapNeedsAnOffsetAndUntimedConnectionsCannotAssumeSummerTime(){
        val autumn=spring.copy(date="2028-10-29")
        val first=museum.copy(startLocalTime="00:30")
        val overlap=first.copy(id="x",startLocalTime="01:30")
        val calendar=Book(london,listOf(autumn),listOf(first,overlap))
        assertNull(calendar.at(overlap))
        assertNull(calendar.stepAt(first,60L))
        assertNull(calendar.elapsedStep(first,"01:30"))
        assertTrue(calendar.ticketArrive(first)!!.contains("UTC+01:00"))
        assertNull(calendar.gapTo(first,overlap))
        val uncertain=calendar.copy(days=listOf(autumn.copy(date=null)))
        assertNull(uncertain.ticketArrive(first,"Asia/Tokyo"))
        assertNull(uncertain.gapTo(first,overlap.copy(timezoneId="Asia/Tokyo")))
        assertEquals("01:30",uncertain.ticketArrive(first))
    }

    @Test fun originalCountryQuotesSurviveIncrementalReviewAndNeverChangeHistoricalUnits(){
        val turn=Exchange("两天行程",null)
        val draft=DraftAssembly(turn)
        val first="""{"plan":{"timezone":"Asia/Kuwait","currency":"KWD","budgetAmount":"20.135",
            "days":[{"dayIndex":1,"items":[{"title":"艺术馆","startTime":"10:00","durationMinutes":60,
            "currency":"JPY","costAmount":"1200"}]}]}}"""
        val initial=draft.publish(raw(first)).plan!!
        assertNull(initial.budgetMinor)
        assertEquals("20.135",initial.originalBudgetQuote())
        val next=raw("""{"plan":{"days":[{"dayIndex":2,"items":[{"title":"公园","startTime":"12:00","durationMinutes":20}]}]}}""")
        val revised=draft.publish(next).plan!!
        assertEquals(initial.days.first(),revised.days.first())
        assertEquals("20.135",revised.originalBudgetQuote())
        assertEquals(1,revised.warnings.count{"20.135" in it})
        assertThrows(DraftConflict::class.java){draft.publish(raw("""{"plan":{"currency":"JPY"}}"""))}
        val final=draft.final(raw("""{"summary":"供确认"}"""))
        assertEquals(revised,turn.interpret(final,null).plan)
    }

    @Test fun patchEstimatesRequireAnExplicitUnitAndLeavePaidReceiptsIntact(){
        val book=Book(london,listOf(spring),listOf(museum.copy(expectedCostMinor=2300L,currency="EUR")))
        val turn=Exchange("更新展馆费用",null)
        fun cost(fields:String,b:Book=book)=turn.interpret("费用预览\n@@PATCH\n"+
            """[{"kind":"stop","id":"m","set":{$fields}}]""",b)
        val change=cost(""""costAmount":"1250","currency":"JPY"""")
        assertEquals("125000",change.patch.single().set["expectedCostMinor"])
        val revised=book.withChanges(book.propose(change.patch,true,turn.question))
        assertEquals(listOf("-23.00 EUR","+1250 JPY"),book.moneyChanges(revised))
        assertThrows(DraftConflict::class.java){cost(""""costAmount":"100"""")}
        assertThrows(DraftConflict::class.java){cost(""""currency":"JPY"""")}
        assertThrows(DraftConflict::class.java){cost(""""expectedCostMinor":"1250"""")}
        val paid=book.copy(items=listOf(museum.copy(actualCostMinor=20_001L,currency="JPY")))
        assertThrows(DraftConflict::class.java){cost(""""costAmount":"1250","currency":"JPY"""",paid)}
        val note=cost(""""costAmount":"1.235","currency":"KWD"""",book.copy(items=listOf(museum))).patch.single()
        assertFalse("expectedCostMinor" in note.set)
        assertTrue("1.235" in note.set.getValue("priceNote"))
    }
}
