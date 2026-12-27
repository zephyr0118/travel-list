package com.example.tripexecutor.ui

import com.example.tripexecutor.provider.GeoPoint
import kotlinx.serialization.json.*
import kotlin.math.*

/** Normalised Web Mercator. Positions are doubles until the last screen projection. */
internal typealias MapXY = Pair<Double, Double>

internal fun mapPoint(x: Double, y: Double) = GeoPoint(
    Math.toDegrees(atan(sinh(PI * (1 - 2 * y.coerceIn(0.0, 1.0))))),
    x.mod(1.0) * 360 - 180,
)

internal fun worldDelta(delta: Double) = delta - round(delta)
internal fun mapScale(zoom: Float) = 256 * 2.0.pow(zoom.toDouble())

internal data class MapCamera(val x: Double, val y: Double, val zoom: Float) {
    fun scale() = mapScale(zoom)

    // Retain the geographical position under the pinch anchor as the scale changes.
    fun move(dx: Double, dy: Double, anchorX: Double, anchorY: Double, factor: Float): MapCamera {
        val z = if (factor.isFinite() && factor > 0f)
            (zoom + log2(factor)).coerceIn(MIN_MAP_ZOOM, MAX_MAP_ZOOM) else zoom
        val next = mapScale(z)
        val change = 1.0 / scale() - 1.0 / next
        return MapCamera((x + anchorX * change - dx / next).mod(1.0),
            (y + anchorY * change - dy / next).coerceIn(0.0, 1.0), z)
    }
}

internal const val MIN_MAP_ZOOM = -.75f
internal const val MAX_MAP_ZOOM = 18f

/** Bounds are measured from the existing regional linework by the atlas
 * generator. Test against the active viewport, including pans across 180°. */
internal data class RegionExtent(
    val file: String, val left: Double, val top: Double, val right: Double, val bottom: Double,
) {
    fun visible(view: MapViewport): Boolean {
        val halfWidth = view.width / (2 * view.scale)
        val halfHeight = view.height / (2 * view.scale)
        val centre = (left + right) / 2
        return abs(worldDelta(view.camera.x - centre)) <= (right - left) / 2 + halfWidth &&
            view.camera.y + halfHeight >= top && view.camera.y - halfHeight <= bottom
    }

    companion object {
        fun read(metadata: String, files: Set<String>): List<RegionExtent> {
            val entries = Json.parseToJsonElement(metadata).jsonObject["legacyBounds"] as? JsonObject
                ?: return emptyList()
            return entries.mapNotNull { (file, shape) ->
                if (file !in files || !file.endsWith(".bin") || '/' in file || '\\' in file) return@mapNotNull null
                val bounds = shape as? JsonArray ?: return@mapNotNull null
                if (bounds.size != 4) return@mapNotNull null
                val values = bounds.map { (it as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null }
                val (left, top, right, bottom) = values
                if (values.any { it !in 0.0..1.0 } || left >= right || top >= bottom) return@mapNotNull null
                RegionExtent(file, left, top, right, bottom)
            }
        }
    }
}

/** Fit the shortest longitudinal interval, including itineraries crossing 180°. */
internal fun fitCamera(
    points: List<MapXY>,
    city: MapXY?,
    width: Double,
    height: Double,
    top: Double,
    bottom: Double,
    centreOn: MapXY? = null,
    maxZoom: Float = 15f,
    fraction: Double = .60,
): MapCamera {
    val safeHeight = (height - top - bottom).coerceAtLeast(1.0)
    val xs = points.map { it.first }.sorted()
    val largestGap = xs.indices.maxByOrNull { i -> (xs.getOrNull(i + 1) ?: (xs[0] + 1.0)) - xs[i] }
    val left = if (largestGap == null) city?.first ?: .5 else xs[(largestGap + 1) % xs.size]
    val spanX = xs.maxOfOrNull { (it - left).mod(1.0) } ?: 0.0
    val north = points.minOfOrNull { it.second } ?: city?.second ?: .5
    val spanY = (points.maxOfOrNull { it.second } ?: north) - north
    val zoom = when {
        xs.isEmpty() -> if (city == null) 1f else 12.6f
        spanX < 1e-10 && spanY < 1e-10 -> maxZoom
        else -> log2(min(width.coerceAtLeast(1.0) / max(1e-10, spanX),
            safeHeight / max(1e-10, spanY)) * fraction / 256)
            .toFloat().coerceIn(MIN_MAP_ZOOM, maxZoom)
    }
    val x = centreOn?.first ?: left + spanX / 2
    val y = centreOn?.second ?: north + spanY / 2
    return MapCamera(x.mod(1.0), (y + (bottom - top) / (2 * mapScale(zoom))).coerceIn(0.0, 1.0), zoom)
}

internal data class PinPosition(val index: Int, val x: Float, val y: Float)
internal data class MapGroup(val centre: PinPosition, val indices: List<Int>) {
    fun separable(pins: List<MapXY?>): Boolean {
        val a = pins.getOrNull(centre.index) ?: return false
        return indices.any { i ->
            val b = pins.getOrNull(i) ?: return@any false
            hypot(worldDelta(a.first - b.first), a.second - b.second) * mapScale(MAX_MAP_ZOOM) >= 33
        }
    }
}

/** Use viewport grid cells rather than scanning every pin for each stop.
 * A detail pin has priority. Colocated items remain individually selectable. */
internal fun groupPins(
    pins: List<PinPosition>,
    selected: Int,
    radius: Float = 30f,
): List<MapGroup> {
    val cells = hashMapOf<Long, MutableList<PinPosition>>()
    fun key(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)
    fun grid(n: Float) = floor(n / radius).toInt()
    pins.forEach { p -> cells.getOrPut(key(grid(p.x), grid(p.y))) { mutableListOf() }.add(p) }
    val used = hashSetOf<Int>()
    fun collect(p: PinPosition): MapGroup? {
        if (!used.add(p.index)) return null
        val members = mutableListOf(p.index)
        val x = grid(p.x)
        val y = grid(p.y)
        for (i in x - 1..x + 1) for (j in y - 1..y + 1) {
            cells[key(i, j)]?.forEach { candidate ->
                if (candidate.index !in used && hypot(p.x - candidate.x, p.y - candidate.y) < radius) {
                    members.add(candidate.index)
                    used.add(candidate.index)
                }
            }
        }
        return MapGroup(p, members.sorted())
    }
    return buildList {
        pins.firstOrNull { it.index == selected }?.let { collect(it)?.let(::add) }
        pins.forEach { collect(it)?.let(::add) }
    }
}

internal fun clusterLabel(ordinals: List<Int?>, separable: Boolean): String {
    val n = ordinals.filterNotNull().sorted()
    if (n.size == 1 && ordinals.size == 1) return n.single().toString()
    if (separable && n.size == ordinals.size && n.size >= 2 &&
        n.zipWithNext().all { (a, b) -> b == a + 1 }) return "${n.first()}-${n.last()}"
    return "${ordinals.size}处"
}

/** Municipality centres are contextual bounds only. Never display a city
 * centre as a stop or use it as a routing endpoint. */
internal fun mapBounds(points: List<MapXY>, cities: List<MapXY>, resolved: Boolean): List<MapXY> =
    if (cities.size > 1 && (!resolved || points.isEmpty())) points + cities else points

internal fun locationProgress(wanted: Int, located: Int) =
    if (located == 0) "正在定位 ${wanted} 站" else "定位中 · $located/$wanted 站"
