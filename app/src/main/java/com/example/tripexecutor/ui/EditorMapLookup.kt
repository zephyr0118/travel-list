package com.example.tripexecutor.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private val locationFields = setOf("title", "address", "city", "boarding", "dropoff")
private val coordinateFields = setOf("latitude", "longitude", "datum")

internal fun PlaceResult.editorFields(): Map<String, String> = mapOf(
    "title" to name, "address" to address.orEmpty(),
    "latitude" to point.latitude.toString(), "longitude" to point.longitude.toString(), "datum" to datum,
)

/** A replacement location clears old coordinates in Plan. A newly selected
 * point must therefore commit as a complete triple, even when just the street
 * address or one ordinate changed. Editing the target invalidates the pick. */
internal fun Map<String,String>.withPickedPoint(values: Map<String,String>, picked: Boolean): Map<String,String> {
    if (!picked || keys.none { it in locationFields || it in coordinateFields }) return this
    return this + values.filterKeys { it in coordinateFields }
}

internal fun Map<String,String>.displayedDatum(initial: Map<String,String>, picked: Boolean): String {
    if (this["latitude"].isNullOrBlank() || this["longitude"].isNullOrBlank()) return ""
    if (!picked && locationFields.any { this[it].orEmpty() != initial[it].orEmpty() }) return ""
    return this["datum"].orEmpty()
}

internal fun MutableMap<String,String>.forgetPickedPoint(field: String): Boolean {
    if (field !in locationFields) return false
    coordinateFields.forEach { remove(it) }
    return true
}

/** Only explicit taps issue a request. Changing the inputs or leaving this
 * editor destroys the search scope and drops its in-flight results. */
@Composable
internal fun EditorMapLookup(
    title: String, city: String, address: String, datum: String,
    search: suspend (MapSearchSource, String, String) -> List<PlaceResult>,
    choose: (PlaceResult) -> Unit, clear: () -> Unit, cloud: Boolean = false,
) {
    key(title, city, address, cloud) {
        val scope = rememberCoroutineScope()
        var active by remember { mutableStateOf<MapSearchSource?>(null) }
        var results by remember { mutableStateOf(emptyList<PlaceResult>()) }
        var message by remember { mutableStateOf("") }
        val enabled = active == null && title.isNotBlank()
        fun query(source: MapSearchSource) {
            if (active != null || title.isBlank()) return
            active = source
            results = emptyList()
            message = ""
            scope.launch {
                try {
                    val items = search(source, title.trim(), city.trim())
                    ensureActive()
                    results = items.filter { it.source == source }
                    if (results.isEmpty()) message = "没有匹配地点，请核对名称和城市。"
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ensureActive()
                    message = when (source) {
                        MapSearchSource.AMAP -> "高德检索不可用，请检查网络和地图密钥。"
                        MapSearchSource.OSM -> "OpenStreetMap 检索暂不可用，请稍后重试。"
                        MapSearchSource.ALONG -> "沿途地点暂时查不到结果，可稍后重试或手动填写。"
                    }
                } finally {
                    active = null
                }
            }
        }
        val location = if (city.isBlank()) "地点名" else "地点名和城市（$city）"
        Caption("点击查询会将${location}发送给所选地图服务。请核对城市和分店。")
        if (cloud) {
            val allowed = publicEditorInput(title, city)
            Action(if (active == MapSearchSource.ALONG) "查找中…" else "用沿途查找地点",
                Icons.Rounded.Search, enabled = enabled && allowed) { query(MapSearchSource.ALONG) }
            Caption(if (allowed) "只向沿途发送公开地点名、城市和类别。沿途会按需查地图服务，不发送备注与门牌。"
                else "请先填写城市和公开地点名，去掉门牌、住址或联系方式。")
        }
        Action(if (active == MapSearchSource.OSM) "查找中…" else "用 OpenStreetMap 搜索",
            Icons.Rounded.Search, enabled = enabled) { query(MapSearchSource.OSM) }
        Caption("© OpenStreetMap contributors · Nominatim")
        Action(if (active == MapSearchSource.AMAP) "查找中…" else "用高德搜索地点",
            Icons.Rounded.Search, enabled = enabled) { query(MapSearchSource.AMAP) }
        if (message.isNotEmpty()) Caption(message)
        for (candidate in results) {
            val detail = listOfNotNull(candidate.attribution ?: candidate.source.label, candidate.address).joinToString(" · ")
            Menu(candidate.name, detail) {
                if (active == null && candidate in results) {
                    results = emptyList()
                    choose(candidate)
                }
            }
        }
        if (datum.isNotBlank()) {
            Caption(if (datum == "GCJ-02") "已选高德坐标，导航使用 GCJ-02。离线地图只显示 WGS84 坐标。"
                else "已选坐标 · $datum")
            Action("移除坐标", enabled = active == null) { results = emptyList(); clear() }
        }
    }
}
