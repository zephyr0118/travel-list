package com.example.tripexecutor.domain

import com.example.tripexecutor.data.ItemEntity

/**
 * Allocate integer ranks for one day in its intended display order. Pending
 * rows were explicitly placed by the caller. No other row changes position.
 * Return the pending ranks and only the old rows that need new numbers; add
 * both to the same reversible edit before checking adjacent connections.
 *
 * A fixed row splits the problem. Inside each gap, leaving an old rank at
 * position i is possible exactly when rank - i does not decrease from the
 * preceding preserved position. A longest such subsequence therefore keeps
 * the maximum number of old ranks, including after many inserts in one gap.
 */
internal fun stopOrders(
    rows: List<ItemEntity>,
    pending: Set<String>,
    movable: (ItemEntity) -> Boolean = { true },
): Map<String, Int> {
    if (pending.isEmpty()) return emptyMap()
    val ids = rows.mapTo(hashSetOf()) { it.id }
    require(ids.size == rows.size && ids.containsAll(pending) &&
        rows.all { it.dayId == rows.first().dayId && it.tripId == rows.first().tripId }) {
        "行程已变化，请重新选择插入位置"
    }
    val count = rows.size
    val result = linkedMapOf<String, Int>()
    val tails = IntArray(count)
    val previous = IntArray(count)
    fun order(i: Int): Long = when (i) {
        -1 -> Int.MIN_VALUE.toLong() - 1
        count -> Int.MAX_VALUE.toLong() + 1
        else -> rows[i].sortOrder.toLong()
    }
    fun fill(a: Int, b: Int) {
        val n = b.toLong() - a - 1
        if (n <= 0) return
        val lower = order(a)
        val upper = order(b)
        // At either open end keep the normal thousand-step spacing where
        // possible, even if the old ranks touch an Int limit.
        val step = minOf(1000L, (upper - lower - 1) / n)
        val start = when {
            a >= 0 -> lower + step
            b < count -> upper - n * step
            else -> {
                val old = rows.indexOfFirst { it.id !in pending }
                val ideal = if (old < 0) step else order(old) - old * step
                ideal.coerceIn(lower + 1, upper - 1 - (n - 1) * step)
            }
        }
        for (i in a + 1 until b) {
            val value = if (a >= 0 && b < count)
                lower + (upper - lower) * (i.toLong() - a) / (b.toLong() - a)
            else start + (i.toLong() - a - 1) * step
            if (rows[i].id in pending || value != order(i)) result[rows[i].id] = value.toInt()
        }
    }
    fun segment(left: Int, right: Int) {
        val min = order(left) - left
        val max = order(right) - right
        require(min <= max) {
            if (left >= 0 && right < count)
                "不能插在两项受保护的安排之间，请另选插入位置"
            else "受保护的安排已在排序边界，请另选插入位置"
        }
        var length = 0
        for (i in left + 1 until right) {
            if (rows[i].id in pending) continue
            val key = order(i) - i
            if (key !in min..max) continue
            var lo = 0
            var hi = length
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                val last = tails[mid]
                if (order(last) - last <= key) lo = mid + 1 else hi = mid
            }
            previous[i] = if (lo == 0) left else tails[lo - 1]
            tails[lo] = i
            if (lo == length) length++
        }
        var end = right
        var i = if (length == 0) left else tails[length - 1]
        while (i != left) {
            fill(i, end)
            end = i
            i = previous[i]
        }
        fill(left, end)
    }
    var left = -1
    var affected = false
    for (i in rows.indices) {
        val row = rows[i]
        if (row.id in pending) affected = true
        else if (row.protected() || row.actualCostMinor != null || !movable(row)) {
            if (affected) segment(left, i)
            affected = false
            left = i
        }
    }
    if (affected) segment(left, count)
    return result
}
