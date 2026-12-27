package com.example.tripexecutor.ui

import kotlin.math.max

/** The middle detent fixes the scale. Every intermediate drawer frame
 * uses this one fitted camera, changing only its vertical projection. */
internal data class DayProjection(
    val camera: MapCamera,
    val middle: Float,
    val bottom: Double,
    val compactAnchor: Float,
    val compactPoint: MapXY?,
) {
    fun at(window: ItineraryViewport) =
        camera.copy(y = (camera.y + (window.bottom - bottom) / (2 * camera.scale())).coerceIn(0.0, 1.0))
}

// A 54% fit can bring the western stop inside the usual 57 dp inset
// on a narrow split screen. Leave room for the back arrow without
// moving the stop or changing the underlying map's scale.
internal fun compactLeft(width: Float): Float =
    (width * ((1 - DAY_FRACTION).toFloat() / 2) - .5f).coerceIn(45f, 57f)

internal fun compactRoom(width: Float, x: Float, fontScale: Float): Int =
    ((max(x - 54, width - 108 - x) - 10) / (12 * fontScale)).toInt().coerceIn(0, 9)

internal fun dayProjection(
    bounds: List<MapXY>, center: MapXY?, points: List<MapXY>, width: Float, screen: Float,
    fontScale: Float, header: Float,
): DayProjection {
    val middle = dayMiddle(screen, fontScale)
    val window = dayViewport(middle, middle, middle, fontScale)
    val camera = fitCamera(bounds, center, width.toDouble(), window.fitHeight,
        window.top, window.bottom, fraction = DAY_FRACTION)
    val regular = DayProjection(camera, middle, window.bottom, middle, null)
    if (width < 200f || camera.zoom >= 10f && points.isNotEmpty()) return regular
    // An intercity day can otherwise show just open water or an empty
    // strip of land. Keep an actual station in the uncovered part of the
    // toolbar. Never promote a city centre to a point on the itinerary.
    val view = MapViewport(camera, width, middle, middle)
    val candidates = points.ifEmpty { bounds.ifEmpty { listOfNotNull(center) } }
    val safe = candidates.filter { view.x(it) in compactLeft(width)..width - 110 }
    val point = safe.minWithOrNull(compareBy<MapXY> { compactRoom(width, view.x(it), fontScale) < 3 }
        .thenBy { view.y(it) }) ?: return regular
    val y = view.y(point)
    val anchorY = max(42f, header - if (screen < 510f) 25f else 36f)
    val lift = if (y !in anchorY - 9..header - 15) y - anchorY else 0f
    return regular.copy(compactAnchor = middle - 2 * lift, compactPoint = point.takeIf { points.isNotEmpty() })
}
