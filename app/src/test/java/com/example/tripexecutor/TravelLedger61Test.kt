package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.settleDock
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class TravelLedger61Test {
    private val trip=TripEntity("trip","演练",TripStatus.DRAFT,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("day","trip",1,sortOrder=1000)
    private val anchors=listOf(104f,324f,552f)

    @Test fun outerSwipeWithDroppedLastEventStillReachesTheIntendedDock(){
        assertEquals(0,settleDock(anchors,552f,222f,222f))
        assertEquals(2,settleDock(anchors,104f,433f,433f))
        assertEquals(1,settleDock(anchors,552f,291f,291f))
        assertEquals(1,settleDock(anchors,104f,340f,385f))
        assertEquals(1,settleDock(anchors,552f,220f,302f))
        assertEquals(0,settleDock(anchors,324f,271f,153f))
    }

    @Test fun longBatchCanBePreviewedWithoutChangingOrOmittingStops(){
        val original=Book(trip,listOf(day),(1..540).map { item("s$it",null,15).copy(sortOrder=it*1000) })
        val changes=original.propose(original.items.map { Op("stop",it.id,mapOf("notes" to "观察门楼 ${it.id}")) },true)
        original.requirePlannerSafe(changes)
        val next=original.withChanges(changes)
        assertEquals(540,changes.size)
        assertTrue(original.items.all{it.notes==null})
        assertTrue(next.items.all{it.notes=="观察门楼 "+it.id})
        assertEquals(original.route.map{it.id},next.route.map{it.id})
    }

    @Test fun ratesConvertSubtotalsOnceAndUnresolvedAmountsStayVisible() {
        val rows=listOf(
            item("tea",null,15).copy(actualCostMinor=100L,currency="EUR"),
            item("tour",null,15).copy(actualCostMinor=100L,currency="EUR"),
            item("rail",null,15).copy(actualCostMinor=210000L,currency="JPY"),
            item("meal",null,15).copy(actualCostMinor=500L,expectedCostMinor=400L),
            item("reserve",null,15).copy(expectedCostMinor=200L,currency="GBP"))
        val calc=SummaryCalculator()
        val rates=listOf(ExchangeRateEntity("trip","EUR","CNY",7.285,""),
            ExchangeRateEntity("trip","GBP","CNY",Double.NaN,""))
        val result=calc.calculate(rows,rates,"CNY")
        assertEquals(1957L,result.actualBaseMinor)
        assertEquals(400L,result.expectedBaseMinor)
        assertEquals(210000L,result.actualByCurrency["JPY"])
        assertEquals(setOf("JPY"),result.unconvertedActual)
        assertEquals(setOf("GBP"),result.unconvertedExpected)
        val extreme=calc.calculate(rows,rates+ExchangeRateEntity("trip","JPY","CNY",1e99,""),"CNY")
        assertEquals(result.actualBaseMinor,extreme.actualBaseMinor)
        assertEquals(result.unconvertedActual,extreme.unconvertedActual)
        assertEquals(4600L,calc.calculate(listOf(rows[2].copy(actualCostMinor=100000L)),
            listOf(ExchangeRateEntity("trip","JPY","CNY",.046,"")),"CNY").actualBaseMinor)
    }

    @Test fun reportingCurrencyCannotRetagAnExistingReceipt() {
        val b=Book(trip,listOf(day),listOf(
            item("paid",null,25).copy(actualCostMinor=1234L,status=ItemStatus.COMPLETED),
            item("expected",null,25).copy(expectedCostMinor=2450L),
            item("hotel",null,5).copy(currency="JPY",actualCostMinor=180000L)))
        val op=listOf(Op("trip",trip.id,mapOf("baseCurrency" to "EUR")))
        val changed=b.propose(b.preserveExpenseUnits(op),false)
        assertEquals(3,changed.size)
        val revised=b.withChanges(changed)
        assertEquals("EUR",revised.trip.baseCurrency)
        assertEquals("CNY",revised.stop("paid")!!.currency)
        assertEquals(1234L,revised.stop("paid")!!.actualCostMinor)
        assertEquals("CNY",revised.stop("expected")!!.currency)
        assertEquals("JPY",revised.stop("hotel")!!.currency)
        assertTrue(runCatching{b.requirePlannerSafe(b.propose(op,true))}.isFailure)
    }

    @Test fun destinationClocksFollowTheTicketAcrossTheDateLine() {
        val d=day.copy(date="2027-01-10",timezoneId="Asia/Tokyo")
        val row=ParsedItem("跨日航班",ItemType.TRANSIT,"21:15",durationMinutes=420,
            boarding="成田",dropoff="檀香山",arrivalTimezoneId="Pacific/Honolulu")
            .itineraryRow("flight","trip",d,1000,"","AI",defaultZoneId=trip.defaultTimezoneId)
        val b=Book(trip,listOf(d),listOf(row))
        assertEquals("09:15",b.ticketArrive(row))
        assertEquals("09:15",row.stationView(null,day=d).end)
        assertEquals("Asia/Tokyo → Pacific/Honolulu",row.clockZones(d,trip.defaultTimezoneId))
        assertEquals("前一日 21:15",b.ticketArrive(row.copy(startLocalTime="09:15")))
        assertEquals("次日 23:15",b.ticketArrive(row.copy(timezoneId="Pacific/Honolulu",arrivalTimezoneId="Asia/Tokyo")))
        assertNull(b.ticketArrive(row.copy(durationMinutes=null,endLocalTime="09:15")))
        val replaced=b.withChanges(b.propose(listOf(Op("stop",row.id,mapOf("dropoff" to "新站"))),false))
        assertNull(replaced.stop(row.id)!!.arrivalTimezoneId)
        assertEquals("Pacific/Honolulu",b.stop(row.id)!!.arrivalTimezoneId)
    }

    @Test fun endOnlyAcrossZonesStaysUnresolvedAndSkippedMinutesAreNotInvented() {
        val d=day.copy(date="2027-03-28",timezoneId="Europe/London")
        val raw=ParsedItem("列车",ItemType.TRANSIT,"00:30","03:00")
        fun materialize(i:ParsedItem)=i.itineraryRow("rail","trip",d,1000,"","AI")
        assertEquals(90,materialize(raw).durationMinutes)
        assertNull(materialize(raw.copy(endTime="01:30")).durationMinutes)
        val through=materialize(raw.copy(arrivalTimezoneId="Europe/Paris"))
        val b=Book(trip,listOf(d),listOf(through))
        assertNull(through.durationMinutes)
        assertNull(b.ticketArrive(through))
        assertTrue(b.issues().any{"到达时间待核" in it})
        val known=through.copy(arrivalTimezoneId="Asia/Tokyo",durationMinutes=120)
        assertEquals("11:30",b.ticketArrive(known))
        assertNull(b.copy(days=listOf(d.copy(date=null))).ticketArrive(known))
        assertNull(materialize(raw.copy(type=ItemType.FOOD,arrivalTimezoneId="Asia/Tokyo")).arrivalTimezoneId)
    }

    @Test fun sortNewDepartureByInstantAndKeepTheLandingDate() {
        val d=day.copy(date="2027-01-10",timezoneId="Asia/Tokyo")
        val row=item("out","21:15",420,ItemType.TRANSIT).copy(sortOrder=1000,arrivalTimezoneId="Pacific/Honolulu")
        val local=ParsedItem("落地",startTime="10:00",timezoneId="Pacific/Honolulu",dateShift=0)
            .itineraryRow("walk","trip",d,2000,"","AI")
        assertFalse(local.beforeStop(row,d,trip.defaultTimezoneId))
        val b=Book(trip,listOf(d),listOf(row))
        val p=b.propose(listOf(Op("stop",set=mapOf("title" to local.title,"dayId" to d.id,
            "type" to local.type.name,"startLocalTime" to "10:00","timezoneId" to "Pacific/Honolulu"))),false)
        assertEquals(listOf("out","落地"),b.withChanges(p).on(d.id).map{it.title})
        assertTrue(local.copy(dateShift=-1).beforeStop(row,d,trip.defaultTimezoneId))
    }

    @Test fun aRepairMovesTimedStepsAndPreservesTheInputForUndo() {
        val before=item("first","09:00",30).copy(sortOrder=1000)
        val steps=Json.encodeToString(listOf(Beat("a","09:45","园内入口"), Beat("b","10:05","前往二层")))
        val second=item("walk","09:45",40).copy(sortOrder=2000,editedSteps=steps,approach=10)
        val b=Book(trip,listOf(day),listOf(before,second))
        val changes=b.propose(listOf(Op("stop",before.id,mapOf("durationMinutes" to "70")),
            Op("stop",second.id,mapOf("notes" to "现场核对"))),true)
        val repaired=b.repair(changes)
        assertEquals(2,repaired.size)
        val moved=b.withChanges(repaired).stop(second.id)!!
        assertEquals("10:20",moved.startLocalTime)
        assertEquals("现场核对",moved.notes)
        assertEquals(listOf("10:20","10:40"),moved.beats().map{it.time})
        assertEquals(second.row(),repaired.single{it.id==second.id}.before)
        assertEquals(steps,second.editedSteps)
    }

    @Test fun wheelRespectsSkippedMinutesAndLongOrCrossZoneTrips() {
        val d=day.copy(date="2027-03-28",timezoneId="Europe/London")
        val visit=item("morning","00:30",90)
        val b=Book(trip,listOf(d),listOf(visit))
        assertFalse(b.durationWheel(visit))
        assertEquals(90,b.wheelMinutes(visit,180,elapsed=false))
        assertNull(b.wheelMinutes(visit,90,elapsed=false))
        val ticket=visit.copy(type=ItemType.TRANSIT,arrivalTimezoneId="Europe/Paris")
        assertTrue(b.durationWheel(ticket))
        assertEquals(90,b.wheelMinutes(ticket,90,elapsed=true))
        assertTrue(b.durationWheel(visit.copy(durationMinutes=1800)))
        assertNull(b.wheelMinutes(ticket,10081,elapsed=true))
    }

    @Test fun knownTimeChangeIsUsedOnCardsAndInScheduleChecks() {
        val d=day.copy(date="2027-03-28",timezoneId="Europe/London")
        val row=item("via", "00:30",90)
        assertEquals("03:00",row.stationView(null,day=d,defaultZoneId=trip.defaultTimezoneId).end)
        val b=Book(trip,listOf(d),listOf(row))
        assertEquals("03:00",b.stepAt(row,90))
        assertEquals(90,b.elapsedStep(row,"03:00"))
        assertNull(b.elapsedStep(row,"01:45"))
        assertTrue(b.copy(items=listOf(row.copy(startLocalTime="01:45"))).issues().any{"时区" in it})
    }
}
