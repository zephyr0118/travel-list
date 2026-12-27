package com.example.tripexecutor.ui

import android.graphics.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlin.math.*

private data class Frame(val x:Double,val y:Double,val scale:Double,val bmp:Bitmap,val factor:Float=1f) {
    val screenScale get() = scale / factor
}
private suspend fun render(sheet:CitySheet,w:Int,h:Int,density:Float,cx:Double,cy:Double,scale:Double,dark:Boolean,
    pins:List<MapXY>, names:Set<String>, ratio:Float):Frame? {
    val bitmap=createBitmap(w,h,Bitmap.Config.ARGB_8888)
    val canvas=android.graphics.Canvas(bitmap)
    val (x,y)=sheet.center.project()
    val f=(scale/1e6).toFloat()
    val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin=Paint.Join.ROUND; strokeCap=Paint.Cap.ROUND }
    canvas.save()
    canvas.translate(w/2f+((x-cx)*scale).toFloat(),h/2f+((y-cy)*scale).toFloat())
    canvas.scale(f,f)
    val active = currentCoroutineContext()
    fun layer(i:Int,color:Long,width:Float=0f) {
        active.ensureActive()
        paint.color=(if(!dark)color else when(i){
            1,3 -> 0xff245378
            2 -> 0xff234941
            4 -> 0xff314356
            5 -> 0xff43576b
            6 -> if(width>4)0xff796e58 else 0xff574f43
            else -> 0xff60758c
        }).toInt()
        paint.style=if(width==0f)Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth=width*density/f
        canvas.drawPath(sheet.paths[i],paint)
    }
    layer(2,0xffc7efc2)
    layer(1,0xffc0ecff)
    layer(3,0xffbde6fb,1.6f)
    val detail=(scale/density/2.1e6).toFloat().coerceIn(.44f,1.6f)
    if(scale/density>1.6e6)layer(4,0xffffffff,1.75f*detail)
    layer(5,0xffffffff,3.0f*detail)
    layer(6,0xffd9e5ef,5.4f*detail)
    layer(6,0xffe8f0ff,4.4f*detail)
    layer(7,0xffc9cfd4,.90f)
    canvas.restore()
    paint.textSize=density*11f
    paint.textAlign=Paint.Align.CENTER
    val placed=mutableListOf<RectF>()
    val reserve = pins.mapNotNull { (u,v) ->
        val px = w/2f + ((u-cx)*scale).toFloat()
        val py = h/2f + ((v-cy)*scale).toFloat()
        if (px !in -100*density..w+100*density || py !in -60*density..h+60*density) null
        else RectF(px-40*density,py-17*density,px+40*density,py+35*density)
    }
    for(site in sheet.labels) {
        if (site.name in names) continue
        if(placed.size>=42)break
        if(scale/density<1.2e6 && site.kind !in setOf("town","suburb","city","quarter","village"))continue
        val (u,v)=site.point.project()
        val px=w/2f+((u-cx)*scale).toFloat()
        val py=h/2f+((v-cy)*scale).toFloat()
        if(px<0 || py<0 || px>w || py>h)continue
        val span=paint.measureText(site.name)/2+12*density
        val r=RectF(px-span,py-18*density,px+span,py+10*density)
        if(placed.any{RectF.intersects(it,r)} || reserve.any{RectF.intersects(it,r)})continue
        placed.add(r)
        paint.style=Paint.Style.STROKE
        paint.strokeWidth=3*density
        paint.color=if(dark)0xff16283a.toInt() else Color.WHITE
        canvas.drawText(site.name,px,py,paint)
        paint.style=Paint.Style.FILL
        paint.color=if(dark)0xffc1d2e1.toInt() else if(site.kind=="park")0xff659465.toInt() else 0xff8a939d.toInt()
        canvas.drawText(site.name,px,py,paint)
    }
    active.ensureActive()
    if (!bitmap.hasMapInk(1.2f)) {
        bitmap.recycle()
        return null
    }
    return Frame(cx,cy,scale,bitmap,ratio)
}

/** Rasterise a single shared entry preview, with a four MiB pixel budget.
 * This runs only for a settled day whose ordinary map is almost hidden. */
internal suspend fun prepareCityPreview(
    view: MapViewport, sheet: CitySheet, style: MapStyle, pins: List<MapXY>, names: Set<String>,
): MapBackdrop? {
    val d = min(style.density, sqrt(1_048_576f / (view.width * view.height)))
    val width = (view.width * d).roundToInt().coerceAtLeast(1)
    val height = (view.height * d).roundToInt().coerceAtLeast(1)
    val raster = render(sheet, width, height, d, view.camera.x, view.camera.y, view.scale * d,
        style.dark, pins, names, d / style.density) ?: return null
    val area = MapCoverage(raster.x, raster.y, raster.scale, width, height, view.scale * style.density)
    return MapBackdrop(area, style, raster.bmp)
}

@Composable internal fun cityLayer(sheet:CitySheet,w:Float,h:Float,density:Float,x:Double,y:Double,scale:Double,
    pins:List<MapXY> = emptyList(), names:Set<String> = emptySet(),
    memory:MapBackdropStore? = null, visiblePixels:Float = h, sweep:MapViewport? = null): Boolean {
    // While moving, reuse the last rendered viewport with its actual projection.
    val dark=C.surface.luminance()<.45f
    return key(sheet,dark,density){
        val style = remember(sheet, dark, density, pins, names) {
            MapStyle(sheet.center, density, dark, pins.hashCode(), names.hashCode())
        }
        var restored by remember { mutableStateOf(memory?.best(style, x, y, scale, w, h, visiblePixels)) }
        var frame by remember{mutableStateOf<Frame?>(null)}
        val old = frame ?: restored?.let { cached ->
            val a = cached.area
            Frame(a.x, a.y, a.scale, cached.bitmap, (a.scale / a.screenScale).toFloat())
        }
        val renderedFor = remember { mutableStateOf<MapStyle?>(restored?.style) }
        // A steady target during a known camera animation means only one
        // background job. The displayed position still follows every frame.
        val rx = sweep?.camera?.x ?: x
        val ry = sweep?.camera?.y ?: y
        val rw = sweep?.let { it.width * density } ?: w
        val rh = sweep?.let { it.height * density } ?: h
        val covered = old != null && renderedFor.value == style && abs(scale / old.screenScale - 1) < .06 &&
            abs(worldDelta(rx - old.x)) * scale + rw / 2 < old.bmp.width * scale / old.scale / 2 &&
            abs(ry - old.y) * scale + rh / 2 < old.bmp.height * scale / old.scale / 2
        val quick = !dark && scale <= 1_120_000.0 && renderedFor.value == null
        val base = if (quick) {
            val thumb by produceState<Bitmap?>(null, sheet) {
                value = withContext(mapRasterDispatcher) { sheet.overview }
            }
            thumb?.let {
                val (cx,cy)=sheet.center.project()
                Frame(cx,cy,560000.0,it)
            }
        } else null
        if (!covered) LaunchedEffect(rx,ry,rw,rh,scale,pins,names){
            if (sweep == null && (frame != null ||
                    (restored?.area?.score(x,y,scale,w,h,visiblePixels) ?: 0.0) >= .5)) delay(72)
            frame=withContext(mapRasterDispatcher){
                val ratio = rasterRatio(rw*1.2f,rh*1.2f,2304f)
                render(sheet, (rw*1.2f*ratio).toInt().coerceAtLeast(1), (rh*1.2f*ratio).toInt().coerceAtLeast(1),
                    density*ratio, rx, ry, scale*ratio, dark, pins, names, ratio)
            }
            frame?.let {
                val area = MapCoverage(it.x, it.y, it.scale, it.bmp.width, it.bmp.height, it.screenScale)
                memory?.put(MapBackdrop(area, style, it.bmp))
            }
            restored = null
            renderedFor.value = style
        }
        // The current frame may only cover the small region above a raised
        // drawer. Recheck the prepared day image as more of the map is exposed.
        fun score(area: MapCoverage) = area.score(x, y, scale, w, h, visiblePixels)
        val oldQuality = old?.let {
            score(MapCoverage(it.x, it.y, it.scale, it.bmp.width, it.bmp.height, it.screenScale))
        } ?: 0.0
        val warmed = if (covered || oldQuality >= .98) null else
            memory?.best(style, x, y, scale, w, h, visiblePixels)?.takeIf { score(it.area) > oldQuality + .02 }
        val showing = warmed?.let {
            val a = it.area
            Frame(a.x, a.y, a.scale, it.bitmap, (a.scale / a.screenScale).toFloat())
        } ?: old?.takeIf { oldQuality > 0 } ?: base
        val regional = if (!quick && showing == null && scale > 0 && density > 0) {
            // The national sheet can be available before the more detailed local
            // paths. It remains aligned while a new, sharp viewport is rasterised.
            val zoom = log2(scale / density / 256).toFloat()
            val view = MapViewport(MapCamera(x, y, zoom), w / density, h / density, h / density)
            regionalLayer(view, dark, pins, names, memory, sweep)
        } else false
        showing?.let{v->
            val img=remember(v){v.bmp.asImageBitmap()}
            Canvas(Modifier.fillMaxSize().testTag(if (v == base) "city-preview" else "city-atlas")){
                val dw=(img.width*scale/v.scale).roundToInt().coerceAtLeast(1)
                val dh=(img.height*scale/v.scale).roundToInt().coerceAtLeast(1)
                drawImage(img,dstOffset=IntOffset(((w-dw)/2+worldDelta(v.x-x)*scale).roundToInt(),((h-dh)/2+(v.y-y)*scale).roundToInt()),dstSize=IntSize(dw,dh))
            }
        }
        showing != null || regional
    }
}

// Regional paths can have hundreds of thousands of vertices. Rasterise an
// overscan margin off the UI thread. The live camera still projects every pin.
@Composable
internal fun ProvinceLayer(paths:List<Path>, w:Float, h:Float, density:Float, x:Double, y:Double, scale:Double) {
    val dark=C.surface.luminance()<.45f
    var frame by remember(paths,dark,density){mutableStateOf<Frame?>(null)}
    val old=frame
    val covered=old!=null && abs(scale/old.screenScale-1)<.08 &&
        (abs(x-old.x)*scale+w/2)<old.bmp.width*scale/old.scale/2 &&
        (abs(y-old.y)*scale+h/2)<old.bmp.height*scale/old.scale/2
    if(!covered && w>0 && h>0){
        LaunchedEffect(paths,dark,x,y,scale,w,h){
            delay(if (old != null) 85 else 34)
            frame=withContext(mapRasterDispatcher){
                val ratio = rasterRatio(w*1.45f,h*1.45f,2304f)
                val width=(w*1.45f*ratio).toInt().coerceAtLeast(1)
                val height=(h*1.45f*ratio).toInt().coerceAtLeast(1)
                val bmp=createBitmap(width,height,Bitmap.Config.ARGB_8888)
                val canvas=Canvas(bmp)
                val factor=(scale*ratio/100000).toFloat()
                canvas.translate(width/2f+((.805f.toDouble()-x)*scale*ratio).toFloat(),height/2f+((.445f.toDouble()-y)*scale*ratio).toFloat())
                canvas.scale(factor,factor)
                val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE}
                val colors=if(dark)longArrayOf(0xff306586,0xff415675,0xff736953) else longArrayOf(0xff9ddaf4,0xffbbc7d0,0xffdae6f3)
                paths.forEachIndexed{i,path->
                    ensureActive()
                    paint.color=colors[i].toInt()
                    paint.strokeWidth=(if(i==0)1.5f else .68f)*density*ratio/factor
                    canvas.drawPath(path,paint)
                }
                Frame(x,y,scale*ratio,bmp,ratio)
            }
        }
    }
    Canvas(Modifier.fillMaxSize()){
        frame?.let{v->
            val dw=(v.bmp.width*scale/v.scale).roundToInt().coerceAtLeast(1)
            val dh=(v.bmp.height*scale/v.scale).roundToInt().coerceAtLeast(1)
            drawImage(v.bmp.asImageBitmap(),dstOffset=IntOffset(((w-dw)/2+(v.x-x)*scale).roundToInt(),((h-dh)/2+(v.y-y)*scale).roundToInt()),dstSize=IntSize(dw,dh))
        }
    }
}

/** Global physical context for long journeys, including when offline.
 * Natural Earth 1:50m coastline, inland water and rivers. Never used to locate stops. */
private object PhysicalMap {
    private val loading = Mutex()
    private var features: List<Path>? = null

    suspend fun read(context: android.content.Context): List<Path> = loading.withLock {
        features?.let { return@withLock it }
        val input = context.assets.open("earth61.pack")
        DataInputStream(GZIPInputStream(input).buffered()).use { data ->
            check(data.readInt() == 0x45413631)
            fun variable(): Int {
                var result = 0
                for (n in 0..28 step 7) {
                    val b = data.readUnsignedByte()
                    result = result or ((b and 127) shl n)
                    if (b < 128) return result
                }
                throw java.io.IOException("Invalid overview tile")
            }
            fun signed(): Int {
                val v = variable()
                return (v ushr 1) xor -(v and 1)
            }
            val result = List(3) { kind ->
                val shape = Path()
                repeat(variable()) {
                    var x = 0
                    var y = 0
                    repeat(variable()) { i ->
                        x += signed()
                        y += signed()
                        if (i == 0) shape.moveTo(x.toFloat(), y.toFloat()) else shape.lineTo(x.toFloat(), y.toFloat())
                    }
                    if (kind != 2) shape.close()
                }
                shape
            }
            if (data.read() != -1) throw java.io.IOException("Unexpected overview data")
            result.also { features = it }
        }
    }
}

/** Draw one physical frame off the UI thread. A four MiB pixel budget allows
 * the camera to retain a previous view while waiting for the precise map. */
internal suspend fun prepareEarthPreview(
    context: android.content.Context, view: MapViewport, style: MapStyle,
): MapBackdrop? {
    val density = style.density
    val dark = style.dark
    val camera = view.camera
    val scale = view.scale * density
    val w = view.width * density
    val h = view.height * density
    if (w <= 0 || h <= 0) return null
    val paths = try { PhysicalMap.read(context) } catch (_: java.io.IOException) { return null }
    val ratio = min(1f, sqrt(1_048_576f / (w * h)) / 1.26f)
    val width = (w * 1.26f * ratio).roundToInt().coerceAtLeast(1)
    val height = (h * 1.26f * ratio).roundToInt().coerceAtLeast(1)
    val actual = scale * ratio
    val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val water = if (dark) 0xff214564.toInt() else 0xffc0ecff.toInt()
    val land = if (dark) 0xff1b2937.toInt() else 0xfff6f6f6.toInt()
    canvas.drawColor(water)
    val step = (actual / 1_000_000).toFloat()
    val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.1f * density * ratio / step }
    val west = floor(camera.x - width / actual / 2).toInt()
    val east = floor(camera.x + width / actual / 2).toInt()
    for (tile in west..east) {
        canvas.withTranslation((width / 2 + (tile - camera.x) * actual).toFloat(),
            (height / 2 - camera.y * actual).toFloat()) {
            canvas.scale(step, step)
            for ((i, path) in paths.withIndex()) {
                currentCoroutineContext().ensureActive()
                brush.color = if (i == 0) land else water
                brush.style = if (i == 2) Paint.Style.STROKE else Paint.Style.FILL
                canvas.drawPath(path, brush)
            }
        }
    }
    return MapBackdrop(MapCoverage(camera.x,camera.y,actual,width,height,scale), style, bitmap)
}

@Composable internal fun EarthLayer(
    view: MapViewport, density: Float, dark: Boolean, memory: MapBackdropStore? = null,
    sweep: MapViewport? = null,
) {
    val context = LocalContext.current.applicationContext
    val camera = view.camera
    val scale = view.scale * density
    val w = view.width * density
    val h = view.height * density
    val style = remember(dark, density) { MapStyle(null, density, dark, 0, 0, physical = true) }
    fun cached(v: MapViewport) = memory?.best(style, v.camera.x, v.camera.y, v.scale * density,
        v.width * density, v.height * density, v.visible * density)
    var frame by remember(context,style) { mutableStateOf(cached(view)) }
    val latest by rememberUpdatedState(sweep ?: view)
    val stableSweep by rememberUpdatedState(sweep != null)
    // Drawer motion can produce 60 cameras a second. Cancelling the renderer
    // on every frame used to leave a white map for the entire gesture.
    LaunchedEffect(context,style) {
        snapshotFlow { latest }.conflate().collect { next ->
            val s = next.scale * density
            fun quality(area: MapCoverage?) = area?.score(next.camera.x, next.camera.y, s,
                next.width*density, next.height*density, next.visible*density) ?: 0.0
            val current = quality(frame?.area)
            if (current >= 2.0) return@collect
            val preview = cached(next)
            if (quality(preview?.area) > current) frame = preview
            if (quality(frame?.area) >= 2.0) return@collect
            // Do not spend time rerendering small movements mid-drag.
            if (!stableSweep && quality(frame?.area) > .42) {
                delay(72)
                if (latest != next) return@collect
            }
            withContext(mapRasterDispatcher) { prepareEarthPreview(context, next, style) }?.let {
                frame = it
                if (latest == next) memory?.put(it)
            }
        }
    }
    val coverage = frame?.area?.score(camera.x,camera.y,scale,w,h,view.visible * density) ?: 0.0
    val tag = when {
        frame == null -> "physical-map-loading"
        coverage >= 2 -> "physical-map"
        else -> "physical-map-preview"
    }
    Canvas(Modifier.fillMaxSize().testTag(tag)) {
        val result = frame ?: return@Canvas
        val v = result.area
        val ratio = scale / v.scale
        if (scale / v.screenScale !in .28..3.8) return@Canvas
        val dw = (v.width * ratio).roundToInt().coerceAtLeast(1)
        val dh = (v.height * ratio).roundToInt().coerceAtLeast(1)
        drawImage(result.bitmap.asImageBitmap(), dstOffset = IntOffset(
            ((w - dw) / 2 + worldDelta(v.x - camera.x) * scale).roundToInt(),
            ((h - dh) / 2 + (v.y - camera.y) * scale).roundToInt()), dstSize = IntSize(dw, dh))
    }
}
