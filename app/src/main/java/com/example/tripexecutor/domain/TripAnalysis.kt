package com.example.tripexecutor.domain

import com.example.tripexecutor.data.ExchangeRateEntity
import com.example.tripexecutor.data.DayEntity
import com.example.tripexecutor.data.FixedLevel
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemStatus
import com.example.tripexecutor.data.ItemType
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject

data class TripSummary(
    val planned: Int, val completed: Int, val skipped: Int, val completionRate: Int,
    val transitCount: Int, val visitedCities: Int, val plannedMinutes: Int,
    val expectedByCurrency: Map<String, Long>, val actualByCurrency: Map<String, Long>,
    val expectedBaseMinor: Long, val actualBaseMinor: Long,
    val dailyCompletion: Map<Int, Pair<Int, Int>> = emptyMap(),
    val executionDeviationMinutes: Long? = null,
    val unconvertedExpected: Set<String> = emptySet(),
    val unconvertedActual: Set<String> = emptySet(),
)

class SummaryCalculator @Inject constructor() {
    fun calculate(items: List<ItemEntity>, rates: List<ExchangeRateEntity>, base: String, days: List<DayEntity> = emptyList()): TripSummary {
        val countable = items.filter { it.type !in setOf(ItemType.NOTE, ItemType.BUFFER) && it.dayId != null }
        val completed = countable.count { it.status == ItemStatus.COMPLETED }; val skipped = countable.count { it.status == ItemStatus.SKIPPED }
        val expected = items.filter { it.dayId!=null }.mapNotNull { i -> i.expectedCostMinor?.let { (i.currency ?: base) to it } }.groupingBy { it.first }.fold(0L) { acc, pair -> acc + pair.second }
        val actual = items.mapNotNull { i -> i.actualCostMinor?.let { (i.currency ?: base) to it } }.groupingBy { it.first }.fold(0L) { acc, pair -> acc + pair.second }
        val rateMap = rates.filter { it.toCurrency==base && it.rate.isFinite() && it.rate>0 }
            .associate { it.fromCurrency to BigDecimal.valueOf(it.rate) }
        // Convert each currency subtotal once. The database has always used
        // hundredths for every currency, even when its display precision differs.
        fun baseTotal(values: Map<String, Long>): Pair<Long,Set<String>> {
            val unresolved=linkedSetOf<String>()
            var result=values[base] ?: 0L
            for((currency,amount) in values) {
                if(currency==base || amount==0L)continue
                val rate=rateMap[currency]
                val converted=rate?.let {
                    try {
                        val value=BigDecimal.valueOf(amount).multiply(it).setScale(0,RoundingMode.HALF_UP)
                        Math.addExact(result,value.longValueExact())
                    }catch(_:ArithmeticException){ null }
                }
                if(converted==null)unresolved.add(currency) else result=converted
            }
            return result to unresolved
        }
        val (estimate,unpriced)=baseTotal(expected)
        val (spent,unconverted)=baseTotal(actual)
        val daysById = days.associateBy { it.id }
        val daily = countable.groupBy { it.dayId }.mapNotNull { (dayId, values) -> daysById[dayId]?.dayIndex?.let { it to (values.count { item -> item.status == ItemStatus.COMPLETED } to values.size) } }.toMap()
        val deviations = countable.mapNotNull { item ->
            val day = daysById[item.dayId] ?: return@mapNotNull null; val date = day.date ?: return@mapNotNull null; val start = item.startLocalTime ?: return@mapNotNull null; val completedAt = item.actualCompletedAt ?: return@mapNotNull null; val zone = item.timezoneId ?: day.timezoneId ?: return@mapNotNull null
            runCatching { val plannedEnd = LocalDateTime.of(LocalDate.parse(date).plusDays(item.dateShift?.toLong() ?: 0L), LocalTime.parse(start)).plusMinutes((item.durationMinutes ?: 0).toLong()).atZone(ZoneId.of(zone)).toInstant(); Duration.between(plannedEnd, java.time.Instant.parse(completedAt)).toMinutes() }.getOrNull()
        }
        return TripSummary(countable.size, completed, skipped, if (countable.isEmpty()) 0 else completed * 100 / countable.size,
            countable.count { it.type in setOf(ItemType.TRANSIT, ItemType.TRANSPORT) },
            countable.filter { it.status == ItemStatus.COMPLETED }.mapNotNull { it.city }.distinct().size,
            items.sumOf { it.durationMinutes ?: 0 }, expected, actual, estimate, spent, daily,
            deviations.takeIf { it.isNotEmpty() }?.sum(), unpriced, unconverted)
    }
}

data class ConflictWarning(val itemId: String?, val message: String)

class ConflictDetector @Inject constructor() {
    fun detect(items: List<ItemEntity>, dayHasDate: Boolean, timezone: String?): List<ConflictWarning> {
        val result = mutableListOf<ConflictWarning>()
        if (timezone.isNullOrBlank()) result += ConflictWarning(null, "Day 尚未设置时区")
        if (!dayHasDate) result += ConflictWarning(null, "Day 未绑定日期，无法判断具体营业日")
        val sorted = items.filter { it.startLocalTime != null }.sortedBy { it.startLocalTime }
        sorted.zipWithNext().forEach { (a, b) ->
            val aEnd = mins(a.startLocalTime!!) + (a.durationMinutes ?: 0); val bStart = mins(b.startLocalTime!!)
            if (aEnd > bStart) result += ConflictWarning(b.id, "${a.title} 与 ${b.title} 时间重叠 ${aEnd - bStart} 分钟")
            if (a.city != null && b.city != null && a.city != b.city && bStart - aEnd < 30) result += ConflictWarning(b.id, "跨城市项目之间可能没有足够交通时间")
        }
        items.filter { it.fixedLevel == FixedLevel.HARD && it.startLocalTime == null }.forEach { result += ConflictWarning(it.id, "Hard Fixed 项目缺少开始时间") }
        items.forEach { item ->
            val plannedStart = item.startLocalTime ?: return@forEach; val opening = item.openingHoursRaw ?: return@forEach
            val match = Regex("([01]?\\d|2[0-3]):([0-5]\\d)\\s*[-–—~至]\\s*([01]?\\d|2[0-3]):([0-5]\\d)").find(opening) ?: return@forEach
            val open = match.groupValues[1].toInt() * 60 + match.groupValues[2].toInt(); val close = match.groupValues[3].toInt() * 60 + match.groupValues[4].toInt(); val start = mins(plannedStart); val end = start + (item.durationMinutes ?: 0)
            if (start < open || end > close) result += ConflictWarning(item.id, "${item.title} 的计划时段不在已保存营业时间 $opening 内")
        }
        return result
    }
    private fun mins(value: String) = value.substringBefore(':').toInt() * 60 + value.substringAfter(':').toInt()
}

object TimezoneTools {
    fun toInstant(dateTime: String, timezoneId: String) = LocalDateTime.parse(dateTime).atZone(ZoneId.of(timezoneId)).toInstant()
    fun transitDuration(departureLocal: String, departureZone: String, arrivalLocal: String, arrivalZone: String): Duration =
        Duration.between(toInstant(departureLocal, departureZone), toInstant(arrivalLocal, arrivalZone))
    fun localAt(instant: String, timezoneId: String): ZonedDateTime = java.time.Instant.parse(instant).atZone(ZoneId.of(timezoneId))
}

data class OptimizationResult(val orderedIds: List<String>, val estimatedSavingMinutes: Int, val isApproximate: Boolean, val explanation: String)

class DayOptimizer @Inject constructor() {
    fun optimize(items: List<ItemEntity>): OptimizationResult {
        val movable = items.filter { it.fixedLevel == FixedLevel.FLEXIBLE && !it.protected() && it.actualCostMinor==null && it.latitude!=null && it.longitude!=null && it.type !in setOf(ItemType.TRANSIT,ItemType.HOTEL) }
        if (items.count { it.latitude != null && it.longitude != null } < 2 || movable.isEmpty()) return OptimizationResult(items.map { it.id }, 0, true, "坐标不足或没有 Flexible 项目，无法产生虚假精确路线；请先补充至少两个地点坐标")
        val hardPositions = items.mapIndexedNotNull { index, item -> index.takeIf { item !in movable }?.let { it to item } }.toMap()
        val available = movable.toMutableList(); val result = MutableList<ItemEntity?>(items.size) { null }
        hardPositions.forEach { (index, item) -> result[index] = item }
        var current = available.removeAt(0)
        result.indices.filter { result[it] == null }.forEach { index ->
            result[index] = current
            if (available.isNotEmpty()) { current = available.minBy { routeScore(current, it) }; available.remove(current) }
        }
        val optimized = result.filterNotNull()
        return OptimizationResult(optimized.map { it.id }, 0, true, "基于缓存坐标 / 直线距离的离线粗略排序")
    }
    private fun pathDistance(values: List<ItemEntity>) = values.zipWithNext().sumOf { (a, b) -> distance(a, b) }
    private fun routeScore(from: ItemEntity, candidate: ItemEntity): Double {
        val cityPenalty = if (from.city != null && candidate.city != null && from.city != candidate.city) 100_000.0 else 0.0
        val hoursPenalty = if (insideOpeningHours(candidate)) 0.0 else 500_000.0
        val durationPenalty = (candidate.durationMinutes ?: 60) * 2.0
        return distance(from, candidate) + cityPenalty + hoursPenalty + durationPenalty
    }
    private fun insideOpeningHours(item: ItemEntity): Boolean {
        val startValue = item.startLocalTime ?: return true; val raw = item.openingHoursRaw ?: return true
        val m = Regex("([01]?\\d|2[0-3]):([0-5]\\d)\\s*[-–—~至]\\s*([01]?\\d|2[0-3]):([0-5]\\d)").find(raw) ?: return true
        fun mins(hour: String, minute: String) = hour.toInt() * 60 + minute.toInt()
        val start = mins(startValue.substringBefore(':'), startValue.substringAfter(':')); val end = start + (item.durationMinutes ?: 0)
        return start >= mins(m.groupValues[1], m.groupValues[2]) && end <= mins(m.groupValues[3], m.groupValues[4])
    }
    private fun distance(a: ItemEntity, b: ItemEntity): Double {
        val ax = a.latitude ?: return 0.0; val ay = a.longitude ?: return 0.0; val bx = b.latitude ?: return 0.0; val by = b.longitude ?: return 0.0
        val dx = Math.toRadians(bx - ax); val dy = Math.toRadians(by - ay); val p = Math.sin(dx / 2) * Math.sin(dx / 2) + Math.cos(Math.toRadians(ax)) * Math.cos(Math.toRadians(bx)) * Math.sin(dy / 2) * Math.sin(dy / 2)
        return 6_371_000 * 2 * Math.atan2(Math.sqrt(p), Math.sqrt(1 - p))
    }
}
