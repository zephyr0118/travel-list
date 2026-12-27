package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.ui.Review
import com.example.tripexecutor.ui.mapInsertion
import org.junit.Assert.*
import org.junit.Test

class StopOrderTest {
    private val trip = TripEntity("t", "测试", TripStatus.DRAFT, createdAt = "", updatedAt = "")
    private val day = DayEntity("d", "t", 1, sortOrder = 1)
    private fun row(id: String, rank: Int) = ItemEntity(id, "t", "d", PoolState.SCHEDULED,
        ItemType.SIGHTSEEING, id, startLocalTime = "13:00", sortOrder = rank, createdAt = "", updatedAt = "")
    private val pin = row("pin", 0)
    private fun ranks(rows: List<ItemEntity>, pending: Set<String> = setOf("pin")): Map<String, Int> {
        val edits = stopOrders(rows, pending)
        assertTrue(edits.keys.containsAll(pending))
        val sorted = rows.map { edits[it.id] ?: it.sortOrder }
        assertTrue(sorted.toString(), sorted.zipWithNext().all { (a, b) -> a < b })
        return edits
    }

    @Test fun freeSlotsDoNotTouchOldRowsEvenNearTheIntegerLimits() {
        val low = row("a", Int.MIN_VALUE)
        val high = row("b", Int.MAX_VALUE)
        assertEquals(mapOf("pin" to -1), ranks(listOf(low, pin, high)))
        assertEquals(mapOf("pin" to 1000), ranks(listOf(pin)))
        assertEquals(mapOf("pin" to Int.MAX_VALUE), ranks(listOf(row("x", Int.MAX_VALUE - 1), pin)))
        assertEquals(mapOf("pin" to Int.MIN_VALUE), ranks(listOf(pin, row("x", Int.MIN_VALUE + 1))))
        assertEquals(2, ranks(listOf(pin, low)).size)
        assertEquals(2, ranks(listOf(high, pin)).size)
    }

    @Test fun fixedAndPaidRowsKeepTheirRanksAndOnlyNecessaryRowsChange() {
        val locked = row("a", 10).copy(fixedLevel = FixedLevel.HARD)
        val paid = row("b", 11).copy(actualCostMinor = 0)
        assertEquals(setOf("pin", "b"), ranks(listOf(locked, pin, row("b", 11))).keys)
        assertEquals(setOf("a", "pin"), ranks(listOf(row("a", 10), pin, paid)).keys)
        assertEquals(mapOf("pin" to 11), ranks(listOf(locked, pin, paid.copy(sortOrder = 12))))
        for (end in listOf(paid, paid.copy(actualCostMinor = null, purchased = true),
            paid.copy(actualCostMinor = null, fixedLevel = FixedLevel.HARD))) {
            val failure = assertThrows(IllegalArgumentException::class.java) {
                stopOrders(listOf(locked, pin, end), setOf("pin"))
            }
            assertTrue(failure.message.orEmpty().contains("不能插在两项受保护"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            stopOrders(listOf(locked, pin, row("b", 11)), setOf("pin")) { false }
        }
        assertThrows(IllegalArgumentException::class.java) {
            stopOrders(listOf(pin, locked.copy(sortOrder = Int.MIN_VALUE)), setOf("pin"))
        }
    }

    @Test fun repeatedMapInsertsStayOrderedAndUndoExactlyIncludingConnections() {
        val original = Book(trip, listOf(day), listOf(row("a", 1000), row("b", 2000).copy(approach = 12)))
        val point = GeoPoint(28.0, 114.0)
        var book = original
        var shifted = false
        repeat(30) { i ->
            val insertion = book.mapInsertion("d", "b")
            val deltas = book.propose(insertion.ops("站$i", point), false)
            assertEquals(deltas.size, deltas.map { it.id }.distinct().size)
            if (insertion.renumber.isNotEmpty()) {
                shifted = true
                assertTrue(Review(book, deltas, false).coupled)
            }
            val next = book.withChanges(deltas)
            val rows = next.on("d")
            assertEquals(listOf("a") + (0..i).map { "站$it" } + "b", rows.map { it.title })
            assertEquals(rows.size, rows.distinctBy { it.sortOrder }.size)
            assertNull(next.stop("b")?.approach)
            assertEquals("手动落点", rows[rows.lastIndex - 1].sourceType)
            assertEquals("WGS84", rows[rows.lastIndex - 1].datum)
            val undo = deltas.map { it.copy(before = it.after, after = it.before) }
            assertEquals(book.on("d"), next.withChanges(undo).on("d"))
            book = next
        }
        assertTrue(shifted)
        assertThrows(IllegalArgumentException::class.java) { original.mapInsertion("d", "gone") }
        assertThrows(IllegalArgumentException::class.java) { original.mapInsertion("gone", null) }
    }

    @Test fun protectedGapsAndIntegerBoundariesMatchIndependentEnumeration() {
        // Each of the six rows can be pending, retained or fixed. Starting
        // ranks are strictly ordered so unsatisfiable cases can only come
        // from the requested placements or from the Int edges.
        val starts = listOf(
            listOf(0, 1, 2, 3, 4, 5), listOf(-10, -9, -8, 0, 3, 7),
            listOf(-100, -3, 1, 2, 3, 9), listOf(-7, -6, 1, 2, 9, 11),
            listOf(Int.MIN_VALUE, Int.MIN_VALUE + 1, -1, 0, Int.MAX_VALUE - 1, Int.MAX_VALUE),
            List(6) { Int.MAX_VALUE - (5 - it) },
        )
        for (values in starts) for (mask in 1..63) {
            val pending = (0..5).filter { mask and (1 shl it) != 0 }
            val old = (0..5).filterNot { it in pending }
            // Pending rows represent new slots, not holes. Shift the
            // following old rows left, as a real insertion requires.
            val source = if (values.first() > 0) values.takeLast(old.size) else values
            val used = old.mapIndexed { i, j -> j to source[i] }.toMap()
            val pendingIds = pending.mapTo(hashSetOf()) { "s$it" }
            for (fixed in 0 until (1 shl old.size)) {
                val rows = (0..5).map { i ->
                    val stop = row("s$i", used[i] ?: 0)
                    if (i in used && fixed and (1 shl old.indexOf(i)) != 0)
                        stop.copy(fixedLevel = FixedLevel.HARD) else stop
                }
                val maximum = (0 until (1 shl old.size)).filter { it and fixed == fixed }.mapNotNull { bits ->
                    val keep = old.filterIndexed { j, _ -> (bits shr j) and 1 == 1 }
                    val points = listOf(-1 to Int.MIN_VALUE.toLong() - 1) +
                        keep.map { it to rows[it].sortOrder.toLong() } + listOf(6 to Int.MAX_VALUE.toLong() + 1)
                    if (points.zipWithNext().all { (a, b) -> b.second - a.second >= b.first - a.first })
                        keep.size else null
                }.maxOrNull()
                if (maximum == null) {
                    assertThrows(IllegalArgumentException::class.java) { stopOrders(rows, pendingIds) }
                } else {
                    val edits = ranks(rows, pendingIds)
                    assertTrue(rows.none { it.fixedLevel == FixedLevel.HARD && it.id in edits })
                    assertEquals(rows.size - maximum, edits.size)
                }
            }
        }
    }

    @Test fun allSmallBatchesRetainAsManyOldNumbersAsPossible() {
        // The exhaustive oracle does not depend on the implementation's subsequence algorithm.
        for (mask in 1..62) {
            val rows = (0..5).map { row("s$it", it * 2 / 3) }
            val pending = rows.indices.filter { (mask shr it) and 1 == 1 }.mapTo(hashSetOf()) { rows[it].id }
            val old = rows.indices.filter { rows[it].id !in pending }
            val maximum = (0 until (1 shl old.size)).maxOf { bits ->
                val keep = old.filterIndexed { j, _ -> (bits shr j) and 1 == 1 }
                if (keep.zipWithNext().all { (a, b) -> rows[b].sortOrder - rows[a].sortOrder >= b - a })
                    keep.size else 0
            }
            assertEquals(rows.size - maximum, ranks(rows, pending).size)
        }
    }
}
