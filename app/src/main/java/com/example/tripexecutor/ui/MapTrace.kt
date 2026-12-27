package com.example.tripexecutor.ui

import androidx.compose.ui.geometry.Offset
import com.example.tripexecutor.provider.RoadKey
import com.example.tripexecutor.provider.RouteResult
import com.example.tripexecutor.provider.project
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Keep the immutable geometry only for legs still drawn by this map. When
 * one road arrives the existing days need neither re-projection nor a second
 * copy of their polylines. A different gate, mode or result misses the cache. */
internal class MapTraceCache {
    private var traces = emptyMap<RoadKey, MapTrace>()

    fun update(roads: Map<RoadKey, RouteResult>): Map<RoadKey, MapTrace> {
        traces = roads.mapValues { (key, road) ->
            traces[key]?.takeIf { it.road === road } ?: MapTrace(road)
        }
        return traces
    }
}

private const val SEGMENTS = 64

/** Store exact projected coordinates, not a simplified path. A block bounds
 * up to 64 consecutive segments and shares its final vertex with the next
 * block, so clipping at a block boundary never loses a road crossing. */
internal class MapTrace(val road: RouteResult) {
    private val xy = DoubleArray(road.points.size * 2)
    private val bounds = DoubleArray((max(0, road.points.size - 1) + SEGMENTS - 1) / SEGMENTS * 4)

    init {
        for ((i, p) in road.points.withIndex()) {
            val (x, y) = p.project()
            xy[2 * i] = x
            xy[2 * i + 1] = y
        }
        for (b in bounds.indices step 4) {
            val start = (b / 4) * SEGMENTS * 2
            val end = min(start + SEGMENTS * 2, xy.size - 2)
            var west = xy[start]
            var east = west
            var top = xy[start + 1]
            var bottom = top
            for (i in start + 2..end step 2) {
                west = min(west, xy[i])
                east = max(east, xy[i])
                top = min(top, xy[i + 1])
                bottom = max(bottom, xy[i + 1])
            }
            bounds[b] = (west + east) / 2
            // A short edge across ±180° can have both vertices off
            // screen and cross the entire viewport. Its ordinary min/max
            // interval excludes exactly the region we need to draw. Keep
            // the latitude cull and test wrapped segments individually.
            bounds[b + 1] = if (east - west >= .5) .5 else (east - west) / 2
            bounds[b + 2] = top
            bounds[b + 3] = bottom
        }
    }

    inline fun visible(view: MapViewport, draw: (Offset, Offset) -> Unit) {
        val s = view.scale
        val eye = view.camera
        val w = view.width / 2
        val h = view.height / 2
        // Include the same five dp stroke margin as clippedLine plus a
        // rounding guard. World wrapping cannot drop a dateline crossing.
        val half = (w + 6) / s
        val top = eye.y - (h + 6) / s
        val bottom = eye.y + (view.visible - h + 6) / s
        for (b in bounds.indices step 4) {
            if (bounds[b + 2] > bottom || bounds[b + 3] < top ||
                abs(worldDelta(bounds[b] - eye.x)) > half + bounds[b + 1]) continue
            var i = (b / 4) * SEGMENTS * 2
            val end = min(i + SEGMENTS * 2, xy.size - 2)
            var p = Offset((worldDelta(xy[i] - eye.x) * s + w).toFloat(), ((xy[i + 1] - eye.y) * s + h).toFloat())
            while (i < end) {
                i += 2
                val a = p
                p = Offset((worldDelta(xy[i] - eye.x) * s + w).toFloat(), ((xy[i + 1] - eye.y) * s + h).toFloat())
                if (i / 2 in road.breaks || abs(a.x - p.x) > s / 2) continue
                if (a.x >= 0 && a.x <= view.width && a.y >= 0 && a.y <= view.visible &&
                    p.x >= 0 && p.x <= view.width && p.y >= 0 && p.y <= view.visible) draw(a, p)
                else {
                    val (start, finish) = clippedLine(a, p, view.width, view.visible) ?: continue
                    draw(start, finish)
                }
            }
        }
    }
}
