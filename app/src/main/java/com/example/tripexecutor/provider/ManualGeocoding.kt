package com.example.tripexecutor.provider

import kotlinx.serialization.json.*

/** Carry the source on the candidate itself, all the way to the editor.
 * A failed or cancelled query can never reinterpret an earlier point. */
enum class MapSearchSource(val label: String, val datum: String) {
    OSM("OpenStreetMap", "WGS84"),
    AMAP("高德地图", "GCJ-02"),
    ALONG("沿途地点", "WGS84"),
}

data class PlaceResult(
    val id: String, val name: String, val address: String?, val point: GeoPoint, val source: MapSearchSource,
    val attribution: String? = null,
) {
    init {
        require(id.isNotBlank() && name.isNotBlank() && point.canPlot())
    }
    val datum get() = source.datum
}

internal fun JsonObject.mapValue(key: String) =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeUnless { it.isBlank() || it == "[]" }

internal fun String.amapPoint(): GeoPoint? {
    val split = split(',')
    if (split.size != 2) return null
    val lon = split[0].trim().toDoubleOrNull() ?: return null
    val lat = split[1].trim().toDoubleOrNull() ?: return null
    return GeoPoint(lat, lon).takeIf { it.canPlot() }
}

internal fun amapPlaces(root: JsonObject): List<PlaceResult> {
    val rows = root["pois"] as? JsonArray ?: error("地点列表格式异常")
    return rows.mapNotNull { element ->
        val poi = element as? JsonObject ?: return@mapNotNull null
        val name = poi.mapValue("name") ?: return@mapNotNull null
        val point = poi.mapValue("location")?.amapPoint() ?: return@mapNotNull null
        val address = listOf("pname", "cityname", "adname", "address")
            .mapNotNull(poi::mapValue).distinct().joinToString(" · ").ifBlank { null }
        PlaceResult(poi.mapValue("id") ?: name, name, address, point, MapSearchSource.AMAP)
    }.distinctBy { it.id to it.point }
}

internal fun osmPlaces(bytes: ByteArray): List<PlaceResult> =
    Json.parseToJsonElement(bytes.decodeToString()).jsonArray.mapNotNull { element ->
        val p = element as? JsonObject ?: return@mapNotNull null
        val point = GeoPoint(p.mapValue("lat")?.toDoubleOrNull() ?: return@mapNotNull null,
            p.mapValue("lon")?.toDoubleOrNull() ?: return@mapNotNull null)
        if (!point.canPlot()) return@mapNotNull null
        val id = p.mapValue("place_id") ?: return@mapNotNull null
        val address = p.mapValue("display_name")
        val name = p.mapValue("name")
            ?: address?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        PlaceResult(id, name, address, point, MapSearchSource.OSM)
    }.distinctBy { it.id to it.point }


internal data class AMapWalk(val seconds: Int, val metres: Int, val points: List<GeoPoint>)

/** Use only service geometry in a verified route. Reject broken steps or
 * disconnected legs rather than drawing a connector to the requested pin. */
internal fun parseAmapWalk(root: JsonObject, from: GeoPoint, to: GeoPoint): AMapWalk {
    val path = root.getValue("route").jsonObject.getValue("paths").jsonArray.first().jsonObject
    val metres = requireNotNull(path.mapValue("distance")?.toIntOrNull()?.takeIf { it > 0 })
    val seconds = requireNotNull(path.mapValue("duration")?.toIntOrNull()?.takeIf { it > 0 })
    val points = mutableListOf<GeoPoint>()
    for (step in path.getValue("steps").jsonArray) {
        val raw = requireNotNull(step.jsonObject.mapValue("polyline"))
        val line = raw.trimEnd(';').split(';').map { requireNotNull(it.amapPoint()) }
        if (points.isNotEmpty()) require(points.last() == line.first())
        for (p in line) if (points.lastOrNull() != p) points += p
    }
    require(points.size >= 2)
    val start = from.distanceTo(points.first())
    val finish = to.distanceTo(points.last())
    val length = points.zipWithNext { a, b -> a.distanceTo(b) }.sum()
    require(start <= 60 && finish <= 60 && start + finish <= maxOf(15.0, from.distanceTo(to) * .45))
    require(length > 0.0 && metres + 5 >= length * .975)
    return AMapWalk(seconds, metres, points)
}
