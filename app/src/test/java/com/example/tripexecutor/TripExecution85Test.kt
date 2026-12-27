package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import com.example.tripexecutor.provider.*
import org.junit.Assert.*
import org.junit.Test

class TripExecution85Test {
    private val trip = TripEntity("t", "水乡", TripStatus.DRAFT, defaultTimezoneId = "Asia/Shanghai",
        createdAt = "", updatedAt = "")
    private val day = DayEntity("d", "t", 1, date = "2027-01-10", sortOrder = 1)
    private val current = ItemEntity("v", "t", "d", PoolState.SCHEDULED, ItemType.SIGHTSEEING,
        "水乡", startLocalTime = "09:00", durationMinutes = 60, sortOrder = 1,
        minDurationMinutes = 60, status = ItemStatus.ACTIVE, createdAt = "", updatedAt = "")
    private val tea = current.copy(id = "c", title = "下午茶", type = ItemType.FOOD,
        status = ItemStatus.PLANNED, startLocalTime = "10:30", durationMinutes = 50,
        minDurationMinutes = 30, approach = 10, extraMinutes = 5, sortOrder = 2)
    private val train = tea.copy(id = "r", title = "归程", type = ItemType.TRANSIT,
        startLocalTime = "12:25", boarding = "广州南站", dropoff = "长沙南站",
        approach = 20, gate = 45, extraMinutes = 0, purchased = true, sortOrder = 3)
    private val book = Book(trip, listOf(day), listOf(current, tea, train))

    @Test fun explicitlyRenamingTheSamePinDoesNotReplanOrLoseProvenance(){
        val visit=StationSources(emptyList(),cloudVisit="1".repeat(64),incomingReceipt="2".repeat(64))
        val saved=tea.copy(travelEvidence=visit.stored(),sourceType="ALONG",latitude=22.83,longitude=113.24,
            datum="WGS84",city="顺德",photoUri="file:private")
        val initial=book.copy(items=listOf(current,saved,train))
        val words="这站改名为河边下午茶"
        val request=initial.local(words,saved.id,day.id)
        val changes=initial.propose(request.changes,true,words)
        initial.requirePlannerSafe(changes)
        val after=initial.withChanges(changes)
        val renamed=checkNotNull(after.stop(saved.id))
        assertEquals("河边下午茶",renamed.title)
        assertEquals(saved.title,renamed.routeTitle())
        assertEquals(saved.latitude,renamed.latitude)
        assertEquals(saved.photoUri,renamed.photoUri)
        assertEquals(saved.choiceKey(null),renamed.choiceKey(null))
        val point=renamed.copy(type=ItemType.SIGHTSEEING)
        assertEquals(saved.copy(type=ItemType.SIGHTSEEING).lookupKey(null),point.lookupKey(null))
        assertFalse(point.lookupKey(null).orEmpty().contains("河边下午茶"))
        assertEquals(saved.stationAlbumKey(trip,null),renamed.stationAlbumKey(trip,null))
        assertEquals(visit.incomingReceipt,renamed.stationSources()?.incomingReceipt)
        assertEquals(saved.approach,renamed.approach)
        assertEquals(train,after.stop(train.id))
        assertTrue(initial.connectionChanges(after).isEmpty())
        assertEquals("另一个地方",renamed.copy(title="另一个地方").routeTitle())
        val restored=after.withChanges(after.propose(listOf(Op("stop",saved.id,mapOf("title" to saved.title))),true,"改名为下午茶"))
        assertEquals(visit,restored.stop(saved.id)?.stationSources())
    }

    @Test fun actualReplacementIsNotJustARenameEvenWithTheSameTime(){
        val old=tea.copy(photoUri="file:private",latitude=22.83,longitude=113.24,datum="WGS84",city="顺德",sourceType="ALONG",
            travelEvidence=StationSources(emptyList(),cloudVisit="1".repeat(64),incomingReceipt="2".repeat(64)).stored())
        val initial=book.copy(items=listOf(current,old,train.copy(purchased=false)))
        val next=initial.withChanges(initial.propose(listOf(Op("stop",tea.id,mapOf("title" to "新餐馆"))),true,"不要改名，换成新餐馆"))
        assertNull(next.stop(tea.id)?.photoUri)
        assertEquals(old.photoUri,next.on(null).single().photoUri)
        assertNull(next.stop(tea.id)?.latitude)
        assertNull(next.stop(tea.id)?.stationSources()?.incomingReceipt)
        assertNull(next.stop(train.id)?.approach)
        assertEquals(2,initial.connectionChanges(next).size)
    }

    @Test fun quickChangesAreBoundedAndNeverTurnARequestForAdviceIntoAnEdit(){
        assertEquals(ClockRequest(35,true),"这站多逛三十五分钟".clockRequest())
        assertEquals(ClockRequest(30,true),"多待半小时".clockRequest())
        assertEquals(ClockRequest(60,true),"多玩一小时".clockRequest())
        assertEquals(ClockRequest(-20),"提前20分钟到达".clockRequest())
        assertEquals(ClockRequest(15),"我晚了一刻钟".clockRequest())
        for(words in listOf("晚了 10 分钟，别改","想多玩半小时，帮我找替代","提前10分钟提醒我",
            "还可以多逛30分钟吗？","如果延误1小时","多逛十十分钟","延长到35分钟","多待35分钟，酒店不动"))
            assertNull(words,words.clockRequest())
        val active=book.local("多逛35分钟",current.id,day.id)
        assertEquals(book.disruption(day.id,current.id,35,false).changes,active.changes)
        assertTrue(active.answer,"多停留 35 分钟" in active.answer)
        assertTrue(book.local("早到20分钟",current.id,day.id).changes.isEmpty())
        assertTrue(book.local("多逛35分钟，别动后面",current.id,day.id).changes.isEmpty())
        assertEquals("35",book.local("停留35分钟",tea.id,day.id).changes.single().set["durationMinutes"])
        assertTrue(book.local("这站多逛900分钟",current.id,day.id).changes.isEmpty())
        assertNull("不要改名，换成新餐馆".requestedLabel())
        val replacement=book.local("不要改名，换成新餐馆",tea.id,day.id)
        assertEquals("新餐馆",replacement.changes.single().set["title"])
    }

    @Test fun stayingLongerPreservesStartAndAccountsForTheConnectionToATicket(){
        val original=current.copy(status=ItemStatus.PLANNED)
        val schedule=book.copy(items=listOf(original,tea,train))
        val question="想多逛35分钟"
        val proposal=schedule.local(question,original.id,day.id)
        assertEquals(proposal.answer,2,proposal.changes.size)
        val changes=schedule.propose(proposal.changes,true,question)
        schedule.requirePlannerSafe(changes)
        val changed=schedule.withChanges(changes)
        assertEquals("09:00",changed.stop(original.id)?.startLocalTime)
        assertEquals(95,changed.stop(original.id)?.durationMinutes)
        assertEquals("10:50",changed.stop(tea.id)?.startLocalTime)
        assertEquals(30,changed.stop(tea.id)?.durationMinutes)
        assertEquals(train,changed.stop(train.id))
        assertTrue(changed.issues().isEmpty())
        val short=schedule.local("多玩10分钟",original.id,day.id)
        assertEquals(mapOf("durationMinutes" to "70"),short.changes.single().set)
        val closed=schedule.copy(items=listOf(original.copy(closingTime="10:20"),tea,train))
        val blocked=closed.local(question,original.id,day.id)
        assertTrue(blocked.answer,"闭馆前还差 15 分钟" in blocked.answer && blocked.changes.isEmpty())
        val missed=schedule.local("多逛50分钟",original.id,day.id)
        assertTrue(missed.answer,missed.changes.isEmpty() && "还差 15 分钟" in missed.answer)
    }

    @Test fun bothDelayEntriesConsumeOnlyNetSlack() {
        val direct = book.delayChanges(current, 35)
        val suggestion = book.disruption(day.id, current.id, 35, false)
        assertTrue(suggestion.answer, suggestion.changes.isNotEmpty())
        val viaAssistant = book.propose(suggestion.changes, true)
        for (delta in listOf(direct, viaAssistant)) {
            val changed = book.withChanges(delta)
            assertEquals("10:50", changed.stop(tea.id)?.startLocalTime)
            assertEquals(30, changed.stop(tea.id)?.durationMinutes)
            assertEquals(current, changed.stop(current.id))
            assertEquals(train, changed.stop(train.id))
        }
    }

    @Test fun preserveSlackAndNeverTurnAConflictIntoACancellation() {
        assertTrue(book.delayChanges(current,10).isEmpty())
        assertTrue("不变" in book.disruption(day.id,current.id,10,false).answer)
        assertTrue(book.disruption(day.id,current.id,-20,false).changes.isEmpty())
        val tooLate=book.disruption(day.id,current.id,50,false)
        assertTrue(tooLate.changes.isEmpty())
        assertTrue(tooLate.answer,"还差 15 分钟" in tooLate.answer)
        assertEquals(20,book.adjustDay(current,35).shortened)
        assertEquals(15,book.adjustDay(current,35).freeMinutes)
        for(locked in listOf(tea.copy(purchased=true),tea.copy(priority=Priority.MUST_GO),
            tea.copy(actualCostMinor=300),tea.copy(bookingNote="已预约"),tea.copy(bufferLocked=true))){
            val changed=book.copy(items=listOf(current,locked,train))
            assertThrows(IllegalArgumentException::class.java){changed.delayChanges(current,35)}
        }
    }

    @Test fun actualVisitRetainsItsCheckInButInvalidatesTheOriginalBusEvenInsideSlack(){
        val at=current.copy(arrivedAt="2027-01-10T01:00:00Z")
        val bus=tea.copy(sourceType="ALONG｜抵达公交 109路",arrivalHint="按原时刻乘车")
        val before=book.copy(items=listOf(at,bus,train))
        val plan=before.adjustDay(at,10)
        assertTrue(plan.needsReview)
        assertFalse(kotlinx.serialization.json.Json.encodeToString(Op.serializer(),plan.ops.single()).contains("fromDelay"))
        val changed=before.withChanges(before.delayChanges(at,10))
        val adjusted=requireNotNull(changed.stop(bus.id))
        assertEquals(at,changed.stop(at.id))
        assertEquals(tea.startLocalTime,adjusted.startLocalTime)
        assertEquals(20L,changed.gapTo(at,adjusted))
        assertEquals(10,changed.departureOffset(at))
        assertEquals(0,before.departureOffset(at))
        assertEquals("公交",adjusted.preferredMode())
        assertNull(adjusted.approach)
        assertNull(adjusted.arrivalHint)
        assertEquals(ConnectionCause.DEPARTURE,before.connectionChanges(changed).single().cause)
        val different=at.copy(entranceNote="新出口")
        assertEquals(0,changed.copy(items=listOf(different,adjusted,train)).departureOffset(different))
        val done=at.copy(status=ItemStatus.COMPLETED,actualCompletedAt="2027-01-10T02:13:02Z")
        assertEquals(14,changed.copy(items=listOf(done,adjusted,train)).departureOffset(done))
        val ticket=bus.copy(purchased=true)
        val locked=book.copy(items=listOf(at,ticket,train))
        val blocked=locked.disruption(day.id,at.id,10,false)
        assertTrue(blocked.answer,blocked.changes.isEmpty() && "核对" in blocked.answer)
    }

    @Test fun activeWalkingForecastDoesNotSpendTheSameSlackTwice(){
        val later=book.withChanges(book.delayChanges(current,35))
        val cafe=checkNotNull(later.stop(tea.id))
        assertEquals(15L,later.gapTo(current,cafe))
        assertEquals(10,later.plannedApproach(cafe))
        assertTrue(later.issues().isEmpty())
        assertTrue("还差 5 分钟" in later.disruption(day.id,current.id,5,false).answer)
    }

    @Test fun scheduledLegIsRecheckedAfterMidnightButWalkingSurvives() {
        val bus=tea.copy(sourceType="ALONG｜抵达公交 线路",arrivalHint="乘末班车")
        val walk=train.copy(purchased=false,sourceType="ALONG｜抵达步行")
        val before=book.copy(items=listOf(current,bus,walk))
        val shift=before.propose(listOf(Op("stop",current.id,mapOf("durationMinutes" to "95"))),false)
        val after=before.withChanges(shift)
        assertNull(after.stop(bus.id)?.approach)
        assertNull(after.stop(bus.id)?.arrivalHint)
        assertEquals("ALONG｜抵达公交",after.stop(bus.id)?.sourceType)
        assertEquals(walk,after.stop(walk.id))
        val changedDate=before.withChanges(before.propose(listOf(Op("day",day.id,mapOf("date" to "2027-01-11"))),false))
        assertNull(changedDate.stop(bus.id)?.approach)
        assertEquals(20,changedDate.stop(walk.id)?.approach)
        val onlyNote=before.propose(listOf(Op("stop",current.id,mapOf("notes" to "多拍几张"))),false)
        assertEquals(listOf(current.id),onlyNote.map{it.id})
    }

    @Test fun movingTheLastBusCannotLeaveALockedTicketWithAnOldClock(){
        val fixed=train.copy(sourceType="ALONG｜抵达公交 末班",arrivalHint="赶最后一班")
        val original=book.copy(items=listOf(current,tea,fixed))
        val shift=listOf(Op("stop",tea.id,mapOf("durationMinutes" to "55")))
        val changes=original.propose(shift,true)
        assertThrows(IllegalArgumentException::class.java){original.requirePlannerSafe(changes)}
        val reviewed=original.withChanges(original.propose(shift,false))
        val ticket=requireNotNull(reviewed.stop(fixed.id))
        assertNull(ticket.approach)
        assertNull(ticket.arrivalHint)
        assertEquals("公交",ticket.preferredMode())
        assertEquals(true,ticket.purchased)
        assertEquals(fixed.startLocalTime,ticket.startLocalTime)
    }

    @Test fun overnightHotelOnlyPropagatesThroughADependentMorning(){
        val bed=current.copy(title="夜宿",type=ItemType.HOTEL,startLocalTime="22:00",durationMinutes=540)
        val day2=day.copy(dayIndex=2,id="tomorrow",date="2027-01-11",sortOrder=2)
        val ferry=train.copy(dayId=day2.id,title="早班轮渡",service="轮渡",boarding="北码头",dropoff="南码头",
            type=ItemType.TRANSIT,gate=30,startLocalTime="08:00")
        val crossing=book.copy(days=listOf(day,day2),items=listOf(bed,ferry))
        assertEquals(10,crossing.adjustDay(bed,10).freeMinutes)
        val delay=crossing.disruption(day.id,bed.id,35,false)
        assertTrue(delay.answer,"还差 25 分钟" in delay.answer && delay.changes.isEmpty())
        val distant=crossing.copy(items=listOf(bed,ferry.copy(startLocalTime="14:00",approach=null)))
        assertTrue(distant.adjustDay(bed,35).ops.isEmpty())
        assertNull(distant.adjustDay(bed,35).protectedId)
        val blocked=book.copy(items=listOf(current,tea.copy(openingHoursRaw="11:00 后开放",lastEntry="16:00")))
        assertTrue(blocked.adjustDay(current,-30).ops.isEmpty())
    }

    @Test fun insertionCreatesExactlyTwoNewPairsAndLeavesTheNextDayAlone(){
        val day2=day.copy(dayIndex=2,id="tomorrow",date="2027-01-11",sortOrder=2)
        val repeat=tea.copy(dayId=day2.id,id="otherDay")
        val prior=route.copy(days=listOf(day,day2),items=route.items+repeat)
        val patch=prior.propose(listOf(Op("stop",set=mapOf("title" to "临时买水","dayId" to day.id,
            "startLocalTime" to "10:15","durationMinutes" to "5","type" to "SHOPPING"))),false)
        val revised=prior.withChanges(patch)
        val moves=prior.connectionChanges(revised)
        assertEquals(listOf("临时买水",tea.title),moves.map{it.to.title})
        assertTrue(moves.all{it.planned==null})
        assertEquals(20,revised.stop(last.id)?.approach)
        assertEquals(10,revised.stop(repeat.id)?.approach)
    }

    @Test fun closingTimeAndArrivalReserveAreSeparate(){
        val cafe=tea.copy(closingTime="11:25")
        val closing=book.copy(items=listOf(current,cafe))
        val move=closing.adjustDay(current,35)
        assertEquals(15,move.shortened)
        val changed=closing.withChanges(closing.delayChanges(current,35))
        assertEquals(35,changed.stop(tea.id)?.durationMinutes)
        assertTrue(changed.issues().isEmpty())
        val deadline=book.copy(items=listOf(current,cafe.copy(lastEntry="10:35")))
        val blocked=deadline.disruption(day.id,current.id,35,false)
        assertTrue(blocked.answer,"最晚入场" in blocked.answer && blocked.changes.isEmpty())
        val missing=book.copy(items=listOf(current,tea.copy(approach=null)))
        assertTrue("路程未核实" in missing.disruption(day.id,current.id,35,false).answer)
    }

    private val last=tea.copy(id="end",title="江边",startLocalTime="12:00",approach=20,sortOrder=3)
    private val route=book.copy(items=listOf(current,tea,last))
    private fun check(leg:ChangedConnection)=ReviewedRoad(leg,"步行",
        RouteResult(listOf(GeoPoint(22.91,113.21),GeoPoint(22.92,113.22)),42,1800,true,"离线 OSM"),
        LegRevision(0,0),null,null)

    @Test fun onlyTouchBothNeighboursAndNeverSumTwoOldLegs(){
        val extra=last.copy(id="far",sortOrder=4,startLocalTime="14:00")
        val prior=route.copy(items=route.items+extra)
        val swap=prior.propose(listOf(Op("stop",tea.id,mapOf("title" to "新餐馆","address" to "新街3号"))),false)
        val next=prior.withChanges(swap)
        val rows=prior.connectionChanges(next)
        assertEquals(listOf(tea.id,last.id),rows.map{it.to.id})
        assertTrue(rows.all{it.cause==ConnectionCause.ENDPOINT && it.needsCheck && it.planned==null})
        assertEquals(extra,next.stop(extra.id))
        val remove=prior.propose(listOf(Op("stop",tea.id,delete=true)),false)
        val deleted=prior.withChanges(remove)
        val leg=prior.connectionChanges(deleted).single()
        assertEquals(current.id,leg.from.id)
        assertEquals(last.id,leg.to.id)
        assertNull(leg.planned)
        val road=check(leg)
        val review=Review(prior,remove,false).withRoads(listOf(road))
        val changed=prior.withChanges(review.changes)
        assertNull(changed.stop(tea.id))
        assertEquals(42,changed.plannedApproach(changed.stop(last.id)!!))
        assertEquals(73L,prior.connectionChanges(changed).single().net)
        assertEquals(20,prior.stop(last.id)?.approach)
        assertThrows(IllegalArgumentException::class.java){Review(prior,swap,false).withRoads(listOf(road))}
        assertThrows(IllegalArgumentException::class.java){Review(prior,remove,false).withRoads(listOf(road,road))}
        assertThrows(IllegalArgumentException::class.java){
            Review(prior,remove,false).withRoads(listOf(road.copy(reply=road.reply.copy(source="直线推测"))))
        }
    }

    @Test fun skippedVisitRequiresANewExplicitPairEvenWithTheSamePlaceName(){
        val skip=route.propose(listOf(Op("stop",tea.id,mapOf("status" to "SKIPPED"))),false)
        val pending=route.withChanges(skip)
        assertNull(pending.plannedApproach(pending.stop(last.id)!!))
        val leg=route.connectionChanges(pending).single()
        val fixed=route.withChanges(Review(route,skip,false).withRoads(listOf(check(leg))).changes)
        val destination=fixed.stop(last.id)!!
        assertFalse(fixed.skippedOrigin(destination))
        assertEquals(42,fixed.plannedApproach(destination))
        val stale=fixed.copy(items=fixed.items.map{if(it.id==current.id)it.copy(id="other") else it})
        assertNull(stale.plannedApproach(destination))
        val gate=fixed.propose(listOf(Op("stop",current.id,mapOf("entranceNote" to "南门"))),false)
        val after=fixed.withChanges(gate)
        assertNull(after.stop(last.id)?.stationSources()?.reviewedOrigin)
        assertNull(after.plannedApproach(after.stop(last.id)!!))
    }

    @Test fun unknownRoadNeverDisplaysCalendarGapAsTravel() {
        val stop = tea.copy(startLocalTime = "10:45", approach = null, extraMinutes = null)
        val view = book.connectionView(current, stop, "步行")
        val label = book.legTiming(current, stop).caption(view, false, current, stop)
        assertTrue(label, "步行" in label && "待核" in label && "45" !in label)
        val measured = book.connectionView(current, stop, "步行", 600, 8)
        val exact = book.legTiming(current, stop, 8).caption(measured, true, current, stop)
        assertTrue(exact, "步行" in exact && "8" in exact && "45" !in exact)
    }
}
