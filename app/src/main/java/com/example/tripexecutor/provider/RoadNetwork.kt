package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.cloudAreaMarker
import com.example.tripexecutor.domain.str
import kotlinx.serialization.json.*
import kotlin.math.*

internal data class RoadKey(val from: GeoPoint, val to: GeoPoint, val mode: String, val receipt: String? = null) {
    fun url(): String {
        require(receipt == null)
        val profile = when (mode) {
            "步行" -> "foot"
            "骑行" -> "bike"
            "驾车" -> "car"
            else -> error("请选择步行、骑行或驾车")
        }
        require(from.canPlot() && to.canPlot() && from != to)
        // Keep the full street geometry for ordinary transfers. On long
        // intercity requests, use the service overview to bound payload size.
        val shape = if (from.distanceTo(to) <= 160_000) "full" else "simplified"
        return "https://routing.openstreetmap.de/routed-$profile/route/v1/driving/" +
            "${from.longitude},${from.latitude};${to.longitude},${to.latitude}" +
            "?overview=$shape&geometries=geojson"
    }
}

internal fun GeoPoint.canPlot() = latitude in -85.0..85.0 && longitude in -180.0..180.0

internal fun GeoPoint.distanceTo(other: GeoPoint): Double {
    val a = sin(Math.toRadians(other.latitude - latitude) / 2).pow(2) +
        cos(Math.toRadians(latitude)) * cos(Math.toRadians(other.latitude)) *
        sin(Math.toRadians(other.longitude - longitude) / 2).pow(2)
    return 12_742_000 * asin(sqrt(a.coerceIn(0.0, 1.0)))
}

/** Resolve the arrival instruction before loading maps or subscribing to a
 * road. A timetable or a user-supplied duration has no implicit profile. */
internal enum class ArrivalRoad(val mode: String?) {
    AUTOMATIC(null), WALK("步行"), CYCLE("骑行"), DRIVE("驾车"),
}

internal fun ItemEntity.arrivalRoad(): ArrivalRoad? {
    val arrival = sourceType?.substringAfter("｜抵达", "")?.trim().orEmpty()
    return when (arrival.substringBefore(' ')) {
        "步行" -> ArrivalRoad.WALK
        "骑行" -> ArrivalRoad.CYCLE
        // A shared car profile supplies only the in-vehicle estimate.
        "驾车", "打车" -> ArrivalRoad.DRIVE
        "" -> if (approach != null || type == ItemType.TRANSIT || type == ItemType.TRANSPORT)
            null else ArrivalRoad.AUTOMATIC
        else -> null
    }
}

internal fun roadKey(from: ItemEntity, to: ItemEntity, a: GeoPoint?, b: GeoPoint?): RoadKey? {
    if (from.tripId != to.tripId || from.dayId == null || from.dayId != to.dayId || from.id == to.id ||
        a == null || b == null || !a.canPlot() || !b.canPlot() || a == b) return null
    val profile = to.arrivalRoad() ?: return null
    val mode = profile.mode ?: run {
        val distance = a.distanceTo(b)
        if (distance > 45_000) return null
        if (distance <= 1_600) "步行" else "驾车"
    }
    return RoadKey(a, b, mode)
}

/** A district, hiking area or named street is useful context but never a
 * precise entrance. A confirmed user-selected gate can supersede it. */
internal suspend fun ItemEntity.isAreaMarker(context: Context, cityHint: String?, sheets: List<CitySheet> = emptyList()): Boolean {
    if (latitude != null || longitude != null) return cloudAreaMarker()
    val choice = PublicData.choice(context, this, cityHint)
    if (choice != null) return choice.kind in streetKinds || choice.role in setOf(PlaceRole.AREA, PlaceRole.STREET, PlaceRole.PEAK)
    val town = city?.ifBlank { null } ?: cityHint
    val local = CityAtlas.match(town, dropoff ?: title, sheets, type = type, aliases = localAliases())
    if (local.chosen?.kind?.let { it in streetKinds } == true || local.issue == PlaceIssue.REGION) return true
    if (type == ItemType.SIGHTSEEING || type == ItemType.ACTIVITY) {
        // An OSM tourism label or Wikidata centroid can describe the whole
        // pedestrian street. It cannot justify an automatic road query.
        val subject = landmark(town)?.point
        if (local.chosen != null || subject != null) {
            val key = (dropoff ?: title).cleanPlace()
            val exact = StreetIndex.named(context, key)
            if (exact.isNotEmpty() && StreetIndex.resolve(context, key, local, town, emptyList(),
                    landmark = subject, knownNames = exact) != null) return true
        }
    }
    // A verified geographic class can qualify an already mapped subject.
    // A nearby feature or a previous match for another ID cannot.
    val current = landmark(town)?.source ?: local.chosen?.id
    if (current == null && worldPoint(cityHint) != null) return false
    return PublicData.diagnostics(context, lookupKey(cityHint)).areaFor(current)
}

/** Only coordinates resolved from two eligible public landmarks. Never pass a
 * user-supplied location, private address, import, booking, title or notes. */
internal fun ItemEntity.automaticMapLookup(cityHint: String?): String? {
    if (tripId == "preview" || type != ItemType.SIGHTSEEING || sourceVisit != null ||
        latitude != null || longitude != null || boarding != null || dropoff != null || purchased == true) return null
    val origin = sourceType?.substringBefore('｜')?.trim()
    if (origin in setOf("手动落点", "导入", "HTML", "LOCAL") ||
        origin.isNullOrBlank() && !sourceText.isNullOrBlank()) return null
    return lookupKey(cityHint)
}

internal fun ItemEntity.eligibleForAutomaticRouting(cityHint: String?): Boolean =
    automaticMapLookup(cityHint) != null

internal class RoadEndpointMismatch(
    val fromOffset: Double, val toOffset: Double, val tolerance: Double,
) : IllegalArgumentException("路网点离地点过远，请先核对入口")

/** Never display a server-returned error string or an exception URL, which
 * could contain user-selected coordinates. */
internal fun routeFailureMessage(error: Exception): String = when (error) {
    is RoadEndpointMismatch -> {
        val far = listOfNotNull(
            if (error.fromOffset > error.tolerance) "路网起点偏离约 ${error.fromOffset.roundToInt()} 米" else null,
            if (error.toOffset > error.tolerance) "路网终点偏离约 ${error.toOffset.roundToInt()} 米" else null,
        ).joinToString("，")
        "$far。请改选附近的门或上下车点后重查。"
    }
    is java.net.SocketTimeoutException -> "路网查询超时，可稍后重试或在地图中查看。"
    is java.net.UnknownHostException, is java.net.ConnectException -> "暂时无法连接路网服务，请检查网络。"
    is java.io.IOException -> when (error.message) {
        "地图服务暂时限流", "地图服务 HTTP 429" -> "路网服务暂时限流，可稍后重试。"
        "地图服务 HTTP 400" -> "附近未查到可通行的路线，请核对出入口。"
        else -> "路网服务暂不可用，可稍后重试或在地图中查看。"
    }
    else -> "路网返回的路线未通过核对，请确认出入口或在地图中查看。"
}

/** Validate both the returned snap and geometry against the requested pair. */
internal fun parseOsrm(bytes: ByteArray, key: RoadKey, cached: Boolean, checkedAt: Long): RouteResult {
    val root = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
    require(root.str("code") == "Ok") { "未找到可通行的路线" }
    val waypoints = root.getValue("waypoints").jsonArray
    require(waypoints.size == 2)
    val offsets = waypoints.map { it.jsonObject.getValue("distance").jsonPrimitive.double }
    val tolerance = when (key.mode) {
        "步行" -> 60.0
        "骑行" -> 100.0
        else -> 180.0
    }
    require(offsets.all { it.isFinite() && it >= 0 })
    if (offsets.any { it > tolerance }) throw RoadEndpointMismatch(offsets[0], offsets[1], tolerance)
    val r = root.getValue("routes").jsonArray.first().jsonObject
    val geometry = r.getValue("geometry").jsonObject
    require(geometry.str("type") == "LineString")
    val points = geometry.getValue("coordinates").jsonArray.map { pair ->
        val data = pair.jsonArray
        GeoPoint(data[1].jsonPrimitive.double, data[0].jsonPrimitive.double).also { require(it.canPlot()) }
    }
    require(points.size >= 2)
    var drawnMetres = 0.0
    for (i in 1..points.lastIndex) drawnMetres += points[i - 1].distanceTo(points[i])
    require(drawnMetres > 0.0)
    val first = key.from.distanceTo(points.first())
    val last = key.to.distanceTo(points.last())
    val direct = key.from.distanceTo(key.to)
    require(first <= tolerance + 3 && last <= tolerance + 3 && first + last <= max(15.0, direct * .45) &&
        abs(first - offsets[0]) <= max(5.0, first * .1) && abs(last - offsets[1]) <= max(5.0, last * .1)) {
        "路网起终点与地点不符，请先核对入口"
    }
    val distance = r.getValue("distance").jsonPrimitive.double
    val seconds = r.getValue("duration").jsonPrimitive.double
    require(seconds in .1..31_536_000.0 && distance in 1.0..40_000_000.0 &&
        distance + 5 >= drawnMetres * .975)
    return RouteResult(points, ceil(seconds / 60).toInt(), distance.roundToInt(), cached, "OSRM", checkedAt,
        first.roundToInt(), last.roundToInt())
}
