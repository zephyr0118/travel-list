package com.example.tripexecutor.ui

import android.content.Context
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalContext
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.project
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Geometry and labels have separate provenance. These seven paint layers
 * are for orientation only. Only a measured, validated walk can draw a route. */
internal class VisitLayer(val origin: MapXY, val groups: List<Path>, val vertices: Int)
private val referenceScale = mapScale(16f)

internal fun readVisitLayer(stream: InputStream): VisitLayer {
    DataInputStream(GZIPInputStream(stream.buffered()).buffered()).use { input ->
        require(input.readInt() == 0x564d5031)
        val bottom = input.readInt()
        val left = input.readInt()
        val top = input.readInt()
        val right = input.readInt()
        require(bottom in -85_000_000..85_000_000 && top - bottom in 1..500_000 &&
                left in -180_000_000..180_000_000 && right - left in 1..500_000)
        val origin = GeoPoint(top/1e6,left/1e6).project()
        val groups = List(7) { Path() }
        val count = input.readInt()
        require(count in 1..9000)
        var vertices = 0
        repeat(count) {
            val kind = input.readUnsignedByte()
            val size = input.readUnsignedShort()
            vertices += size
            require(kind in groups.indices && size in 2..4000 && vertices <= 200_000)
            val path = groups[kind]
            repeat(size) { i ->
                val y = input.readInt()
                val x = input.readInt()
                require(y in bottom..top && x in left..right)
                val pt = GeoPoint(y/1e6,x/1e6).project()
                val u = ((pt.first - origin.first)*referenceScale).toFloat()
                val v = ((pt.second - origin.second)*referenceScale).toFloat()
                if (i == 0) path.moveTo(u,v) else path.lineTo(u,v)
            }
            if (kind <= 2) path.close()
        }
        require(input.read() == -1)
        return VisitLayer(origin,groups,vertices)
    }
}

private object VisitLayers {
    private val lock = Mutex()
    private val names = Regex("[a-z]{1,40}")
    private val cache = object : LruCache<String,VisitLayer>(220_000) {
        override fun sizeOf(key: String, value: VisitLayer) = value.vertices.coerceAtLeast(20_000)
    }
    fun peek(key: String) = cache.get(key)
    suspend fun get(context: Context, key: String): VisitLayer? = lock.withLock {
        if (!names.matches(key)) return@withLock null
        peek(key) ?: withContext(Dispatchers.IO) {
            try {
                context.assets.open("visits/$key.vmp").use(::readVisitLayer).also { cache.put(key,it) }
            } catch (_: IOException) { null }
            catch (_: IllegalArgumentException) { null }
        }
    }
}

private val dayColors = listOf(Color(0xffdceedd),Color(0xffb3dff8),Color(0xffe0e2e6),Color(0xffa5d6f7),
    Color.White,Color.White,Color(0xffd6b298))
private val nightColors = listOf(Color(0xff27473e),Color(0xff234963),Color(0xff3a4551),Color(0xff2d5672),
    Color(0xff647485),Color(0xff697884),Color(0xffa2806b))

@Composable internal fun VisitBackground(
    asset: String?, view: MapViewport, night: Boolean, pins: List<MapXY>, labels: Set<String>,
) {
    if (asset == null) {
        regionalLayer(view,night,pins,labels)
        return
    }
    val context = LocalContext.current.applicationContext
    val layer by key(asset) {
        produceState(VisitLayers.peek(asset)) { value = VisitLayers.get(context,asset) }
    }
    val detail = layer
    if (detail == null) {
        regionalLayer(view,night,pins,labels)
        return
    }
    val palette = if (night) nightColors else dayColors
    Canvas(Modifier.fillMaxSize()) {
        val anchor = view.projected(detail.origin) * density
        val ratio = (view.scale/referenceScale).toFloat() * density
        val street = (view.camera.zoom-12f).coerceIn(1f,6f)
        translate(anchor.x,anchor.y) {
            scale(ratio,ratio,Offset.Zero) {
                detail.groups.forEachIndexed { kind, path ->
                    if (kind <= 2) drawPath(path,palette[kind])
                    else {
                        val width = when(kind) {
                            3 -> street*1.2f
                            4 -> street
                            5 -> street*.47f
                            else -> street*.36f
                        }
                        drawPath(path,palette[kind],style=Stroke(width*density/ratio,
                            cap=StrokeCap.Round,join=StrokeJoin.Round))
                    }
                }
            }
        }
    }
}
