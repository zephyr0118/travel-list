package com.example.tripexecutor

import com.example.tripexecutor.data.ChangeType
import com.example.tripexecutor.data.FixedLevel
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.domain.AdjustmentEngine
import com.example.tripexecutor.domain.AdjustmentStrategy
import com.example.tripexecutor.domain.DayOptimizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdjustmentEngineTest {
    private val engine = AdjustmentEngine()

    @Test fun `AC03 hard never moves and soft requires confirmation`() {
        val proposal = engine.propose(listOf(item("flex", "10:00", 60), item("soft", "12:00", 60, fixed = FixedLevel.SOFT), item("hard", "14:00", 60, fixed = FixedLevel.HARD)), 20, AdjustmentStrategy.SHIFT_ALL)
        assertTrue(proposal.changes.none { it.itemId == "hard" })
        assertTrue(proposal.changes.single { it.itemId == "soft" }.requiresSoftFixedConfirmation)
        assertEquals("10:20", proposal.changes.single { it.itemId == "flex" }.newStart)
    }

    @Test fun `AC04 delay consumes buffer first`() {
        val proposal = engine.propose(listOf(item("buffer", "10:00", 30, ItemType.BUFFER), item("next", "10:30", 60)), 20, AdjustmentStrategy.SHIFT_ALL)
        val change = proposal.changes.single()
        assertEquals(ChangeType.CHANGE_DURATION, change.type)
        assertEquals(10, change.newDuration)
        assertEquals(20, proposal.consumedBufferMinutes)
        assertEquals(0, proposal.remainingDelayMinutes)
    }

    @Test fun `AC05 hard appointment is not shifted beyond`() {
        val proposal = engine.propose(listOf(item("visit", "12:30", 60), item("booking", "14:00", 60, fixed = FixedLevel.HARD)), 60, AdjustmentStrategy.SHIFT_ALL)
        assertTrue(proposal.changes.none { it.itemId == "booking" })
        assertEquals(30, proposal.maximumShiftMinutes)
        assertTrue(proposal.warnings.any { it.contains("最多顺延") })
    }

    @Test fun `same input is deterministic`() {
        val input = listOf(item("a", "09:00", 60), item("b", "11:00", 30))
        assertEquals(engine.propose(input, 15, AdjustmentStrategy.SHIFT_ALL), engine.propose(input, 15, AdjustmentStrategy.SHIFT_ALL))
    }

    @Test fun `AC18 optimizer refuses fake precision without coordinates`() {
        val result = DayOptimizer().optimize(listOf(item("a", "09:00", 60), item("b", "11:00", 60)))
        assertEquals(0, result.estimatedSavingMinutes)
        assertTrue(result.isApproximate)
        assertTrue(result.explanation.contains("坐标不足"))
    }

    @Test fun `AC06 early completion exposes three non destructive choices`() {
        val result = engine.propose(listOf(item("next", "11:00", 60)), -25, AdjustmentStrategy.SHIFT_ALL)
        assertEquals(-25, result.remainingDelayMinutes)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.warnings.single().contains("提前下一站"))
        assertTrue(result.warnings.single().contains("插入 Trip Pool"))
        assertTrue(result.warnings.single().contains("保持原计划"))
    }

    @Test fun `optimizer never repositions hard or soft anchors`() {
        fun located(id: String, lat: Double, fixed: FixedLevel = FixedLevel.FLEXIBLE) = item(id, null, 60, fixed = fixed).copy(latitude = lat, longitude = 120.0)
        val input = listOf(located("flex-a", 31.0), located("soft", 35.0, FixedLevel.SOFT), located("flex-b", 30.0), located("hard", 40.0, FixedLevel.HARD))
        val result = DayOptimizer().optimize(input)
        assertEquals(1, result.orderedIds.indexOf("soft"))
        assertEquals(3, result.orderedIds.indexOf("hard"))
    }
}
