package com.example.tripexecutor.provider

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** A convenient public starting point can be outside the attraction.
 * Keep it separate from place identity, saved positions and scheduled stops. */
internal data class RoadAccess(
    val ref: String,
    val point: GeoPoint,
    val name: String,
    val label: String,
    val distanceMetres: Int,
    val group: Int,
    val linked: Boolean = false,
    val kind: String = "",
    val automatic: Boolean = false,
)

private val accessKinds = mapOf(
    "entrance" to ("入口" to 0), "exit" to ("出口" to 0),
    "gate" to ("门或闸口" to 0), "subway_entrance" to ("地铁出入口" to 2), "city_gate" to ("城门" to 0),
    "visitor" to ("游客中心" to 0), "ticket" to ("票务点" to 0),
    "taxi" to ("出租车站" to 1), "parking" to ("停车场" to 1),
    "station" to ("车站" to 2), "train_station" to ("火车站" to 2),
    "metro" to ("地铁站" to 2), "subway_entrance" to ("地铁出入口" to 2),
    "halt" to ("停靠站" to 2), "bus_station" to ("汽车站" to 2),
    "bus_stop" to ("公交站" to 2), "terminal" to ("客运站" to 2),
    "ferry_terminal" to ("客运码头" to 2),
)
private const val RADIUS_METRES = 2_500.0

/** Hide duplicate names on the same platform or two segments of one gate.
 * Retain similarly named places with different roles or different positions. */
internal fun accessPoints(
    origin: GeoPoint, leaving: Boolean, sites: Sequence<Site>, owner: Site? = null,
): List<RoadAccess> {
    // Location alone is not evidence that a nearby gate belongs to this stop.
    // An explicit pin elsewhere also takes precedence over a same-name match.
    val subject = owner?.takeIf { it.id.isNotBlank() && it.point.distanceTo(origin) < 80 }
    val choices = sites.mapNotNull { site ->
        val (label, group) = accessKinds[site.kind] ?: return@mapNotNull null
        if (site.kind == "exit" && !leaving || site.name.isBlank() || !site.point.canPlot()) return@mapNotNull null
        val metres = origin.distanceTo(site.point)
        if (metres !in 3.0..RADIUS_METRES) return@mapNotNull null
        val linked = site.parentId.isNotEmpty() && site.parentId == subject?.id
        if (!linked && subject != null && site.parentId.isNotEmpty() && group == 0) return@mapNotNull null
        val priority = when {
            linked -> if (site.kind in setOf("ticket","visitor")) -1 else -2
            site.kind == "city_gate" -> 0
            group == 0 -> 1
            else -> group + 1
        }
        RoadAccess(site.id, site.point, site.name, label, metres.roundToInt(), priority, linked, site.kind)
    }.distinctBy { it.ref }.sortedWith(compareBy({ it.group }, { it.distanceMetres }, { it.name }))
    val result = mutableListOf<RoadAccess>()
    val buckets = mutableMapOf<Pair<String, String>, MutableList<GeoPoint>>()
    for (candidate in choices) {
        val near = buckets.getOrPut(candidate.name to candidate.label) { mutableListOf() }
        if (near.none { it.distanceTo(candidate.point) < 80 }) {
            near.add(candidate.point)
            result.add(candidate)
        }
    }
    return result
}

internal suspend fun publicAccessPoints(
    context: Context, origin: GeoPoint, leaving: Boolean, local: List<CitySheet>,
    town: String? = null, title: String? = null,
): List<RoadAccess> = withContext(Dispatchers.Default) {
    val places = PlaceAreas.nearby(context, origin, RADIUS_METRES, 600, accessKinds.keys)
    val cityPoints = local.asSequence().flatMap { it.names.values.asSequence().flatten() }
        .filter { it.kind in accessKinds }
    val match = title?.takeIf { it.isNotBlank() }?.let { CityAtlas.match(town, it, local) }
    val doors = match?.entrances.orEmpty().asSequence()
    accessPoints(origin, leaving, doors + places.asSequence() + cityPoints, match?.chosen)
}
