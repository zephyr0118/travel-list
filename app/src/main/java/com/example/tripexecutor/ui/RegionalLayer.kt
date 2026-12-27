package com.example.tripexecutor.ui

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.provider.RegionFeature.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import kotlin.math.*

/** Coordinates relative to this tile's origin avoid precision loss in the
 * east at high zoom. Tile features never enter the geocoder or route solver. */
private class RegionalTile(chunk: RegionChunk, body: ByteArray) {
    data class Label(val rank: Int, val x: Float, val y: Float, val text: String)
    val origin = GeoPoint(chunk.south, chunk.west).project()
    val features = List(RegionFeature.entries.size) { Path() }
    val words = mutableListOf<Label>()
    var bytes = 2_048
        private set

    init {
        decodeRegionalTile(body, object : RegionVisitor {
            private var step = 0.0
            private lateinit var latitudes: FloatArray
            override fun grid(n: Int) {
                step = 1.0 / (n * chunk.stride)
                latitudes = FloatArray(n + 1) { Float.NaN }
            }
            private fun east(x: Int) = (x * step * (1e6 / 360)).toFloat()
            private fun north(y: Int): Float {
                val known = latitudes[y]
                if (!known.isNaN()) return known
                val point = GeoPoint(chunk.south + y * step, chunk.west)
                return ((point.project().second - origin.second) * 1e6).toFloat().also { latitudes[y] = it }
            }
            override fun vertex(kind: RegionFeature, x: Int, y: Int, first: Boolean) {
                val path = features[kind.ordinal]
                if (first) path.moveTo(east(x), north(y)) else path.lineTo(east(x), north(y))
                bytes += 16
            }
            override fun label(priority: Int, x: Int, y: Int, text: String) {
                words.add(Label(priority, east(x), north(y), text))
                bytes += 160
            }
        })
    }
}

/** Sorted byte ranges allow one asset read per viewport even when a release
 * is packaged by a toolchain that recompresses the concatenated gzip files. */
internal suspend fun hasRegionalTile(assets: AssetManager, point: MapXY) = withContext(Dispatchers.IO) {
    try { RegionalCache.hasTile(assets, point) }
    catch (_: IOException) { false }
    catch (_: IllegalArgumentException) { false }
}

private object RegionalCache {
    private val lock = Mutex()
    private var index: RegionTable? = null
    private val tiles = object : LruCache<Int, RegionalTile>(8 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: RegionalTile) = value.bytes
    }

    private fun table(assets: AssetManager) =
        index ?: RegionTable.read(assets.open("national61/tiles.idx")).also { index = it }

    suspend fun hasTile(assets: AssetManager, point: MapXY) = lock.withLock {
        val p = mapPoint(point.first, point.second)
        table(assets).chunks(p.longitude,p.latitude,p.longitude,p.latitude,true).isNotEmpty()
    }

    suspend fun read(assets: AssetManager, camera: MapCamera, spanX: Double, spanY: Double) = lock.withLock {
        val table = table(assets)
        val lon = camera.x * 360 - 180
        val south = mapPoint(camera.x, camera.y + spanY / 2).latitude
        val north = mapPoint(camera.x, camera.y - spanY / 2).latitude
        val chunks = table.chunks(lon - spanX * 180, south, lon + spanX * 180, north, camera.zoom >= 10.4f)
        val result = ArrayList<RegionalTile>(chunks.size)
        val needed = chunks.filter { chunk ->
            val tile = tiles[chunk.key]
            if (tile != null) result.add(tile)
            tile == null
        }
        if (needed.isNotEmpty()) {
            val file = if (needed.first().detailed) "tiles.atlas" else "overview.atlas"
            DataInputStream(assets.open("national61/$file", AssetManager.ACCESS_RANDOM)).use { input ->
                var pos = 0L
                for (chunk in needed) {
                    currentCoroutineContext().ensureActive()
                    require(chunk.offset >= pos)
                    while (pos < chunk.offset) {
                        val skipped = input.skip(chunk.offset - pos)
                        if (skipped <= 0) throw EOFException("Truncated regional map")
                        pos += skipped
                    }
                    val bytes = ByteArray(chunk.size)
                    input.readFully(bytes)
                    pos += chunk.size
                    val tile = RegionalTile(chunk, bytes)
                    tiles.put(chunk.key, tile)
                    result.add(tile)
                }
            }
        }
        result
    }
}

private data class RegionalFrame(
    val camera: MapCamera, val scale: Double, val bitmap: Bitmap,
    val pins: List<MapXY>, val names: Set<String>,
)

/** A .25° tile can contain a road many kilometres outside a zoomed view.
 * Check the central viewport, excluding the pan buffer. A transparent map
 * must not suppress a fallback or imply available street coverage. */
internal fun Bitmap.hasMapInk(overscan: Float): Boolean {
    val w = (width / overscan).roundToInt().coerceIn(1, width)
    val h = (height / overscan).roundToInt().coerceIn(1, height)
    val left = (width - w) / 2
    val top = (height - h) / 2
    val band = IntArray(w * min(8, h))
    for (offset in 0 until h step 8) {
        val count = min(8, h - offset)
        getPixels(band, 0, w, left, top + offset, w, count)
        for (i in 0 until w * count) if (band[i] ushr 24 > 0) return true
    }
    return false
}

private suspend fun regionalView(
    context: Context, view: MapViewport, density: Float, dark: Boolean,
    pins: List<MapXY>, names: Set<String>, includeWalk: Boolean = true,
): RegionalFrame? {
    val camera = view.camera
    val zoom = camera.zoom
    val margin = 1.24f
    val d = density * rasterRatio(view.width * margin * density,view.height * margin * density,2048f)
    val width = (view.width * margin * d).toInt().coerceAtLeast(1)
    val height = (view.height * margin * d).toInt().coerceAtLeast(1)
    val scale = view.scale * d
    val tiles = try {
        RegionalCache.read(context.assets, camera, width / scale, height / scale)
    } catch (_: IOException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    // At park scale, the regional extract has few paths between roads.
    // Draw the real neighbourhood graph where it exists. This never joins two
    // unrelated segments or turns a marker into an implied route.
    val walk = if (includeWalk && zoom >= 15f) {
        val center = mapPoint(camera.x, camera.y)
        WalkAtlas.around(context, center, margin = (max(width, height) * 180.0 / scale).coerceIn(.004, .018))
    } else null
    if (tiles.isEmpty() && walk == null) return null
    val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    val px = (scale / 1e6).toFloat()
    val active = currentCoroutineContext()
    val road = (2.0.pow((zoom - 13) * .40)).toFloat().coerceIn(.45f, 1.65f)
    val reserved = mutableListOf<RectF>()
    fun atX(x: Double) = (width * .5 + worldDelta(x - camera.x) * scale).toFloat()
    fun atY(y: Double) = (height * .5 + (y - camera.y) * scale).toFloat()
    for ((x, y) in pins) {
        val u = atX(x)
        val v = atY(y)
        if (u in -90*d..width+90*d && v in -50*d..height+50*d)
            reserved.add(RectF(u - 40*d, v - 18*d, u + 40*d, v + 35*d))
    }
    val words = mutableListOf<RegionalTile.Label>()
    val maxRank = when {
        zoom < 8.4f -> 0
        zoom < 10.4f -> 1
        zoom < 11.4f -> 3
        zoom < 12.7f -> 6
        zoom < 13.3f -> 7
        zoom < 14.3f -> 8
        else -> 9
    }
    for (tile in tiles) {
        active.ensureActive()
        val tx = atX(tile.origin.first)
        val ty = atY(tile.origin.second)
        canvas.withTranslation(tx, ty) {
            canvas.scale(px, px)
            fun layer(feature: RegionFeature, light: Long, night: Long, size: Float = 0f) {
                val path = tile.features[feature.ordinal]
                if (path.isEmpty) return
                brush.color = (if (dark) night else light).toInt()
                brush.style = if (size == 0f) Paint.Style.FILL else Paint.Style.STROKE
                brush.strokeWidth = size * d / px
                canvas.drawPath(path, brush)
            }
            layer(PARK, 0xffc7efc2, 0xff234941)
            layer(WATER, 0xffc0ecff, 0xff245378)
            layer(RIVER, 0xffb5e4fa, 0xff245378, 1.85f * road)
            layer(COAST, 0xffacdefa, 0xff265373, 1.50f * road)
            if (zoom >= 12f) layer(LOCAL, 0xffffffff, 0xff314356, 1.7f * road)
            if (zoom >= 11f) layer(TERTIARY, 0xffffffff, 0xff394c60, 2.3f * road)
            layer(SECONDARY, 0xffffffff, 0xff43576b, 3.1f * road)
            for (kind in listOf(PRIMARY, TRUNK, MOTORWAY)) {
                val size = (when (kind) { MOTORWAY -> 4.4f; TRUNK -> 3.9f; else -> 3.5f }) * road
                layer(kind, 0xffd2e0ee, 0xff796e58, size + if (zoom < 10) .35f else .9f)
                layer(kind, 0xffe8f0ff, 0xff574f43, size)
            }
            layer(RAIL, 0xffc9cfd4, 0xff60758c, if (zoom < 10) .58f else .98f)
            if (zoom >= 12f) layer(METRO, 0xffafc7dc, 0xff45678c, .90f)
        }
        for (word in tile.words) {
            if (word.rank > maxRank || word.text in names) continue
            val x = tx + word.x * px
            val y = ty + word.y * px
            if (x in 0f..width.toFloat() && y in 0f..height.toFloat()) words.add(word.copy(x = x, y = y))
        }
    }

    if (walk != null) {
        active.ensureActive()
        val foot = Path()
        val steps = Path()
        var count = 0
        walk.forEachLink { a, b, flags ->
            if (count++ % 256 == 0) active.ensureActive()
            val u = a.project()
            val v = b.project()
            val x0 = atX(u.first)
            val x1 = atX(v.first)
            val y0 = atY(u.second)
            val y1 = atY(v.second)
            if (max(x0,x1) >= 0 && min(x0,x1) <= width && max(y0,y1) >= 0 && min(y0,y1) <= height) {
                val target = if (flags and 4 == 0) foot else steps
                target.moveTo(x0,y0)
                target.lineTo(x1,y1)
            }
        }
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = if (zoom >= 16f) d * 2.9f else d * 1.9f
        brush.color = if (dark) 0xff41566a.toInt() else 0xffffffff.toInt()
        canvas.drawPath(foot, brush)
        brush.strokeWidth *= .68f
        brush.color = if (dark) 0xff8d7353.toInt() else 0xffe3cba8.toInt()
        canvas.drawPath(steps, brush)
        for (site in walk.sites) {
            if (site.name.length !in 2..11 || site.name in names) continue
            val rank = when (site.kind) {
                WalkKind.SIGHT, WalkKind.LOOKOUT -> 5
                WalkKind.GATE, WalkKind.HELP, WalkKind.WHARF, WalkKind.LIFT -> 6
                else -> continue
            }
            val (x, y) = site.point.project()
            val u = atX(x)
            val v = atY(y)
            if (u in 0f..width.toFloat() && v in 0f..height.toFloat())
                words.add(RegionalTile.Label(rank, u, v, site.name))
        }
    }
    brush.textAlign = Paint.Align.CENTER
    val placed = mutableSetOf<String>()
    words.sortWith(compareBy({ it.rank }, { hypot(it.x - width / 2f, it.y - height / 2f) }))
    for ((rank, x, y, text) in words) {
        active.ensureActive()
        if (text in placed) continue
        brush.textSize = (when (rank) { 0 -> 13f; 1 -> 12f; 8, 9 -> 10f; else -> 11f }) * d
        brush.isFakeBoldText = rank == 0
        val half = brush.measureText(text) / 2 + 8 * d
        val area = RectF(x - half, y - 12 * d, x + half, y + 12 * d)
        if (reserved.any { RectF.intersects(area, it) }) continue
        reserved.add(area)
        placed.add(text)
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = 3f * d
        brush.color = (if (dark) 0xff16283a else 0xffffffff).toInt()
        val base = y - (brush.ascent() + brush.descent()) / 2
        canvas.drawText(text, x, base, brush)
        brush.style = Paint.Style.FILL
        brush.color = (when {
            dark -> 0xffc1d2e1
            rank == 0 -> 0xff626e7e
            rank <= 2 -> 0xff727e8b
            rank == 6 -> 0xff6c90ad
            else -> 0xff8a939d
        }).toInt()
        canvas.drawText(text, x, base, brush)
    }
    active.ensureActive()
    if (!bitmap.hasMapInk(margin)) {
        bitmap.recycle()
        return null
    }
    return RegionalFrame(camera, scale, bitmap, pins, names)
}

internal suspend fun prepareRegionPreview(
    context: Context, view: MapViewport, style: MapStyle, pins: List<MapXY>, names: Set<String>,
): MapBackdrop? {
    val d = min(style.density, sqrt(1_048_576f / (view.width * view.height)) / 1.24f)
    val raster = regionalView(context, view, d, style.dark, pins, names) ?: return null
    val area = MapCoverage(view.camera.x, view.camera.y, raster.scale, raster.bitmap.width,
        raster.bitmap.height, view.scale * style.density)
    return MapBackdrop(area, style, raster.bitmap)
}

internal enum class RegionalStage { LOADING, DRAWN, EMPTY }

@Composable
internal fun regionalLayer(
    view: MapViewport, dark: Boolean, pins: List<MapXY>, hiddenNames: Set<String>, memory: MapBackdropStore? = null,
    sweep: MapViewport? = null,
): Boolean = regionalStage(view, dark, pins, hiddenNames, memory, sweep) == RegionalStage.DRAWN

/** Until a new frame is ready, reproject the old one at the current camera.
 * A pending frame is never interpreted as evidence that the map is empty. */
@Composable
internal fun regionalStage(
    view: MapViewport, dark: Boolean, pins: List<MapXY>, hiddenNames: Set<String>, memory: MapBackdropStore? = null,
    sweep: MapViewport? = null,
): RegionalStage {
    if (view.camera.zoom < 6.6f || view.width < 1 || view.height < 1) return RegionalStage.EMPTY
    val density = LocalDensity.current.density
    val context = LocalContext.current.applicationContext
    val camera = view.camera
    val style = remember(density, dark, pins, hiddenNames) {
        MapStyle(null, density, dark, pins.hashCode(), hiddenNames.hashCode())
    }
    var restored by remember(context, density, dark) {
        mutableStateOf(memory?.best(style, camera.x, camera.y, view.scale * density, view.width * density,
            view.height * density, view.visible * density))
    }
    var frame by remember(context, density, dark) { mutableStateOf<RegionalFrame?>(null) }
    val old = frame ?: restored?.let { cached ->
        val a = cached.area
        val z = log2(a.screenScale / density / 256).toFloat()
        RegionalFrame(MapCamera(a.x, a.y, z), a.scale, cached.bitmap, pins, hiddenNames)
    }
    val target = sweep ?: view
    val covered = old != null && (restored == null || restored?.style == style) &&
        old.pins == pins && old.names == hiddenNames &&
        abs(target.camera.zoom - old.camera.zoom) < .09f &&
        (abs(worldDelta(target.camera.x - old.camera.x)) + target.width / (2 * target.scale)) * old.scale < old.bitmap.width / 2 &&
        (abs(target.camera.y - old.camera.y) + target.height / (2 * target.scale)) * old.scale < old.bitmap.height / 2
    val scale = view.scale * density
    // A previously prepared local or regional image may cover the entire
    // exposed window even if the old viewport was only a narrow strip.
    fun quality(area: MapCoverage) = area.score(camera.x, camera.y, scale,
        view.width * density, view.height * density, view.visible * density)
    val oldQuality = old?.let {
        quality(MapCoverage(it.camera.x,it.camera.y,it.scale,it.bitmap.width,it.bitmap.height,
            it.camera.scale() * density))
    } ?: 0.0
    val warmed = if (covered || oldQuality >= .98) null else
        memory?.best(style, camera.x, camera.y, scale, view.width * density,
            view.height * density, view.visible * density)?.takeIf { quality(it.area) > oldQuality + .02 }
    // Moving a drawer can change only the exposed height. In that case
    // keep the already running full-surface draw.
    val request = remember(target.camera, target.width, target.height, style) { Any() }
    var preview by remember(request) { mutableStateOf<RegionalFrame?>(null) }
    var empty by remember(request) { mutableStateOf(false) }
    if (!covered) LaunchedEffect(request, pins, hiddenNames) {
        val sameStops = old != null && old.pins == pins && old.names == hiddenNames
        if (sweep == null && (oldQuality >= .5 || sameStops && frame != null)) delay(72)
        // Avoid a blank park while the pedestrian index is cold. Render
        // genuine land, water and roads first, then add paths at full scale.
        // Only the first cold neighbourhood needs an extra frame (<= 2 MiB).
        if (target.camera.zoom >= 15f && !WalkAtlas.indexed && warmed == null && oldQuality < .15) {
            val d = min(density, sqrt(524_288f / (target.width * target.height)) / 1.24f)
            preview = withContext(mapRasterDispatcher) {
                regionalView(context, target, d, dark, pins, hiddenNames, includeWalk = false)
            }
        }
        frame = withContext(mapRasterDispatcher) { regionalView(context, target, density, dark, pins, hiddenNames) }
        frame?.let {
            val area = MapCoverage(it.camera.x, it.camera.y, it.scale, it.bitmap.width, it.bitmap.height, target.scale * density)
            memory?.put(MapBackdrop(area, style, it.bitmap))
        }
        empty = frame == null
        preview = null
        restored = null
    }
    val absent = if (empty) RegionalStage.EMPTY else RegionalStage.LOADING
    val v = preview ?: warmed?.let {
        val area = it.area
        val z = log2(area.screenScale / density / 256).toFloat()
        RegionalFrame(MapCamera(area.x,area.y,z),area.scale,it.bitmap,pins,hiddenNames)
    } ?: old?.takeIf { oldQuality > 0 } ?: return absent
    val dx = worldDelta(v.camera.x - camera.x) * scale
    val dy = (v.camera.y - camera.y) * scale
    if (abs(v.camera.zoom - camera.zoom) > 1.75f ||
        abs(dx) > view.width * density || abs(dy) > view.height * density) return absent
    val img = remember(v.bitmap) { v.bitmap.asImageBitmap() }
    ComposeCanvas(Modifier.fillMaxSize().testTag(if (preview != null) "regional-preview" else "regional-atlas")) {
        val w = (img.width * scale / v.scale).roundToInt().coerceAtLeast(1)
        val h = (img.height * scale / v.scale).roundToInt().coerceAtLeast(1)
        drawImage(img, dstOffset = IntOffset(((size.width - w) / 2 + dx).roundToInt(),
            ((size.height - h) / 2 + dy).roundToInt()), dstSize = IntSize(w, h))
    }
    return RegionalStage.DRAWN
}
