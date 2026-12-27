package com.example.tripexecutor.ui

import android.graphics.Bitmap
import com.example.tripexecutor.provider.GeoPoint
import kotlinx.coroutines.Dispatchers
import kotlin.math.sqrt
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** At most two large draws may run concurrently, or one on a small heap.
 * A cancelled camera change must not fan out into one bitmap per CPU core. */
internal val mapRasterDispatcher = Dispatchers.Default.limitedParallelism(
    if (Runtime.getRuntime().maxMemory() <= 192L * 1024 * 1024 ||
        Runtime.getRuntime().availableProcessors() < 4) 1 else 2
)

/** The edge cap alone permits a 2304² bitmap on a square screen. Keep a
 * complete frame within the cache budget, retaining resolution on phones. */
internal fun rasterBudget(heap: Long) = min(12L * 1024 * 1024, heap / 16).coerceAtLeast(4)
internal fun rasterRatio(width: Float, height: Float, edge: Float,
    budget: Long = rasterBudget(Runtime.getRuntime().maxMemory())): Float {
    if (width <= 0 || height <= 0 || !width.isFinite() || !height.isFinite()) return 0f
    return minOf(1f, edge / max(width,height), sqrt(budget / 4.0 / width / height).toFloat())
}

/** World coordinates and actual pixel scale of a previously drawn backdrop.
 * The visible part of the target can be smaller than the surface itself
 * because the detail drawer covers part of the map. */
internal data class MapCoverage(
    val x: Double, val y: Double, val scale: Double,
    val width: Int, val height: Int, val screenScale: Double,
) {
    /** Positive for a useful preview and >= 2 for a full-resolution match.
     * Keep the best fit rather than the newest image: on back the newest
     * image is usually a different zoom, centred on the last selected POI. */
    fun score(cx: Double, cy: Double, targetScale: Double, w: Float, h: Float, visible: Float): Double {
        if (scale <= 0 || w <= 0 || h <= 0 || visible <= 0) return 0.0
        val zoom = targetScale / screenScale
        if (zoom !in .45..2.1) return 0.0
        val factor = targetScale / scale
        val dx = worldDelta(x - cx) * targetScale
        val dy = (y - cy) * targetScale
        val full = abs(dx) + w / 2 <= width * factor / 2 &&
            abs(dy) + h / 2 <= height * factor / 2
        if (full && abs(zoom - 1) < .06) return 3.0 - abs(zoom - 1)
        val l = (w - width * factor) / 2 + dx
        val t = (h - height * factor) / 2 + dy
        val right = min(w.toDouble(), l + width * factor)
        val bottom = min(visible.toDouble(), t + height * factor)
        val area = max(0.0, right - max(0.0, l)) * max(0.0, bottom - max(0.0, t))
        val fraction = area / (w * visible)
        return if (fraction < .15) 0.0 else fraction / (1 + abs(ln(zoom)))
    }
}

internal data class MapStyle(
    val local: GeoPoint?, val density: Float, val dark: Boolean,
    val pinLayout: Int, val labelLayout: Int, val preview: Boolean = false, val physical: Boolean = false,
)
internal data class MapBackdrop(val area: MapCoverage, val style: MapStyle, val bitmap: Bitmap)

/** The raised drawer may leave only a few dp after the system and action
 * bars. Cropping a local map under the handle is preferable to zooming a
 * city walk out to an entire province. The virtual height affects zoom only,
 * while top/bottom still locate the real midpoint of the uncovered strip. */
internal data class ItineraryViewport(val top: Double, val bottom: Double, val fitHeight: Double)

/** The collapsed and middle stops share one map. Dragging uncovers it at
 * a constant scale. Once the drawer settles, only the vertical anchor moves. */
internal fun dayMiddle(screen: Float, fontScale: Float): Float {
    if (screen < 510f) return max(82f, screen * .41f)
    val limit = screen - 240f - max(0f, fontScale - 1f) * 84f
    return min(screen * .41f, limit).coerceAtLeast(104f)
}

private fun dayInset(middle: Float) = (middle - 156.0).coerceIn(8.0, 56.0)
internal const val DAY_FRACTION = .54
internal fun dayViewport(height: Float, middle: Float, anchor: Float, fontScale: Float): ItineraryViewport {
    // Fit once to the middle window, including room for controls and larger pins.
    val inset = dayInset(middle)
    val controls = if (middle > 145) 56.0 else 25.0
    val maxSpan = middle - inset - 2 * (controls + 10 * max(0f, fontScale - 1f))
    val span = max(12.0, min((middle - 80) * .63, maxSpan))
    val top = 68.0
    // The optical centre can be below the visible edge when the sheet is raised.
    val bottom = height - anchor + top - inset
    return ItineraryViewport(top, bottom, top + bottom + span / DAY_FRACTION)
}

/** A real map tap can move from a short day canvas to a full-height
 * detail canvas. Keep the old screen projection for the first frame, then
 * translate the camera and the map together. Nothing here is persisted. */
internal data class StationTap(
    val trip: String, val day: String, val item: String, val point: MapXY, val departure: Boolean,
    val view: MapViewport, val returning: Boolean = false,
) {
    fun connects(tripId: String, scope: String, focus: String?): Boolean =
        tripId == trip && item == focus && scope == if (returning) day else "poi/$day"

    /** One draw can cover the whole selection motion. A reprojected source
     * bitmap alone leaves a hard vertical edge when the point was near a
     * screen border. Bound the envelope if a user has panned far offscreen. */
    fun sweep(height: Float, focusY: Double): MapViewport? {
        val start = camera(height,focusY,0f)
        val end = camera(height,focusY,1f)
        val dx = worldDelta(end.x - start.x)
        val dy = end.y - start.y
        val w = abs(dx) * view.scale
        val h = abs(dy) * view.scale
        if (w > view.width || h > max(height,view.height) || w + h < 1) return null
        val centre = MapCamera((start.x + dx/2).mod(1.0),start.y + dy/2,start.zoom)
        val tall = height + h.toFloat()
        return MapViewport(centre,view.width + w.toFloat(),tall,tall)
    }

    fun camera(height: Float, focusY: Double, fraction: Float): MapCamera {
        val base = view.camera
        val t = fraction.coerceIn(0f, 1f).toDouble()
        val original = base.y + (height - view.height) / (2 * view.scale)
        val target = point.second + (height / 2 - focusY) / view.scale
        return MapCamera(
            (base.x + worldDelta(point.first - base.x) * t).mod(1.0),
            (original + (target - original) * t).coerceIn(0.0, 1.0), base.zoom,
        )
    }
}

/** A later drawer drag can resize or move the viewport. Reuse an entry
 * envelope only while it really contains the new projection. */
internal fun MapViewport.encloses(other: MapViewport) =
    camera.zoom == other.camera.zoom &&
        abs(worldDelta(other.camera.x - camera.x)) * scale + other.width / 2 <= width / 2 + .5 &&
        abs(other.camera.y - camera.y) * scale + other.height / 2 <= height / 2 + .5

internal const val MAP_TAP_MILLIS = 220
private fun detailInset(visible: Float, fontScale: Float): Double {
    val lower = (if (visible > 145f) 64.0 else 35.0) + 16 * max(0f, fontScale - 1f)
    return (visible - 2 * lower).coerceIn(0.0, 55.0)
}

/** The day drawer and the detail drawer have different middle stops.
 * Returning to a day keeps the point centred over the compact card. */
internal fun daySelectionY(dayCentre: Double, screen: Float, fontScale: Float): Double {
    val middle = dayMiddle(screen, fontScale)
    val normal = (middle + dayInset(middle)) / 2
    val detail = min(middle, (screen * .40f).roundToInt().toFloat())
    return dayCentre - normal + (detail + detailInset(detail, fontScale)) / 2
}

internal fun itineraryViewport(
    width: Float, height: Float, visible: Float, screen: Float, detail: Boolean, embedded: Boolean,
    fontScale: Float = 1f,
): ItineraryViewport {
    val top = if (embedded) 8.0 else if (detail) 42.0 + detailInset(visible, fontScale) else 68.0
    val bottom = max(0f, height - visible) + if (detail) 42.0 else 24.0
    val minUsable = if (embedded) 0.0 else minOf(220.0, width * .65, max(40.0, screen * .4 - 96))
    return ItineraryViewport(top, bottom, max(height.toDouble(), top + bottom + minUsable))
}

/** While the drawer is at the top only a narrow map strip is visible.
 * Cover the union of possible station views with one shared off-screen raster.
 * Leave some room below them while the new sheet slides into place. */
internal fun detailPreview(points: List<MapXY>, width: Float, screen: Float): MapViewport? {
    if (width < 100 || screen < 180 || points.isEmpty()) return null
    val height = max(100f, screen * .40f)
    val area = itineraryViewport(width, height, height, screen, detail = true, embedded = false)
    val fit = fitCamera(points, null, width.toDouble(), area.fitHeight,
        area.top, area.bottom, maxZoom = 15f, fraction = .58)
    val scale = fit.scale()
    val horizontal = points.maxOf { abs(worldDelta(it.first - fit.x)) } * scale
    val vertical = (points.maxOf { it.second } - points.minOf { it.second }) * scale
    val extra = min(160f, screen - height)
    val centre = fit.copy(y = fit.y + extra / (2.0 * scale))
    val w = width + (2 * horizontal).toFloat() + 32f
    val h = height + vertical.toFloat() + extra + 32f
    return MapViewport(centre, w, h, h)
}

/** Activity-scoped, ephemeral, accessed on the main thread. Only generated
 * public base maps are stored here. User pins, routes and titles are separate
 * vector overlays and must never be included in the cached bitmap. */
internal class MapBackdropStore {
    private val frames = ArrayDeque<MapBackdrop>()
    private val maxBytes = min(16L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 16)
    private var used = 0L

    fun containsPreview(style: MapStyle, view: MapViewport): Boolean = frames.any {
        it.style == style && it.area.x == view.camera.x && it.area.y == view.camera.y &&
            it.area.screenScale == view.scale * style.density
    }

    fun put(backdrop: MapBackdrop) {
        val bytes = backdrop.bitmap.allocationByteCount
        if (bytes > maxBytes) return
        while (used + bytes > maxBytes || frames.size >= 4) {
            // A live Canvas may still display a frame. Do not recycle it.
            used -= frames.removeLast().bitmap.allocationByteCount
        }
        frames.addFirst(backdrop)
        used += bytes
    }

    fun best(style: MapStyle, x: Double, y: Double, scale: Double, w: Float, h: Float, visible: Float): MapBackdrop? {
        var score = 0.0
        var best: MapBackdrop? = null
        for (frame in frames) {
            if (frame.style.dark != style.dark || frame.style.density != style.density || frame.style.physical != style.physical) continue
            val quality = frame.area.score(x, y, scale, w, h, visible)
            // A different style can still be a correctly projected preview.
            val candidate = if (frame.style == style) quality else min(.9, quality)
            if (candidate > score) {
                best = frame
                score = candidate
            }
        }
        return best
    }
}
