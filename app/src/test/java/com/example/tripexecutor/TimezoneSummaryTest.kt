package com.example.tripexecutor

import com.example.tripexecutor.data.ExchangeRateEntity
import com.example.tripexecutor.data.ItemStatus
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.domain.SummaryCalculator
import com.example.tripexecutor.domain.TimezoneTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimezoneSummaryTest {
    @Test fun `cross timezone and overnight transit uses instants`() {
        val duration = TimezoneTools.transitDuration("2026-09-02T23:30", "Asia/Shanghai", "2026-09-03T05:30", "Asia/Tokyo")
        assertEquals(300, duration.toMinutes())
        val flight = TimezoneTools.transitDuration("2026-09-02T18:00", "Asia/Tokyo", "2026-09-02T17:30", "Asia/Shanghai")
        assertEquals(30, flight.toMinutes())
    }

    @Test fun `AC15 summary excludes notes buffers and converts currencies`() {
        val completed = item("temple", "09:00", 60).copy(status = ItemStatus.COMPLETED, city = "京都", expectedCostMinor = 1000, actualCostMinor = 1200, currency = "CNY")
        val skipped = item("food", "12:00", 60).copy(status = ItemStatus.SKIPPED, expectedCostMinor = 100_000, actualCostMinor = 80_000, currency = "JPY")
        val buffer = item("buffer", "13:00", 30, ItemType.BUFFER).copy(status = ItemStatus.COMPLETED)
        val note = item("note", null, 0, ItemType.NOTE)
        val summary = SummaryCalculator().calculate(listOf(completed, skipped, buffer, note), listOf(ExchangeRateEntity("trip", "JPY", "CNY", .05, "now")), "CNY")
        assertEquals(2, summary.planned)
        assertEquals(50, summary.completionRate)
        assertEquals(6000, summary.expectedBaseMinor)
        assertEquals(5200, summary.actualBaseMinor)
        assertTrue(summary.expectedByCurrency.keys.containsAll(listOf("CNY", "JPY")))
    }
}
