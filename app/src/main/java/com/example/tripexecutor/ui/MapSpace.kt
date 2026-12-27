package com.example.tripexecutor.ui

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** A short window has room for a map and a single compact stop, but not
 * the full portrait carousel. The navigation bar is outside both targets. */
internal data class DayDockSpace(val lower: Float, val sideBySide: Boolean)

internal fun dayDockSpace(height: Float, width: Float, bottom: Float, fontScale: Float): DayDockSpace {
    val normal = 240f + max(0f, bottom - 24f) + max(0f, fontScale - 1f) * 84f
    if (height >= 510f) return DayDockSpace(height - normal, false)
    val reserve = min(normal, height * .43f)
    // Grip 24; tabs at least 40 plus underline, spacing and divider.
    val tabs = ceil(max(40f, 12f + 18f * fontScale) + 10.5f)
    val card = max(60f, ceil(20f * fontScale) + 20f)
    val fixed = 24f + bottom.coerceAtLeast(0f)
    val split = width >= 300f && reserve < fixed + tabs + card
    val content = if (split) max(tabs, card) else tabs + card
    return DayDockSpace(height - max(reserve, fixed + content), split)
}

/** Keep the legal names inside the gap between the switch and both 48 dp
 * map buttons. Only very narrow windows need a separate source row. */
internal data class MapFooterSpace(
    val left: Float, val right: Float, val compactSwitch: Boolean, val ownRow: Boolean,
) {
    fun contentWidth(width: Float) = (width - left - right).coerceAtLeast(1f)
}

internal fun mapFooterSpace(width: Float, scale: Float, detail: Boolean): MapFooterSpace {
    // Includes the touch padding outside the visible white controls.
    val right = 103f
    val full = ceil(75f + 26f * scale)
    val compact = !detail && width - full - right < 84f
    val left = when {
        detail -> 6f
        compact -> 69f
        else -> full
    }
    val centre = max(left, right)
    return when {
        width - 2 * centre >= 142f -> MapFooterSpace(centre, centre, compact, false)
        width - left - right >= 84f -> MapFooterSpace(left, right, compact, false)
        else -> MapFooterSpace(6f, 6f, compact, true)
    }
}
