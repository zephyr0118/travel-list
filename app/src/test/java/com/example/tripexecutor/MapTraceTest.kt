package com.example.tripexecutor

import androidx.compose.ui.geometry.Offset
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class MapTraceTest {
    private fun segments(points: List<GeoPoint>, view: MapViewport): List<Pair<Offset,Offset>> =
        points.zipWithNext().mapNotNull { (a, b) ->
            val start = view.projected(a.project())
            val end = view.projected(b.project())
            if (abs(end.x - start.x) > view.scale / 2) null
            else clippedLine(start, end, view.width, view.visible)
        }

    @Test fun clippingPreservesEveryVisibleSegmentIncludingBlockEdgesAndDateLine() {
        for (size in listOf(0,1,2,63,64,65,66,128,129,2213)) {
            val points = List(size) { i ->
                GeoPoint(32.03 + .04 * sin(i * .06), (359.98 + .06 * cos(i * .04)).mod(360.0) - 180)
            }
            val trace = MapTrace(RouteResult(points,30,2000,true))
            val (x,y) = GeoPoint(32.03,179.98).project()
            for (zoom in listOf(-.75f,6f,10f,13.35f,15f,18f)) {
                for (dx in listOf(0.0,84.0,-120.0,420.0)) {
                    val camera = MapCamera((x + dx / mapScale(zoom)).mod(1.0), y, zoom)
                    val frame = MapViewport(camera,360f,568f,321f)
                    val expected = segments(points, frame)
                    var i = 0
                    trace.visible(frame) { a, b ->
                        val old = expected[i++]
                        assertTrue((old.first - a).getDistance() < .001f)
                        assertTrue((old.second - b).getDistance() < .001f)
                    }
                    assertEquals(expected.size, i)
                }
            }
        }
    }

    @Test fun offscreenEndsOfOneDateLineCrossingCannotCullTheMiddleOfIt() {
        val crossing = listOf(GeoPoint(0.0, 179.4), GeoPoint(0.0, -179.1))
        for (points in listOf(crossing, crossing.reversed())) for (zoom in listOf(12f, 14f, 18f)) {
            val view = MapViewport(MapCamera(0.0, .5, zoom), 360f, 360f, 360f)
            assertTrue(points.all { view.x(it.project()) !in 0f..360f })
            val expected = segments(points, view).single()
            val found = mutableListOf<Pair<Offset, Offset>>()
            MapTrace(RouteResult(points, 30, 2000, true)).visible(view) { a, b -> found.add(a to b) }
            assertEquals(expected, found.single())
        }
    }

    @Test fun changesToOneRoadDoNotRebuildOtherGeometryOrRetainRemovedLegs() {
        val start = GeoPoint(32.1,118.8)
        val end = GeoPoint(32.11,118.85)
        val key = RoadKey(start,end,"步行")
        val other = key.copy(mode = "驾车")
        val first = RouteResult(listOf(start,end),80,6000,true)
        val second = first.copy(durationMinutes = 15)
        val cache = MapTraceCache()
        val a = cache.update(mapOf(key to first))
        val b = cache.update(mapOf(key to first, other to second))
        assertSame(a[key], b[key])
        val c = cache.update(mapOf(key to second))
        assertFalse(other in c)
        assertNotSame(a[key], c[key])
        assertTrue(cache.update(emptyMap()).isEmpty())
        assertNotSame(a[key], cache.update(mapOf(key to first))[key])
    }
}
