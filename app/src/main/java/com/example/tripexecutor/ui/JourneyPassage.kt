package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.PublicData

/** A quoted entrance is a sign to look for, not an inferred road endpoint. */
internal data class Passage(
    val title: String, val detail: String? = null, val publisher: String? = null,
    val url: String? = null, val destinationName: String? = null, val originName: String? = null,
)

private val northGate = Passage(
    "神武门 → 景山南门",
    "出神武门，按过街指引到景山南门。",
    "公园指引", "https://gygl.beijing.gov.cn/whgy/whgy_wsgc/201912/t20191206_885562.html",
    "北京景山公园南门", "北京故宫博物院神武门",
)

internal fun ItemEntity.passageFrom(from: ItemEntity, day: DayEntity?): Passage? {
    if (day == null || dayId != day.id || from.dayId != day.id || tripId != day.tripId ||
        from.tripId != tripId || from.id == id || from.status == ItemStatus.SKIPPED ||
        status == ItemStatus.SKIPPED || unconfirmedCloudPlace() || from.unconfirmedCloudPlace()) return null
    // A stored direction may have become stale when a stop was moved.
    // Never revive it or silently replace it with an unrelated preset.
    if (arrivalHint != null) return arrivalGuideFrom(from, day)?.let { Passage(it) }
    if (!entranceNote.isNullOrBlank() || !from.dropoff.isNullOrBlank() || !boarding.isNullOrBlank() ||
        sourceType?.contains("｜抵达") == true) return null
    if (handbookSite(day.primaryCity) != "景山公园") return null
    return when (from.handbookSite(day.primaryCity)) {
        "故宫博物院", "故宫" -> northGate
        else -> null
    }
}

@Composable internal fun rememberPassage(vm: MainViewModel, from: ItemEntity, to: ItemEntity, day: DayEntity?): Passage? {
    val suggestion = remember(from, to, day) { to.passageFrom(from, day) } ?: return null
    val changed by PublicData.choiceRevisionTick.collectAsState()
    return remember(from, to, day, changed, suggestion) {
        if (PublicData.choice(vm.context, from, from.city ?: day?.primaryCity) != null ||
            PublicData.choice(vm.context, to, to.city ?: day?.primaryCity) != null) null else suggestion
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun PassageNote(
    vm: MainViewModel, passage: Passage, findGate: ((String) -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth().testTag("leg-passage").padding(top = 9.dp, bottom = 3.dp)) {
        val compact = passage.detail == null
        if (compact) {
            Text("建议走法", fontSize = 13.sp, lineHeight = 19.sp, color = journeyBlue)
            Gap(3)
            ArticleParagraph(passage.title, "directions-" + passage.title, lines = 3)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(JourneyIcons.walk, null, tint = journeyBlue, modifier = Modifier.size(17.dp))
                Space(6)
                Text(passage.title, color = coal, fontSize = 15.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold)
            }
            Gap(4)
            Text(passage.detail.orEmpty(), color = Ink, fontSize = 14.sp, lineHeight = 22.sp)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                if (findGate != null && passage.destinationName != null) {
                    TextButton({ findGate(passage.destinationName) }, Modifier.testTag("passage-gate"),
                        contentPadding = PaddingValues(0.dp)) {
                        Text("地图找南门", color = journeyBlue, fontSize = 14.sp)
                        Space(4)
                        Icon(Icons.Outlined.Place, null, Modifier.size(15.dp), tint = journeyBlue)
                    }
                }
                if (passage.url != null && passage.publisher != null) {
                    TextButton({ vm.context.openSource(passage.url) }, contentPadding = PaddingValues(0.dp)) {
                        Text(passage.publisher, color = muted, fontSize = 13.sp)
                        Space(4)
                        Icon(Icons.Outlined.OpenInNew, null, Modifier.size(14.dp), tint = muted)
                    }
                }
            }
        }
    }
}

/** Status text describes exactly what a traveller can check, even for
 * uncertain areas. A mode without a road never shows a time or distance. */
internal fun legModeHint(mode: String, loaded: Boolean, needsGate: Boolean, valid: Boolean): String = when {
    !loaded -> when (mode) {
        "步行" -> "核对出入口与步道"
        "骑行" -> "核对可骑行路段"
        "打车" -> "确认接送地点"
        "驾车" -> "查目的地周边停车场"
        else -> "核对站点与班次"
    }
    needsGate -> when (mode) {
        "步行" -> "选好门再查步道"
        "骑行" -> "核对禁骑区与停车点"
        "打车" -> "先选上下车地点"
        "驾车" -> "先找附近停车场"
        else -> "核对站点与出入口"
    }
    !valid -> when (mode) {
        "步行" -> "按名称找入口"
        "骑行" -> "核对可骑行路段"
        "打车" -> "确认接送地点"
        "驾车" -> "核对停车位置"
        else -> "核对附近车站"
    }
    else -> when (mode) {
        "步行" -> "查步行路程"
        "骑行" -> "查可骑行路线"
        "打车" -> "车程不含等车"
        "驾车" -> "查路线，不含停车"
        else -> "去地图核对班次"
    }
}
