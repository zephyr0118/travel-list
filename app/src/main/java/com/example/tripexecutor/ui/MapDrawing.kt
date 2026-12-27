package com.example.tripexecutor.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.shape.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import java.util.Locale
import kotlin.math.*

private val mapColors = listOf(Color(0xff33c2ff), Color(0xffff9b54), Color(0xff7b74ff),
    Color(0xff7ad200), Color(0xffbf72ff), Color(0xff29b8ad), Color(0xfffc7681))
private fun dayColor(day: Int) = mapColors[(day - 1).mod(mapColors.size)]

/** All overlay layout is in dp, including camera gestures. Convert to physical pixels
 * only at Canvas and Modifier.offset boundaries. */
internal data class MapViewport(val camera: MapCamera, val width: Float, val height: Float, val visible: Float) {
    val scale = camera.scale()
    fun x(p: MapXY) = (worldDelta(p.first - camera.x) * scale + width / 2).toFloat()
    fun y(p: MapXY) = ((p.second - camera.y) * scale + height / 2).toFloat()
    fun at(x: Float, y: Float): MapXY = (camera.x + (x - width / 2) / scale).mod(1.0) to
        (camera.y + (y - height / 2) / scale).coerceIn(0.0, 1.0)
    fun projected(p: MapXY) = Offset(x(p), y(p))
}

internal data class MapLine(
    val dayId: String?,
    val origin: GeoPoint,
    val end: GeoPoint,
    val road: RoadKey? = null,
    val receipt: CloudApproach? = null,
)

/** An unresolved place never joins the route through a fictitious shortcut.
 * Tickets are two distinct endpoints, with the schedule between them. */
internal fun itineraryLines(
    items: List<ItemEntity>,
    places: List<GeoPoint?>,
    departures: List<GeoPoint?>,
    areas: Set<Int> = emptySet(),
    measured: Map<String,CloudApproach> = emptyMap(),
): List<MapLine> = buildList {
    var prior = -1
    for ((i, item) in items.withIndex()) {
        // Preserve the skipped marker and its number for restoration, but
        // draw no arrival or ride for it. A gap cannot reuse an old road.
        if (item.status == ItemStatus.SKIPPED) continue
        val end = places[i]
        val depart = departures[i]
        val arrivalPoint = if (item.boarding != null) depart else end
        if (prior >= 0 && items[prior].dayId != item.dayId) prior = -1
        if (arrivalPoint != null && prior >= 0 && item.dayId != null) {
            val a = places[prior]!!
            val estimated = prior in areas || (depart == null && i in areas)
            val approach = measured[item.id]?.takeIf { i == prior + 1 && it.prior.point == a &&
                it.next.point == arrivalPoint && it.proof!=null }
            if (approach!=null) add(MapLine(item.dayId,approach.key.from,approach.key.to,approach.key,approach))
            else if (a != arrivalPoint) add(MapLine(item.dayId, a, arrivalPoint,
                if (i == prior + 1 && !estimated)
                    roadKey(items[prior], item, a, arrivalPoint) else null))
        }
        if (depart != null && end != null && depart != end)
            add(MapLine(item.dayId, depart, end))
        when {
            end != null -> prior = i
            item.type in setOf(ItemType.SIGHTSEEING, ItemType.ACTIVITY, ItemType.TRANSIT, ItemType.TRANSPORT) -> prior = -1
        }
    }
}

/** Clip before applying dashes. A long flight at street zoom may extend millions of
 * pixels outside the viewport, and may cross the 180° meridian. */
internal fun clippedLine(
    a: Offset, b: Offset, width: Float, height: Float
): Pair<Offset, Offset>? {
    var start = 0f
    var end = 1f
    val d = b - a
    fun limit(p: Float, q: Float): Boolean {
        if (p == 0f) return q >= 0f
        val t = q / p
        if (p < 0f) start = max(start, t) else end = min(end, t)
        return start <= end
    }
    if (!limit(-d.x, a.x + 5) || !limit(d.x, width + 5 - a.x) ||
        !limit(-d.y, a.y + 5) || !limit(d.y, height + 5 - a.y)) return null
    return (a + d * start) to (a + d * end)
}

private fun DrawScope.arrow(a: Offset, b: Offset, ink: Color, at: Float = .5f) {
    val length = (a - b).getDistance()
    if (length < 12f) return
    val u = (b - a) / length
    val v = Offset(-u.y, u.x)
    val tip = a + (b - a) * at + u * 2f
    for (sign in listOf(-1f, 1f))
        drawLine(ink, tip, tip - u * 3.4f + v * (sign * 2.6f), 1.6f, StrokeCap.Round)
}

/** The line starts and ends at the network projections, never at the
 * landmark centres. Chevrons follow reliable visible segments only. */
internal fun DrawScope.walkRibbon(view: MapViewport, line: List<MapXY>, color: Color, directed: Boolean = true) {
    if (line.size < 2) return
    val d = density
    scale(d, d, Offset.Zero) {
        val path = Path()
        val arrows = ArrayList<Pair<Offset, Offset>>()
        var p = view.projected(line.first())
        var last: Offset? = null
        var untilArrow = 34f
        for (i in 1 until line.size) {
            val a = p
            p = view.projected(line[i])
            if (abs(p.x - a.x) > view.scale * .5) continue
            val (start, finish) = clippedLine(a, p, view.width, view.visible) ?: continue
            if (start != last) path.moveTo(start.x, start.y)
            path.lineTo(finish.x, finish.y)
            last = finish
            if (!directed) continue
            val length = (finish - start).getDistance()
            untilArrow -= length
            if (length >= 12f && untilArrow <= 0f) {
                arrows.add(start to finish)
                untilArrow = 80f
            }
        }
        drawPath(path, Color.White, style = Stroke(6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(path, color, style = Stroke(4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        for ((a, b) in arrows) arrow(a, b, Color.White)
    }
}

private data class LinePath(val start: MapXY, val end: MapXY, val color: Color, val path: MapTrace?)

@Composable
internal fun MapRoutes(
    view: MapViewport,
    lines: List<MapLine>,
    roads: Map<RoadKey, RouteResult>,
    indices: Map<String, Int>,
    overview: Boolean,
    stops: List<MapXY?>,
    boarding: List<MapXY?>,
    items: List<ItemEntity>,
) {
    val cache = remember { MapTraceCache() }
    val paths = remember(lines, roads, indices) {
        val traces = cache.update(roads)
        lines.map { line -> LinePath(line.origin.project(), line.end.project(), dayColor(indices[line.dayId] ?: 1),
            traces[line.road]) }
    }
    Canvas(Modifier.fillMaxSize()) {
        val d = density
        val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))
        scale(d, d, Offset.Zero) {
            for (line in paths) {
                val a = view.projected(line.start)
                val b = Offset(a.x + (worldDelta(line.end.first - line.start.first) * view.scale).toFloat(),
                    view.y(line.end))
                val route = line.path
                if (route == null) {
                    val (start, end) = clippedLine(a, b, view.width, view.visible) ?: continue
                    if ((end - start).getDistance() < 7f) continue
                    drawLine(Color.White.copy(.72f), start, end, 3.6f, StrokeCap.Round, dash)
                    drawLine(line.color, start, end, 2.15f, StrokeCap.Round, dash)
                    if ((end - start).getDistance() > 64f) arrow(start, end, line.color)
                } else {
                    var drawing: Path? = null
                    var tail = Offset.Unspecified
                    var arrowStart = Offset.Unspecified
                    var arrowEnd = Offset.Unspecified
                    route.visible(view) { start, finish ->
                        val path = drawing ?: Path().also { drawing = it }
                        if (tail != start) path.moveTo(start.x, start.y)
                        path.lineTo(finish.x, finish.y)
                        tail = finish
                        if ((finish - start).getDistance() >= 18 && (finish - a).getDistance() > 22 &&
                            (start - b).getDistance() > 22) {
                            arrowStart = start
                            arrowEnd = finish
                        }
                    }
                    val path = drawing ?: continue
                    drawPath(path, Color.White, style = Stroke(5.3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(path, line.color, style = Stroke(3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    if (arrowStart != Offset.Unspecified) arrow(arrowStart, arrowEnd, Color.White)
                }
            }
            fun point(i: Int, p: MapXY?) {
                if (p == null) return
                val centre = view.projected(p)
                if (centre.x !in -5f..view.width + 5 || centre.y !in -5f..view.visible + 5) return
                drawCircle(Color.White, if (overview) 4.8f else 4f, centre)
                drawCircle(dayColor(indices[items[i].dayId] ?: 1), if (overview) 3.8f else 2.9f, centre)
            }
            if (overview) stops.forEachIndexed { i, p -> point(i, p) }
            boarding.forEachIndexed { i, p -> point(i, p) }
        }
    }
}

private fun Modifier.locate(x: Float, y: Float) =
    offset { IntOffset((x * density).roundToInt(), (y * density).roundToInt()) }

private data class MapName(val text: String, val x: Float, val y: Float, val selected: Boolean)

@Composable
private fun MapNames(names: List<MapName>, dark: Boolean, modifier: Modifier = Modifier) {
    val brush = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeJoin = Paint.Join.ROUND
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    }
    Canvas(modifier.fillMaxSize()) {
        val canvas = drawContext.canvas.nativeCanvas
        brush.textSize = 11.sp.toPx()
        for (name in names) {
            val px = name.x * density
            val py = name.y * density - (brush.descent() + brush.ascent()) / 2
            brush.isFakeBoldText = name.selected
            brush.style = Paint.Style.STROKE
            brush.strokeWidth = 2.7f * density
            brush.color = if (dark) 0xff17232d.toInt() else android.graphics.Color.WHITE
            canvas.drawText(name.text, px, py, brush)
            brush.style = Paint.Style.FILL
            brush.color = when {
                dark -> 0xfff4f5f8.toInt()
                name.selected -> 0xff222222.toInt()
                else -> 0xff666666.toInt()
            }
            canvas.drawText(name.text, px, py, brush)
        }
    }
}

/** Test the actual route segment rather than its bounding box. A bend
 * around a pin can leave a usable space even within the route bounds. */
internal fun MapViewport.routeCrosses(box: Rect, line: List<MapXY>): Boolean {
    if (line.size < 2) return false
    var a = projected(line.first())
    val pad = box.inflate(5f)
    for (i in 1 until line.size) {
        val b = projected(line[i])
        if (!(a.x < pad.left && b.x < pad.left || a.x > pad.right && b.x > pad.right ||
              a.y < pad.top && b.y < pad.top || a.y > pad.bottom && b.y > pad.bottom) &&
            clippedLine(a - box.topLeft, b - box.topLeft, box.width, box.height) != null) return true
        a = b
    }
    return false
}

/** Labels follow the selected routing endpoints, even when a nearby gate
 * replaces the original landmark for a single preview. */
@Composable
internal fun LegEndpointNames(
    view: MapViewport, endpoints: List<MapXY>, names: List<String>, dark: Boolean, line: List<MapXY>,
) {
    val typeScale = LocalDensity.current.fontScale
    val pins = endpoints.map { view.projected(it) }
    val blocked = pins.map { Rect(it.x - 13, it.y - 13, it.x + 13, it.y + 13) }.toMutableList()
    val labels = buildList {
        for ((i, p) in pins.withIndex()) {
            if (p.x !in 0f..view.width || p.y !in 0f..view.height) continue
            val full = names.getOrNull(i)?.takeIf { it.isNotBlank() } ?: continue
            val limit = ((view.width * .46f / (11 * typeScale)).toInt()).coerceIn(4, 13)
            val text = if (full.length <= limit) full else full.take(limit - 1) + "…"
            val rx = min(view.width / 2f, text.length * 5.8f * typeScale + 5)
            val ry = 8 * typeScale
            val x = p.x.coerceIn(rx, max(rx, view.width - rx))
            val slots = listOf(
                Offset(x, p.y + 14 + ry), Offset(x, p.y - 14 - ry),
                Offset(p.x + 14 + rx, p.y), Offset(p.x - 14 - rx, p.y),
            )
            val available = slots.map { Rect(it.x - rx, it.y - ry, it.x + rx, it.y + ry) }
                .filter { box -> box.left >= 0 && box.top >= 0 && box.right <= view.width &&
                    box.bottom <= view.height - 28 && blocked.none { it.overlaps(box) } }
            val target = available.firstOrNull { !view.routeCrosses(it, line) } ?: available.firstOrNull() ?: continue
            add(MapName(text, target.center.x, target.center.y, true))
            blocked.add(target)
        }
    }
    MapNames(labels, dark)
}

internal data class StationPin(
    val item: ItemEntity,
    val point: MapXY,
    val name: String,
    val number: Int?,
    val departure: Boolean,
    val area: Boolean,
)

/** Keep a ticket's station of departure selectable independently of the arrival
 * without giving the ticket an extra stop number or a synthetic itinerary row. */
internal fun stationPins(
    items: List<ItemEntity>, stops: List<MapXY?>, boarding: List<MapXY?>,
    ordinals: Map<String, Int>, areas: Set<Int>,
): List<StationPin> = buildList {
    for ((i, item) in items.withIndex()) {
        val end = stops[i]
        if (end != null) add(StationPin(item, end,
            (item.dropoff ?: item.title.substringAfterLast('→')).trim(),
            ordinals[item.id], departure = false, area = i in areas))
        val start = boarding[i] ?: continue
        val name = item.boarding?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        if (start != end) add(StationPin(item, start, name, null, departure = true, area = false))
    }
}

/** When only the top bar is visible, a regional day still needs one real
 * geographic reference. Keep the label between the fixed navigation actions.
 * Full-sized markers and their touch targets return with the exposed map. */
@Composable
internal fun CompactStation(view: MapViewport, pin: StationPin, day: Int, dark: Boolean, header: Float) {
    val x = view.x(pin.point)
    val y = view.y(pin.point)
    if (x !in compactLeft(view.width)..view.width - 110 || y !in header - 49..header - 14) return
    val f = LocalDensity.current.fontScale
    val left = x - 54
    val right = view.width - 108 - x
    val length = compactRoom(view.width, x, f)
    val name = pin.name + if (pin.area) "·片区" else ""
    if (length >= 3 && name.isNotBlank()) {
        val label = if (name.length <= length) name else name.take(length - 1) + "…"
        val dx = (9 + label.length * 5.6f * f) * if (left > right) -1 else 1
        MapNames(listOf(MapName(label, x + dx, y, false)), dark)
    }
    Canvas(Modifier.fillMaxSize().testTag("compact-station")) {
        val pos = Offset(x * density, y * density)
        drawCircle(Color.White, 5.4f * density, pos)
        drawCircle(dayColor(day), 4.1f * density, pos)
    }
}

@Composable
internal fun DayPins(
    view: MapViewport, pins: List<StationPin>, indices: Map<String, Int>,
    selectedId: String?, dark: Boolean, departure: Boolean = false,
    onGroup: (List<StationPin>, Boolean) -> Unit,
) {
    val selected = pins.indexOfFirst { it.item.id == selectedId && it.departure == departure }
        .takeIf { it >= 0 } ?: pins.indexOfFirst { it.item.id == selectedId }
    val stops = remember(pins) { pins.map { it.point } }
    val fontScale = LocalDensity.current.fontScale
    val cityLabels = remember(pins) {
        pins.map { pin -> if (pin.departure) pin.item.ticketCity(pin.name, pin.item.city) else pin.item.mapCity() }
    }
    val positions = stops.mapIndexedNotNull { i, p ->
        val x = view.x(p)
        val y = view.y(p)
        if (x !in 0f..view.width || y !in 0f..view.visible) null else PinPosition(i, x, y)
    }
    val groups = groupPins(positions, selected, max(29f, 22f * fontScale))
    val blocked = groups.map { g ->
        val (_, x, y) = g.centre
        val radius = if (g.indices.size > 1) 24f else 16f
        Rect(x - radius, y - 16, x + radius, y + 16)
    }.toMutableList()
    if (view.visible > 145 && view.width > 202) {
        blocked += Rect(0f,view.visible-47,99f,view.visible)
        blocked += Rect(view.width-100,view.visible-47,view.width,view.visible)
        blocked += Rect(view.width/2-69,view.visible-21,view.width/2+69,view.visible)
    }
    val names = mutableListOf<MapName>()
    for (g in groups) {
        val (i, x, y) = g.centre
        if (view.visible < 148) continue
        val cluster = g.indices.size > 1 && i != selected
        // Two distant groups at a regional zoom still need geographic context.
        // Never give a mixed-city group a single, misleading municipality.
        val label = if (!cluster) pins[i].name else {
            if (view.camera.zoom >= 10f) continue
            g.indices.map { cityLabels[it] }.distinct().singleOrNull() ?: continue
        }
        if (label.isBlank()) continue
        val limit = min(13, floor(min(view.width, 152f) / (11 * fontScale)).toInt().coerceAtLeast(3))
        val qualifier = if (!cluster && pins[i].area) " · 片区" else ""
        val available = max(3, limit - qualifier.length)
        val title = (if (label.length > available) label.take(available - 1) + "…" else label) + qualifier
        val rx = min(view.width / 2, title.length * 5.7f * fontScale + 3)
        val ry = 7.5f * fontScale
        val labelX = x.coerceIn(rx, max(rx, view.width - rx))
        val centres = listOf(y + 17 + ry, y - 17 - ry)
        for (cy in centres) {
            if (cy + ry > view.visible - 10 || cy - ry < 0) continue
            val bounds = Rect(labelX - rx, cy - ry, labelX + rx, cy + ry)
            if (blocked.any { it.overlaps(bounds) }) continue
            names += MapName(title, labelX, cy, i == selected)
            blocked += bounds
            break
        }
    }
    MapNames(names, dark)
    for (group in groups.asReversed()) {
        val (i, x, y) = group.centre
        val pin = pins[i]
        val item = pin.item
        val cluster = group.indices.size > 1
        val chosen = i == selected
        val expand = cluster && view.camera.zoom < MAX_MAP_ZOOM && group.separable(stops)
        val text = clusterLabel(group.indices.map { pins[it].number }, expand)
        val number = pin.number
        val title = if (cluster) "${group.indices.size} 个地点，" + if (expand) "放大查看" else "选择地点"
            else (number?.let { "第${it}站，" } ?: if (pin.departure) "出发站，" else "") + pin.name +
                if (pin.area) "，片区" else ""
        val fill = if (chosen) Color.Black else dayColor(indices[item.dayId] ?: 1)
        val diameter = max(if (chosen) 32f else 30f, 12 * fontScale + 13)
        val width = if (cluster || (number ?: 0) >= 100)
            max(38f, text.length * 7.6f * fontScale + 16f) else diameter
        val touchWidth = max(width, 48f)
        val touchHeight = max(diameter, 48f)
        key(item.id, pin.departure) {
            Box(Modifier.locate(x - touchWidth / 2, y - touchHeight / 2).size(touchWidth.dp, touchHeight.dp).clip(CircleShape)
                .semantics { contentDescription = title; this.selected = chosen }
                .clickable(onClickLabel = title) { onGroup(group.indices.map { pins[it] }, expand) },
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(width.dp, diameter.dp).background(Color.White, CircleShape)
                    .padding(3.dp).background(fill, CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (cluster || number != null) Text(text, fontSize = 12.sp,
                        lineHeight = 15.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                    else Icon(remember(item) { item.stationView(null).icon() }, null, Modifier.size(15.dp), Color.White)
                }
            }
        }
    }
}

private fun metresText(m: Double) = if (m < 1000) "${m.roundToInt()}米"
    else String.format(Locale.ROOT, "%.1f公里", m / 1000)

/** A stored AMap coordinate is real navigation evidence. It is neither
 * missing nor safe to pass through as a WGS84 marker. */
internal fun ItemEntity.amapOnly(): Boolean {
    val lat = latitude ?: return false
    val lon = longitude ?: return false
    return datum == MapSearchSource.AMAP.datum && lat in -90.0..90.0 && lon in -180.0..180.0
}

internal data class MapNotice(val index: Int, val message: String)
internal fun mapNotice(
    missing: List<Int>, providerOnly: Set<Int>, selected: Int, hasDeparture: Boolean,
): MapNotice? {
    if (missing.isEmpty()) return null
    val first = if (selected in missing) selected else missing.firstOrNull { it !in providerOnly } ?: missing.first()
    val message = when {
        first in providerOnly -> if (selected == first) "仅高德坐标" else "${providerOnly.size}站仅高德坐标"
        first == selected && hasDeparture -> "抵达点待确认"
        first == selected -> "位置待确认"
        else -> "${missing.count { it !in providerOnly }}站待定位"
    }
    return MapNotice(first,message)
}

/** Do not turn a straight-line length or partial route into a claimed driving distance. */
internal fun mapLength(total: Int, located: Int, lines: List<MapLine>, roads: Map<RoadKey, LegEvidence>): String {
    if (located < total || lines.isEmpty()) return "已定位 $located/$total"
    val known = lines.mapNotNull { roads[it.road] }
    return if (known.size == lines.size) metresText(known.sumOf { it.distanceMeters.toDouble() })
        else "直线 " + metresText(lines.sumOf { it.origin.distanceTo(it.end) })
}

internal data class DateTarget(val dayId: String, val itemId: String, val point: Offset)
internal data class DateCandidates(val width: Float, val anchors: List<DateTarget>)
internal data class DateBadge(
    val primary: DateTarget, val rect: Rect, val touch: Rect, val more: MutableList<DateTarget> = mutableListOf(),
)

/** Keep every day with a visible station reachable. If neither the actual
 * anchor nor its neighbouring slots can fit a full touch target, use the
 * nearest existing date menu. Never move the underlying route or its pins. */
internal fun dateBadges(view: MapViewport, groups: List<DateCandidates>, fontScale: Float): List<DateBadge> {
    val badges = ArrayList<DateBadge>()
    val placed = mutableListOf<Rect>()
    val controls = view.visible > 145 && view.width > 202
    val height = 26 * fontScale + 4
    val touchHeight = max(height, 48f)
    val pad = (touchHeight - height) / 2
    if (controls) {
        placed += Rect(0f, view.visible - 48, 101f, view.visible)
        placed += Rect(view.width - 100, view.visible - 48, view.width, view.visible)
        placed += Rect(view.width / 2 - 76, view.visible - 22, view.width / 2 + 76, view.visible)
    }
    // Keep the system icons and trip actions accessible during a pan.
    if (view.visible > 195) {
        placed += Rect(0f, 0f, view.width, 42f)
        placed += Rect(0f, 42f, 54f, 98f)
        placed += Rect(view.width - 106, 42f, view.width, 98f)
    }
    for ((requested, anchors) in groups) {
        if (anchors.isEmpty()) continue
        val width = min(view.width, max(48f, requested))
        var accepted: DateBadge? = null
        outer@for (step in listOf(0, 1, -1, 2, -2, 3, -3)) {
            for (target in anchors) {
                val p = target.point
                val x = (p.x - width / 2 + (step % 2) * (width / 2 + 4)).coerceIn(0f, max(0f, view.width - width))
                val y = p.y - height - 6 + step * (touchHeight + 4)
                val hit = Rect(x, y - pad, x + width, y + height + pad)
                if (hit.top < 0 || hit.bottom > view.visible || placed.any { it.overlaps(hit.inflate(2f)) }) continue
                accepted = DateBadge(target, Rect(x, y, x + width, y + height), hit)
                break@outer
            }
        }
        if (accepted == null) {
            if (badges.isNotEmpty()) {
                val nearest = badges.minBy { badge ->
                    anchors.minOf { (it.point - badge.primary.point).getDistanceSquared() }
                }
                nearest.more.add(anchors.minBy { (it.point - nearest.primary.point).getDistanceSquared() })
                continue
            }
            // Extremely small viewports or oversized text can leave no normal
            // slot. Keep one full-size chooser instead of losing every date.
            val x = (view.width - width) / 2
            val top = ((view.visible - touchHeight) / 2).coerceAtLeast(0f)
            val hit = Rect(x, top, x + width, top + touchHeight)
            accepted = DateBadge(anchors.first(), Rect(x, top + pad, x + width, top + pad + height), hit)
        }
        placed += accepted.touch
        badges += accepted
    }
    return badges
}

/** Keep the existing anchor while an arrival remains visible. If only a
 * ticket's departure is visible, the day must still be reachable there. */
internal fun dayAnchors(
    view: MapViewport, dayId: String, rows: List<Int>, items: List<ItemEntity>,
    stops: List<MapXY?>, boarding: List<MapXY?>,
): List<DateTarget> {
    fun visible(points: List<MapXY?>) = rows.mapNotNull { i ->
        val p = points.getOrNull(i) ?: return@mapNotNull null
        val xy = view.projected(p)
        if (xy.x in 0f..view.width && xy.y in 0f..view.visible) DateTarget(dayId, items[i].id, xy) else null
    }
    return visible(stops).ifEmpty { visible(boarding) }
}

/** Never display a partial set of lines as a day's total distance. */
internal fun partialTicketLabel(
    rows: List<Int>, items: List<ItemEntity>, stops: List<MapXY?>, boarding: List<MapXY?>,
): String? {
    var from = false
    var to = false
    for (i in rows) if (!items[i].boarding.isNullOrBlank()) {
        if (boarding.getOrNull(i) == null) from = true
        if (stops[i] == null && !items[i].amapOnly()) to = true
    }
    return when {
        from && to -> "起止点待核"
        from -> "出发点待核"
        to -> "抵达点待核"
        else -> null
    }
}

@Composable
internal fun OverviewPins(
    view: MapViewport, items: List<ItemEntity>, days: List<DayEntity>, stops: List<MapXY?>,
    lines: List<MapLine>, roads: Map<RoadKey, LegEvidence>, areas: Set<Int>,
    boarding: List<MapXY?> = emptyList(), select: (ItemEntity) -> Unit,
) {
    val byDay = remember(items) { items.indices.filter { items[it].needsPin() }.groupBy { items[it].dayId } }
    val legs = remember(lines) { lines.groupBy { it.dayId } }
    val daysById = remember(days) { days.associateBy { it.id } }
    val rowsById = remember(items) { items.associateBy { it.id } }
    val labels = remember(items, stops, boarding, legs, roads, areas) {
        byDay.mapValues { (id, rows) ->
            val partial = partialTicketLabel(rows, items, stops, boarding)
            val regions = rows.count { it in areas }
            val located = rows.count { stops[it] != null && it !in areas }
            if (partial != null) partial
            else if (regions > 0) "${located}站 · ${regions}片区"
            else if (rows.any { items[it].amapOnly() }) "图上 $located/${rows.size}站"
            else mapLength(rows.size, located, legs[id].orEmpty(), roads)
        }
    }
    val f = LocalDensity.current.fontScale
    val captions = remember(days) { days.associate { it.id to it.tabName() } }
    val badges = remember(view, days, items, stops, boarding, labels, f) {
        val candidates = days.mapNotNull { day ->
            val rows = byDay[day.id] ?: return@mapNotNull null
            val label = labels[day.id].orEmpty()
            val textWidth = max(label.length * 6.8f, label.length * 5.4f + label.count { it.code >= 0x2e80 } * 3.6f)
            val width = max(66f, max(captions[day.id].orEmpty().length * 7f, textWidth) * f + 8f)
            val anchors = dayAnchors(view, day.id, rows, items, stops, boarding)
            DateCandidates(width,anchors)
        }
        dateBadges(view, candidates, f)
    }
    var choosing by remember(days) { mutableStateOf(emptyList<DateTarget>()) }
    for (badge in badges) {
        val day = daysById[badge.primary.dayId] ?: continue
        val ink = dayColor(day.dayIndex)
        val rect = badge.rect
        val anchor = badge.primary.point
        val base = Offset(anchor.x.coerceIn(rect.left + 4, max(rect.left + 4, rect.right - 4)),
            if (rect.top > anchor.y) rect.top else rect.bottom)
        Canvas(Modifier.fillMaxSize()) {
            if ((base - anchor).getDistance() > 12f) drawLine(ink, base * density, anchor * density, 1.3f * density)
            else drawPath(Path().apply {
                moveTo((base.x - 4) * density, base.y * density)
                lineTo((base.x + 4) * density, base.y * density)
                lineTo(anchor.x * density, anchor.y * density)
                close()
            }, ink)
        }
        val grouped = badge.more.isNotEmpty()
        val action = if (grouped) "从 ${1 + badge.more.size} 天中选择" else "查看第${day.dayIndex}天"
        Box(Modifier.locate(badge.touch.left, badge.touch.top).size(badge.touch.width.dp, badge.touch.height.dp)
            .clickable(onClickLabel = action, role = Role.Button) {
                if (grouped) choosing = listOf(badge.primary) + badge.more
                else rowsById[badge.primary.itemId]?.takeIf { it.dayId == day.id }?.let(select)
            }, contentAlignment = Alignment.Center) {
            Column(Modifier.size(rect.width.dp, rect.height.dp).background(ink, RoundedCornerShape(5.dp)),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(captions[day.id].orEmpty(), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1)
                Text(if (grouped) "另 ${badge.more.size} 天" else labels[day.id].orEmpty(),
                    fontSize = 9.sp, lineHeight = 12.sp, color = Color.White, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
    }
    if (choosing.isNotEmpty()) {
        val current = choosing.mapNotNull { target ->
            val day = daysById[target.dayId] ?: return@mapNotNull null
            val row = rowsById[target.itemId]?.takeIf { it.dayId == day.id } ?: return@mapNotNull null
            day to row
        }
        if (current.isNotEmpty()) TravelChoice(
            onDismissRequest = { choosing = emptyList() },
            title = { Head("选择日期") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 390.dp).testTag("overview-date-choices")) {
                    items(current, key = { it.first.id }) { (day, row) ->
                        val info = listOfNotNull(day.primaryCity, labels[day.id]).joinToString(" · ")
                        Menu(day.tabName(), info) { choosing = emptyList(); select(row) }
                    }
                }
            },
            confirmButton = { Action("取消") { choosing = emptyList() } },
        )
    }
}


internal data class NearbyPlace(val name: String, val point: GeoPoint, val note: String)

@Composable
internal fun RegionLabels(
    view: MapViewport, hints: List<String?>, dark: Boolean, pins: List<MapXY> = emptyList(),
    compactHeader: Float? = null,
) {
    val indexed by CityAtlas.indexed.collectAsState()
    val district = view.camera.zoom >= 9f
    val towns = remember(hints, indexed, district) {
        val preferred = (hints.filterNotNull() + CityAtlas.options).distinct().mapNotNull { name ->
            CityAtlas.center(name)?.let { name to it.project() }
        }
        val areas = PlaceAreas.forMap().asSequence().filter { district || it.level <= 5 }
            .sortedBy { it.level }.map { it.name.removeSuffix("市") to it.center.project() }
        preferred + areas
    }
    val names = mutableListOf<MapName>()
    val rects = pins.map { p ->
        val (x, y) = view.projected(p)
        Rect(x - 40, y - 20, x + 40, y + 34)
    }.toMutableList()
    val f = LocalDensity.current.fontScale
    if (compactHeader != null) {
        // Compact station names sit beside their dot and can extend past
        // the small rectangular exclusion used for ordinary pins.
        rects += Rect(50f, compactHeader - 49 - 8 * f, view.width - 105, compactHeader - 14 + 8 * f)
    }
    val world = if (view.camera.zoom < 10f) WorldTowns.current() else null
    val nearby = remember(world, view) { world?.visible(view).orEmpty() }
    val preferredNames = remember(hints) { hints.filterNotNull().toSet() }
    if (nearby.isNotEmpty() && view.visible > 145f) {
        rects += Rect(0f,view.visible - 45,view.width,view.visible)
        rects += Rect(view.width - 119 * f,view.visible - 78 * f,view.width,view.visible)
    }
    for ((name, p) in towns.asSequence() + nearby.asSequence()) {
        val x = view.x(p)
        val y = view.y(p)
        if (x !in 0f..view.width || y !in 5f..view.visible) continue
        val width = max(32f, name.length * 6f * f + 5f)
        val bounds = Rect(x - width, y - 14 * f, x + width, y + 14 * f)
        if (bounds.left < 0 || bounds.right > view.width || rects.any { it.overlaps(bounds) }) continue
        rects += bounds
        names += MapName(name, x, y, name in preferredNames && nearby.isNotEmpty())
    }
    val layer = if (nearby.isNotEmpty()) Modifier.testTag("regional-towns") else Modifier
    MapNames(names, dark, layer)
}

@Composable
internal fun Neighbourhood(
    context: android.content.Context, view: MapViewport, visibleCenter: MapXY,
    sheets: List<CitySheet>, stops: List<MapXY?>, dark: Boolean, show: (NearbyPlace) -> Unit,
) {
    val center = mapPoint(visibleCenter.first, visibleCenter.second)
    val suggestions by produceState<List<NearbyPlace>?>(null, center, sheets) {
        kotlinx.coroutines.delay(200)
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val graph = WalkAtlas.around(context, center, margin = .012)
            val atlas = PlaceAreas.nearby(context, center, 4_000.0, 120)
            val candidates = buildList {
                graph?.sites?.forEach { place ->
                    add(NearbyPlace(place.label, place.point, "${place.kind.title} · © OpenStreetMap"))
                }
                for (site in atlas) {
                    if (site.kind in streetKinds) continue
                    val note = if (site.id.startsWith("n")) "附近地点" else "附近地物 · 参考位置"
                    add(NearbyPlace(site.name, site.point, "$note · © OpenStreetMap"))
                }
                for (sheet in sheets) for (site in sheet.labels)
                    if (site.kind !in streetKinds && site.point.metres(center) < 4000)
                        add(NearbyPlace(site.name, site.point, "附近地点 · © OpenStreetMap"))
            }
            candidates.sortedBy { it.point.metres(center) }.distinctBy { it.name }.take(120)
        }
    }
    val places = suggestions ?: return
    val blocks = stops.filterNotNull().map { p ->
        val (x, y) = view.projected(p)
        Rect(x - 34, y - 25, x + 34, y + 32)
    }.toMutableList()
    var count = 0
    for (place in places) {
        val (x, y) = view.projected(place.point.project())
        if (x !in 32f..view.width - 32 || y !in 42f..view.visible - 58) continue
        val rect = Rect(x - 35, y - 8, x + 35, y + 22)
        if (blocks.any { it.overlaps(rect) }) continue
        blocks += rect
        val delta = place.point.distanceTo(center)
        Column(Modifier.locate(rect.left, y - 3).width(70.dp).clickable {
            show(place.copy(note = place.note + "\n距地图中心直线约" + metresText(delta)))
        }, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(7.dp).background(Color(0xff46b990), CircleShape).border(1.dp, Color.White, CircleShape))
            Text(place.name, Modifier.background(if (dark) Color(0xbb17242e) else Color(0xccffffff), CircleShape)
                .padding(horizontal = 3.dp), color = if (dark) Color.White else Color(0xff426c6a),
                fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (++count >= 14) break
    }
    if (count == 0) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Text("本区域暂无可显示的周边地点", Modifier.padding(top = 66.dp).background(
            if (dark) Color(0xee17242e) else Color(0xeefafafa), CircleShape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
            color = if (dark) Color.White else Color(0xff666666), fontSize = 11.sp, lineHeight = 14.sp)
    }
}
