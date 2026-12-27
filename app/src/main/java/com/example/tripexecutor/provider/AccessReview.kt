package com.example.tripexecutor.provider

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt

private val publicRef = Regex("[nwr][1-9][0-9]{0,12}")
private val publicEntity = Regex("Q[1-9][0-9]{0,11}")
private val publicLabel = Regex("""[\p{L}\p{N} ·・()（）-]{1,44}""")
private fun String.clearLabel() = publicLabel.matches(this) && isNotBlank() && count(Char::isDigit) < 5

private fun Site.accessKind(): String? = when (kind) {
    "metro" -> "地铁"
    "station", "halt" -> "铁路"
    "train_station" -> "站房"
    "terminal" -> if ("航站楼" in name) "航站楼" else "客运站"
    "ferry_terminal" -> "码头"
    "aerodrome" -> "机场"
    in streetKinds -> "街段"
    "neighbourhood", "quarter", "suburb" -> "片区"
    "attraction", "park", "garden", "museum", "national_park", "theme_park", "heritage",
    "nature_reserve", "memorial", "place_of_worship", "city_gate", "monument" -> "景点"
    else -> null
}

private fun Site.publicObject() = publicRef.matches(id) && name.clearLabel() &&
    (area.isEmpty() || area.clearLabel())

private fun Site.gateLabel(owner: Site, direction: Boolean): String? {
    if (parentId != owner.id || !publicObject()) return null
    if (kind == "subway_entrance" && owner.kind != "metro") return null
    val label = when (kind) {
        "subway_entrance" -> if (name.endsWith(" · 出入口")) {
            val code = name.removeSuffix(" · 出入口")
            code + if (code.all(Char::isDigit)) "号口" else "口"
        } else name
        "entrance", "visitor", "ticket", "gate" -> name
        "exit" -> if ("出口" in name) name else "$name 出口"
        else -> return null
    }
    val distance = point.metres(owner.point)
    if (distance !in 0.0..4000.0) return null
    if (!direction || distance < 15) return label
    val dx = (point.longitude - owner.point.longitude) * cos(Math.toRadians(owner.point.latitude))
    val sector = (atan2(point.latitude - owner.point.latitude, dx) * 4 / PI).roundToInt().mod(8)
    val bearing = listOf("东","东北","北","西北","西","西南","南","东南")[sector]
    return "$label（主体图点${bearing}侧）"
}

/** Only indexed public labels can appear in this text. A parent reference is
 * required for a door. Multiple records are not evidence of a transfer. */
internal fun accessFacts(subjects: List<Site>, doors: List<Site>): String? {
    val known = subjects.filter { it.publicObject() && it.accessKind() != null }.distinctBy { it.id }
    if (known.isEmpty()) return null
    val byOwner = doors.filter { it.parentId.isNotEmpty() }.distinctBy { it.id }.groupBy { it.parentId }
    val groups = known.filter { raw ->
        raw.area.isNotBlank() || known.none {
            it.area.isNotBlank() && it.name == raw.name && it.accessKind() == raw.accessKind()
        }
    }.groupBy { Triple(it.accessKind(), it.area, it.name) }
    var significant = false
    val descriptions = groups.mapNotNull { (key, sites) ->
        val (kind, area) = key
        val first = sites.first()
        val linked = sites.flatMap { site -> byOwner[site.id].orEmpty().mapNotNull { it.gateLabel(site, sites.size == 1) } }.distinct()
        if (kind == "站房" && linked.isEmpty() && groups.keys.any { it.first == "铁路" && it.second == area })
            return@mapNotNull null
        val label = if (kind in listOf("铁路", "地铁") && !first.name.endsWith("站") && first.name + "站" in first.aliases)
            first.name + "站" else first.name
        val scope = if (area.isBlank()) "" else "（$area）"
        val detail = when {
            kind == "街段" -> "，起止口待核"
            kind == "地铁" && sites.size > 1 -> {
                val q = first.entity
                val same = publicEntity.matches(q) && sites.all { it.entity == q && first.point.metres(it.point) < 1200 }
                if (same) "，多个图点关联同一站条目" else "，有多个同名图点"
            }
            else -> ""
        }
        if (detail.isNotEmpty() || linked.isNotEmpty()) significant = true
        val entries = if (linked.isEmpty()) "" else linked.take(2).joinToString("、", "，标有",
            if (linked.size > 2) "等" else "")
        "$kind $label$scope$detail$entries"
    }
    if (descriptions.isEmpty() || descriptions.size == 1 && !significant) return null
    return descriptions.take(4).joinToString("；", "OSM · ", "。仅供辨认，换乘与通行需另核。")
}

/** For the planner's background review only. The index has already been
 * populated by public place tools. No context, disk, network, or choice store. */
internal fun reviewAccess(city: String, title: String): String? {
    if (!CityAtlas.indexed.value || !city.clearLabel() || !title.clearLabel()) return null
    val town = CityAtlas.city(city) ?: return null
    if (town.adminStem().placeKey() != city.adminStem().placeKey()) return null
    val index = PoiCatalogue.names(town) ?: PoiCatalogue.ticketNames(town) ?: return null
    val target = title.placeKey()
    if (!target.usablePlace()) return null
    if (target.endsWith("口") && "站" in target) {
        val door = CityAtlas.namedPassengerStation(town, title, metro = true) ?: return null
        val owner = index[door.parentName.placeKey()]?.firstOrNull {
            it.id == door.parentId && it.kind == "metro"
        } ?: return null
        return accessFacts(listOf(owner), listOf(door))
    }
    val place = CityAtlas.match(town, title)
    val rail = CityAtlas.match(town, title, metroOnly = false)
    val metro = CityAtlas.match(town, title, metroOnly = true)
    val localMetro = metro.chosen ?: if (target.endsWith("站"))
        CityAtlas.namedPassengerStation(town, title, metro = true) else null
    val names = setOf(target, target.removePrefix(town.adminStem().placeKey()))
    val objects = (listOfNotNull(rail.chosen, localMetro, place.chosen) +
        rail.candidates + metro.candidates + place.candidates).distinctBy { it.id }.filter { site ->
        if (site === localMetro) true
        else (listOf(site.name) + site.aliases).any {
            val label = it.placeKey()
            if (site.kind in stations) label.removeSuffix("站") == target.removeSuffix("站")
            else label in names
        }
    }
    if (place.issue == PlaceIssue.CONFLICT || rail.issue == PlaceIssue.CONFLICT || metro.issue == PlaceIssue.CONFLICT) {
        val found = objects.firstOrNull { it.publicObject() && it.kind in stations } ?: return null
        return "OSM · ${found.name}的同名站点标注冲突，请核对票面和线路。"
    }
    val doors = objects.flatMap { index[it.name.placeKey()].orEmpty() }.filter { it.parentId.isNotEmpty() }
    return accessFacts(objects, doors)
}
