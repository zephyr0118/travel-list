package com.example.tripexecutor

import com.example.tripexecutor.data.FixedLevel
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.PoolState
import com.example.tripexecutor.data.Priority

fun item(
    id: String,
    start: String?,
    duration: Int,
    type: ItemType = ItemType.SIGHTSEEING,
    fixed: FixedLevel = FixedLevel.FLEXIBLE,
    priority: Priority = Priority.PREFER,
    bufferLocked: Boolean = false,
) = ItemEntity(id, "trip", "day", if (start == null) PoolState.UNSCHEDULED_DAY else PoolState.SCHEDULED,
    type, id, startLocalTime = start, durationMinutes = duration, fixedLevel = fixed, priority = priority,
    bufferLocked = bufferLocked, sortOrder = id.hashCode(), createdAt = "2026-01-01T00:00:00Z", updatedAt = "2026-01-01T00:00:00Z")
