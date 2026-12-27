package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.tripexecutor.provider.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.*

internal fun legDistanceText(metres: Int): String =
    if (metres >= 1000) String.format(java.util.Locale.ROOT, "%.1f 公里", metres / 1000.0)
    else "$metres 米"

/** Read only. Switching profile, correcting either endpoint or choosing transit
 * removes the old geometry immediately, without starting another request. */
@Composable internal fun LegMap(vm: MainViewModel, origin: GeoPoint?, destination: GeoPoint?, mode: String,
    startName: String = "", endName: String = "", measured: CloudApproach? = null) {
    if (origin == null || destination == null || mode !in setOf("步行", "骑行", "驾车", "公交", "打车")) return
    val key = measured?.key ?: RoadKey(origin, destination, mode)
    if(key.mode!=mode || key.from!=origin || key.to!=destination)return
    val roads by vm.openAtlas.roads.collectAsState()
    val route = measured?.line ?: roads[key] ?: return
    if(route.points.size<2)return
    if (measured==null && route.source.isRemoteRoad() && System.currentTimeMillis() - route.checkedAt !in 0L until 86_400_000L) return
    var fullscreen by rememberSaveable(key) { mutableStateOf(false) }
    val elements = remember(key, route) { listOf(MapLine("leg", origin, destination, key)) }
    val name = "$mode ${legDistanceText(route.distanceMeters)}，约 ${route.durationMinutes} 分钟"
    val localZone = measured?.proof?.zone?.let{ZoneId.of(it)} ?: ZoneId.systemDefault()
    val whenChecked = remember(route.checkedAt,localZone) {
        if (route.checkedAt <= 0L) "" else " · " + Instant.ofEpochMilli(route.checkedAt)
            .atZone(localZone).format(DateTimeFormatter.ofPattern("MM.dd HH:mm")) +
            if(measured!=null) " 当地时间查询" else " 查询"
    }
    val offsets = if (max(route.startOffset, route.endOffset) > 0)
        " · 起终点分别偏移约 ${route.startOffset}、${route.endOffset} 米" else ""
    val notices = listOfNotNull("台阶".takeIf { route.stairs }, "坡段".takeIf { route.slopes })
    val terrain = if (notices.isEmpty()) "" else " · 含" + notices.joinToString("和")
    val caution = if(measured?.proof?.partial==true)" · 仅画已取得的分段" else ""
    val expired = measured?.proof?.let{rememberReceiptExpired(it.validUntil)} == true
    val expiryNote = if(expired)" · 已过期，出发前请复核" else ""
    val estimate = if(measured?.proof?.carTime==true)" · 按驾车路网估算，不含等车" else ""
    val caption = "${route.source}$whenChecked$offsets$terrain$caution$estimate$expiryNote" +
        if (route.source == "离线 OSM") " · 按 60 米/分钟估算" else ""
    val shape = remember(route) { route.points.map { it.project() } }
    val points = remember(key, shape) { shape + origin.project() + destination.project() }
    val city = remember(key) {
        CityAtlas.options.mapNotNull { n -> CityAtlas.center(n)?.let { n to it.metres(origin) } }
            .minByOrNull { it.second }?.takeIf { it.second < 48_000 }?.first
    }
    val sheet by key(city) {
        produceState(CityAtlas.sheet(city), city) {
            if (city != null && value == null) value = loadForRoute(vm.context, listOf(city)).firstOrNull()
        }
    }
    val reserved = remember(origin, destination) { listOf(origin.project(), destination.project()) }
    val endpoints = remember(startName, endName) { listOf(startName, endName) }
    val hidden = remember(endpoints) { endpoints.filter { it.isNotBlank() }.toSet() }
    @Composable fun routeMap(full: Boolean) {
        val dark = C.surface.luminance() < .45f
        val density = LocalDensity.current.density
        val modifier = if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(156.dp)
            .clip(RoundedCornerShape(16.dp)).clickable(onClickLabel = "查看完整路线") { fullscreen = true }
        BoxWithConstraints(modifier.testTag(if (full) "route-full" else "route-card")
            .background(if (dark) Color(0xff1b2937) else Color(0xfff6f6f6))
            .semantics { contentDescription = name }) {
            val width = maxWidth.value
            val height = maxHeight.value
            val fitted = remember(points, width, height) {
                fitCamera(points, null, width.toDouble(), height.toDouble(), 8.0, 20.0,
                    maxZoom = MAX_MAP_ZOOM, fraction = .76)
            }
            var manual by remember(fitted) { mutableStateOf<MapCamera?>(null) }
            val camera = manual ?: fitted
            val viewport = MapViewport(camera, width, height, height)
            val gestures = if (full) Modifier.pointerInput(fitted) {
                detectTransformGestures { anchor, pan, zoom, _ ->
                    manual = (manual ?: fitted).move(pan.x / density.toDouble(), pan.y / density.toDouble(),
                        anchor.x / density.toDouble() - width / 2,
                        anchor.y / density.toDouble() - height / 2, zoom)
                }
            } else Modifier
            Box(Modifier.fillMaxSize().then(gestures)) {
                val detail = sheet?.takeIf { layer ->
                    val (x, y) = layer.center.project()
                    camera.zoom >= 11.7f && abs(worldDelta(x - camera.x)) + width / (2 * viewport.scale) < .19 / 360 &&
                        abs(y - camera.y) + height / (2 * viewport.scale) < .16 / 360
                }
                if (camera.zoom < 10f) EarthLayer(viewport, density, dark)
                // The small city overview is a low-zoom preview. Magnifying it for a
                // route would blur streets until the per-viewport image arrives.
                if (detail != null && camera.zoom >= 14.7f) {
                    cityLayer(detail, width * density, height * density, density,
                        camera.x, camera.y, viewport.scale * density, reserved, hidden)
                } else regionalLayer(viewport, dark, reserved, hidden)
                MapRoutes(viewport, elements, mapOf(key to route), mapOf("leg" to 1), false,
                    emptyList(), emptyList(), emptyList())
                Canvas(Modifier.fillMaxSize()) {
                    fun mark(point: GeoPoint, color: Color) {
                        val p = viewport.projected(point.project()) * density
                        drawCircle(Color.White, 7.dp.toPx(), p)
                        drawCircle(color, 5.dp.toPx(), p)
                    }
                    mark(origin, Color(0xff159af2))
                    mark(destination, Color(0xffff8c44))
                }
                if (full) LegEndpointNames(viewport, reserved, endpoints, dark, shape)
            }
            Column(Modifier.align(Alignment.BottomStart)
                .padding(start = 8.dp, bottom = 6.dp, end = if (full) 72.dp else 8.dp)
                .background(C.surface.copy(.96f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                Text("© OpenStreetMap contributors", color = coal, fontSize = 11.sp, lineHeight = 15.sp)
            }
            if (full) IconButton(onClick = { manual = null }, modifier = Modifier.align(Alignment.BottomEnd)
                .padding(12.dp).background(C.surface, CircleShape)) { Icon(Icons.Outlined.CropFree, "全图") }
            else Icon(Icons.Outlined.OpenInFull, "展开路线", Modifier.align(Alignment.TopEnd).padding(9.dp)
                .background(C.surface, CircleShape).padding(7.dp).size(16.dp))
        }
    }
    Gap(10)
    routeMap(false)
    if(measured==null)Caption(caption) else
        (offsets+terrain).removePrefix(" · ").takeIf{it.isNotBlank()}?.let{Caption(it)}
    if (fullscreen) Dialog(onDismissRequest = { fullscreen = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(C.surface).safeDrawingPadding().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Head(name, 17) }
                IconButton(onClick = { fullscreen = false }) { Icon(Icons.Outlined.Close, "关闭路线") }
            }
            Box(Modifier.weight(1f).clip(RoundedCornerShape(20.dp))) { routeMap(true) }
            Gap(8)
            Caption(caption)
            measured?.proof?.meetingNote?.let{Caption(it,journeyBlue)}
            Caption(if(mode=="公交")"蓝点出发，橙点到达。含步行和换乘，班次请于当天核对。"
                else "蓝点出发，橙点到达。未计入接近路网的时间，请依现场标志通行。")
        }
    }
}
