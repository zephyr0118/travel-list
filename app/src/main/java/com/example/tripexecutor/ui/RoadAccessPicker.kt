package com.example.tripexecutor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.CancellationException

internal data class LegOrigins(
    val start: GeoPoint? = null, val end: GeoPoint? = null,
    val startPrecise: Boolean = false, val endPrecise: Boolean = false,
    val startName: String? = null, val endName: String? = null,
    val startAccess: RoadAccess? = null, val endAccess: RoadAccess? = null,
)

@Composable
internal fun RoadAccessControls(
    origins: LegOrigins, fromCity: String?, toCity: String?,
    from: RoadAccess?, to: RoadAccess?, enabled: Boolean,
    picker: MutableState<Boolean?> = remember(origins) { mutableStateOf(null) },
    retain: Boolean = false,
    select: (leaving: Boolean, access: RoadAccess?) -> Unit,
) {
    if (origins.start == null && origins.end == null) return
    var picking by picker
    Gap(10)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (leaving in listOf(true, false)) {
            val point = if (leaving) origins.start else origins.end
            if (point == null) continue
            val chosen = if (leaving) from else to
            val heading = if (leaving) "起点" else "终点"
            val action = "更换$heading"
            Row(Modifier.weight(1f).clip(CircleShape).background(paper)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = action) { picking = leaving }
                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                Icon(Icons.Outlined.Place, null, Modifier.size(16.dp), Sub)
                Space(4)
                Text(chosen?.let { "$heading · ${it.name}" } ?: action, color = coal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, lineHeight = 17.sp)
            }
        }
    }
    if (from != null || to != null) {
        Gap(5)
        val automatic = from?.automatic==true || to?.automatic==true
        val manual = from?.automatic==false || to?.automatic==false
        val scope = when {
            retain && manual -> "已记住这段路的选择，原行程地点不变。"
            automatic -> "已按离线地图选取本站关联点，可点上方更换。"
            else -> "所选地点仅用于本次查路。"
        }
        Caption(scope+"进出景区和步行接驳时间另计。")
    }
    val leaving = picking ?: return
    val origin = (if (leaving) origins.start else origins.end) ?: return
    val city = if (leaving) fromCity else toCity
    val chosen = if (leaving) from else to
    val subject = if (leaving) origins.startName else origins.endName
    val context = LocalContext.current.applicationContext
    var query by remember { mutableStateOf("") }
    val candidates by produceState<List<RoadAccess>?>(null, origin, city, leaving, subject) {
        value = try {
            publicAccessPoints(context, origin, leaving, loadForRoute(context, listOf(city)), city, subject)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
    val matches = remember(candidates, query) {
        val text = query.trim()
        candidates?.filter { text.isBlank() || text in it.name || text in it.label }
    }
    TravelChoice(onDismissRequest = { picking = null }, title = {
        Head(if (leaving) "选择附近起点" else "选择附近终点")
    }, text = {
        Column {
            Caption("2.5 公里内的直线距离。附近地点不一定是本站的门，请核对开放和上下车条件。")
            Gap(8)
            Field(query, "搜索附近的门、车站或停车场") { query = it }
            if (chosen != null) Menu(if(retain && !chosen.automatic)"恢复自动选择" else "恢复行程地点", "当前 · ${chosen.name}") {
                select(leaving, null)
                picking = null
            }
            when {
                matches == null -> { Gap(12); Caption("正在读取离线地图…") }
                matches.isEmpty() -> {
                    Gap(12)
                    Caption(if (query.isBlank()) "附近没有已收录的出入口或交通点" else "没有匹配的附近地点")
                }
                else -> key(query) {
                    LazyColumn(Modifier.heightIn(max = 310.dp)) {
                        items(matches, key = { it.ref }) { item ->
                            val text = if (item.ref == chosen?.ref) "✓  ${item.name}" else item.name
                            val relation = if (item.linked) "本站关联 · " else ""
                            Menu(text, "$relation${item.label} · 距原地点约 ${item.distanceMetres} 米") {
                                select(leaving, item)
                                picking = null
                            }
                        }
                    }
                }
            }
            Gap(5)
            Caption("© OpenStreetMap contributors")
        }
    }, confirmButton = { Action("取消") { picking = null } })
}
