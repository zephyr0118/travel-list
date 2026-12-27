package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*

internal enum class StopPattern {
    VISIT, GALLERY, TRAIL, STROLL, CAMERA, TABLE, BITE, MARKET, NIGHT, RETURN,
    BAG, TICKET, LOCAL_RIDE, PAUSE, NOTE, EVENT
}

private val photoTitle = Regex("日[出落]|晨曦|机位|摄影|拍照|观景台|晚霞")
private val streetTitle = Regex("老街|古城|街区|步行街|[Cc]ity ?[Ww]alk")
private val tourTitle = Regex("徒步|登山|登顶|步道|风景区|栈道")
private val hallTitle = Regex("博物[馆院]|美术馆|纪念馆|展览馆|艺术馆|陈列馆")
private val marketTitle = Regex("夜市|市集|美食街|小吃街|菜市场")

internal fun ItemEntity.pattern(returning: Boolean = false): StopPattern = when {
    layout() in setOf(StopLayout.LINK, StopLayout.METRO, StopLayout.BUS) -> StopPattern.LOCAL_RIDE
    face() == StopFace.TICKET -> StopPattern.TICKET
    face() == StopFace.LUGGAGE -> StopPattern.BAG
    type == ItemType.NOTE -> StopPattern.NOTE
    face() == StopFace.NOTE -> StopPattern.PAUSE
    type == ItemType.HOTEL -> if (returning) StopPattern.RETURN else StopPattern.NIGHT
    subtype in setOf("food_area", "market") || marketTitle.containsMatchIn(title) -> StopPattern.MARKET
    type == ItemType.FOOD -> if (subtype == "snack") StopPattern.BITE else StopPattern.TABLE
    subtype == "museum" -> StopPattern.GALLERY
    subtype in setOf("photo", "sunrise", "sunset") || photoTitle.containsMatchIn(title) -> StopPattern.CAMERA
    subtype == "trail" || tourTitle.containsMatchIn(title) -> StopPattern.TRAIL
    subtype == "stroll" || streetTitle.containsMatchIn(title) -> StopPattern.STROLL
    hallTitle.containsMatchIn(title) -> StopPattern.GALLERY
    type == ItemType.ACTIVITY -> StopPattern.EVENT
    else -> StopPattern.VISIT
}

internal data class StopContext(val returning: Boolean = false, val pair: ItemEntity? = null)

/** Only match unambiguous tasks in itinerary order. Never pair a bag in one
 * city with a pickup in another city, or two simultaneous deposits. */
internal fun List<ItemEntity>.stopContexts(): Map<String, StopContext> {
    val hotels = mutableSetOf<Triple<String?, String, String?>>()
    val waiting = mutableListOf<ItemEntity>()
    return buildMap {
        for (s in this@stopContexts) {
            if (s.dayId == null || s.status == ItemStatus.SKIPPED || s.type != ItemType.HOTEL) continue
            when (s.subtype) {
                "luggage_drop" -> waiting += s
                "luggage_pickup" -> {
                    val options = waiting.filter { it.dayId == s.dayId &&
                        (it.city == null || s.city == null || it.city == s.city) &&
                        (it.address == null || s.address == null || it.address == s.address) }
                    val match = options.singleOrNull() ?: continue
                    put(s.id, StopContext(pair = match))
                    put(match.id, StopContext(pair = s))
                    waiting.remove(match)
                }
                "check_out" -> Unit
                else -> if (!hotels.add(Triple(s.city ?: s.dayId, s.title.trim(), s.address)))
                    put(s.id, StopContext(returning = true))
            }
        }
    }
}

internal data class StopCopy(
    val pattern: StopPattern,
    val heading: String,
    val label: String,
    val accent: String?,
    val body: String?,
    val path: List<String>,
)

private val joinSteps = Regex(" *[→➜⟶] *")
internal fun String.shortNodes(): List<String> = split(joinSteps).map(String::trim).filter(String::isNotEmpty)
    .takeIf { parts -> parts.size in 2..8 && parts.all { it.length <= 18 } }.orEmpty()

internal fun ItemEntity.stopCopy(model: StationView, context: StopContext): StopCopy {
    val pattern = pattern(context.returning)
    val label = when (pattern) {
        StopPattern.GALLERY -> when {
            !bookingNote.isNullOrBlank() -> "展馆 · 预约"
            lastEntry != null -> "限时入场"
            durationMinutes != null && durationMinutes <= 55 -> "短线看展"
            durationMinutes != null && durationMinutes >= 90 -> "慢逛展馆"
            else -> "展馆"
        }
        StopPattern.TRAIL -> "徒步"
        StopPattern.STROLL -> "漫步"
        StopPattern.CAMERA -> "拍照"
        StopPattern.RETURN -> "回酒店"
        StopPattern.NIGHT -> nights?.takeIf { it > 0 }?.let { model.category + " · $it 晚" } ?: model.category
        StopPattern.BITE -> "小吃"
        StopPattern.LOCAL_RIDE -> when (subtype) {
            "taxi" -> "打车"
            "walk" -> "步行"
            else -> model.category
        }
        StopPattern.TABLE -> "用餐"
        StopPattern.MARKET -> if (type == ItemType.FOOD) "寻味" else "市集"
        StopPattern.NOTE -> "笔记"
        else -> model.category
    }
    val accent = when (pattern) {
        StopPattern.BAG -> context.pair?.let {
            val what = if (subtype == "luggage_drop") "取回" else "寄存"
            it.startLocalTime?.let { time -> "$time $what" } ?: if (subtype == "luggage_drop") "已安排取回" else "已安排寄存"
        }
        StopPattern.GALLERY, StopPattern.EVENT -> model.limit ?: bookingNote?.takeIf { it.length <= 29 }
        StopPattern.TABLE, StopPattern.BITE -> priceNote?.takeIf { it.length <= 23 }
        StopPattern.CAMERA, StopPattern.TRAIL, StopPattern.STROLL -> model.limit
        StopPattern.TICKET, StopPattern.LOCAL_RIDE -> null
        else -> model.limit
    }?.trim()?.takeIf { it.isNotBlank() }
    val anchor = cloudAnchorNote()
    val text = if (anchor == null) model.copy else model.copy?.lines()?.mapNotNull { line ->
        line.removePrefix(anchor).trimStart('。', ' ').takeUnless(String::isBlank)
    }?.joinToString("\n")
    val body = text?.lines()?.filterNot { line ->
        line == accent || (line == model.limit && pattern == StopPattern.TICKET && lastEntry == null && closingTime == null) ||
            (line == "计划入住 $nights 晚" && pattern == StopPattern.NIGHT)
    }?.joinToString("\n")?.trim()?.takeIf { it.isNotBlank() }
    val path = if (pattern in setOf(StopPattern.TRAIL, StopPattern.STROLL, StopPattern.MARKET,
            StopPattern.GALLERY, StopPattern.VISIT, StopPattern.EVENT)) {
        val steps = beats().map { it.action.trim() }.filter { it.isNotBlank() }
        steps.takeIf { it.size in 2..8 && it.all { name -> name.length <= 18 } }
            ?: body?.lineSequence()?.map { it.shortNodes() }?.firstOrNull { it.isNotEmpty() }.orEmpty()
    } else emptyList()
    val rest = if (path.isEmpty()) body else body?.lines()?.filterNot { it.shortNodes() == path || it in path }
        ?.joinToString("\n")?.trim()?.takeIf { it.isNotBlank() }
    val heading = model.number?.let { "$it." }.orEmpty() + title
    return StopCopy(pattern, heading, label, accent, rest, path)
}
