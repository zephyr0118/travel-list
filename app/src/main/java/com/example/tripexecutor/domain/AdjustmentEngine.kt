package com.example.tripexecutor.domain

import com.example.tripexecutor.data.AdjustmentProposal
import com.example.tripexecutor.data.ChangeType
import com.example.tripexecutor.data.FixedLevel
import com.example.tripexecutor.data.ItemChange
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.Priority
import java.security.MessageDigest
import javax.inject.Inject

enum class AdjustmentStrategy { SHIFT_ALL, COMPRESS, REMOVE_LOW_PRIORITY, MANUAL }

class AdjustmentEngine @Inject constructor() {
    fun propose(items: List<ItemEntity>, adjustmentMinutes: Int, strategy: AdjustmentStrategy): AdjustmentProposal {
        val ordered = items.filter { it.startLocalTime != null && it.status.name=="PLANNED" && it.purchased!=true && it.priority!=Priority.MUST_GO }.sortedWith(compareBy<ItemEntity> { minutes(it.startLocalTime!!) }.thenBy { it.sortOrder })
        if (adjustmentMinutes <= 0) return earlyProposal(ordered, -adjustmentMinutes)
        var remaining = adjustmentMinutes
        val changes = mutableListOf<ItemChange>(); val warnings = mutableListOf<String>()
        var consumed = 0
        ordered.filter { it.type == ItemType.BUFFER && !it.bufferLocked && (it.durationMinutes ?: 0) > 0 }.forEach { buffer ->
            if (remaining <= 0) return@forEach
            val take = minOf(remaining, buffer.durationMinutes ?: 0); remaining -= take; consumed += take
            changes += ItemChange(buffer.id, ChangeType.CHANGE_DURATION, oldDuration = buffer.durationMinutes,
                newDuration = (buffer.durationMinutes ?: 0) - take, description = "消耗机动时间 $take 分钟")
        }
        val nextHard = ordered.firstOrNull { it.fixedLevel == FixedLevel.HARD }
        val maximum = nextHard?.let { hard ->
            val previousEnd = ordered.takeWhile { it.id != hard.id }.filter { it.type != ItemType.BUFFER }.maxOfOrNull { endMinutes(it) }
            if (previousEnd == null) remaining else (minutes(hard.startLocalTime!!) - previousEnd).coerceAtLeast(0)
        }
        if (remaining > 0) when (strategy) {
            AdjustmentStrategy.SHIFT_ALL -> {
                ordered.filter { it.type != ItemType.BUFFER }.forEach { item ->
                    when (item.fixedLevel) {
                        FixedLevel.HARD -> warnings += "${item.title} 是 Hard Fixed，保持 ${item.startLocalTime} 不变"
                        FixedLevel.SOFT -> changes += move(item, remaining, true)
                        FixedLevel.FLEXIBLE -> changes += move(item, remaining, false)
                    }
                }
                if (maximum != null && remaining > maximum) warnings += "下一固定预约前最多顺延 $maximum 分钟，需压缩或删除其他项目"
            }
            AdjustmentStrategy.COMPRESS -> {
                var need = remaining
                ordered.filter { compressible(it) && it.fixedLevel != FixedLevel.HARD }.forEach { item ->
                    if (need <= 0) return@forEach
                    val current = item.durationMinutes ?: return@forEach
                    val min = minimumDuration(item); val cut = minOf(need, (current - min).coerceAtLeast(0)); need -= cut
                    if (cut > 0) changes += ItemChange(item.id, ChangeType.CHANGE_DURATION, oldDuration = current, newDuration = current - cut, description = "${item.title} 缩短 $cut 分钟")
                }
                if (need > 0) warnings += "在最低停留时长约束下仍有 $need 分钟无法消化"
                remaining = need
            }
            AdjustmentStrategy.REMOVE_LOW_PRIORITY -> {
                var need = remaining
                ordered.filter { it.fixedLevel != FixedLevel.HARD && it.type !in setOf(ItemType.BUFFER, ItemType.NOTE) }
                    .sortedBy { priorityRank(it.priority) }.forEach { item ->
                        if (need <= 0) return@forEach
                        changes += ItemChange(item.id, ChangeType.MOVE_TO_POOL, description = "将 ${item.title} 移回 Trip Pool")
                        need -= item.durationMinutes ?: 30
                    }
                remaining = need.coerceAtLeast(0)
                if (remaining > 0) warnings += "移除低优先级项目后仍不足 $remaining 分钟"
            }
            AdjustmentStrategy.MANUAL -> warnings += "手动模式不会自动修改项目，请在时间轴中逐项编辑"
        }
        return AdjustmentProposal(stableId(items, adjustmentMinutes, strategy), changes, warnings.distinct(), consumed, remaining, maximum)
    }

    private fun earlyProposal(items: List<ItemEntity>, early: Int): AdjustmentProposal {
        val warnings = if (early > 0) listOf("提前 $early 分钟：可提前下一站、插入 Trip Pool 地点或保持原计划") else emptyList()
        return AdjustmentProposal(stableId(items, -early, AdjustmentStrategy.SHIFT_ALL), emptyList(), warnings, 0, -early)
    }
    private fun move(item: ItemEntity, by: Int, soft: Boolean): ItemChange = ItemChange(item.id, ChangeType.MOVE_TIME,
        oldStart = item.startLocalTime, newStart = format(minutes(item.startLocalTime!!) + by), description = "${item.title} 顺延 $by 分钟", requiresSoftFixedConfirmation = soft)
    private fun compressible(item: ItemEntity) = item.type !in setOf(ItemType.HOTEL, ItemType.TRANSIT, ItemType.NOTE) && (item.durationMinutes ?: 0) > 0
    private fun minimumDuration(item: ItemEntity): Int {
        item.minDurationMinutes?.let { return it }
        val default = maxOf(15, ((item.durationMinutes ?: 0) * .6).toInt())
        return if (item.type == ItemType.FOOD) maxOf(30, default) else default
    }
    private fun priorityRank(value: Priority) = when (value) { Priority.OPTIONAL -> 0; Priority.PREFER -> 1; Priority.MUST_GO -> 2 }
    private fun endMinutes(item: ItemEntity) = minutes(item.startLocalTime!!) + (item.durationMinutes ?: 0)
    private fun minutes(value: String) = value.substringBefore(':').toInt() * 60 + value.substringAfter(':').toInt()
    private fun format(value: Int): String { require(value in 0..1439) { "请明确选择跨日日期" }; val v=value; return "%02d:%02d".format(v / 60, v % 60) }
    private fun stableId(items: List<ItemEntity>, minutes: Int, strategy: AdjustmentStrategy): String {
        val input = items.sortedBy { it.id }.joinToString("|") { "${it.id}:${it.startLocalTime}:${it.durationMinutes}:${it.fixedLevel}:${it.priority}" } + ":$minutes:$strategy"
        return MessageDigest.getInstance("SHA-256").digest(input.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}
