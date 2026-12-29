package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Preserve skipped cards for restoration, but never use one as an
 * endpoint in the day list, its detail sheet or its route picker. */
internal fun Book.departureFor(to: ItemEntity): ItemEntity? {
    if (to.dayId == null || to.status == ItemStatus.SKIPPED) return null
    val rows = on(to.dayId)
    val index = rows.indexOfFirst { it.id == to.id }
    for (i in index - 1 downTo 0) if (rows[i].status != ItemStatus.SKIPPED) return rows[i]
    return null
}

internal fun Book.nextVisit(from: ItemEntity): ItemEntity? {
    if (from.dayId == null || from.status == ItemStatus.SKIPPED) return null
    val rows = on(from.dayId)
    val index = rows.indexOfFirst { it.id == from.id }
    if (index < 0) return null
    for (i in index + 1 until rows.size) if (rows[i].status != ItemStatus.SKIPPED) return rows[i]
    return null
}

/** A comparison between new endpoints must not carry over the previous
 * transport mode, walking directions or journey time. Do not persist this
 * display-only projection. Boarding, check-in and reserve stay with the stop. */
internal fun ItemEntity.withoutIncomingLeg() = copy(
    approach = null, arrivalHint = null, arrivalContext = null,
    sourceType = sourceType?.substringBefore("｜抵达")?.ifEmpty { null },
)

/** All times are local to the next stop. A free interval is not a route duration. */
internal data class LegTiming(
    val gap: Long?,
    val travel: Long?,
    val arrival: String?,
    val target: String?,
    val latestStart: String?,
    val spare: Long?,
    val reserve: Long,
    val kind: StopLayout,
    val needsGate: Boolean,
    val includesApproach: Boolean,
    /** Upper bound on transfer time, including any unscheduled waits. */
    val travelBudget: Long?,
    val streetOnly: Boolean = false,
) {
    val boarding get() = kind == StopLayout.RAIL || kind == StopLayout.AIR || kind == StopLayout.FERRY
    val destinationLabel get() = when (kind) {
        StopLayout.AIR -> "到机场"
        StopLayout.FERRY -> "到码头"
        StopLayout.RAIL -> "到站"
        else -> "到达"
    }
    val targetLabel get() = when (kind) {
        StopLayout.AIR -> "到机场目标"
        StopLayout.FERRY -> "到港目标"
        StopLayout.RAIL -> "进站目标"
        else -> "计划开始"
    }
    val needsEarlyArrival get() = if (kind == StopLayout.RAIL) "进站提前量待核" else "到达提前量待核"
    val conflict get() = (spare ?: travelBudget ?: gap ?: 0) < 0L
    val limitLabel get() = travelBudget?.let {
        when {
            it < 0 -> "还没算路程就晚 " + shortMinutes(-it)
            it == 0L -> "没有留出路程时间"
            else -> "路上最多 " + shortMinutes(it)
        }
    }
    val margin get() = spare?.let {
        when {
            it < 0 -> (if(streetOnly)"至少缺 " else "缺 ") + shortMinutes(-it)
            it == 0L -> "没有余量"
            else -> "余 " + shortMinutes(it)
        }
    }
}

/** A gap of zero with no measured travel is a missing transfer, never
 * proof that adjacent venues are only a zero-minute walk apart. */
internal fun LegTiming.transferCheck(from: ItemEntity, to: ItemEntity, mode: String?): String? {
    if (gap != 0L || travel != null || includesApproach || conflict) return null
    val sameTown = from.city.isNullOrBlank() || to.city.isNullOrBlank() ||
        from.city.removeSuffix("市") == to.city.removeSuffix("市")
    val walk = if (mode.isNullOrBlank()) sameTown &&
        from.face() == StopFace.PLACE && to.face() == StopFace.PLACE else mode == "步行"
    return if (walk) "未留间隔 · 请核对步行时间" else "未留间隔 · 请核对路程时间"
}

private val journeyClock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

private fun ZonedDateTime.labelOn(reference: ZonedDateTime): String {
    val offset = ChronoUnit.DAYS.between(reference.toLocalDate(), toLocalDate())
    val prefix = when (offset) {
        0L -> ""
        -1L -> "前一日 "
        1L -> "次日 "
        else -> if (offset > 0) "+$offset 天 " else "$offset 天 "
    }
    // Disambiguate the two occurrences of a repeated local minute at a DST transition.
    val zoneSuffix = if (zone.rules.getValidOffsets(toLocalDateTime()).size > 1) " " + getOffset().id else ""
    return prefix + journeyClock.format(this) + zoneSuffix
}

internal fun Book.legTiming(
    from: ItemEntity,
    to: ItemEntity,
    minutes: Int? = approachEvidence(from,to)?.minutes,
    late: Int = 0,
    otherEndpoint: Boolean = false,
    streetOnly: Boolean? = null,
): LegTiming {
    val gap = gapTo(from, to)
    val kind = to.layout()
    val boarding = kind == StopLayout.RAIL || kind == StopLayout.AIR || kind == StopLayout.FERRY
    val gate = to.gate?.takeIf { it >= 0 }?.toLong()
    val needsGate = boarding && gate == null
    val safety = to.extraMinutes?.toLong()?.coerceAtLeast(0) ?: 0L
    // The original plan may reserve more than the measured door-to-door ETA.
    // Apply only that difference to this exact approach, never to a comparison.
    val original = if (!otherEndpoint && minutes != null && to.preferredMode() == null)
        clockFor(to)?.takeIf {
            (it.seconds + 59) / 60 == minutes && from.stationSources()?.cloudVisit == it.fromVisit &&
                (!it.variable || it.departure == null || departureSeconds(from) == it.departure)
        } else null
    val margin = if (original != null && !from.deliversTo(to))
        ((to.approach ?: 0) - (original.seconds + 59) / 60).coerceAtLeast(0) else 0
    val reserve = safety + margin
    // An explicitly timed approach ending at the same station has already
    // been subtracted by gapTo. Do not subtract the ride a second time.
    val covered = !otherEndpoint && from.deliversTo(to)
    val travel = if (covered) 0L else minutes?.takeIf { it >= 0 }?.toLong()
    val day = day(to.dayId)
    val due = if (day?.date == null) to.clockStart(day, trip.defaultTimezoneId) else at(to)
    val target = if (needsGate) null else due?.minusMinutes(gate ?: 0L)
    val arrival = if (travel != null && gap != null)
        due?.minusMinutes(gap)?.plusMinutes(travel + late) else null
    val budget = if (gap != null && !needsGate) gap - (gate ?: 0L) - reserve - late else null
    val spare = if (travel != null && budget != null) budget - travel else null
    val latest = if (travel != null) target?.minusMinutes(travel + reserve) else null
    fun local(value: ZonedDateTime?) = if (due != null) value?.labelOn(due) else null
    // A walk measured to the street can prove a shortfall. It cannot
    // establish spare time or the last safe departure for reaching a door.
    val street=!covered && !otherEndpoint && (streetOnly ?: (clockFor(to)?.let{
        it.streetOnly && (to.preferredMode()==null || to.preferredMode()==it.mode) &&
            from.stationSources()?.cloudVisit==it.fromVisit
    }==true))
    return LegTiming(
        gap, travel, local(arrival).takeUnless{street}, local(target), local(latest).takeUnless{street},
        spare?.takeIf{!street || it<0L}, reserve, kind, needsGate, covered, budget.takeUnless { covered }, street
    )
}
