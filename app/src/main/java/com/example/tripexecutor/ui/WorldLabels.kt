package com.example.tripexecutor.ui

import android.content.res.AssetManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.*

/** Only an initial fit with no local street data and no route uses this scale.
 * Manual zoom, multiple separate points and shared detail cameras take priority. */
internal fun contextZoom(width: Float, available: Double): Float =
    log2(min(width / 8.0, available.coerceAtLeast(130.0) / 3.6) * 360 / 256)
        .toFloat().coerceIn(4.5f, 6.45f)

internal fun contextAnchor(points: List<MapXY>, city: MapXY?): MapXY? =
    if (points.isEmpty()) city else points.first().takeIf { p -> points.all { it == p } }

/** An index cell can contain a road far outside a single stop's viewport.
 * Try the wider street and intercity levels before the physical overview.
 * This runs only after a completed empty draw, never on a loading frame. */
internal fun widerMapLevel(zoom: Float, context: Float): Float? = when {
    zoom > 13f -> 13f
    zoom > 11f -> 11f
    zoom >= 10f -> context
    else -> null
}

/** A permission is not proof of a working street service. While the
 * renderer loads its intended street viewport, keep showing the physical
 * context instead. Never request the fallback camera itself: that would
 * oscillate between cached world tiles and uncached local streets. */
internal data class LayerCameras(val display: MapCamera, val request: MapCamera?) {
    val aligned get() = display == request
}

internal fun layerCameras(
    street: MapCamera, context: MapCamera?, directed: MapCamera?, allowed: Boolean, ready: Boolean,
): LayerCameras {
    val intended = directed ?: street
    val request = intended.takeIf { allowed && it.zoom >= 1f }
    val display = directed ?: if (context != null && (request == null || !ready)) context else street
    return LayerCameras(display, request)
}

/** The low-zoom earth layer stops at zoom ten. Offer to return to its
 * real geography only if a freely moved viewport is now missing both
 * base layers and itinerary points. Never replace a selected camera. */
internal fun needsAreaOverview(
    view: MapViewport, pins: List<MapXY>, moved: Boolean, hasStreets: Boolean,
    regions: List<RegionExtent>,
): Boolean = moved && !hasStreets && view.camera.zoom >= 10f &&
    (view.camera.zoom >= 11.5f || regions.none { it.visible(view) }) &&
    pins.none { view.x(it) in 0f..view.width && view.y(it) in 0f..view.visible }

/** © GeoNames (CC BY 4.0). These low-zoom city labels are independent of
 * venue searches, routing and user pins. */
internal class WorldTowns private constructor(
    private val names: Array<String>, private val xs: FloatArray, private val ys: FloatArray,
) {
    /** Reject offscreen names before allocating objects. The rank order
     * lets us bound work even when an entire continent is in the viewport. */
    fun visible(view: MapViewport): List<Pair<String, MapXY>> {
        val w = view.width / (2 * view.scale)
        val top = view.camera.y - view.height / (2 * view.scale)
        val bottom = top + (view.visible - 15).coerceAtLeast(0f) / view.scale
        return buildList {
            for (i in names.indices) {
                val y = ys[i].toDouble()
                if (y < top || y > bottom) continue
                val x = xs[i].toDouble()
                if (abs(worldDelta(x - view.camera.x)) > w) continue
                add(names[i] to (x to y))
                if (size >= 128) break
            }
        }
    }

    companion object {
        @Volatile private var loaded: WorldTowns? = null
        @Synchronized private fun load(assets: AssetManager) =
            loaded ?: read(assets.open("town61.pack")).also { loaded = it }

        @Composable fun current(): WorldTowns? {
            val assets = LocalContext.current.assets
            return produceState(loaded, assets) {
                if (value == null) value = withContext(Dispatchers.IO) {
                    try { load(assets) } catch (_: IOException) { null }
                    catch (_: IllegalArgumentException) { null }
                }
            }.value
        }

        fun read(stream: InputStream): WorldTowns = DataInputStream(GZIPInputStream(stream).buffered()).use { input ->
            require(input.readInt() == 0x474e3631) // GN61
            val size = input.readInt()
            require(size in 1..100_000)
            val xs = FloatArray(size)
            val ys = FloatArray(size)
            val buffer = ByteArray(255)
            val names = Array(size) { i ->
                val p = GeoPoint(input.readInt() / 1e5, input.readInt() / 1e5)
                require(abs(p.latitude) < 85 && abs(p.longitude) <= 180)
                val xy = p.project()
                xs[i] = xy.first.toFloat()
                ys[i] = xy.second.toFloat()
                val n = input.readUnsignedByte()
                require(n > 0)
                input.readFully(buffer, 0, n)
                String(buffer, 0, n, Charsets.UTF_8)
            }
            require(input.read() == -1)
            WorldTowns(names, xs, ys)
        }
    }
}
