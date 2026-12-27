package com.example.tripexecutor.ui

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.domain.needsPin
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private val alongKinds = setOf("heritage","site","tower","museum","attraction","artwork","temple",
    "place_of_worship","memorial","monument","ruins","viewpoint","city_gate","gallery","castle",
    "archaeological_site","garden","fort","park","marketplace","clock","bridge")
private val gates = setOf("entrance","exit","city_gate","gate","visitor","subway_entrance")

internal data class StreetAnchor(val name: String, val point: GeoPoint)
internal data class StreetGuide(
    val name: String, val route: StreetRoute,
    val previous: StreetAnchor?, val next: StreetAnchor?,
    val first: Site?, val last: Site?, val features: List<StreetFeature>,
) {
    val title get() = "沿${name}向${route.direction}走"
    fun side(begin: Boolean): String {
        val p = if (begin) route.start else route.end
        val gate = if (begin) first else last
        if (gate != null) return gate.option().name + "附近"
        val anchor = if (begin) previous else next
        if (anchor != null && p.distanceTo(anchor.point) < 650)
            return anchor.name + if (p.distanceTo(anchor.point) < 25) "附近" else "一侧"
        return if (begin) streetBearing(route.end, route.start) + "侧" else route.direction + "侧"
    }
    fun label(begin: Boolean): String {
        val p = if (begin) route.start else route.end
        val neighbour = if (begin) previous else next
        val title = if (begin) "起点" else "终点"
        val distance = neighbour?.let { p.distanceTo(it.point).roundToInt() }
        if (neighbour == null || distance == null || distance < 2) return title + " · " + side(begin)
        val gate = if (begin) first else last
        val landmark = if (gate != null && gate.name != neighbour.name || distance >= 650) " · " + side(begin) else ""
        return title + landmark + " · 距" + neighbour.name + "直线约 " + legDistanceText(distance)
    }
    val measures get() = "街段 ${legDistanceText(route.path.metres)} · 步行约 ${route.path.minutes} 分钟"
}

/** Per-visit and local only. Never write a suggested street endpoint into
 * the itinerary or treat a neighbouring stop's distance as a transfer. */
internal suspend fun resolveStreetGuide(
    context: Context, book: Book, item: ItemEntity, city: String?,
): StreetGuide? = withContext(Dispatchers.Default) {
    if (city == null || item.latitude != null || item.longitude != null || item.dayId == null)
        return@withContext null
    CityAtlas.index(context)
    val choice = PublicData.choice(context, item, city)
    if (choice != null && choice.role != PlaceRole.STREET) return@withContext null
    val local = loadForRoute(context, listOf(city))
    val name = item.dropoff ?: item.title
    val initial = CityAtlas.match(city, name, local, type = item.type, aliases = item.localAliases())
    val label = initial.chosen?.takeIf { it.kind in streetKinds }?.name ?: name.cleanPlace()
    val named = StreetIndex.named(context, label)
    if (initial.candidates.none { it.kind in streetKinds } && named.isEmpty()) return@withContext null
    val stops = book.on(item.dayId).filter { it.status != ItemStatus.SKIPPED && it.needsPin() }
    val index = stops.indexOfFirst { it.id == item.id }
    if (index < 0) return@withContext null
    suspend fun adjacent(i: Int, departing: Boolean): StreetAnchor? {
        val stop = stops.getOrNull(i) ?: return null
        val ticket = departing && stop.boarding != null
        val town = if (ticket) stop.ticketCity(stop.boarding, city) ?: city else stop.mapCity() ?: city
        val sheets = if (town == city) local else loadForRoute(context, listOf(town))
        val p = if (ticket) stop.boardingPoint(town, sheets)
            else if (stop.isAreaMarker(context, town, sheets)) null else stop.confirmedPoint(context, town, sheets)
        if (p == null || !p.canPlot()) return null
        return StreetAnchor(if (ticket) stop.boarding!! else stop.dropoff ?: stop.title, p)
    }
    val previous = adjacent(index - 1, false)
    val next = adjacent(index + 1, true)
    val resolved = if (initial.chosen != null) initial else CityAtlas.match(city, name, local,
        anchors = listOfNotNull(previous?.point, next?.point), type = item.type, aliases = item.localAliases())
    val street = StreetIndex.resolve(context, label, resolved, city, listOfNotNull(previous?.point, next?.point),
        choice?.id, item.landmark(city)?.point, named) ?: return@withContext null
    val route = streetRoute(street.runs, previous?.point, next?.point) ?: return@withContext null
    val middle = route.path.points[route.path.points.size / 2]
    val radius = route.path.points.maxOf { it.distanceTo(middle) } + 110
    val options = PlaceAreas.nearby(context, middle, radius.coerceAtMost(5000.0), 500, alongKinds + gates)
    fun near(point: GeoPoint, entering: Boolean): Site? = options.asSequence()
        .filter { it.kind in gates && (!entering || it.kind != "exit") }
        .filter { it.parentName.isNotBlank() || it.name.length >= 3 && it.name !in setOf("主入口","主出口","出入口","游客中心") }
        .filter { it.point.distanceTo(point) <= 35 }.minByOrNull { it.point.distanceTo(point) }
    val begin = near(route.start, true)
    val finish = near(route.end, false)?.takeIf { it.id != begin?.id }
    val anchors = listOfNotNull(previous, next)
    val features = streetFeatures(route.path, options.filter { option ->
        option.kind in alongKinds && option.name != street.title && option.id != begin?.id && option.id != finish?.id &&
            !option.name.endsWith("公司") &&
            anchors.none { it.name == option.name || it.point.distanceTo(option.point) < 15 }
    })
    StreetGuide(street.title, route, previous, next, begin, finish, features)
}

@Composable internal fun StreetDirections(vm: MainViewModel, book: Book, item: ItemEntity, city: String?) {
    if (city == null || item.dayId == null) return
    // Only the visit and its two immediate neighbours can change the bearing.
    // Updating an unrelated photo must not close an open street or reset its camera.
    val stops = remember(book.items, item.dayId) {
        book.on(item.dayId).filter { it.status != ItemStatus.SKIPPED && it.needsPin() }
    }
    val guide by key(item.id, city) {
        produceState<StreetGuide?>(null, stops, item) {
            val index = stops.indexOfFirst { it.id == item.id }
            val updates = (index - 1..index + 1).mapNotNull { stops.getOrNull(it) }
                .map { PublicData.choiceRevisionFor(vm.context, it, it.mapCity() ?: city) }
            if (index < 0) value = null
            else combine(updates) { revisions -> revisions.maxOrNull() }.collect {
                value = resolveStreetGuide(vm.context, book, item, city)
            }
        }
    }
    val walk = guide ?: return
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    var full by rememberSaveable(item.id) { mutableStateOf(false) }
    val context = vm.context
    val title = if (walk.previous == null && walk.next == null) "街段参考 · " + walk.title else walk.title
    val intro = walk.side(true) + " → " + walk.side(false) + "\n" + walk.measures
    Menu(title, intro, Icons.AutoMirrored.Outlined.DirectionsWalk) { expanded = !expanded }
    if (!expanded) return
    val path = walk.route.path
    StreetMap(walk, false) { full = true }
    Gap(8)
    Caption(walk.label(true))
    for (point in walk.features) {
        Caption("沿途 · ${point.site.name}，距街线约 ${point.offset} 米")
    }
    Caption(walk.label(false))
    if (path.stairs || path.slopes) Caption(if (path.stairs) "这段有台阶" else "这段有坡度", C.error)
    if (item.durationMinutes?.let { it <= path.minutes } == true)
        Caption("步行已占用本站的预留时间，建议缩短游览范围。", C.error)
    Caption("起终点是街上的参考位置，未核实出入口。按每分钟 60 米估算，不含接驳或沿途停留。过街与开放情况请以现场为准。")
    Strip {
        for ((i, way) in walk.route.sources.withIndex()) {
            Action(if (walk.route.sources.size == 1) "查看街段来源" else "路段 ${i + 1}") {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, "https://www.openstreetmap.org/way/$way".toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { vm.report("无法打开街段来源") }
            }
        }
    }
    if (full) Dialog(onDismissRequest = { full = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(C.surface).safeDrawingPadding().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Head(title, 17) }
                IconButton({ full = false }) { Icon(Icons.Outlined.Close, "关闭街段") }
            }
            Box(Modifier.weight(1f)) { StreetMap(walk, true) {} }
            Gap(8)
            Head(walk.measures, 16)
            fun point(p: GeoPoint) = String.format(Locale.ROOT, "%.6f, %.6f", p.latitude, p.longitude)
            Caption("蓝点起 · ${point(walk.route.start)}")
            Caption("橙点止 · ${point(walk.route.end)}")
            Caption("WGS84 街段位置，不代表已核实的入口。")
        }
    }
}

@Composable private fun StreetMap(guide: StreetGuide, full: Boolean, expand: () -> Unit) {
    val dark = C.surface.luminance() < .45f
    val density = LocalDensity.current.density
    val shape = RoundedCornerShape(16.dp)
    val size = if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(182.dp)
        .clickable(onClickLabel = "放大街段", onClick = expand)
    BoxWithConstraints(size.testTag(if (full) "street-full" else "street-mini")
        .clip(shape).background(if (dark) Color(0xff1b2937) else Color(0xfff6f6f6))
        .semantics { contentDescription = guide.title }) {
        val width = maxWidth.value
        val height = maxHeight.value
        val route = guide.route
        val labels = remember(guide) { listOf("起点", "终点") + guide.features.map { it.site.name } }
        val pins = remember(guide) { (listOf(route.start, route.end) + guide.features.map { it.site.point }).map { it.project() } }
        val line = remember(route) { route.path.points.map { it.project() } }
        val fit = remember(guide, width, height) {
            fitCamera(pins + line, null, width.toDouble(), height.toDouble(), 18.0, 29.0,
                maxZoom = MAX_MAP_ZOOM, fraction = .78)
        }
        var manual by remember(fit) { mutableStateOf<MapCamera?>(null) }
        val camera = manual ?: fit
        val viewport = MapViewport(camera, width, height, height)
        val gestures = if (full) Modifier.pointerInput(fit) {
            detectTransformGestures { at, pan, zoom, _ ->
                manual = (manual ?: fit).move(pan.x / density.toDouble(), pan.y / density.toDouble(),
                    at.x / density.toDouble() - width / 2, at.y / density.toDouble() - height / 2, zoom)
            }
        } else Modifier
        Box(Modifier.fillMaxSize().then(gestures)) {
            regionalLayer(viewport, dark, pins, labels.toSet())
            Canvas(Modifier.fillMaxSize()) {
                walkRibbon(viewport, line, Color(0xff29a8ef))
                for ((i, loc) in pins.withIndex()) {
                    val point = viewport.projected(loc) * this.density
                    val color = when (i) { 0 -> Color(0xff1498ef); 1 -> Color(0xffff8a46); else -> Color(0xff258660) }
                    val radius = if (i < 2) 6.dp.toPx() else 4.dp.toPx()
                    drawCircle(Color.White, radius + 1.7.dp.toPx(), point)
                    drawCircle(color, radius, point)
                }
            }
            LegEndpointNames(viewport, pins, labels, dark, line)
        }
        Text("© OpenStreetMap contributors", Modifier.align(Alignment.BottomStart).padding(6.dp)
            .background(C.surface.copy(.94f), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
            color = Ink, fontSize = 10.sp, lineHeight = 13.sp)
        if (full) IconButton(onClick = { manual = null }, modifier = Modifier.align(Alignment.BottomEnd)
            .padding(8.dp).background(C.surface, CircleShape)) { Icon(Icons.Outlined.CropFree, "街段全图") }
        else Icon(Icons.Outlined.OpenInFull, "展开街段", Modifier.align(Alignment.TopEnd).padding(8.dp)
            .background(C.surface, CircleShape).padding(6.dp).size(17.dp), tint = Ink)
    }
}
