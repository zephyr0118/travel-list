package com.example.tripexecutor.provider

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.PriorityQueue
import kotlin.math.*

internal data class StreetRoute(val path: WalkPath, val sources: List<Long>) {
    val start get() = path.points.first()
    val end get() = path.points.last()
    val direction get() = streetBearing(start, end)
}

internal fun streetBearing(a: GeoPoint, b: GeoPoint): String {
    val north = b.latitude - a.latitude
    val east = (b.longitude - a.longitude) * cos(Math.toRadians((a.latitude + b.latitude) / 2))
    val i = (atan2(east, north) * 4 / PI).roundToInt().mod(8)
    return listOf("北","东北","东","东南","南","西南","西","西北")[i]
}

private class StreetVertex(val node: StreetNode) {
    val links = mutableListOf<StreetEdge>()
    val point get() = node.point
}
private class StreetEdge(
    val to: StreetVertex, val way: Long, val flags: Int, val outward: Int, val length: Double,
)
private class StreetVisit(
    val node: StreetVertex, val length: Double, val previous: StreetVisit?, val edge: StreetEdge?,
)

/** A route is confined to actually named street ways. Vertices must share
 * their OSM ID, including at crossings. The two neighbouring stops only
 * choose a direction and never contribute invented access legs. */
internal suspend fun streetRoute(
    runs: List<StreetRun>, before: GeoPoint?, after: GeoPoint?, avoidSteps: Boolean = false,
): StreetRoute? {
    val job = currentCoroutineContext()
    val nodes = linkedMapOf<Long, StreetVertex>()
    for (run in runs) {
        job.ensureActive()
        if (run.flags and 3 == 0 || avoidSteps && run.flags and 4 != 0) continue
        var previous: StreetVertex? = null
        for (node in run.nodes) {
            if (!node.point.canPlot()) return null
            val vertex = nodes.getOrPut(node.id) { StreetVertex(node) }
            if (vertex.point != node.point) return null
            val last = previous
            if (last != null && last !== vertex) {
                val metres = last.point.distanceTo(vertex.point)
                last.links += StreetEdge(vertex, run.way, run.flags, 1, metres)
                vertex.links += StreetEdge(last, run.way, run.flags, 2, metres)
            }
            previous = vertex
        }
    }
    fun search(start: StreetVertex, reverse: Boolean): Map<StreetVertex, StreetVisit> {
        val best = mutableMapOf<StreetVertex, StreetVisit>()
        val queue = PriorityQueue<StreetVisit>(compareBy({ it.length }, { it.node.node.id }))
        val base = StreetVisit(start, 0.0, null, null)
        best[start] = base
        queue.add(base)
        while (queue.isNotEmpty()) {
            job.ensureActive()
            val visit = queue.remove()
            if (best[visit.node] !== visit) continue
            for (edge in visit.node.links) {
                val permitted = if (reverse) 3 - edge.outward else edge.outward
                if (edge.flags and permitted == 0) continue
                val d = visit.length + edge.length
                if (d >= (best[edge.to]?.length ?: Double.POSITIVE_INFINITY)) continue
                val next = StreetVisit(edge.to, d, visit, edge)
                best[edge.to] = next
                queue.add(next)
            }
        }
        return best
    }

    val unseen = nodes.values.toMutableSet()
    var pick: StreetRoute? = null
    var score = Double.POSITIVE_INFINITY
    while (unseen.isNotEmpty()) {
        job.ensureActive()
        val group = mutableListOf(unseen.first())
        unseen.remove(group.first())
        var i = 0
        while (i < group.size) {
            for (edge in group[i++].links) if (unseen.remove(edge.to)) group.add(edge.to)
        }
        if (group.size < 2) continue
        fun nearest(p: GeoPoint) = group.minBy { it.point.distanceTo(p) }
        val reverse = before == null && after != null
        val start = when {
            before != null -> nearest(before)
            after != null -> nearest(after)
            else -> group.firstOrNull { v -> v.links.size == 1 && v.links.any { it.flags and it.outward != 0 } }
                ?: group.first()
        }
        val visits = search(start, reverse)
        val goal = if (before != null && after != null) {
            // An unreachable target on a one-way street is not permission to
            // turn around or choose a different endpoint on the same arm.
            visits[nearest(after)]
        } else visits.values.maxByOrNull { it.length }
        if (goal == null || goal.length < 12 || start.point.distanceTo(goal.node.point) < 8) continue
        val order = generateSequence(goal) { it.previous }.toList().let { if (reverse) it else it.asReversed() }
        val points = order.map { it.node.point }
        val evidence = order.mapNotNull { it.edge }
        val access = (before?.distanceTo(points.first()) ?: 0.0) + (after?.distanceTo(points.last()) ?: 0.0)
        if (access > score || access == score && goal.length <= (pick?.path?.metres ?: 0)) continue
        score = access
        val path = WalkPath(points, goal.length.roundToInt(), 0, 0,
            evidence.any { it.flags and 4 != 0 }, evidence.any { it.flags and 8 != 0 })
        pick = StreetRoute(path, evidence.map { it.way }.distinct())
    }
    return pick
}

/** Only exact-name street candidates in the same compact stretch as the
 * resolved way. A district-level or explicitly pinned coordinate alone is
 * never enough to invent a walk. */
internal fun streetWays(chosen: Site, candidates: List<Site>): Set<Long> {
    if (chosen.kind !in streetKinds || !chosen.id.startsWith("w")) return emptySet()
    val name = chosen.name.placeKey()
    val pending = candidates.filter {
        it.id != chosen.id && it.id.startsWith("w") && it.kind in streetKinds &&
            it.name.placeKey() == name && it.point.metres(chosen.point) <= 3400
    }.distinctBy { it.id }.toMutableList()
    val near = mutableListOf(chosen)
    var i = 0
    while (i < near.size && pending.isNotEmpty()) {
        val here = near[i++].point
        val members = pending.iterator()
        while (members.hasNext()) {
            val row = members.next()
            if (row.point.metres(here) < 950) {
                near += row
                members.remove()
            }
        }
    }
    return near.mapNotNull { it.id.drop(1).toLongOrNull()?.takeIf { id -> id > 0 } }.toSet()
}

internal data class StreetFeature(val site: Site, val offset: Int, val along: Int)

/** Project a public landmark onto the polyline only for ordering and for its
 * perpendicular distance. Neither the route nor the landmark is moved. */
internal fun streetFeatures(path: WalkPath, options: List<Site>): List<StreetFeature> {
    if (path.points.size < 2) return emptyList()
    val lengths = path.points.zipWithNext { a, b -> a.distanceTo(b) }
    val suitable = options.distinctBy { it.id }.mapNotNull { site ->
        val p = site.point
        if (!p.canPlot() || site.name.isBlank()) return@mapNotNull null
        val cosine = cos(Math.toRadians(p.latitude))
        var gap = Double.POSITIVE_INFINITY
        var walked = 0.0
        var along = 0.0
        for (i in lengths.indices) {
            val a = path.points[i]
            val b = path.points[i + 1]
            val dx = (b.longitude - a.longitude) * cosine
            val dy = b.latitude - a.latitude
            val x = (p.longitude - a.longitude) * cosine
            val y = p.latitude - a.latitude
            val norm = dx * dx + dy * dy
            val t = if (norm == 0.0) 0.0 else ((x * dx + y * dy) / norm).coerceIn(0.0, 1.0)
            val offset = hypot(x - t * dx, y - t * dy) * 111195
            if (offset < gap) {
                gap = offset
                along = walked + lengths[i] * t
            }
            walked += lengths[i]
        }
        if (gap > 100 || along < 5 || along > walked - 5) null
        else StreetFeature(site, gap.roundToInt(), along.roundToInt())
    }.sortedBy { it.offset }
    val first = suitable.firstOrNull() ?: return emptyList()
    val next = suitable.firstOrNull {
        it.site.name != first.site.name && abs(it.along - first.along) >= (path.metres * .15).coerceIn(20.0, 100.0)
    }
    return listOfNotNull(first, next).sortedBy { it.along }
}


internal data class StreetSelection(val title: String, val runs: List<StreetRun>)

/** An attraction can occupy a line in OSM while the POI index also contains
 * a label node. Match only the original name and a compact local group.
 * A city centre bounds the search but is never a routing endpoint or anchor. */
internal fun selectStreet(
    title: String,
    resolution: LocalResolution,
    exactNames: Set<Long>,
    runs: List<StreetRun>,
    anchors: List<GeoPoint>,
    cityCenter: GeoPoint?,
    choiceId: String? = null,
    landmark: GeoPoint? = null,
): StreetSelection? {
    if (runs.isEmpty() || resolution.issue in setOf(PlaceIssue.CONFLICT, PlaceIssue.BRANCHES, PlaceIssue.INVALID, PlaceIssue.OTHER_CITY))
        return null
    val chosen = if (choiceId != null)
        resolution.candidates.singleOrNull { it.id == choiceId && it.kind in streetKinds } ?: return null
    else resolution.chosen
    val street = chosen?.takeIf { it.kind in streetKinds && it.id.startsWith("w") }
    val validContext = setOf("attraction", "site", "heritage", "neighbourhood", "quarter", "suburb", "artwork")
    if (chosen != null && chosen.kind !in streetKinds && chosen.kind !in validContext) return null
    val key = (street?.name ?: title).placeKey()
    if (!key.usablePlace()) return null
    val labelled = resolution.candidates.filter { it.kind in streetKinds && it.name.placeKey() == key }
    val landmarks = resolution.candidates.filter { it.kind == "attraction" && it.name.placeKey() == key }
    val places = listOfNotNull(chosen?.point, landmarks.singleOrNull()?.point, landmark).distinct()
    // Optional supplemental ways can be in another province. When no local
    // place matches, require a nearby independent itinerary stop as evidence.
    val extra = runs.filter { it.way in exactNames }.groupBy { it.way }.mapNotNull { (way, slices) ->
        val row = slices.maxBy { it.nodes.size }
        val p = row.nodes[row.nodes.size / 2].point
        if (cityCenter == null || cityCenter.metres(p) > 60_000) return@mapNotNull null
        if (places.none { p.metres(it) < 1_100 } && anchors.none { p.metres(it) < 1_100 }) return@mapNotNull null
        Site(title, p, "w$way", 2, "street")
    }
    val candidates = (labelled + extra).distinctBy { it.id }
    val representative = street ?: streetRepresentative(candidates, anchors + places) ?: return null
    val ids = streetWays(representative, candidates)
    val kept = runs.filter { it.way in ids }
    if (kept.isEmpty()) return null
    if (street == null) {
        val near = candidates.filter { it.id.drop(1).toLongOrNull() in ids }
        if (places.none { p -> near.any { p.metres(it.point) < 1_100 } } &&
            anchors.none { p -> near.any { p.metres(it.point) < 1_100 } }) return null
        if (chosen != null && near.none { it.point.metres(chosen.point) < 1_100 }) return null
    }
    return StreetSelection(representative.name, kept)
}
