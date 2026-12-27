package com.example.tripexecutor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*

internal fun LegTiming.caption(view: ConnectionView, measured: Boolean, from: ItemEntity, to: ItemEntity): String {
    transferCheck(from, to, view.mode)?.let { return it }
    val label = when {
        includesApproach -> "上一段已到站"
        travel == null && travelBudget != null && travelBudget != gap -> limitLabel ?: view.caption
        travel == null -> view.caption
        measured -> "路网约 " + view.caption.substringBefore(" · 缺")
        else -> "预计 " + shortMinutes(travel)
    }
    return listOfNotNull(view.mode?.takeUnless { includesApproach }, label).joinToString(" · ")
}

private fun LegTiming.detail(): String? = when {
    needsGate -> listOfNotNull(arrival?.let { "约 $it 到" }, "提前量待核").joinToString(" · ")
    arrival != null && target != null && boarding -> "约 $arrival $destinationLabel  ·  $targetLabel $target"
    arrival != null && spare != null && spare <= 0 -> "约 $arrival 到达"
    else -> null
}

@Composable internal fun LegConnection(
    from: ItemEntity, to: ItemEntity, timing: LegTiming, view: ConnectionView,
    measured: Boolean, directions: String?, edit: Boolean, open: () -> Unit, recheck: Boolean = false,
) {
    TraceJourneyPass("connection")
    val route = timing.caption(view, measured, from, to)
    val tint = when {
        timing.conflict -> C.error
        timing.transferCheck(from, to, view.mode) != null -> journeyBlue
        else -> muted
    }
    val rail = if (paper == Color.White) Color(0xffb8c9d3) else C.outline
    val showClock = !edit && timing.boarding && timing.spare != null
    val hint = if (edit) null else timing.detail()
    val margin = if (timing.boarding || timing.conflict || (timing.spare ?: 16L) <= 15L) timing.margin else null
    val glyphX = if (edit) 14.dp else 30.dp
    Row(Modifier.fillMaxWidth().testTag("leg:" + to.id).clickable(role = Role.Button,
        onClickLabel = from.title + "到" + to.title + "的交通信息", onClick = open)
        .drawBehind {
            val x = glyphX.toPx()
            val path = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx()))
            drawLine(rail, Offset(x, 5.dp.toPx()), Offset(x, size.height - 5.dp.toPx()),
                strokeWidth = 1.6.dp.toPx(), pathEffect = path)
        }
        .heightIn(min = if (edit) 48.dp else 56.dp)
        .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(glyphX * 2).height(32.dp), contentAlignment = Alignment.Center) {
            Icon(legIcon(view.mode), null, Modifier.background(paper, CircleShape).padding(5.dp)
                .size(17.dp), tint = tint)
        }
        Space(if (edit) 12 else 14)
        Column(Modifier.weight(1f)) {
            if (recheck) {
                Text("从「" + (from.dropoff ?: from.title) + "」重新核对交通", color = journeyBlue,
                    fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Gap(2)
            }
            if (showClock) {
                Text(route, fontSize = 13.sp, lineHeight = 19.sp, color = muted)
                Gap(3)
                TimingStrip(timing)
            } else {
                val count = listOfNotNull(route, margin).joinToString("  ·  ")
                Text(count, fontSize = 13.sp, lineHeight = 19.sp, color = tint,
                    fontWeight = if (timing.conflict) FontWeight.SemiBold else FontWeight.Medium)
                if (hint != null) {
                    Gap(2)
                    Text(hint, fontSize = 13.sp, lineHeight = 19.sp, color = if (timing.conflict) C.error else coal,
                        style = numberStyle)
                }
            }
            if (directions != null) {
                Gap(2)
                Text("建议 · " + directions, color = muted, fontSize = 13.sp, lineHeight = 19.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = tint)
    }
}

@Composable private fun TimingStrip(timing: LegTiming) {
    val narrow = journeyWidth() < 336.dp || LocalDensity.current.fontScale > 1.2f ||
        listOfNotNull(timing.arrival, timing.target, timing.spare?.let { shortMinutes(kotlin.math.abs(it)) })
            .any { it.length > 6 }
    val values = listOfNotNull(
        timing.arrival?.let { ("预计" + timing.destinationLabel) to it },
        timing.target?.let { timing.targetLabel to it },
        timing.spare?.let { (if (it < 0L) "缺口" else "机动") to shortMinutes(kotlin.math.abs(it)) },
    )
    val color = if (timing.conflict) C.error else journeyBlue
    if (narrow) {
        values.forEachIndexed { index, (label, value) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = muted, fontSize = 13.sp, lineHeight = 19.sp)
                Space(10)
                Text(value, color = if (index == 2) color else coal, fontSize = 15.sp, lineHeight = 20.sp,
                    style = numberStyle, fontWeight = FontWeight.SemiBold)
            }
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            values.forEachIndexed { index, (label, value) ->
                Column(Modifier.weight(1f)) {
                    Text(value, color = if (index == 2) color else coal, fontSize = 16.sp, lineHeight = 22.sp,
                        style = numberStyle, fontWeight = FontWeight.Bold)
                    Text(label, color = muted, fontSize = 12.sp, lineHeight = 18.sp)
                }
            }
        }
    }
}

@Composable internal fun TimingPreview(
    vm: MainViewModel, b: Book, from: ItemEntity, to: ItemEntity, minutes: Int?, alternate: Boolean,
    routeName: String, mode: String, delay: Int, onDelay: (Int) -> Unit, close: () -> Unit,
) {
    val timing = remember(b, from, to, minutes, delay, alternate) {
        b.legTiming(from, to, minutes, delay, alternate)
    }
    val status = timing.transferCheck(from, to, mode) ?: when {
        timing.includesApproach -> "上一段已包含到站交通"
        minutes != null -> routeName + shortMinutes(minutes.toLong())
        timing.limitLabel != null -> timing.limitLabel + " · 路程待查"
        timing.gap == null -> "两站时间待核"
        timing.gap < 0L -> "时间重叠 " + shortMinutes(-timing.gap)
        else -> "可用间隔 " + shortMinutes(timing.gap) + " · 路程待查"
    }
    val note = listOfNotNull(
        status,
        if (timing.needsGate) timing.needsEarlyArrival else to.gate?.takeIf { it > 0 }?.let { "提前 $it 分钟" },
        timing.reserve.takeIf { it > 0 }?.let { "另留 $it 分钟" }
    ).joinToString(" · ")
    Column(Modifier.fillMaxWidth().testTag("leg-timing").padding(vertical = 10.dp)) {
        val missing = if (timing.gap != null || minutes != null) null else when {
            from.startLocalTime == null || (from.durationMinutes == null && from.endLocalTime == null) -> from
            to.startLocalTime == null -> to
            else -> null
        }
        if (missing != null) {
            Row(Modifier.fillMaxWidth().testTag("leg-add-time")
                .clickable(role = Role.Button, onClickLabel = "补充「" + missing.title + "」的安排时间") {
                    close()
                    vm.edit("stop", missing.id)
                }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (missing == from) "还缺上一站的离开时间" else "还缺下一站的开始时间",
                    Modifier.weight(1f), color = muted, fontSize = 13.sp, lineHeight = 20.sp)
                Space(8)
                Text("补时间", fontSize = 14.sp, color = journeyBlue, fontWeight = FontWeight.SemiBold)
                Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), tint = journeyBlue)
            }
            if (timing.boarding || timing.reserve > 0L)
                Text(note, color = muted, fontSize = 13.sp, lineHeight = 20.sp)
        } else Text(note, fontSize = 13.sp, lineHeight = 20.sp,
            color = if (timing.conflict) C.error else muted)
        if (minutes == null && timing.target != null && timing.travelBudget != null) {
            Gap(3)
            Row(Modifier.fillMaxWidth().heightIn(min = if (delay > 0) 48.dp else 24.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(timing.targetLabel + " " + timing.target + if (delay > 0) " · 已晚走 $delay 分钟" else "",
                    Modifier.weight(1f), fontSize = 14.sp, lineHeight = 21.sp, color = coal, style = numberStyle,
                    fontWeight = FontWeight.Medium)
                if (delay > 0) TextButton({ onDelay(0) }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("按时", color = journeyBlue)
                }
            }
        }
        if (timing.spare != null) {
            Gap(9)
            TimingStrip(timing)
            Gap(5)
            if (timing.latestStart != null && !timing.includesApproach) {
                Text("最迟 " + timing.latestStart + " 出发" +
                    if (from.timezoneId != to.timezoneId) " · 以下一站当地时间计" else "",
                    color = if (timing.conflict) C.error else muted, fontSize = 13.sp, lineHeight = 19.sp)
            }
            val columns = if (LocalDensity.current.fontScale > 1.35f) 2 else 4
            for (row in listOf(0, 15, 40, 60).chunked(columns)) Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                row.forEach { late ->
                    val selected = late == delay
                    val name = if (late == 0) "按时" else "+$late 分"
                    Box(Modifier.weight(1f).testTag("delay-$late")
                        .selectable(selected, role = Role.RadioButton) { onDelay(late) }
                        .heightIn(min = 48.dp).padding(vertical = 4.dp)
                        .background(if (selected) C.primaryContainer else chalk, CircleShape)
                        .semantics { contentDescription = if (late == 0) "按时出发" else "晚走 $late 分钟" },
                        contentAlignment = Alignment.Center) {
                        Text(name, Modifier.padding(horizontal = 4.dp, vertical = 8.dp), fontSize = 13.sp,
                            lineHeight = 18.sp, color = if (selected) journeyBlue else muted,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
            if (timing.conflict) {
                Row(Modifier.fillMaxWidth().testTag("delay-alternatives").clickable(role = Role.Button, onClickLabel = "让 AI 比较替代交通") {
                    close()
                    val late = if (delay == 0) "按计划走" else "晚走 $delay 分钟"
                    vm.studio.open(b.trip.id, to.id, "从「" + from.title + "」到「" + to.title +
                        "」，" + late + "，目前" + timing.margin +
                        "。比较地铁、打车或缩短前一站停留的方案，保留已订班次，先别修改。")
                }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    val better = when {
                        timing.travelBudget == null -> "上一段需提前结束，请核对到站时间"
                        timing.travelBudget <= 0 -> "只换交通方式来不及，请提前出发"
                        else -> timing.limitLabel + "，可换更快的路线"
                    }
                    Text(better, Modifier.weight(1f), color = C.error, fontSize = 13.sp, lineHeight = 19.sp)
                    Space(6)
                    Text("问 AI", color = journeyBlue, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), tint = journeyBlue)
                }
            } else {
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    val label = if (delay == 0) "试算晚走几分钟的影响，不改行程"
                        else "试算晚走 $delay 分钟，原计划保持不变"
                    Text(label, color = muted, fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
        }
    }
}
