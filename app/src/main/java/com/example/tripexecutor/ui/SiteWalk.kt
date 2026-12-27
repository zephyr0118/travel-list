package com.example.tripexecutor.ui

import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Map
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class SiteArea(
    val graph: WalkGraph,
    val origin: GeoPoint,
    val sights: List<WalkSite>,
    val owned: Set<Long>,
)

internal fun siteArea(graph: WalkGraph, origin: GeoPoint, name: String, city: String?,
    source: String?, strictSelection: Boolean): SiteArea? {
    // Parent IDs in the walk database refer to independently checked closed
    // OSM ways. A selected entrance or a similarly named neighbour is not a parent.
    val way = source?.takeIf { it.startsWith('w') }?.drop(1)?.toLongOrNull()?.takeIf { it > 0 }?.let { -it }
    val scope = way ?: if (strictSelection) null else graph.sites.filter { site ->
        site.kind == WalkKind.SIGHT && site.name.isNotEmpty() &&
            (site.name == name || city != null && site.name == name.removePrefix(city)) &&
            site.point.metres(origin) < 180
    }.singleOrNull()?.ref
    // A large park's confirmed children may lie well beyond its centre.
    // Only extend the search for an exact nonzero geometry parent. Unrelated
    // facilities remain nearby suggestions within the original 700 m.
    val inside = graph.sites.filter { it.parentRef != 0L && it.parentRef == scope }.mapTo(hashSetOf()) { it.ref }
    val ordered = graph.sites.filter {
        val metres = it.point.metres(origin)
        it.ref != scope && metres >= 8 && it.name != name && (metres < 700 || it.ref in inside)
    }
        .sortedWith(compareBy<WalkSite> { it.ref !in inside }.thenBy { it.name.isBlank() }
            .thenBy { it.kind !in setOf(WalkKind.SIGHT, WalkKind.LOOKOUT, WalkKind.GATE) }
            .thenBy { it.point.metres(origin) })
    if (ordered.isEmpty()) return null
    return SiteArea(graph, origin, ordered, inside.intersect(ordered.map { it.ref }.toSet()))
}

/** Named children require polygon containment; all other results remain "周边".
 * The selected outing is internal to the current stop. Never commit a second leg. */
@Composable internal fun SiteWalk(vm: MainViewModel, b: Book, s: ItemEntity) {
    if (s.type != ItemType.SIGHTSEEING && s.type != ItemType.ACTIVITY) return
    val indexed by CityAtlas.indexed.collectAsState()
    val city = s.mapCity() ?: b.day(s.dayId)?.primaryCity
    StreetDirections(vm, b, s, city)
    var expanded by rememberSaveable(s.id) { mutableStateOf(false) }
    val area by key(s, city) {
        produceState<SiteArea?>(null, indexed, expanded) {
            PublicData.choiceRevisionFor(vm.context, s, city).collect {
                value = withContext(Dispatchers.Default) {
                    val sheets = loadForRoute(vm.context, listOf(city))
                    val centre = s.confirmedPoint(vm.context, city, sheets) ?: return@withContext null
                    val explicit = PublicData.choice(vm.context, s, city)
                    val pinned = s.latitude != null || s.longitude != null
                    val match = if (pinned) null else CityAtlas.match(city, s.dropoff ?: s.title, sheets,
                        type = s.type, aliases = s.localAliases())
                    val source = when {
                        pinned -> null
                        explicit?.role in setOf(PlaceRole.ENTRANCE, PlaceRole.EXIT, PlaceRole.VISITOR, PlaceRole.TICKET) ->
                            // A chosen gate moves the start, not the attraction's boundary.
                            match?.entrances?.singleOrNull { it.id == explicit?.id }?.parentId
                        explicit != null -> explicit.id
                        else -> match?.chosen?.takeIf { it.point.metres(centre) <= 700 }?.id
                    }
                    suspend fun nearby(radius: Double): SiteArea? {
                        val graph = WalkAtlas.around(vm.context, centre, margin = radius) ?: return null
                        return siteArea(graph, centre, s.title, city, source, explicit != null || pinned)
                    }
                    // Decode the wider area on demand. Try it immediately when
                    // there is a known outline but nothing around its centroid.
                    if (expanded) nearby(.016) ?: nearby(.009)
                    else nearby(.009) ?: if (source?.startsWith("w") == true) nearby(.016) else null
                }
            }
        }
    }
    val data = area ?: return
    val owned = data.owned.isNotEmpty()
    Row(Modifier.fillMaxWidth().testTag("inside-walks")
        .clickable(onClickLabel = if (expanded) "收起步道" else "查看步道", role = Role.Button) { expanded = !expanded }
        .heightIn(min = 60.dp).padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Map, null, Modifier.size(21.dp), tint = journeyBlue)
        Space(11)
        Column(Modifier.weight(1f)) {
            Text(if (owned) "景区内与周边步道" else "周边步道与设施", color = coal, fontSize = 16.sp,
                lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
            val highlights = data.sights.map { it.kind.title }.distinct().take(3).joinToString(" · ")
            Text(highlights + "  等 " + data.sights.size + " 处", color = muted, fontSize = 13.sp, lineHeight = 20.sp)
        }
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(21.dp), tint = muted)
    }
    var startId by rememberSaveable(s.id, data.origin) { mutableStateOf<Long?>(null) }
    var endId by rememberSaveable(s.id, data.origin) { mutableStateOf<Long?>(null) }
    var skipSteps by rememberSaveable(s.id) { mutableStateOf(false) }
    var category by rememberSaveable(s.id, data.origin) { mutableStateOf<String?>(null) }
    var trace by rememberSaveable(s.id, data.origin) { mutableStateOf(longArrayOf()) }
    if (!expanded) return
    var query by rememberSaveable(s.id, data.origin) { mutableStateOf("") }
    val ctx = LocalContext.current
    val byId = remember(data) { data.sights.associateBy { it.ref } }
    val start = (trace.lastOrNull() ?: startId)?.let { byId[it] }
    val origin = start?.point ?: data.origin
    val originName = start?.label ?: "当前地标附近"
    val earlier by key(data, trace, startId, skipSteps) {
        produceState<WalkSeries?>(if (trace.isEmpty()) WalkSeries(emptyList()) else null) {
            if (trace.isNotEmpty()) value = withContext(Dispatchers.Default) {
                val first = startId?.let { byId[it]?.point } ?: data.origin
                val visits = trace.asList().mapNotNull { byId[it]?.point }
                if (visits.size != trace.size) null else data.graph.through(listOf(first) + visits, skipSteps)
            }
        }
    }
    val candidates = remember(data, start, category, trace, query) {
        val needle = query.trim()
        data.sights.filter {
            it.ref != start?.ref && (category == null || category == it.kind.name) &&
                (needle.isEmpty() || it.label.contains(needle, ignoreCase = true))
        }.sortedBy { it.ref in trace }
    }
    val target = candidates.firstOrNull { it.ref == endId } ?: candidates.firstOrNull()
    val result by key(data, origin, target, skipSteps) {
        produceState<Pair<Boolean, WalkPath?>>(true to null) {
            value = false to withContext(Dispatchers.Default) {
                target?.let { data.graph.route(origin, it.point, skipSteps) }
            }
        }
    }
    val route = result.second
    if (trace.isNotEmpty()) {
        val itinerary = trace.asList().mapNotNull { byId[it]?.label }
        Caption((listOf(startId?.let { byId[it]?.label } ?: s.title) + itinerary).joinToString(" → "))
        val prior = earlier
        if (prior == null) Caption("已选路段尚未验证连通，暂不合计。")
        else Head("已选 ${trace.size} 段 · ${prior.metres} 米 · 约 ${prior.minutes} 分钟", 15)
        Strip {
            Action("撤回上一段") { trace = trace.copyOf(trace.size - 1); endId = null }
            Action("重选步道") { trace = longArrayOf(); startId = null; endId = null }
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("从 " + originName + " 出发", Modifier.weight(1f), color = coal, fontSize = 15.sp,
            fontWeight = FontWeight.Medium, lineHeight = 22.sp)
        if (start != null && trace.isEmpty()) TextButton(onClick = { startId = null }) { Text("从地标出发") }
    }
    Strip {
        val kinds = remember(data.sights) { listOf(null) + data.sights.map { it.kind }.distinct() }
        kinds.forEach { kind ->
            val selected = category == kind?.name
            Column(Modifier.selectable(selected, role = Role.Tab) { category = kind?.name; endId = null }
                .heightIn(min = 48.dp).padding(horizontal = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(kind?.title ?: "全部", color = if (selected) journeyBlue else muted, fontSize = 14.sp,
                    lineHeight = 22.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                Gap(4)
                Box(Modifier.size(20.dp, 2.dp).background(if (selected) journeyBlue else Color.Transparent, CircleShape))
            }
        }
    }
    if (data.sights.size > 12 || query.isNotEmpty()) {
        Field(query,"在 ${data.sights.size} 处看点和设施中查找") { query = it; endId = null }
    }
    var shown by remember(category, data, query) { mutableIntStateOf(3) }
    val visiblePoints = if (target != null && target !in candidates.take(shown))
        listOf(target) + candidates.take(shown - 1) else candidates.take(shown)
    visiblePoints.forEach { point ->
        val selected = point == target
        val location = if (point.ref in data.owned) "范围内" else "周边"
        val distance = legDistanceText(point.point.metres(origin).roundToInt())
        Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) { endId = point.ref }
            .heightIn(min = 50.dp).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text((if (selected) "✓  " else "") + point.label,
                Modifier.weight(1f), fontSize = 15.sp, lineHeight = 22.sp, color = if (selected) journeyBlue else coal,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
            Space(9)
            Text("$location · 直线约 $distance", Modifier.widthIn(max = 156.dp), color = muted,
                fontSize = 12.sp, lineHeight = 18.sp)
        }
        HorizontalDivider(color = hairline, thickness = .65.dp)
    }
    if (shown < candidates.size) TextButton(onClick = { shown += 6 }) { Text("查看更多", color = journeyBlue) }
    if (candidates.isEmpty()) Caption(if (query.isNotBlank()) "没有符合名称和分类的点位" else "当前分类没有其他点位")
    if (query.isNotEmpty()) Action("清空检索") { query = "" }
    if (target != null) {
        Row(Modifier.fillMaxWidth().toggleable(value = skipSteps, role = Role.Switch,
            onValueChange = { skipSteps = it }).heightIn(min = 54.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("绕开已标记的台阶", Modifier.weight(1f), color = coal, fontSize = 14.sp, lineHeight = 21.sp)
            Switch(checked = skipSteps, onCheckedChange = null)
        }
        WalkDrawing(data, origin, originName, target, route, earlier, result.first) { chosen ->
            endId = chosen.ref
            category = null
            query = ""
        }
        Gap(5)
        Text("蓝点起步，橙点结束 · © OpenStreetMap contributors · ODbL 1.0",
            color = muted, fontSize = 12.sp, lineHeight = 18.sp)
        Gap(10)
        if (route != null) {
            Head("${route.metres} 米 · 步行约 ${route.minutes} 分钟", 16)
            val hazards = listOfNotNull("有台阶".takeIf { route.stairs }, "有坡道".takeIf { route.slopes })
            if (hazards.isNotEmpty()) Caption(hazards.joinToString(" · "), C.error)
            Caption("两端路网点距标记约 ${route.startOffset}、${route.endOffset} 米。按每分钟 60 米估算，未计入接近步道、停留和返程。")
            s.durationMinutes?.let { window ->
                if (window * 60L <= route.metres + (earlier?.metres ?: 0L))
                    Caption("步行已占用本站预留时间，建议缩短行走范围。", C.error)
            }
        } else if (result.first) Caption("查询离线步道…")
        else {
            Caption("未找到连接两端的可靠步道，仅显示周边位置。")
            val canMoveStart = startId == null && trace.isEmpty()
            val suggestion by key(data, origin, target, skipSteps, canMoveStart) {
                produceState<WalkSuggestion?>(null) {
                    value = withContext(Dispatchers.Default) {
                        data.graph.alternative(origin, target, data.sights, skipSteps, canMoveStart)
                    }
                }
            }
            suggestion?.let { option ->
                val label = (option.start?.label ?: originName) + " → " + option.end.label
                Gap(8)
                Caption("附近另有连通步道 · " + option.path.metres + " 米")
                Menu(label, "查看这段步道，原行程不变") {
                    option.start?.let { startId = it.ref }
                    endId = option.end.ref
                    category = null
                    query = ""
                }
            }
        }
        Caption("开放状态、通行限制和无障碍条件请以现场为准。")
        Strip {
            if (route != null && earlier != null) Action("选这段，继续走", filled = true) {
                if (trace.lastOrNull() != target.ref) trace += target.ref
                query = ""
                endId = null
                category = null
            }
            Action(if (trace.isEmpty()) "从这处出发" else "清空后从这处出发") {
                trace = longArrayOf()
                startId = target.ref
                query = ""
                endId = null
                category = null
            }
            Action("查看点位来源") {
                runCatching {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, target.osmUrl.toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { vm.report("无法打开地图来源") }
            }
        }
    }
}

@Composable private fun WalkDrawing(
    data: SiteArea, start: GeoPoint, originName: String, end: WalkSite, route: WalkPath?,
    earlier: WalkSeries?, loading: Boolean, onPick: (WalkSite) -> Unit,
) {
    val label = "$originName → ${end.label}"
    var full by rememberSaveable(start) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(185.dp).clip(RoundedCornerShape(16.dp))
        .clickable(onClickLabel = "查看内部步道") { full = true }
        .semantics { contentDescription = label }) {
        WalkPlot(data, start, originName, end, route, null)
        Icon(Icons.Outlined.OpenInFull, "展开步道", modifier = Modifier.align(Alignment.TopEnd)
            .padding(9.dp).background(C.surface, CircleShape).padding(6.dp).size(17.dp), tint = Ink)
    }
    if (full) Dialog(onDismissRequest = { full = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(C.surface).safeDrawingPadding().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, modifier = Modifier.weight(1f), fontSize = 17.sp, maxLines = 2, color = Ink)
                IconButton(onClick = { full = false }) { Icon(Icons.Outlined.Close, "关闭步道", tint = Ink) }
            }
            Box(Modifier.weight(1f).clip(RoundedCornerShape(18.dp))) {
                WalkPlot(data, start, originName, end, route, earlier, onPick)
            }
            Gap(8)
            if (route != null) Head("${route.metres} 米 · 这段步行约 ${route.minutes} 分钟", 16)
            else if (loading) Caption("查询离线步道…")
            else Caption("这里未找到可靠的连接路径。")
            val legend = listOfNotNull(
                "点绿色圆点可切换目的地".takeIf { data.owned.any { it != end.ref } },
                "青色为已选路径".takeIf { earlier?.legs?.isNotEmpty() == true },
                "蓝色为当前预览".takeIf { route != null },
                "浅棕色为台阶",
            )
            Caption(legend.joinToString("，") + "。")
            if (route != null) Caption("按每分钟 60 米估算，不含离开步道、停留和返程。通行条件以现场为准。")
        }
    }
}

/** Return only known children of this attraction. Separation is in screen dp,
 * using the same projection as the route, background, text and tap target. */
internal fun SiteArea.touchableChildren(view: MapViewport, fixed: List<MapXY>): List<WalkSite> {
    if (owned.isEmpty()) return emptyList()
    val placed = fixed.map { view.projected(it) }.toMutableList()
    val visible = ArrayList<WalkSite>()
    for (site in sights) {
        if (site.ref !in owned || site.name.isBlank()) continue
        val p = view.projected(site.point.project())
        if (p.x < 24 || p.y < 24 || p.x > view.width - 24 || p.y > view.height - 54) continue
        if (p.x > view.width - 86 && p.y > view.height - 86) continue
        if (placed.any { abs(p.x - it.x) < 52 && abs(p.y - it.y) < 52 }) continue
        visible += site
        placed += p
    }
    return visible
}

@Composable private fun WalkPlot(
    data: SiteArea, start: GeoPoint, originName: String, end: WalkSite,
    route: WalkPath?, history: WalkSeries?, onPick: ((WalkSite) -> Unit)? = null,
) {
    val interactive = onPick != null
    val dark = C.surface.luminance() < .5f
    val backdrop = if (dark) Tint else Color(0xfff1f4f7)
    val street = if (dark) Color(0xff475567) else Color.White
    val ink = Color(0xff008bc5)
    val fixed = remember(start, end) { listOf(start.project(), end.point.project()) }
    val active = remember(route) { route?.points.orEmpty().map { it.project() } }
    val past = remember(history) { history?.legs.orEmpty().map { leg -> leg.points.map { it.project() } } }
    BoxWithConstraints(Modifier.fillMaxSize().background(backdrop)) {
        val w = maxWidth.value
        val h = maxHeight.value
        val fit = remember(fixed, active, past, w, h) {
            fitCamera(fixed + active + past.flatten(), null, w.toDouble(), h.toDouble(),
                if (interactive) 24.0 else 12.0, if (interactive) 56.0 else 18.0,
                maxZoom = MAX_MAP_ZOOM, fraction = if (interactive) .79 else .73)
        }
        var manual by remember(fixed, w, h) { mutableStateOf<MapCamera?>(null) }
        val view = MapViewport(manual ?: fit, w, h, h)
        val gestures = if (interactive) Modifier.pointerInput(fit) {
            detectTransformGestures { at, pan, zoom, _ ->
                manual = (manual ?: fit).move(pan.x / density.toDouble(), pan.y / density.toDouble(),
                    at.x / density.toDouble() - w / 2, at.y / density.toDouble() - h / 2, zoom)
            }
        } else Modifier
        val children = remember(data, view, fixed, interactive) {
            if (interactive) data.touchableChildren(view, fixed) else emptyList()
        }
        val pins = remember(fixed, children) { fixed + children.map { it.point.project() } }
        val labels = remember(originName, end, children) {
            listOf(if (originName == "当前地标附近") "起点" else originName, end.label) + children.map { it.label }
        }
        Box(Modifier.fillMaxSize().then(gestures)) {
            val backdropReady = regionalLayer(view, dark, pins, labels.toSet())
            Canvas(Modifier.fillMaxSize()) {
                // At close range the regional renderer includes WA61 paths and
                // steps. Keep immediate offline lines while a new tile is loading.
                if (!backdropReady || view.camera.zoom < 15f) {
                    val streets = Path()
                    val steps = Path()
                    data.graph.forEachLink { a, b, flags ->
                        val u = view.projected(a.project()) * density
                        val v = view.projected(b.project()) * density
                        if (maxOf(u.x, v.x) >= 0 && minOf(u.x, v.x) <= size.width &&
                            maxOf(u.y, v.y) >= 0 && minOf(u.y, v.y) <= size.height) {
                            val path = if (flags and 4 != 0) steps else streets
                            path.moveTo(u.x, u.y)
                            path.lineTo(v.x, v.y)
                        }
                    }
                    val weight = 3.dp.toPx()
                    drawPath(streets, street, style = Stroke(weight, cap = StrokeCap.Round))
                    drawPath(steps, if (dark) Color(0xffac8359) else Color(0xffd7bc95),
                        style = Stroke(weight * .6f, cap = StrokeCap.Round))
                }
                for (leg in past) walkRibbon(view, leg, Color(0xff30b5a1), directed = false)
                walkRibbon(view, active, ink)
                val brush = if (interactive) android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    textAlign = android.graphics.Paint.Align.CENTER
                    isFakeBoldText = true
                    textSize = 11.sp.toPx()
                    color = android.graphics.Color.WHITE
                } else null
                for (i in pins.indices.reversed()) {
                    val point = view.projected(pins[i]) * density
                    val radius = (if (i > 1) 5 else if (interactive) 12 else 7).dp.toPx()
                    val colour = when (i) { 0 -> ink; 1 -> Color(0xffff853e); else -> Color(0xff258660) }
                    drawCircle(Color.White, radius + 1.5.dp.toPx(), point)
                    drawCircle(colour, radius, point)
                    if (i <= 1 && brush != null) {
                        drawContext.canvas.nativeCanvas.drawText(if (i == 0) "起" else "终", point.x,
                            point.y - (brush.ascent() + brush.descent()) / 2, brush)
                    }
                }
            }
            LegEndpointNames(view, pins, labels, dark, active)
            if (onPick != null) children.forEachIndexed { i, point ->
                val xy = view.projected(pins[i + 2])
                val action = "预览到" + point.label
                Box(Modifier.absoluteOffset((xy.x - 24).dp, (xy.y - 24).dp).size(48.dp)
                    .clip(CircleShape).semantics { contentDescription = action }
                    .clickable(onClickLabel = action) { onPick(point) })
            }
        }
        if (interactive) {
            IconButton(onClick = { manual = null }, modifier = Modifier.align(Alignment.BottomEnd)
                .padding(10.dp).background(C.surface, CircleShape)) { Icon(Icons.Outlined.CropFree, "步道全图", tint = Ink) }
            Text("© OpenStreetMap · ODbL 1.0", modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
                .background(C.surface.copy(.94f), RoundedCornerShape(5.dp)).padding(horizontal = 4.dp, vertical = 2.dp),
                fontSize = 10.sp, color = Ink)
        }
    }
}
