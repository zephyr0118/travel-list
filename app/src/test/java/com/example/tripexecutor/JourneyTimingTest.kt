package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import com.example.tripexecutor.provider.GeoPoint
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class JourneyTimingTest {
    private val trip = TripEntity("t", "到海边", TripStatus.DRAFT, defaultTimezoneId = "Asia/Shanghai",
        createdAt = "", updatedAt = "")
    private val day = DayEntity("d", "t", 1, date = "2027-01-10", sortOrder = 1)
    private val museum = ItemEntity("m", "t", "d", PoolState.SCHEDULED, ItemType.SIGHTSEEING,
        "南京博物院", startLocalTime = "09:00", durationMinutes = 120, sortOrder = 1,
        createdAt = "", updatedAt = "")
    private val train = museum.copy(id = "r", type = ItemType.TRANSPORT, subtype = "rail",
        title = "南京站 → 青岛站", boarding = "南京站", dropoff = "青岛站", startLocalTime = "12:30",
        approach = 40, gate = 20, durationMinutes = 285, sortOrder = 2)
    private val b = Book(trip, listOf(day), listOf(museum, train))

    @Test fun skippedOriginCannotSpendAStoredDurationOrMoveALockedTrain() {
        val skip = museum.copy(id = "skip", sortOrder = 2, status = ItemStatus.SKIPPED)
        val ticket = train.copy(sortOrder = 3, approach = 85, extraMinutes = 10, purchased = true,
            fixedLevel = FixedLevel.HARD, sourceType = "导入｜ALONG｜抵达打车", arrivalHint = "旧门口上车",
            arrivalContext = "old")
        val changed = b.copy(items = listOf(ticket, museum, skip))
        assertEquals(ticket, changed.nextVisit(museum))
        assertEquals(museum, changed.departureFor(ticket))
        assertNull(changed.departureFor(skip))
        assertNull(changed.nextVisit(skip))
        assertNull(changed.plannedApproach(ticket))
        assertNull(changed.guide(museum, ticket, Instant.EPOCH)?.margin)
        assertNull(changed.connectionTo(ticket, Instant.EPOCH))
        assertTrue(changed.issues().isEmpty())
        val revised = changed.legTiming(museum, ticket)
        assertEquals(60L, revised.travelBudget)
        assertNull(revised.arrival)
        assertNull(revised.spare)
        assertEquals("12:10", revised.target)
        assertEquals(15L, changed.legTiming(museum, ticket, minutes = 45).spare)
        val comparison = ticket.withoutIncomingLeg()
        assertNull(comparison.arrivalHint)
        assertNull(comparison.arrivalContext)
        assertEquals("导入｜ALONG", comparison.sourceType)
        val saved = changed.connectionView(museum, ticket)
        assertNull(saved.mode)
        assertNull(saved.slack)
        assertFalse(saved.caption.contains("85"))
        val fresh = changed.connectionView(museum, ticket, "步行", 750, 15)
        assertEquals("步行", fresh.mode)
        assertEquals(45L, fresh.slack)
        val delay = assertThrows(IllegalStateException::class.java) { changed.delayChanges(museum, 30) }
        assertTrue(delay.message.orEmpty().contains("路程未核实"))
        val edit = Delta("stop", museum.id, museum.row(), museum.copy(notes = "留影").row())
        assertEquals(listOf(edit), changed.repair(listOf(edit)))
        assertEquals(ticket, changed.stop(ticket.id))
        assertEquals(85, ticket.approach)

        val close = changed.copy(items = changed.items.map {
            if (it.id == ticket.id) it.copy(startLocalTime = "11:20") else it
        })
        assertTrue(close.issues().single().contains("缺 10 分钟"))
        assertThrows(IllegalArgumentException::class.java) { close.repair(listOf(edit)) }
    }

    @Test fun twoSkippedVehiclesHaveNeitherArrivalLegsNorBoardingLines() {
        val ride = train.copy(id = "ride", sortOrder = 1, dropoff = "南京南站", approach = 17)
        val missed = train.copy(id = "bus", subtype = "bus", sortOrder = 2, status = ItemStatus.SKIPPED)
        val cancelled = train.copy(id = "train", sortOrder = 3, status = ItemStatus.SKIPPED)
        val due = train.copy(sortOrder = 4, sourceType = "手工｜抵达驾车")
        val following = museum.copy(id = "food", sortOrder = 5, approach = 15)
        val current = b.copy(items = listOf(following, due, missed, cancelled, ride))
        assertEquals(ride, current.departureFor(due))
        assertEquals(due, current.nextVisit(ride))
        assertNull(current.plannedApproach(due))
        assertEquals(15, current.plannedApproach(following))
        assertEquals(17, current.plannedApproach(ride))
        val items = current.on(day.id).take(4)
        val points = List(4) { GeoPoint(32.0 + it * .01, 118.8) }
        val ends = List(4) { GeoPoint(32.0 + it * .01, 118.9) }
        val lines = itineraryLines(items, ends, points)
        assertEquals(3, lines.size)
        assertEquals(listOf(points[0], ends[0], points[3]), lines.map { it.origin })
        assertEquals(listOf(ends[0], points[3], ends[3]), lines.map { it.end })
        assertTrue(lines.none { it.road != null })
    }

    @Test fun skipReviewUsesTheVisibleStatusAndKeepsInternalEventTimesOut() {
        val skip = b.propose(listOf(Op("stop", museum.id, mapOf("status" to "SKIPPED"))), assistant = false)
        val change = skip.single { it.id == museum.id }
        val preview = change.describe(b)
        assertTrue(preview.contains("已跳过"))
        assertFalse(preview.contains("skippedAt"))
        assertNotNull(change.after?.str("skippedAt"))
        assertEquals(ItemStatus.PLANNED, b.stop(museum.id)?.status)
    }

    @Test fun skippingTheLastVisitNeverRemovesTomorrowOrAnUnscheduledEntry() {
        val tomorrow = day.copy(id = "d2", dayIndex = 2, date = "2027-01-11", sortOrder = 2)
        val stop = museum.copy(status = ItemStatus.SKIPPED)
        val morning = train.copy(dayId = tomorrow.id)
        val unplanned = train.copy(id = "u", dayId = null, poolState = PoolState.TRIP_POOL)
        val changed = b.copy(days = listOf(day, tomorrow), items = listOf(morning, unplanned, stop))
        assertNull(changed.departureFor(morning))
        assertNull(changed.nextVisit(stop))
        assertEquals(40, changed.plannedApproach(morning))
        assertNotNull(changed.connectionTo(morning, Instant.EPOCH))
        assertNull(changed.departureFor(unplanned))
        assertEquals(40, changed.plannedApproach(unplanned))
        val skippedFirst = b.copy(items = listOf(stop, train))
        assertNull(skippedFirst.departureFor(train))
        assertNull(skippedFirst.plannedApproach(train))
    }

    @Test fun aSkippedNoteOrRestDoesNotChangeTheTransferEndpoint() {
        for (kind in listOf(ItemType.NOTE, ItemType.BUFFER, ItemType.FREE_TIME)) {
            val note = museum.copy(id = "note", type = kind, sortOrder = 2, status = ItemStatus.SKIPPED)
            val ticket = train.copy(sortOrder = 3)
            val current = b.copy(items = listOf(ticket, note, museum))
            assertEquals(museum, current.departureFor(ticket))
            assertEquals(40, current.plannedApproach(ticket))
            assertEquals("11:40", current.legTiming(museum, ticket).arrival)
        }
    }

    @Test fun departureAndStationDeadline() {
        val onTime = b.legTiming(museum, train)
        assertEquals(90L, onTime.gap)
        assertEquals("11:40", onTime.arrival)
        assertEquals("12:10", onTime.target)
        assertEquals("11:30", onTime.latestStart)
        assertEquals(30L, onTime.spare)
        val later = b.legTiming(museum, train, late = 40)
        assertEquals("12:20", later.arrival)
        assertEquals("12:10", later.target)
        assertEquals("缺 10分钟", later.margin)
        assertTrue(later.conflict)
    }

    @Test fun unmeasuredTransferCanShowAnUpperBoundButNeverAnArrival() {
        val unknown = train.copy(approach = null)
        val onTime = b.legTiming(museum, unknown)
        assertEquals(70L, onTime.travelBudget)
        assertEquals("路上最多 1小时10分钟", onTime.limitLabel)
        assertNull(onTime.margin)
        assertNull(onTime.arrival)
        val late = b.legTiming(museum, unknown, late = 40)
        assertEquals(30L, late.travelBudget)
        assertEquals("路上最多 30分钟", late.limitLabel)
        assertNull(late.latestStart)
        val exhausted = b.legTiming(museum, unknown.copy(extraMinutes = 20), late = 60)
        assertTrue(exhausted.conflict)
        assertEquals(-10L, exhausted.travelBudget)
        assertEquals("还没算路程就晚 10分钟", exhausted.limitLabel)
        assertNull(b.legTiming(museum, unknown.copy(gate = null)).travelBudget)
        assertNull(b.legTiming(museum.copy(durationMinutes = null), unknown).travelBudget)
    }

    @Test fun adjoiningVisitsNeedTravelEvenWhenTheirClocksTouch() {
        val next = museum.copy(id = "n", title = "邻近展馆", startLocalTime = "11:00")
        val leg = b.legTiming(museum, next)
        assertEquals(0L, leg.gap)
        assertNull(leg.arrival)
        assertEquals("未留间隔 · 请核对步行时间", leg.transferCheck(museum, next, null))
        assertEquals("未留间隔 · 请核对路程时间", leg.transferCheck(museum, next, "公交"))
        assertNull(b.legTiming(museum, next, 10).transferCheck(museum, next, "步行"))
        assertNull(b.legTiming(museum, next, late = 15).transferCheck(museum, next, "步行"))
        assertNull(leg.transferCheck(museum, next, null)?.takeIf { "0分钟" in it })
    }

    @Test fun reserveAndRouteReplaceOnlyTheirOwnTerms() {
        val leg = b.legTiming(museum, train.copy(extraMinutes = 12), minutes = 45)
        assertEquals("11:45", leg.arrival)
        assertEquals("12:10", leg.target)
        assertEquals("11:13", leg.latestStart)
        assertEquals(13L, leg.spare)
        val end = b.legTiming(museum, museum.copy(startLocalTime = "11:50"), minutes = 15)
        assertEquals("11:15", end.arrival)
        assertEquals(35L, end.spare)
        assertFalse(end.boarding)
    }

    @Test fun blankIsUnknownNotZero() {
        val noRoute = b.legTiming(museum, train.copy(approach = null))
        assertNull(noRoute.arrival)
        assertNull(noRoute.spare)
        assertNull(noRoute.latestStart)
        val noGate = b.legTiming(museum, train.copy(gate = null))
        assertTrue(noGate.needsGate)
        assertNull(noGate.target)
        assertNull(noGate.spare)
        assertNull(b.legTiming(museum.copy(durationMinutes = null), train).arrival)
        assertNull(b.legTiming(museum, train.copy(startLocalTime = null)).target)
        assertNull(b.copy(trip = trip.copy(defaultTimezoneId = null)).legTiming(museum, train).arrival)
    }

    @Test fun explicitTransferIsNeverChargedTwice() {
        val taxi = museum.copy(startLocalTime = "11:00", durationMinutes = 40,
            type = ItemType.TRANSIT, subtype = "taxi", dropoff = "南京站")
        val leg = b.legTiming(taxi, train)
        assertTrue(leg.includesApproach)
        assertEquals("11:40", leg.arrival)
        assertEquals(30L, leg.spare)
        assertFalse(b.legTiming(taxi, train, otherEndpoint = true).includesApproach)
        assertFalse(b.legTiming(taxi.copy(dropoff = "南京南站"), train).includesApproach)
    }

    @Test fun overnightShowsRelativeDaysWithoutInventingADate() {
        val undated = b.copy(days = listOf(day.copy(date = null)))
        val leg = undated.legTiming(museum.copy(startLocalTime = "21:00"),
            train.copy(startLocalTime = "00:10", dateShift = 1))
        assertEquals("前一日 23:40", leg.arrival)
        assertEquals("前一日 23:50", leg.target)
        assertEquals(10L, leg.spare)
        val missed = undated.legTiming(museum.copy(startLocalTime = "21:00"),
            train.copy(startLocalTime = "23:55"), late = 30)
        assertEquals("次日 00:10", missed.arrival)
        assertTrue(missed.conflict)
    }

    @Test fun invalidDaylightSavingBoundaryNeverYieldsConfidentMargin() {
        val gap = b.copy(days = listOf(day.copy(date = "2027-03-14", timezoneId = "America/New_York")))
            .legTiming(museum.copy(startLocalTime = "02:05"), train)
        assertNull(gap.arrival)
        assertNull(gap.spare)
    }
}
