package com.example.tripexecutor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.provider.*

internal data class MapArea(
    val id: String,
    val name: String,
    val breadcrumb: String,
    val point: GeoPoint,
    val level: Int,
    val zoom: Float,
    val gazetteer: Boolean = false,
) {
    private val full = (breadcrumb + name).filterNot { it.isWhitespace() || it == '·' }
    private val compact = full.filterNot { it in "省市区县" }
    fun rank(q: String): Int = when {
        q.isEmpty() -> level
        q == name || q == name.removeSuffix("市") -> 0
        name.startsWith(q) -> 1
        q in name -> 2
        q in full || q in compact -> 3
        else -> 4
    }
}

/** The area picker only moves the viewport. Looking at another city should
 * never reinterpret an itinerary's unresolved places or trigger research. */
internal fun mapAreas(
    areas: List<PlaceArea>,
    local: Map<String, GeoPoint>,
    cityCenter: (String) -> GeoPoint? = CityAtlas::center,
): List<MapArea> {
    val added = mutableSetOf<String>()
    return buildList {
        for (a in areas) {
            if (a.name.isBlank() || !a.center.canPlot()) continue
            val trail = listOf(a.province, a.city).distinct().filter { it.isNotBlank() && it != a.name }
            val label = trail.joinToString(" · ")
            val name = a.name.removeSuffix("市")
            val detailed = local[name]?.takeIf { it.metres(a.center) < 55_000 }
            if (detailed != null) added.add(name)
            // An OSM admin_centre can be the municipal offices, even in
            // another district. Prefer the city gazetteer for city-wide
            // views, while retaining the district's own centre at level 6.
            val corrected = a.centerSource.startsWith("g")
            val urban = if (!corrected && a.level <= 5 && a.name.endsWith("市")) cityCenter(name)?.takeIf {
                it.canPlot() && it.metres(a.center) < 55_000 &&
                    it.latitude in a.south..a.north && it.longitude in a.west..a.east
            } else null
            val province = a.level == 4 && !a.name.endsWith("市")
            val z = if (province) 7.4f else if (a.level >= 6) 13f else 12.4f
            add(MapArea(a.id, a.name, label, detailed ?: urban ?: a.center, a.level, z,
                gazetteer = detailed == null && (corrected || urban != null && urban != a.center)))
        }
        for ((name, point) in local) if (name !in added)
            add(MapArea("local/$name", name, "离线街道", point, 5, 12.6f))
    }
}

private val mapSpaces = Regex("""\s+""")

/** Use exact gazetteer names and aliases only. The trip-title interpreter is
 * intentionally broader and would turn a venue into a city result. */
internal fun mapAreaSearch(areas: List<MapArea>, query: String, indexed: Boolean): List<MapArea> {
    val raw = query.trim().replace(mapSpaces, " ")
    val q = raw.replace(" ", "")
    val matches = areas.mapNotNull { area -> area.rank(q).takeIf { q.isEmpty() || it < 4 }?.let { it to area } }
        .sortedWith(compareBy({ it.first }, { it.second.level }, { it.second.name }))
    val rows = matches.map { it.second }
    if (!indexed || q.length < 2 || matches.firstOrNull()?.first == 0) return rows
    val aliases = buildList {
        CityAtlas.localName(raw)?.let { add(it) }
        // GeoNames sometimes includes the municipal suffix in the official
        // English name. Keep that full name visible to avoid silent guesses.
        if (' ' in raw && raw.all { it.isLetter() || it == ' ' } && !raw.endsWith(" City", true)) {
            CityAtlas.localName(raw + " City")?.let { add(it) }
        }
    }
    for (name in aliases) {
        val center = CityAtlas.center(name)?.takeIf { it.canPlot() } ?: continue
        val local = areas.filter { it.rank(name) == 0 && it.point.metres(center) < 55_000 }
        if (local.isNotEmpty()) return (local + rows).distinctBy { it.id }
        return listOf(MapArea("world/" + name, name, "城市参考位置", center, 5, 11.8f, gazetteer = true)) + rows
    }
    return rows
}

@Composable
internal fun MapAreaPicker(indexed: Boolean, dismiss: () -> Unit, select: (MapArea) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val areas = remember(indexed) {
        val local = CityAtlas.options.mapNotNull { name -> CityAtlas.center(name)?.let { name to it } }.toMap()
        mapAreas(PlaceAreas.forMap(), local)
    }
    val found = remember(areas, query, indexed) { mapAreaSearch(areas, query, indexed) }
    AlertDialog(onDismissRequest = dismiss, title = { Head("选择地图区域") }, text = {
        Column {
            Field(query, "搜索城市、省份或区县") { query = it }
            if (found.isEmpty()) Caption(if (indexed) "未找到该区域，可以换个地名试试" else "正在加载区域")
            key(query) {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(found, key = { it.id }) { area ->
                        val subtitle = if (area.gazetteer) listOf(area.breadcrumb, "© GeoNames")
                            .filter(String::isNotBlank).joinToString(" · ") else area.breadcrumb
                        Menu(area.name, subtitle) { select(area) }
                    }
                }
            }
        }
    }, confirmButton = { Action("关闭", click = dismiss) })
}
