package com.example.tripexecutor.provider

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.platform.SecureKeyStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject

data class GeoPoint(val latitude: Double, val longitude: Double)
data class PlaceResult(val id: String, val name: String, val address: String?, val point: GeoPoint?)
data class RouteResult(val points: List<GeoPoint>, val durationMinutes: Int, val distanceMeters: Int, val cached: Boolean)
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
    private val json = Json { ignoreUnknownKeys = true }
    override suspend fun searchPlace(query: String, city: String?) = runCatching {
        require(query.isNotBlank()) { "搜索词不能为空" }; val root = request("place/text", mapOf("keywords" to query, "city" to city.orEmpty(), "offset" to "20")); root["pois"]!!.jsonArray.map { element -> val poi = element.jsonObject; PlaceResult(poi.text("id") ?: poi.text("name").orEmpty(), poi.text("name").orEmpty(), poi.text("address"), poi.text("location")?.toPoint()) }
    }
    override suspend fun geocode(address: String) = runCatching { val root = request("geocode/geo", mapOf("address" to address)); root["geocodes"]!!.jsonArray.first().jsonObject.text("location")!!.toPoint() }
    override suspend fun reverseGeocode(point: GeoPoint) = runCatching { request("geocode/regeo", mapOf("location" to "${point.longitude},${point.latitude}"))["regeocode"]!!.jsonObject.text("formatted_address") ?: error("高德未返回地址") }
    override suspend fun getRoute(points: List<GeoPoint>) = runCatching {
        require(points.size >= 2) { "路线至少需要两个坐标" }; var seconds = 0; var meters = 0; val path = mutableListOf(points.first())
        points.zipWithNext().forEach { (from, to) -> val route = walking(from, to); seconds += route.first; meters += route.second; path += route.third }
        RouteResult(path, kotlin.math.ceil(seconds / 60.0).toInt().coerceAtLeast(1), meters, false)
    }
    override suspend fun estimateTravelTime(from: GeoPoint, to: GeoPoint) = runCatching { (walking(from, to).first / 60.0).toInt().coerceAtLeast(1) }
    override fun markers(items: List<ItemEntity>) = items.mapNotNull { item ->
        val lat = item.latitude ?: return@mapNotNull null; val lng = item.longitude ?: return@mapNotNull null
        MapMarker(item.id, item.title, GeoPoint(lat, lng), item.status.name)
    }
    fun openSearch(item: ItemEntity) {
        val uri = if (item.latitude != null && item.longitude != null) "androidamap://viewMap?sourceApplication=TripExecutor&poiname=${Uri.encode(item.title)}&lat=${item.latitude}&lon=${item.longitude}&dev=0"
        else "androidamap://keywordNavi?sourceApplication=TripExecutor&keyword=${Uri.encode(item.address ?: item.title)}&style=2"
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private suspend fun walking(from: GeoPoint, to: GeoPoint): Triple<Int, Int, List<GeoPoint>> {
        val root = request("direction/walking", mapOf("origin" to "${from.longitude},${from.latitude}", "destination" to "${to.longitude},${to.latitude}")); val path = root["route"]!!.jsonObject["paths"]!!.jsonArray.first().jsonObject
        val points = path["steps"]!!.jsonArray.flatMap { it.jsonObject.text("polyline").orEmpty().split(';').mapNotNull { value -> value.toPointOrNull() } }
        return Triple(path.text("duration")?.toIntOrNull() ?: error("缺少路线数据"), path.text("distance")?.toIntOrNull() ?: error("缺少路线数据"), points + to)
    }
    private suspend fun request(path: String, params: Map<String, String>): JsonObject = withContext(Dispatchers.IO) {
        val key = keys.get("AMAP") ?: error("尚未配置高德 Web Service Key；离线仍可显示已存坐标并跳转导航")
        val query = (params + ("key" to key)).filterValues { it.isNotBlank() }.entries.joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8") }=${URLEncoder.encode(it.value, "UTF-8")}" }
        val connection = URL("https://restapi.amap.com/v3/$path?$query").openConnection() as HttpURLConnection
        connection.instanceFollowRedirects=false; connection.connectTimeout = 12_000; connection.readTimeout = 20_000
        val code = connection.responseCode; val body = (if (code in 200..299) connection.inputStream else connection.errorStream).bufferedReader().use { it.readText() }
        if (code !in 200..299) error("高德服务 HTTP $code")
        val root = json.parseToJsonElement(body).jsonObject; if (root.text("status") != "1") error(root.text("info") ?: "高德服务请求失败"); root
    }
    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "[]" }
    private fun String.toPoint(): GeoPoint = split(',').let { GeoPoint(it[1].toDouble(), it[0].toDouble()) }
    private fun String.toPointOrNull(): GeoPoint? = runCatching { toPoint() }.getOrNull()
    private fun straightDistance(a: GeoPoint, b: GeoPoint): Double { val dx = a.latitude - b.latitude; val dy = a.longitude - b.longitude; return Math.sqrt(dx * dx + dy * dy) * 111_000 }
}

class StoredCoordinatesMapProvider @Inject constructor() : MapProvider {
    override val id = "stored"
    override suspend fun searchPlace(query: String, city: String?) = Result.failure<List<PlaceResult>>(unsupported())
    override suspend fun geocode(address: String) = Result.failure<GeoPoint>(unsupported())
    override suspend fun reverseGeocode(point: GeoPoint) = Result.failure<String>(unsupported())
    override suspend fun getRoute(points: List<GeoPoint>) = Result.failure<RouteResult>(unsupported())
    override suspend fun estimateTravelTime(from: GeoPoint, to: GeoPoint) = Result.failure<Int>(unsupported())
    override fun markers(items: List<ItemEntity>) = items.mapNotNull { i -> if (i.latitude != null && i.longitude != null) MapMarker(i.id, i.title, GeoPoint(i.latitude, i.longitude), i.status.name) else null }
    private fun unsupported() = IllegalStateException("离线模式只展示已保存坐标")
}
