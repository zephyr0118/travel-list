package com.example.tripexecutor.provider

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.platform.SecureKeyStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.math.ceil
import kotlin.math.roundToInt
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject

data class GeoPoint(val latitude: Double, val longitude: Double)
data class RouteResult(
    val points: List<GeoPoint>,
    val durationMinutes: Int,
    val distanceMeters: Int,
    val cached: Boolean,
    val source: String = "OSRM",
    val checkedAt: Long = 0,
    val startOffset: Int = 0,
    val endOffset: Int = 0,
    val stairs: Boolean = false,
    val slopes: Boolean = false,
)
data class MapMarker(val id: String, val title: String, val point: GeoPoint, val state: String)

interface MapProvider {
    val id: String
    suspend fun searchPlace(query: String, city: String? = null): Result<List<PlaceResult>>
    suspend fun geocode(address: String): Result<GeoPoint>
    suspend fun reverseGeocode(point: GeoPoint): Result<String>
    suspend fun getRoute(points: List<GeoPoint>): Result<RouteResult>
    suspend fun estimateTravelTime(from: GeoPoint, to: GeoPoint): Result<Int>
    fun markers(items: List<ItemEntity>): List<MapMarker>
    fun polyline(route: RouteResult): List<GeoPoint> = route.points
}

class AMapProvider @Inject constructor(@ApplicationContext private val context: Context, private val keys: SecureKeyStore) : MapProvider {
    override val id = "amap"
    suspend fun base(center:GeoPoint,zoom:Int,width:Int,height:Int):android.graphics.Bitmap?=withContext(Dispatchers.IO) {
        runCatching {
            val token=keys.get("AMAP") ?: return@runCatching null
            require(center.latitude in -85.0..85.0 && center.longitude in -180.0..180.0)
            val point=String.format(java.util.Locale.US,"%.6f,%.6f",center.longitude,center.latitude)
            val url="https://restapi.amap.com/v3/staticmap?location=$point&zoom=$zoom&size=${width}*$height&key="+URLEncoder.encode(token,"UTF-8")
            val c=URL(url).openConnection() as javax.net.ssl.HttpsURLConnection
            try {
                c.instanceFollowRedirects=false;c.connectTimeout=4500;c.readTimeout=7000
                require(c.responseCode==200 && c.contentType.orEmpty().startsWith("image/"))
                val bytes=c.inputStream.use { input ->
                    val out=java.io.ByteArrayOutputStream()
                    val buf=ByteArray(8192)
                    while(true) {val n=input.read(buf);if(n<0)break;require(out.size()+n<=5_000_000);out.write(buf,0,n)}
                    out.toByteArray()
                }
                val info=android.graphics.BitmapFactory.Options().apply {inJustDecodeBounds=true}
                android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,info)
                require(info.outWidth==width && info.outHeight==height)
                android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size)
            } finally {c.disconnect()}
        }.getOrNull()
    }
    override suspend fun searchPlace(query: String, city: String?) = runCatching {
        require(query.isNotBlank()) { "搜索词不能为空" }
        amapPlaces(request("place/text", mapOf("keywords" to query.trim(), "city" to city.orEmpty().trim(), "offset" to "20")))
    }
    override suspend fun geocode(address: String) = runCatching {
        require(address.isNotBlank())
        val root = request("geocode/geo", mapOf("address" to address))
        root.getValue("geocodes").jsonArray.mapNotNull { it.jsonObject.mapValue("location")?.amapPoint() }
            .distinct().singleOrNull() ?: error("地址不唯一或缺少可用坐标")
    }
    override suspend fun reverseGeocode(point: GeoPoint) = runCatching {
        require(point.canPlot())
        val root = request("geocode/regeo", mapOf("location" to "${point.longitude},${point.latitude}"))
        root.getValue("regeocode").jsonObject.mapValue("formatted_address") ?: error("高德未返回地址")
    }
    override suspend fun getRoute(points: List<GeoPoint>) = runCatching {
        require(points.size >= 2) { "路线至少需要两个坐标" }
        val path = mutableListOf<GeoPoint>()
        var seconds = 0L
        var meters = 0L
        for (i in 1..points.lastIndex) {
            val route = walking(points[i - 1], points[i])
            if (path.isEmpty()) path.addAll(route.points)
            else {
                require(path.last() == route.points.first())
                path.addAll(route.points.drop(1))
            }
            seconds += route.seconds
            meters += route.metres
        }
        require(meters <= Int.MAX_VALUE && seconds <= Int.MAX_VALUE)
        RouteResult(path, ceil(seconds / 60.0).toInt(), meters.toInt(), false, "高德", System.currentTimeMillis(),
            points.first().distanceTo(path.first()).roundToInt(),points.last().distanceTo(path.last()).roundToInt())
    }
    override suspend fun estimateTravelTime(from: GeoPoint, to: GeoPoint) = runCatching {
        ceil(walking(from, to).seconds / 60.0).toInt()
    }
    override fun markers(items: List<ItemEntity>) = items.mapNotNull { item ->
        if (item.datum != "GCJ-02") return@mapNotNull null
        val lat = item.latitude ?: return@mapNotNull null; val lng = item.longitude ?: return@mapNotNull null
        if (lat !in -85.0..85.0 || lng !in -180.0..180.0) return@mapNotNull null
        MapMarker(item.id, item.title, GeoPoint(lat, lng), item.status.name)
    }
    fun openSearch(item: ItemEntity) {
        val uri = if (item.datum == "GCJ-02" && item.latitude != null && item.longitude != null) "androidamap://viewMap?sourceApplication=TripExecutor&poiname=${Uri.encode(item.title)}&lat=${item.latitude}&lon=${item.longitude}&dev=0"
        else "androidamap://keywordNavi?sourceApplication=TripExecutor&keyword=${Uri.encode(item.address ?: item.title)}&style=2"
        context.startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private suspend fun walking(from: GeoPoint, to: GeoPoint): AMapWalk = withContext(Dispatchers.IO) {
        require(from.canPlot() && to.canPlot() && from != to)
        val result = request("direction/walking", mapOf("origin" to "${from.longitude},${from.latitude}",
            "destination" to "${to.longitude},${to.latitude}"))
        parseAmapWalk(result,from,to)
    }
    private suspend fun request(path: String, params: Map<String, String>): JsonObject = withContext(Dispatchers.IO) {
        val key = keys.get("AMAP") ?: error("尚未配置高德 Web Service Key；离线仍可显示已存坐标并跳转导航")
        val query = (params + ("key" to key)).filterValues { it.isNotBlank() }.entries.joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8") }=${URLEncoder.encode(it.value, "UTF-8")}" }
        val connection = URL("https://restapi.amap.com/v3/$path?$query").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12_000
            connection.readTimeout = 20_000
            val code = connection.responseCode
            if (code !in 200..299) error("高德服务 HTTP $code")
            val body = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val block = ByteArray(8192)
                while (true) {
                    val n = input.read(block)
                    if (n < 0) break
                    require(output.size() + n <= 4_000_000)
                    output.write(block, 0, n)
                }
                output.toString("UTF-8")
            }
            val root = Json.parseToJsonElement(body).jsonObject
            if (root.mapValue("status") != "1") error("高德服务请求失败")
            root
        } finally {
            connection.disconnect()
        }
    }
}

class StoredCoordinatesMapProvider @Inject constructor() : MapProvider {
    override val id = "stored"
    override suspend fun searchPlace(query: String, city: String?) = Result.failure<List<PlaceResult>>(unsupported())
    override suspend fun geocode(address: String) = Result.failure<GeoPoint>(unsupported())
    override suspend fun reverseGeocode(point: GeoPoint) = Result.failure<String>(unsupported())
    override suspend fun getRoute(points: List<GeoPoint>) = Result.failure<RouteResult>(unsupported())
    override suspend fun estimateTravelTime(from: GeoPoint, to: GeoPoint) = Result.failure<Int>(unsupported())
    override fun markers(items: List<ItemEntity>) = items.mapNotNull { i -> if (i.datum == "WGS84" && i.latitude != null && i.longitude != null && i.latitude in -85.0..85.0 && i.longitude in -180.0..180.0) MapMarker(i.id, i.title, GeoPoint(i.latitude, i.longitude), i.status.name) else null }
    private fun unsupported() = IllegalStateException("离线模式只展示已保存坐标")
}
