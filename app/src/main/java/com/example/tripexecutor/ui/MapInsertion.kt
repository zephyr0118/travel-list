package com.example.tripexecutor.ui

import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.PoolState
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.domain.Op
import com.example.tripexecutor.domain.stopOrders
import com.example.tripexecutor.provider.GeoPoint

internal data class MapInsertion(
    val dayId: String, val rank: Int, val renumber: List<Op>,
) {
    fun ops(title: String, geo: GeoPoint) = listOf(Op("stop", set = mapOf(
        "title" to title.trim().ifEmpty { "地图落点" }, "dayId" to dayId, "sortOrder" to rank.toString(),
        "latitude" to geo.latitude.toString(), "longitude" to geo.longitude.toString(),
        "datum" to "WGS84", "sourceType" to "手动落点",
    ))) + renumber
}

/** Resolve the chosen neighbour by id against the latest snapshot. A stale
 * selection must not silently turn a precise insertion into an append. */
internal fun Book.mapInsertion(dayId: String, beforeId: String?): MapInsertion {
    val rows = on(dayId).toMutableList()
    val index = if (beforeId == null) rows.size else rows.indexOfFirst { it.id == beforeId }
    require(day(dayId) != null && index >= 0) { "行程已变化，请重新选择插入位置" }
    val new = ItemEntity("", trip.id, dayId, PoolState.UNSCHEDULED_DAY,
        ItemType.SIGHTSEEING, "地图落点", sortOrder = 0, createdAt = "", updatedAt = "")
    rows.add(index, new)
    val ranks = stopOrders(rows, setOf(new.id))
    val changes = ranks.filterKeys { it != new.id }.map { (id, rank) ->
        Op("stop", id, mapOf("sortOrder" to rank.toString()))
    }
    return MapInsertion(dayId, ranks.getValue(new.id), changes)
}
